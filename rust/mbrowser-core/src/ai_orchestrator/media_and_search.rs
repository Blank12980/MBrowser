use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use reqwest::multipart;
use serde_json::json;
use std::time::{Duration, Instant};
use super::{AgentSourceItem, AiModelEntry, AiRequestTelemetry, AiToolSpec, AsrResponse, MAX_DDG_BODY_BYTES, MAX_SMALL_JSON_BYTES, MAX_TTS_AUDIO_BYTES, StageTiming, TOKIO_RT, TtsResponse, apply_body_patch, apply_transport_to_request, build_http_client, effective_provider_label, has_active_transport_plugin, lookup_model_benchmarks, now_id, proxy_label, read_response_bytes_capped, read_response_json_capped, read_response_text_capped, resolve_ai_transport, telemetry_provider_with_gateway};

fn infer_audio_mime(filename: &str) -> &'static str {
    let lower = filename.to_ascii_lowercase();
    if lower.ends_with(".wav") {
        "audio/wav"
    } else if lower.ends_with(".ogg") || lower.ends_with(".opus") {
        "audio/ogg"
    } else if lower.ends_with(".m4a") || lower.ends_with(".mp4") {
        "audio/mp4"
    } else if lower.ends_with(".webm") {
        "audio/webm"
    } else if lower.ends_with(".flac") {
        "audio/flac"
    } else {
        "audio/mpeg"
    }
}

