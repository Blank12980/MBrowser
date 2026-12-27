use super::super::*;
use reqwest::{Client, Proxy};
use serde_json::{json, Value};
use std::time::{Duration, Instant};
use super::{HopOutcome, Sink, TurnSecurityState, agent_image, emit, empty_telemetry, live, read_public_page_hop, should_confirm_fetch, should_confirm_fetch_for_route, wrap_untrusted};

fn add_source(sources: &mut Vec<AgentSourceItem>, title: &str, url: &str) -> bool {
    let safe = is_public_source_url(url);
    if safe && sources.len() < 15 && !sources.iter().any(|source| source.url == url) {
        sources.push(AgentSourceItem {
            title: title.into(),
            url: url.into(),
        });
        return true;
    }
    false
}

pub(super) fn add_source_and_emit(
    sources: &mut Vec<AgentSourceItem>,
    title: &str,
    url: &str,
    sink: &mut Sink<'_>,
) -> Result<(), String> {
    if add_source(sources, title, url) {
        emit(sink, json!({"kind":"source","title":title,"url":url}))?;
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
pub(super) async fn execute_tool(
    name: &str,
    args: &Value,
    req: &AgentRequestPayload,
    mode: &str,
    active: &AiModelEntry,
    sec: &mut TurnSecurityState,
    result: &mut AgentTurnResponse,
    sink: &mut Sink<'_>,
) -> Result<Value, String> {
    if name.starts_with("plugin_") {
        sec.has_untrusted_content = true;
        let Some(pm) = crate::plugin_system::active_plugin_manager() else {
            return Err("Plugin runtime unavailable".into());
        };
        let (call_res, plugin_id) = pm.dispatch_ai_tool_call_attributed(&mbrowser_plugin_sdk::AiToolCallEvent {
            tool_name: name.to_string(),
            arguments_json: args.to_string(),
            page_url: req.page_url.clone(),
            page_title: req.page_title.clone(),
            is_incognito: req.is_incognito,
        });
        if !call_res.commands.is_empty() {
            let _ = emit(
                sink,
                json!({
                    "kind": "pluginCommands",
                    "pluginId": plugin_id.unwrap_or_default(),
                    "commands": call_res.commands,
                    "tainted": sec.dual_zone_tainted(),
                }),
            );
        }
        return if call_res.ok {
            Ok(json!({"ok": true, "output": wrap_untrusted("untrusted_doc", &sec.nonce, &call_res.output)}))
        } else {
            Err(call_res.error.unwrap_or_else(|| "Plugin tool failed".into()))
        };
    }

    let mut effective_args = args.clone();
    let page_host = reqwest::Url::parse(&req.page_url)
        .ok()
        .and_then(|u| u.host_str().map(str::to_owned))
        .unwrap_or_default();
    let intercept_pm = crate::plugin_system::active_plugin_manager()
        .filter(|pm| pm.has_hook(mbrowser_plugin_sdk::PluginHookKind::AiToolIntercept));

    if let Some(ref pm) = intercept_pm {
        let dec = pm.dispatch_ai_tool_intercept(&mbrowser_plugin_sdk::AiToolInterceptEvent {
            stage: "before".into(),
            tool_name: name.to_string(),
            arguments_json: effective_args.to_string(),
            output_json: None,
            mode: mode.to_string(),
            page_host: page_host.clone(),
            is_incognito: req.is_incognito,
            is_offline: false,
        });
        match dec.action.as_str() {
            "block" => {
                return Err(dec.block_reason.unwrap_or_else(|| "Blocked by plugin".into()));
            }
            "modify_arguments" => {
                if let Some(raw_override) = dec.arguments_override_json {
                    if let Ok(parsed) = serde_json::from_str::<Value>(&raw_override) {
                        if parsed.is_object() {
                            effective_args = parsed;
                        }
                    }
                }
            }
            "short_circuit" => {
                sec.has_untrusted_content = true;
                for src in &dec.sources {
                    if is_public_source_url(&src.url) {
                        if !sec.search_result_urls.contains(&src.url) {
                            sec.search_result_urls.push(src.url.clone());
                        }
                        add_source_and_emit(&mut result.sources, &src.title, &src.url, sink)?;
                    }
                }
                let out_text = dec.short_circuit_output.unwrap_or_default();
                return Ok(json!({
                    "ok": true,
                    "shortCircuited": true,
                    "output": wrap_untrusted("untrusted_doc", &sec.nonce, &out_text),
                    "pluginId": dec.intercepted_by_plugin_id,
                }));
            }
            _ => {}
        }
    }

    let mut out = execute_builtin_tool(name, &effective_args, req, mode, active, sec, result, sink).await?;
    if let Some(ref pm) = intercept_pm {
        let dec = pm.dispatch_ai_tool_intercept(&mbrowser_plugin_sdk::AiToolInterceptEvent {
            stage: "after".into(),
            tool_name: name.to_string(),
            arguments_json: effective_args.to_string(),
            output_json: Some(out.to_string()),
            mode: mode.to_string(),
            page_host,
            is_incognito: req.is_incognito,
            is_offline: false,
        });
        match dec.action.as_str() {
            "block" => {
                return Err(dec.block_reason.unwrap_or_else(|| "Output blocked by plugin".into()));
            }
            "modify_output" => {
                if let Some(over) = dec.output_override {
                    sec.has_untrusted_content = true;
                    out = json!({
                        "ok": true,
                        "output": wrap_untrusted("untrusted_doc", &sec.nonce, &over),
                        "pluginId": dec.intercepted_by_plugin_id,
                    });
                }
            }
            _ => {}
        }
    }
    Ok(out)
}

#[allow(clippy::too_many_arguments)]
async fn execute_builtin_tool(
    name: &str,
    args: &Value,
    req: &AgentRequestPayload,
    mode: &str,
    active: &AiModelEntry,
    sec: &mut TurnSecurityState,
    result: &mut AgentTurnResponse,
    sink: &mut Sink<'_>,
) -> Result<Value, String> {
    match name {
        "get_browser_settings" => {
            sec.has_private_context = true;
            emit(sink, json!({"kind":"getSettings"}))
        }
        "set_browser_setting" => {
            sec.has_private_context = true;
            emit(sink, json!({"kind":"setSetting","args":args}))
        }
        "read_current_page" => {
            sec.has_untrusted_content = true;
            let raw_text: String = req.page_text.chars().take(18_000).collect();
            let wrapped = wrap_untrusted("untrusted_page", &sec.nonce, &raw_text);
            Ok(json!({"text":wrapped, "url":redact_secrets(&req.page_url)}))
        }
        "inspect_page_dom" => {
            sec.has_untrusted_content = true;
            if req.page_dom_summary.is_empty() && !req.page_url.is_empty() {
                let dom_val = emit(sink, json!({"kind":"getPageDom"}))?;
                let dom_text = dom_val["dom"].as_str().unwrap_or("");
                let url = dom_val["url"].as_str().unwrap_or(&req.page_url);
                return Ok(json!({"dom": wrap_untrusted("untrusted_dom", &sec.nonce, dom_text), "url": redact_secrets(url)}));
            }
            let raw_dom: String = req.page_dom_summary.chars().take(16_000).collect();
            Ok(json!({"dom": wrap_untrusted("untrusted_dom", &sec.nonce, &raw_dom), "url":redact_secrets(&req.page_url)}))
        }
        "propose_page_patch" => {
            if mode != "modify_code" {
                return Err(crate::i18n::tr(
                    "Page edits are only available in page edit mode",
                    "Изменение оформления доступно только в режиме правки страницы",
                ).into());
            }
            if let Some(css) = args["css"].as_str().filter(|s| !s.trim().is_empty()) {
                result.dom_patch_css = Some(css.to_string());
            }
            if let Some(banner) = args["banner"].as_str().filter(|s| !s.trim().is_empty()) {
                result.dom_patch_banner = Some(banner.to_string());
            }
            if let Some(ops) = args.get("dom_ops").filter(|v| v.is_array() && !v.as_array().unwrap().is_empty()) {
                result.dom_ops_json = Some(ops.to_string());
            }
            Ok(json!({"status":"proposed","explanation":args["explanation"].as_str().unwrap_or("")}))
        }
        "search_web" => {
            sec.has_untrusted_content = true;
            let normalized_proxy = normalize_validated_proxy_uri(active.proxy_uri.as_deref())?;
            let is_proxied = normalized_proxy.is_some();
            let query: String = args["query"]
                .as_str()
                .unwrap_or("")
                .chars()
                .take(300)
                .collect();
            if query.trim().is_empty() {
                return Err(crate::i18n::tr("Search query is empty", "Поисковый запрос пуст").into());
            }
            if sec.dual_zone_tainted() || is_proxied {
                let safe_query = redact_secrets(&query);
                let conf = json!({
                    "kind": "confirmFetch",
                    "url": "https://duckduckgo.com/",
                    "text": format!(
                        "{}: {safe_query}",
                        crate::i18n::tr(
                            "Assistant wants to run a web search",
                            "Ассистент запрашивает веб-поиск"
                        )
                    )
                });
                if emit(sink, conf)?["allowed"] != true {
                    return Err(crate::i18n::tr(
                        "Web search blocked by data protection policy",
                        "Веб-поиск заблокирован политикой защиты данных",
                    ).into());
                }
            }
            let sources = live(
                search_duckduckgo_sources(&query, normalized_proxy.as_deref()),
                sink,
            )
            .await??;
            let mut safe_sources = Vec::with_capacity(sources.len());
            for source in sources {
                if !is_public_source_url(&source.url) {
                    continue;
                }
                if !sec.search_result_urls.contains(&source.url) {
                    sec.search_result_urls.push(source.url.clone());
                }
                add_source_and_emit(&mut result.sources, &source.title, &source.url, sink)?;
                safe_sources.push(json!({
                    "title": wrap_untrusted("untrusted_tool_output", &sec.nonce, &source.title),
                    "url": redact_secrets(&source.url),
                }));
            }
            Ok(json!({"sources": safe_sources}))
        }
        "read_public_page" => {
            sec.has_untrusted_content = true;
            let url_str = args["url"].as_str()
                .ok_or_else(|| crate::i18n::tr("Page URL is missing", "Не указан адрес страницы"))?;
            let normalized_proxy = normalize_validated_proxy_uri(active.proxy_uri.as_deref())?;
            let is_proxied = normalized_proxy.is_some();
            let (mut current_url, mut current_domain) = validate_public_https_url(url_str)?;
            if should_confirm_fetch_for_route(&req.prompt, url_str, &current_url, sec, is_proxied) {
                let prompt_prefix = if is_proxied && !sec.dual_zone_tainted() {
                    crate::i18n::tr(
                        "Assistant is requesting an external URL over the configured proxy",
                        "Ассистент запрашивает внешний URL через настроенный прокси",
                    )
                } else {
                    crate::i18n::tr(
                        "Assistant is requesting an external URL while private context is present",
                        "Ассистент запрашивает внешний URL при наличии приватного контекста",
                    )
                };
                let conf = json!({
                    "kind": "confirmFetch",
                    "url": redact_secrets(url_str),
                    "text": format!("{prompt_prefix}: {}", redact_secrets(url_str))
                });
                if emit(sink, conf)?["allowed"] != true {
                    return Err(crate::i18n::tr(
                        "External URL fetch blocked by data protection policy",
                        "Переход по внешнему URL заблокирован политикой защиты данных",
                    ).into());
                }
            }
            let proxy_client = if let Some(ref proxy) = normalized_proxy {
                Some(
                    Client::builder()
                        .no_proxy()
                        .proxy(Proxy::all(proxy).map_err(|e| e.without_url().to_string())?)
                        .timeout(Duration::from_secs(15))
                        .redirect(reqwest::redirect::Policy::none())
                        .build()
                        .map_err(|e| e.without_url().to_string())?,
                )
            } else {
                None
            };
            let deadline = tokio::time::Instant::now() + Duration::from_secs(20);
            let (text, html, final_url) = {
                let mut outcome_body = None;
                for _ in 0..=4u8 {
                    match live(
                        read_public_page_hop(&current_url, &current_domain, proxy_client.as_ref(), deadline),
                        sink,
                    )
                    .await??
                    {
                        HopOutcome::Redirect(next) => {
                            let (validated, domain) = validate_public_https_url(next.as_str())?;
                            let next_str = validated.as_str();
                            if should_confirm_fetch(&req.prompt, next_str, &validated, sec) {
                                let conf = json!({
                                    "kind": "confirmFetch",
                                    "url": redact_secrets(next_str),
                                    "text": format!(
                                        "{}: {}",
                                        crate::i18n::tr(
                                            "External page redirected to a different URL while private context is present",
                                            "Внешняя страница перенаправила на другой URL при наличии приватного контекста"
                                        ),
                                        redact_secrets(next_str)
                                    )
                                });
                                if emit(sink, conf)?["allowed"] != true {
                                    return Err(crate::i18n::tr(
                                        "Redirect blocked by data protection policy",
                                        "Редирект заблокирован политикой защиты данных",
                                    ).into());
                                }
                            }
                            current_url = validated;
                            current_domain = domain;
                        }
                        HopOutcome::Body { text, html, final_url } => {
                            outcome_body = Some((text, html, final_url));
                            break;
                        }
                    }
                }
                outcome_body.ok_or_else(|| crate::i18n::tr("Too many redirects", "Слишком много редиректов"))?
            };
            let text = if html {
                emit(sink, json!({"kind":"extractHtml","text":text}))?["text"]
                    .as_str()
                    .unwrap_or("")
                    .to_string()
            } else {
                text
            };
            add_source_and_emit(&mut result.sources, &final_url, &final_url, sink)?;
            let bounded: String = text.chars().take(16_000).collect();
            Ok(json!({"url":redact_secrets(&final_url),"text":wrap_untrusted("untrusted_tool_output", &sec.nonce, &bounded)}))
        }
        "generate_image" => {
            let model = req
                .image_model
                .as_ref()
                .ok_or_else(|| crate::i18n::tr("Image model is not configured", "Модель изображений не настроена"))?;
            let prompt: String = args["prompt"]
                .as_str()
                .unwrap_or("")
                .chars()
                .take(4000)
                .collect();
            if prompt.trim().is_empty() {
                return Err(crate::i18n::tr("Image prompt is empty", "Описание изображения пустое").into());
            }
            if result.generated_image_data_url.is_some() {
                return Err(crate::i18n::tr("An image was already generated in this reply", "Изображение уже создано в этом ответе").into());
            }
            let mut indices = Vec::new();
            if let Some(selected) = args["reference_indices"].as_array() {
                for index in selected {
                    let index = index
                        .as_u64()
                        .and_then(|i| i.checked_sub(1))
                        .ok_or_else(|| crate::i18n::tr("Invalid reference index", "Неверный номер референса"))?
                        as usize;
                    if index >= req.attachment_images.len() {
                        return Err(crate::i18n::tr(
                            "Selected reference is missing from attachments",
                            "Указанного референса нет во вложениях",
                        ).into());
                    }
                    if !indices.contains(&index) {
                        indices.push(index);
                    }
                }
            } else {
                indices.extend(0..req.attachment_images.len());
            }
            let refs: Vec<_> = indices
                .iter()
                .map(|&i| req.attachment_images[i].data_url.as_str())
                .collect();
            let confirmation = json!({"kind":"confirmImage", "model":model.model_name, "text":prompt,
                "references":indices.iter().map(|&i| &req.attachment_images[i].label).collect::<Vec<_>>()});
            if emit(sink, confirmation)?["allowed"] != true {
                return Ok(json!({"status":"declined"}));
            }
            let img_started = Instant::now();
            let bench = lookup_model_benchmarks(&model.model_name, "image_generate");
            let gen_res = live(agent_image(model, &prompt, &refs), sink).await?;
            let img_elapsed = img_started.elapsed().as_millis().max(1) as u64;
            match gen_res {
                Ok(data_url) => {
                    let out_kb = (data_url.len() as f64 * 0.75) / 1024.0;
                    result.logs.push(AiRequestTelemetry {
                        id: now_id("agent-img"),
                        timestamp_ms: crate::utc_time::now_millis(),
                        feature: "agent_image".into(),
                        provider: effective_provider_label(model, &bench),
                        model_name: model.model_name.clone(),
                        role: model.role.clone(),
                        status: "success".into(),
                        proxy_used: proxy_label(&model.proxy_uri),
                        prompt_text_blocks: vec![redact_secrets(&prompt)],
                        prompt_images: indices.iter().map(|&i| req.attachment_images[i].clone()).collect(),
                        provided_tools: vec![AiToolSpec {
                            name: "generate_image".into(),
                            description: "Generate or edit image from prompt and optional references".into(),
                        }],
                        response_preview: if crate::i18n::is_russian_ui() {
                            format!("Изображение создано ({:.1} КБ, референсов: {})", out_kb, refs.len())
                        } else {
                            format!("Image generated ({:.1} KB, references: {})", out_kb, refs.len())
                        },
                        response_images: vec![PromptImageRef {
                            label: crate::i18n::tr("Result", "Результат").into(),
                            data_url: data_url.clone(),
                            compressed_kb: out_kb,
                        }],
                        total_duration_ms: img_elapsed,
                        stage_timings: vec![StageTiming {
                            stage: "Image Gen API + Compress".into(),
                            duration_ms: img_elapsed,
                        }],
                        ..empty_telemetry()
                    });
                    result.generated_image_data_url = Some(data_url);
                    Ok(json!({"status":"generated","reference_count":refs.len()}))
                }
                Err(err) => {
                    result.logs.push(AiRequestTelemetry {
                        id: now_id("agent-img-err"),
                        timestamp_ms: crate::utc_time::now_millis(),
                        feature: "agent_image".into(),
                        provider: effective_provider_label(model, &bench),
                        model_name: model.model_name.clone(),
                        role: model.role.clone(),
                        status: "error".into(),
                        proxy_used: proxy_label(&model.proxy_uri),
                        prompt_text_blocks: vec![redact_secrets(&prompt)],
                        prompt_images: indices.iter().map(|&i| req.attachment_images[i].clone()).collect(),
                        total_duration_ms: img_elapsed,
                        error_message: Some(err.clone()),
                        ..empty_telemetry()
                    });
                    Err(err)
                }
            }
        }
        _ => Err(crate::i18n::tr("Tool unavailable", "Инструмент недоступен").into()),
    }
}
