use serde_json::{json, Value};
use std::time::Instant;
use super::{AiModelEntry, AiRequestTelemetry, AiToolCallRecord, AiToolSpec, MAX_ERROR_BODY_BYTES, MAX_JSON_BODY_BYTES, MAX_SMALL_JSON_BYTES, PromptImageRef, StageTiming, apply_body_patch, apply_reasoning_effort, apply_transport_to_request, compute_cost_usd, effective_provider_label, extract_image_ref_from_chat_json, extract_json_object, extract_reasoning_text, has_active_transport_plugin, lookup_model_benchmarks, now_id, proxy_label, read_response_json_capped, read_response_text_capped, resolve_ai_transport_for_url, strip_reasoning_params, telemetry_provider_with_gateway};

pub struct DecisionOutcome {
    pub proceed: bool,
    pub reason: String,
    pub suggested_mode: Option<String>,
    pub needs_web_search: Option<bool>,
    pub log: Option<AiRequestTelemetry>,
}

pub(super) fn is_native_decision_model(model: &AiModelEntry) -> bool {
    let lower = model.model_name.trim().to_ascii_lowercase();
    model.base_url.trim().trim_end_matches('/').ends_with("/decisions")
        || lower.contains("pplx-decider")
        || lower.starts_with("typesafe/jev")
        || lower.starts_with("cloudflare/clef")
        || lower.contains("-decider")
        || lower.contains("/decider")
}

fn decision_endpoint(base_url: &str) -> String {
    let base = base_url.trim().trim_end_matches('/');
    if base.ends_with("/decisions") {
        return base.to_string();
    }
    let base = base.strip_suffix("/chat/completions").unwrap_or(base);
    let origin = ["/api/v1", "/v1", "/api/alpha", "/api"]
        .iter()
        .find_map(|suffix| base.strip_suffix(suffix))
        .unwrap_or(base);
    format!("{origin}/api/alpha/decisions")
}

fn decision_questions(task: &str) -> Value {
    if task.starts_with("agent_route:") {
        json!({
            "mode": {"type":"choice", "instructions":"Classify the user's requested action.",
                "criteria": {"chat":"General assistant or any tool request", "summarize":"Summarize the current page",
                    "modify_code":"Explicitly modify current page styles", "search_sources":"Find sources",
                    "fact_check":"Verify specific claims"}},
            "needs_web_search": {"type":"choice", "instructions":"Is independent public web research needed?",
                "criteria":{"yes":"Needs independent research", "no":"Can be answered from provided context"}}
        })
    } else {
        let criteria = if task == "image_has_translatable_text" {
            json!({"yes":"Image probably contains readable text or evidence is inconclusive", "no":"Clearly decorative and without text"})
        } else {
            json!({"yes":"Page requires translation to the target language or evidence is inconclusive", "no":"Page text is already in the target language"})
        };
        json!({"proceed":{"type":"choice", "instructions":"Decide whether the browser should run this translation step.", "criteria":criteria}})
    }
}