pub fn transcribe_audio_asr(
    audio_bytes: Vec<u8>,
    filename: String,
    asr_model: AiModelEntry,
    fallback_model: Option<AiModelEntry>,
    max_retries: u32,
) -> AsrResponse {
    let max_retries = max_retries.min(5);
    TOKIO_RT.block_on(async move {
        let started = Instant::now();
        let mut last_err = String::new();
        let mut transcript = String::new();
        let mut status = "error".to_string();
        let mut used_model = asr_model.clone();
        let mut used_proxy_label = proxy_label(&asr_model.proxy_uri);
        let mut used_gateway_label = String::new();

        if audio_bytes.is_empty() {
            last_err = crate::i18n::tr("Audio data is empty or unavailable", "Аудиоданные пусты или недоступны").into();
        } else {
            let mime = infer_audio_mime(&filename);
            let mut candidates: Vec<&AiModelEntry> = Vec::with_capacity(max_retries as usize + 2);
            for _ in 0..=max_retries {
                candidates.push(&asr_model);
            }
            if let Some(fb) = fallback_model.as_ref() {
                candidates.push(fb);
            }

            for (attempt, active) in candidates.into_iter().enumerate() {
                if attempt > 0 {
                    tokio::time::sleep(Duration::from_millis(500 * attempt as u64)).await;
                }
                if active.base_url.trim().is_empty()
                    || (active.api_key.trim().is_empty() && !has_active_transport_plugin())
                {
                    last_err = "ASR model API key or Base URL not configured".into();
                    continue;
                }
                used_model = (*active).clone();
                match resolve_ai_transport(active, "asr", "audio/transcriptions", false) {
                    Ok(transport) => {
                        used_proxy_label = transport.effective_proxy_label.clone();
                        used_gateway_label = telemetry_provider_with_gateway(
                            effective_provider_label(active, &lookup_model_benchmarks(&active.model_name, "asr")),
                            &transport,
                        );
                        let part = match multipart::Part::bytes(audio_bytes.clone())
                            .file_name(filename.clone())
                            .mime_str(mime)
                        {
                            Ok(p) => p,
                            Err(_) => multipart::Part::bytes(audio_bytes.clone()).file_name(filename.clone()),
                        };
                        let form = multipart::Form::new()
                            .text("model", active.model_name.clone())
                            .part("file", part);
                        match apply_transport_to_request(
                            transport.client.post(&transport.endpoint_url),
                            &transport,
                            false,
                        )
                        .multipart(form)
                        .send()
                        .await
                        {
                            Ok(resp) if resp.status().is_success() => {
                                match read_response_json_capped(resp, MAX_SMALL_JSON_BYTES).await {
                                    Ok(val) => {
                                        transcript = val["text"].as_str().unwrap_or("").to_string();
                                        status = if attempt > 0 { "retried".into() } else { "success".into() };
                                        last_err.clear();
                                        break;
                                    }
                                    Err(e) => last_err = format!("{}: {e}", crate::i18n::tr("Failed to parse ASR response", "Ошибка разбора ответа ASR")),
                                }
                            }
                            Ok(resp) => last_err = format!("HTTP {}", resp.status()),
                            Err(e) => last_err = e.without_url().to_string(),
                        }
                    }
                    Err(e) => last_err = e,
                }
            }
        }

        let elapsed = started.elapsed().as_millis().max(1) as u64;
        let bench = lookup_model_benchmarks(&used_model.model_name, "asr");
        let input_tokens = u32::try_from(audio_bytes.len() / 256).unwrap_or(u32::MAX).max(64);
        let output_tokens = if transcript.is_empty() {
            0
        } else {
            u32::try_from(transcript.len() / 4).unwrap_or(u32::MAX).max(1)
        };
        let asr_ok = status != "error";
        let log = AiRequestTelemetry {
            id: now_id("asr"),
            timestamp_ms: crate::utc_time::now_millis(),
            feature: "asr".into(),
            provider: if used_gateway_label.is_empty() {
                effective_provider_label(&used_model, &bench)
            } else {
                used_gateway_label
            },
            model_name: used_model.model_name.clone(),
            role: "asr".into(),
            status,
            proxy_used: used_proxy_label,
            prompt_text_blocks: vec![format!("Audio file: {filename} ({} B)", audio_bytes.len())],
            prompt_images: Vec::new(),
            provided_tools: vec![AiToolSpec {
                name: "transcribe_audio".into(),
                description: "Transcribe page audio via configured ASR model".into(),
            }],
            reasoning_block: if last_err.is_empty() {
                "ASR transcription completed.".into()
            } else {
                last_err.clone()
            },
            called_tools: Vec::new(),
            response_preview: transcript.chars().take(320).collect(),
            response_images: Vec::new(),
            input_tokens,
            cached_tokens: 0,
            output_tokens,
            total_tokens: input_tokens.saturating_add(output_tokens),
            cost_usd: if asr_ok { 0.002 } else { 0.0 },
            decision_savings_usd: 0.0,
            ttft_ms: elapsed,
            tokens_per_sec: 0.0,
            total_duration_ms: elapsed,
            stage_timings: vec![StageTiming { stage: "ASR Upload & Decode".into(), duration_ms: elapsed }],
            error_message: if last_err.is_empty() { None } else { Some(last_err) },
        };
        AsrResponse { transcript, logs: vec![log] }
    })
}