pub(super) async fn run_decision_gate(
    decision_model: Option<&AiModelEntry>,
    task_name: &str,
    prompt_summary: &str,
    heuristic_pass: bool,
    heuristic_reason: &str,
    estimated_saved_usd: f64,
) -> DecisionOutcome {
    let Some(dm) = decision_model else {
        return DecisionOutcome {
            proceed: heuristic_pass,
            reason: heuristic_reason.to_string(),
            suggested_mode: None,
            needs_web_search: None,
            log: None,
        };
    };
    if dm.base_url.trim().is_empty() || (dm.api_key.trim().is_empty() && !has_active_transport_plugin()) {
        return DecisionOutcome {
            proceed: heuristic_pass,
            reason: heuristic_reason.to_string(),
            suggested_mode: None,
            needs_web_search: None,
            log: None,
        };
    }

    let started = Instant::now();
    let dm_name = dm.model_name.clone();
    let mut dm_proxy_label = proxy_label(&dm.proxy_uri);
    let bench = lookup_model_benchmarks(&dm_name, "decision");
    let mut provider_label = effective_provider_label(dm, &bench);

    let mut allow = heuristic_pass;
    let mut reasoning = heuristic_reason.to_string();
    let mut suggested_mode: Option<String> = None;
    let mut needs_web_search: Option<bool> = None;
    let mut input_tokens = 0u32;
    let mut cached_tokens = 0u32;
    let mut output_tokens = 0u32;
    let mut status = "error".to_string();
    let mut err_msg: Option<String> = None;
    let mut ttft_ms = 0u64;

    let mut native = is_native_decision_model(dm);
    let initial_url = native.then(|| decision_endpoint(&dm.base_url));
    match resolve_ai_transport_for_url(
        dm,
        "decision_gate",
        "chat/completions",
        initial_url.as_deref(),
        false,
    ) {
        Ok(transport) => {
            dm_proxy_label = transport.effective_proxy_label.clone();
            provider_label = telemetry_provider_with_gateway(provider_label, &transport);
            let mut endpoint = transport.endpoint_url.clone();
            let native_body = || {
                json!({
                    "model": dm.model_name,
                    "state": {"task": task_name, "context": prompt_summary},
                    "questions": decision_questions(task_name)
                })
            };
            let mut body = if native {
                native_body()
            } else {
                let mut chat = json!({
                    "model": dm.model_name,
                    "temperature": 0.0,
                    "max_tokens": 160,
                    "messages": [
                        {
                            "role": "system",
                            "content": "You are a fast Decision Model gate. Reply strictly with valid JSON {\"proceed\": true|false, \"reason\": \"short\", \"mode\": \"chat|summarize|modify_code|search_sources|fact_check\", \"needs_web_search\": true|false}."
                        },
                        { "role": "user", "content": format!("Task: {task_name}\nContext: {prompt_summary}") }
                    ]
                });
                if let Some(sub) = dm
                    .preferred_sub_provider
                    .as_deref()
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                {
                    chat["provider"] = json!({ "order": [sub], "allow_fallbacks": true });
                }
                chat
            };
            let applied_reasoning = !native && apply_reasoning_effort(&mut body, dm);
            if applied_reasoning {
                body["max_tokens"] = json!(512);
            }
            apply_body_patch(&mut body, &transport);

            let mut req_start = Instant::now();
            let send_res = match apply_transport_to_request(
                transport.client.post(&endpoint),
                &transport,
                true,
            )
            .json(&body)
            .send()
            .await
            {
                Ok(resp) if applied_reasoning && matches!(resp.status().as_u16(), 400 | 422) => {
                    strip_reasoning_params(&mut body);
                    req_start = Instant::now();
                    apply_transport_to_request(
                        transport.client.post(&endpoint),
                        &transport,
                        true,
                    )
                    .json(&body)
                    .send()
                    .await
                }
                other => other,
            };
            let send_res = match send_res {
                Ok(resp) if !resp.status().is_success() => {
                    let code = resp.status();
                    let txt = read_response_text_capped(resp, MAX_ERROR_BODY_BYTES)
                        .await
                        .unwrap_or_default();
                    let txt_lower = txt.to_ascii_lowercase();
                    if !native && code.as_u16() == 400 && (txt_lower.contains("/api/alpha/decisions") || txt_lower.contains("decisions model")) {
                        native = true;
                        endpoint = decision_endpoint(&transport.effective_base_url);
                        body = native_body();
                        req_start = Instant::now();
                        match apply_transport_to_request(
                            transport.client.post(&endpoint),
                            &transport,
                            true,
                        )
                        .json(&body)
                        .send()
                        .await
                        {
                            Ok(r) => Some(r),
                            Err(e) => {
                                ttft_ms = req_start.elapsed().as_millis().max(1) as u64;
                                err_msg = Some(e.without_url().to_string());
                                None
                            }
                        }
                    } else {
                        ttft_ms = req_start.elapsed().as_millis().max(1) as u64;
                        err_msg = Some(format!("HTTP {code}: {}", txt.chars().take(200).collect::<String>()));
                        None
                    }
                }
                Ok(resp) => Some(resp),
                Err(e) => {
                    ttft_ms = req_start.elapsed().as_millis().max(1) as u64;
                    err_msg = Some(e.without_url().to_string());
                    None
                }
            };
            if let Some(resp) = send_res {
                    ttft_ms = req_start.elapsed().as_millis().max(1) as u64;
                    if resp.status().is_success() {
                        match read_response_json_capped(resp, MAX_SMALL_JSON_BYTES).await {
                            Ok(val) => {
                                ttft_ms = req_start.elapsed().as_millis().max(1) as u64;
                                let choice = |name: &str| val["answers"][name]["choice"].as_str();
                                let yes_no = |name| match choice(name) {
                                    Some("yes") => Some(true),
                                    Some("no") => Some(false),
                                    _ => None,
                                };
                                let parsed = if native {
                                    json!({
                                        "proceed": yes_no("proceed"),
                                        "mode": choice("mode"),
                                        "needs_web_search": yes_no("needs_web_search")
                                    })
                                } else {
                                    val["choices"][0]["message"]["content"].as_str()
                                        .and_then(extract_json_object).unwrap_or(Value::Null)
                                };
                                suggested_mode = parsed["mode"].as_str()
                                    .filter(|mode| matches!(*mode, "chat" | "summarize" | "modify_code" | "search_sources" | "fact_check"))
                                    .map(String::from);
                                needs_web_search = parsed["needs_web_search"].as_bool();
                                let valid = if task_name.starts_with("agent_route:") {
                                    suggested_mode.is_some()
                                } else {
                                    parsed["proceed"].as_bool().is_some()
                                };
                                if valid {
                                    status = "success".to_string();
                                    allow = parsed["proceed"].as_bool().unwrap_or(heuristic_pass);
                                    reasoning = parsed["reason"].as_str().filter(|s| !s.trim().is_empty())
                                        .map(String::from)
                                        .unwrap_or_else(|| suggested_mode.as_ref().map(|mode| format!("{}: {mode}", crate::i18n::tr("Route", "Маршрут")))
                                            .unwrap_or_else(|| if allow {
                                                crate::i18n::tr("Translation needed", "Перевод нужен").into()
                                            } else {
                                                crate::i18n::tr("Translation skipped", "Перевод пропущен").into()
                                            }));
                                } else {
                                    err_msg = Some(crate::i18n::tr(
                                        "Model returned a decision outside declared options",
                                        "Модель вернула решение вне объявленных вариантов",
                                    ).into());
                                }
                                let usage = &val["usage"];
                                input_tokens = usage["input_tokens"].as_u64().or_else(|| usage["prompt_tokens"].as_u64()).map(|n| u32::try_from(n).unwrap_or(u32::MAX)).unwrap_or(0);
                                cached_tokens = usage["prompt_tokens_details"]["cached_tokens"].as_u64().map(|n| u32::try_from(n).unwrap_or(u32::MAX)).unwrap_or(0);
                                output_tokens = usage["output_tokens"].as_u64().or_else(|| usage["completion_tokens"].as_u64()).map(|n| u32::try_from(n).unwrap_or(u32::MAX)).unwrap_or(0);
                            }
                            Err(e) => {
                                err_msg = Some(format!("JSON decode error: {e}"));
                            }
                        }
                    } else {
                        let code = resp.status();
                        let txt = read_response_text_capped(resp, MAX_ERROR_BODY_BYTES)
                            .await
                            .unwrap_or_default();
                        err_msg = Some(format!("HTTP {code}: {}", txt.chars().take(200).collect::<String>()));
                    }
            }
        }
        Err(e) => {
            err_msg = Some(e);
        }
    }

    let elapsed = started.elapsed().as_millis().max(1) as u64;
    let cost = if status == "success" {
        compute_cost_usd(&bench, input_tokens, cached_tokens, output_tokens)
    } else {
        0.0
    };
    let savings = if status == "success" && !allow {
        estimated_saved_usd
    } else {
        0.0
    };

    let log = AiRequestTelemetry {
        id: now_id("dec"),
        timestamp_ms: crate::utc_time::now_millis(),
        feature: "decision_gate".into(),
        provider: provider_label,
        model_name: dm_name,
        role: "decision".into(),
        status: status.clone(),
        proxy_used: dm_proxy_label,
        prompt_text_blocks: vec![format!("[{task_name}] {prompt_summary}")],
        prompt_images: Vec::new(),
        provided_tools: vec![AiToolSpec {
            name: "decision_gate".into(),
            description: "Fast binary/routing check to reduce cost and latency".into(),
        }],
        reasoning_block: err_msg.clone().unwrap_or_else(|| reasoning.clone()),
        called_tools: vec![AiToolCallRecord {
            name: "decision_gate".into(),
            description: "Evaluate whether heavy LLM / ImageGen invocation is required".into(),
            arguments_json: json!({ "task": task_name }).to_string(),
            result_summary: if status == "success" {
                format!("proceed={allow}")
            } else {
                format!("error (fail-open proceed={allow})")
            },
        }],
        response_preview: err_msg
            .clone()
            .unwrap_or_else(|| format!("proceed={allow} · {reasoning}")),
        response_images: Vec::new(),
        input_tokens,
        cached_tokens,
        output_tokens,
        total_tokens: input_tokens.saturating_add(output_tokens),
        cost_usd: cost,
        decision_savings_usd: savings,
        ttft_ms,
        tokens_per_sec: if elapsed > 0 && output_tokens > 0 {
            (output_tokens as f64) / (elapsed as f64 / 1000.0)
        } else {
            0.0
        },
        total_duration_ms: elapsed,
        stage_timings: vec![StageTiming {
            stage: "Decision Gate".into(),
            duration_ms: elapsed,
        }],
        error_message: err_msg,
    };

    DecisionOutcome {
        proceed: allow,
        reason: reasoning,
        suggested_mode,
        needs_web_search,
        log: Some(log),
    }
}

pub(super) async fn call_chat_completion(
    model: &AiModelEntry,
    feature: &str,
    system_prompt: &str,
    user_content: Value,
    prompt_text_preview: Vec<String>,
    prompt_images: Vec<PromptImageRef>,
    provided_tools: Vec<AiToolSpec>,
) -> Result<(String, AiRequestTelemetry), String> {
    let started = Instant::now();
    if model.base_url.trim().is_empty() || (model.api_key.trim().is_empty() && !has_active_transport_plugin()) {
        return Err("API key or Base URL not configured for model".into());
    }

    let transport = resolve_ai_transport_for_url(model, feature, "chat/completions", None, false)?;
    let endpoint = transport.endpoint_url.clone();

    let mut body = json!({
        "model": model.model_name,
        "temperature": 0.15,
        "messages": [
            { "role": "system", "content": system_prompt },
            { "role": "user", "content": user_content }
        ]
    });
    if let Some(sub) = model
        .preferred_sub_provider
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        body["provider"] = json!({
            "order": [sub],
            "allow_fallbacks": true
        });
    }
    let applied_reasoning = apply_reasoning_effort(&mut body, model);
    apply_body_patch(&mut body, &transport);

    let mut req_start = Instant::now();
    let preparation_ms = started.elapsed().as_millis() as u64;
    let mut resp = apply_transport_to_request(
        transport.client.post(&endpoint),
        &transport,
        true,
    )
    .json(&body)
    .send()
    .await
    .map_err(|e| e.without_url().to_string())?;
    if applied_reasoning && matches!(resp.status().as_u16(), 400 | 422) {
        strip_reasoning_params(&mut body);
        req_start = Instant::now();
        resp = apply_transport_to_request(
            transport.client.post(&endpoint),
            &transport,
            true,
        )
        .json(&body)
        .send()
        .await
        .map_err(|e| e.without_url().to_string())?;
    }
    let headers_ms = req_start.elapsed().as_millis() as u64;
    let body_started = Instant::now();

    if !resp.status().is_success() {
        let code = resp.status();
        let err_body = read_response_text_capped(resp, MAX_ERROR_BODY_BYTES)
            .await
            .unwrap_or_default();
        return Err(format!("HTTP {code}: {}", err_body.chars().take(180).collect::<String>()));
    }

    let payload: Value = read_response_json_capped(resp, MAX_JSON_BODY_BYTES).await?;
    let total_duration_ms = started.elapsed().as_millis().max(1) as u64;

    let msg = &payload["choices"][0]["message"];
    let content = &msg["content"];
    let text = if let Some(text) = content.as_str() {
        text.to_owned()
    } else if let Some(parts) = content.as_array() {
        parts.iter().filter_map(|part| part["text"].as_str()).collect::<Vec<_>>().join("\n")
    } else {
        String::new()
    };
    let reasoning = extract_reasoning_text(msg);
    let mut response_images = Vec::new();
    if let Some(img_ref) = extract_image_ref_from_chat_json(&payload) {
        let normalized_url = if img_ref.starts_with("data:image/") {
            Some(img_ref)
        } else if !img_ref.starts_with("http://") && !img_ref.starts_with("https://") && img_ref.len() > 64 {
            Some(format!("data:image/png;base64,{img_ref}"))
        } else {
            None
        };
        if let Some(data_url) = normalized_url {
            let kb = (data_url.len() as f64 * 0.75) / 1024.0;
            response_images.push(PromptImageRef {
                label: crate::i18n::tr("Generated image", "Сгенерированное изображение").into(),
                data_url,
                compressed_kb: kb,
            });
        }
    }

    let input_tokens = payload["usage"]["prompt_tokens"]
        .as_u64()
        .map(|n| u32::try_from(n).unwrap_or(u32::MAX))
        .unwrap_or(0);
    let cached_tokens = payload["usage"]["prompt_tokens_details"]["cached_tokens"]
        .as_u64()
        .map(|n| u32::try_from(n).unwrap_or(u32::MAX))
        .unwrap_or(0);
    let output_tokens = payload["usage"]["completion_tokens"]
        .as_u64()
        .map(|n| u32::try_from(n).unwrap_or(u32::MAX))
        .unwrap_or_else(|| u32::try_from((text.len() / 4).max(1)).unwrap_or(u32::MAX));
    let total_tokens = input_tokens.saturating_add(output_tokens);

    let bench = lookup_model_benchmarks(&model.model_name, &model.role);
    let cost_usd = compute_cost_usd(&bench, input_tokens, cached_tokens, output_tokens);
    let decode_ms = body_started.elapsed().as_millis().max(1) as u64;
    let tokens_per_sec = (output_tokens as f64) / (decode_ms as f64 / 1000.0);
    let provider_label = telemetry_provider_with_gateway(
        effective_provider_label(model, &bench),
        &transport,
    );

    let telemetry = AiRequestTelemetry {
        id: now_id("ai"),
        timestamp_ms: crate::utc_time::now_millis(),
        feature: feature.into(),
        provider: provider_label,
        model_name: model.model_name.clone(),
        role: model.role.clone(),
        status: "success".into(),
        proxy_used: transport.effective_proxy_label,
        prompt_text_blocks: prompt_text_preview,
        prompt_images,
        provided_tools,
        reasoning_block: reasoning,
        called_tools: Vec::new(),
        response_preview: text.chars().take(360).collect(),
        response_images,
        input_tokens,
        cached_tokens,
        output_tokens,
        total_tokens,
        cost_usd,
        decision_savings_usd: 0.0,
        ttft_ms: 0,
        tokens_per_sec,
        total_duration_ms,
        stage_timings: vec![
            StageTiming {
                stage: crate::i18n::tr("Preparing request", "Подготовка запроса").into(),
                duration_ms: preparation_ms,
            },
            StageTiming {
                stage: crate::i18n::tr("Waiting for HTTP headers", "Ожидание заголовков HTTP").into(),
                duration_ms: headers_ms,
            },
            StageTiming {
                stage: crate::i18n::tr("Reading and parsing response", "Чтение и разбор ответа").into(),
                duration_ms: decode_ms,
            },
        ],
        error_message: None,
    };

    Ok((text, telemetry))
}