pub fn synthesize_speech_tts(text: String, tts_model: AiModelEntry) -> TtsResponse {
    TOKIO_RT.block_on(async move {
        let started = Instant::now();
        let mut audio_b64 = String::new();
        let mut err_msg = None;
        let mut status = "error".to_string();
        let mut used_proxy_label = proxy_label(&tts_model.proxy_uri);
        let mut used_provider_label = String::new();

        if tts_model.base_url.trim().is_empty()
            || (tts_model.api_key.trim().is_empty() && !has_active_transport_plugin())
        {
            err_msg = Some("TTS model API key or Base URL not configured".into());
        } else {
            match resolve_ai_transport(&tts_model, "tts", "audio/speech", false) {
                Ok(transport) => {
                    used_proxy_label = transport.effective_proxy_label.clone();
                    used_provider_label = telemetry_provider_with_gateway(
                        effective_provider_label(&tts_model, &lookup_model_benchmarks(&tts_model.model_name, "tts")),
                        &transport,
                    );
                    let mut body = json!({
                        "model": tts_model.model_name,
                        "input": text,
                        "voice": "alloy",
                        "response_format": "mp3"
                    });
                    apply_body_patch(&mut body, &transport);
                    match apply_transport_to_request(
                        transport.client.post(&transport.endpoint_url),
                        &transport,
                        false,
                    )
                    .json(&body)
                    .send()
                    .await
                    {
                        Ok(resp) if resp.status().is_success() => {
                            match read_response_bytes_capped(resp, MAX_TTS_AUDIO_BYTES).await {
                                Ok(bytes) => {
                                    audio_b64 = B64.encode(&bytes);
                                    status = "success".into();
                                }
                                Err(e) => err_msg = Some(e),
                            }
                        }
                        Ok(resp) => err_msg = Some(format!("HTTP {}", resp.status())),
                        Err(e) => err_msg = Some(e.without_url().to_string()),
                    }
                }
                Err(e) => err_msg = Some(e),
            }
        }

        let elapsed = started.elapsed().as_millis().max(1) as u64;
        let bench = lookup_model_benchmarks(&tts_model.model_name, "tts");
        let tts_tokens = u32::try_from(text.len() / 4).unwrap_or(u32::MAX);
        let tts_ok = status == "success";
        let log = AiRequestTelemetry {
            id: now_id("tts"),
            timestamp_ms: crate::utc_time::now_millis(),
            feature: "tts".into(),
            provider: if used_provider_label.is_empty() {
                effective_provider_label(&tts_model, &bench)
            } else {
                used_provider_label
            },
            model_name: tts_model.model_name,
            role: "tts".into(),
            status,
            proxy_used: used_proxy_label,
            prompt_text_blocks: vec![text.chars().take(240).collect()],
            prompt_images: Vec::new(),
            provided_tools: vec![AiToolSpec {
                name: "synthesize_speech".into(),
                description: "Generate speech audio for transcript/page reading".into(),
            }],
            reasoning_block: String::new(),
            called_tools: Vec::new(),
            response_preview: if audio_b64.is_empty() {
                err_msg.clone().unwrap_or_default()
            } else {
                format!("Audio generated ({} chars b64)", audio_b64.len())
            },
            response_images: Vec::new(),
            input_tokens: tts_tokens,
            cached_tokens: 0,
            output_tokens: 0,
            total_tokens: tts_tokens,
            cost_usd: if tts_ok { 0.001 } else { 0.0 },
            decision_savings_usd: 0.0,
            ttft_ms: elapsed,
            tokens_per_sec: 0.0,
            total_duration_ms: elapsed,
            stage_timings: vec![StageTiming { stage: "TTS Synthesis".into(), duration_ms: elapsed }],
            error_message: err_msg,
        };
        TtsResponse {
            audio_base64: audio_b64,
            mime_type: "audio/mpeg".into(),
            logs: vec![log],
        }
    })
}

fn strip_html_tags(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut in_tag = false;
    for ch in raw.chars() {
        match ch {
            '<' => in_tag = true,
            '>' => in_tag = false,
            _ if !in_tag => out.push(ch),
            _ => {}
        }
    }
    out.replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&nbsp;", " ")
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

fn decode_ddg_href(raw_href: &str) -> String {
    let href = raw_href.trim().replace("&amp;", "&");
    let full = if href.starts_with("//") {
        format!("https:{href}")
    } else if href.starts_with('/') {
        format!("https://duckduckgo.com{href}")
    } else {
        href
    };
    if let Ok(parsed) = reqwest::Url::parse(&full) {
        for (k, v) in parsed.query_pairs() {
            if k == "uddg" && (v.starts_with("https://") || v.starts_with("http://")) {
                return v.into_owned();
            }
        }
        if matches!(parsed.scheme(), "https" | "http") {
            return full;
        }
    }
    String::new()
}

pub(crate) fn parse_ddg_html_results(html: &str) -> Vec<(String, String, String)> {
    let mut results = Vec::new();
    let mut cursor = 0usize;
    while let Some(rel) = html[cursor..].find("result__a") {
        let marker_pos = cursor + rel;
        let tag_start = html[..marker_pos].rfind('<').unwrap_or(marker_pos);
        let Some(tag_end_rel) = html[tag_start..].find('>') else { break };
        let open_tag = &html[tag_start..tag_start + tag_end_rel + 1];
        let body_start = tag_start + tag_end_rel + 1;
        let Some(close_rel) = html[body_start..].find("</a>") else { break };
        let title = strip_html_tags(&html[body_start..body_start + close_rel]);
        cursor = body_start + close_rel + 4;

        let href = open_tag
            .as_bytes()
            .windows(5)
            .position(|w| w.eq_ignore_ascii_case(b"href="))
            .map(|pos| &open_tag[pos + 5..])
            .and_then(|rest| {
                let q = rest.chars().next()?;
                if q == '"' || q == '\'' {
                    rest[1..].split(q).next()
                } else {
                    rest.split_whitespace().next()
                }
            })
            .map(decode_ddg_href)
            .unwrap_or_default();

        if href.is_empty() || title.is_empty() {
            continue;
        }
        let mut window_end = (cursor + 1200).min(html.len());
        while window_end > cursor && !html.is_char_boundary(window_end) {
            window_end -= 1;
        }
        let snippet = if let Some(s_rel) = html[cursor..window_end].find("result__snippet") {
            let s_pos = cursor + s_rel;
            if let Some(gt) = html[s_pos..].find('>') {
                let s_body = s_pos + gt + 1;
                if let Some(end_tag) = html[s_body..].find("</a>").or_else(|| html[s_body..].find("</div>")) {
                    strip_html_tags(&html[s_body..s_body + end_tag])
                } else {
                    String::new()
                }
            } else {
                String::new()
            }
        } else {
            String::new()
        };

        if !results.iter().any(|(_, u, _)| u == &href) {
            results.push((title, href, snippet));
        }
        if results.len() >= 6 {
            break;
        }
    }
    results
}

pub(super) async fn search_duckduckgo_sources(
    query: &str,
    proxy_uri: Option<&str>,
) -> Result<Vec<AgentSourceItem>, String> {
    let client = build_http_client(proxy_uri)?;
    let encoded: String = url::form_urlencoded::byte_serialize(query.as_bytes()).collect();
    let mut sources = Vec::new();

    let api_url = format!("https://api.duckduckgo.com/?q={encoded}&format=json&no_html=1&skip_disambig=1");
    if let Ok(resp) = client
        .get(&api_url)
        .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
        .send()
        .await
    {
        if let Ok(val) = read_response_json_capped(resp, MAX_DDG_BODY_BYTES).await {
            if let (Some(u), Some(heading)) = (val["AbstractURL"].as_str(), val["Heading"].as_str()) {
                if !u.is_empty() {
                    sources.push(AgentSourceItem {
                        title: heading.to_string(),
                        url: u.to_string(),
                    });
                }
            }
            if let Some(topics) = val["RelatedTopics"].as_array() {
                for topic in topics.iter().take(5) {
                    if let (Some(u), Some(t)) = (topic["FirstURL"].as_str(), topic["Text"].as_str()) {
                        if !sources.iter().any(|s| s.url == u) {
                            sources.push(AgentSourceItem {
                                title: t.chars().take(90).collect(),
                                url: u.to_string(),
                            });
                        }
                    }
                }
            }
        }
    }

    if sources.len() < 2 {
        let html_url = format!("https://html.duckduckgo.com/html/?q={encoded}");
        if let Ok(resp) = client
            .get(&html_url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
            .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
            .send()
            .await
        {
            if resp.status().is_success() {
                if let Ok(html) = read_response_text_capped(resp, MAX_DDG_BODY_BYTES).await {
                    for (title, url, snippet) in parse_ddg_html_results(&html) {
                        if sources.iter().any(|s| s.url == url) {
                            continue;
                        }
                        let label = if snippet.is_empty() {
                            title
                        } else {
                            format!("{title} — {}", snippet.chars().take(120).collect::<String>())
                        };
                        sources.push(AgentSourceItem { title: label, url });
                        if sources.len() >= 6 {
                            break;
                        }
                    }
                }
            }
        }
    }
    Ok(sources)
}
