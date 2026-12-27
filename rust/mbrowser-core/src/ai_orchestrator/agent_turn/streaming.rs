use super::super::*;
use serde_json::{json, Value};
use std::collections::BTreeMap;
use std::time::Instant;
use super::{AGENT_MAX_TOKENS, MAX_ANNOTATIONS_ENTRIES, MAX_ERROR_BODY_BYTES, MAX_NON_SSE_BODY_BYTES, MAX_REASONING_DETAILS_BYTES, MAX_REASONING_DETAILS_ENTRIES, MAX_SSE_BUFFER_BYTES, MAX_TOOL_ARGS_BYTES, MAX_TOOL_CALL_ENTRIES, Sink, client_web_tools, emit, live};

#[derive(Default)]
pub(super) struct ToolCallAccum {
    pub(super) id: String,
    pub(super) name: String,
    pub(super) arguments: String,
}

#[derive(Default)]
pub(super) struct Round {
    pub(super) text: String,
    pub(super) reasoning: String,
    pub(super) reasoning_details: BTreeMap<u64, Value>,
    reasoning_details_bytes: usize,
    pub(super) calls: BTreeMap<u64, ToolCallAccum>,
    pub(super) annotations: Vec<Value>,
    pub(super) usage: Value,
    pub(super) ttft: u64,
    pub(super) proxy_used: String,
    pub(super) gateway_label: Option<String>,
    pub(super) plugin_id: Option<String>,
    finished: bool,
}

impl Round {
    fn consume(
        &mut self,
        value: &Value,
        started: Instant,
        sink: &mut Sink<'_>,
    ) -> Result<(), String> {
        if !value["error"].is_null() {
            return Err(value["error"]["message"]
                .as_str()
                .unwrap_or_else(|| crate::i18n::tr("Provider stream error", "Ошибка потока провайдера"))
                .to_string());
        }
        if value["usage"].is_object() {
            self.usage = value["usage"].clone();
            if let Some(tokens) = self.reasoning_tokens() {
                emit(sink, json!({"kind":"usage","tokens":tokens}))?;
            }
        }
        let choice = &value["choices"][0];
        if let Some(reason) = choice["finish_reason"].as_str() {
            if reason == "error" {
                return Err(crate::i18n::tr("Provider interrupted the response", "Провайдер прервал ответ").into());
            }
            self.finished = true;
        }
        let delta = if choice["delta"].is_object() {
            &choice["delta"]
        } else {
            &choice["message"]
        };
        let content = &delta["content"];
        let text = content
            .as_str()
            .map(String::from)
            .or_else(|| {
                content.as_array().map(|parts| {
                    parts
                        .iter()
                        .filter_map(|part| part["text"].as_str())
                        .collect::<Vec<_>>()
                        .join("")
                })
            })
            .unwrap_or_default();
        let reasoning = delta["reasoning_content"]
            .as_str()
            .or_else(|| delta["reasoning"].as_str())
            .map(String::from)
            .unwrap_or_else(|| {
                delta["reasoning_details"]
                    .as_array()
                    .map(|details| {
                        details
                            .iter()
                            .filter_map(|d| d["text"].as_str().or_else(|| d["summary"].as_str()))
                            .collect::<Vec<_>>()
                            .join("")
                    })
                    .unwrap_or_default()
            });
        if self.ttft == 0
            && (!text.is_empty() || !reasoning.is_empty() || delta["tool_calls"].is_array())
        {
            self.ttft = started.elapsed().as_millis().max(1) as u64;
        }
        if !text.is_empty() && self.text.len() < MAX_SSE_BUFFER_BYTES {
            let remaining = MAX_SSE_BUFFER_BYTES - self.text.len();
            let mut take = remaining.min(text.len());
            while take > 0 && !text.is_char_boundary(take) {
                take -= 1;
            }
            if take > 0 {
                let slice = &text[..take];
                self.text.push_str(slice);
                emit(sink, json!({"kind":"text","text":slice}))?;
            }
        }
        if !reasoning.is_empty() && self.reasoning.len() < MAX_SSE_BUFFER_BYTES {
            let remaining = MAX_SSE_BUFFER_BYTES - self.reasoning.len();
            let mut take = remaining.min(reasoning.len());
            while take > 0 && !reasoning.is_char_boundary(take) {
                take -= 1;
            }
            if take > 0 {
                let slice = &reasoning[..take];
                self.reasoning.push_str(slice);
                emit(sink, json!({"kind":"reasoning","text":slice}))?;
            }
        }
        if let Some(details) = delta["reasoning_details"].as_array() {
            for (index, detail) in details.iter().enumerate() {
                if self.reasoning_details_bytes >= MAX_REASONING_DETAILS_BYTES {
                    break;
                }
                let key_idx = detail["index"].as_u64().unwrap_or(index as u64);
                if !self.reasoning_details.contains_key(&key_idx)
                    && self.reasoning_details.len() >= MAX_REASONING_DETAILS_ENTRIES
                {
                    continue;
                }
                let slot = self
                    .reasoning_details
                    .entry(key_idx)
                    .or_insert_with(|| json!({}));
                if let Some(fields) = detail.as_object() {
                    for (key, value) in fields {
                        match (key.as_str(), slot[key].as_str(), value.as_str()) {
                            ("text" | "summary" | "data", Some(old), Some(new)) => {
                                let rem = MAX_REASONING_DETAILS_BYTES
                                    .saturating_sub(self.reasoning_details_bytes);
                                let mut take = rem.min(new.len());
                                while take > 0 && !new.is_char_boundary(take) {
                                    take -= 1;
                                }
                                if take > 0 {
                                    let mut combined = String::with_capacity(old.len() + take);
                                    combined.push_str(old);
                                    combined.push_str(&new[..take]);
                                    self.reasoning_details_bytes += take;
                                    slot[key] = Value::String(combined);
                                }
                            }
                            _ if !value.is_null() => {
                                if let Some(s) = value.as_str() {
                                    let rem = MAX_REASONING_DETAILS_BYTES
                                        .saturating_sub(self.reasoning_details_bytes);
                                    let mut take = rem.min(s.len());
                                    while take > 0 && !s.is_char_boundary(take) {
                                        take -= 1;
                                    }
                                    if take > 0 {
                                        self.reasoning_details_bytes += take;
                                        slot[key] = Value::String(s[..take].to_string());
                                    }
                                } else {
                                    slot[key] = value.clone();
                                }
                            }
                            _ => {}
                        }
                    }
                }
            }
        }
        if let Some(calls) = delta["tool_calls"].as_array() {
            for (index, delta) in calls.iter().enumerate() {
                let key_idx = delta["index"].as_u64().unwrap_or(index as u64);
                if !self.calls.contains_key(&key_idx) && self.calls.len() >= MAX_TOOL_CALL_ENTRIES {
                    continue;
                }
                let call = self.calls.entry(key_idx).or_default();
                if let Some(id) = delta["id"].as_str().filter(|id| !id.is_empty()) {
                    if call.id.len() < 256 {
                        call.id = id.chars().take(256).collect();
                    }
                }
                if let Some(name_frag) = delta["function"]["name"].as_str() {
                    let rem = 128usize.saturating_sub(call.name.len());
                    let mut take = rem.min(name_frag.len());
                    while take > 0 && !name_frag.is_char_boundary(take) {
                        take -= 1;
                    }
                    call.name.push_str(&name_frag[..take]);
                }
                if let Some(arg_frag) = delta["function"]["arguments"].as_str() {
                    let rem = MAX_TOOL_ARGS_BYTES.saturating_sub(call.arguments.len());
                    let mut take = rem.min(arg_frag.len());
                    while take > 0 && !arg_frag.is_char_boundary(take) {
                        take -= 1;
                    }
                    call.arguments.push_str(&arg_frag[..take]);
                }
            }
        }
        if let Some(annotations) = delta["annotations"].as_array() {
            let rem = MAX_ANNOTATIONS_ENTRIES.saturating_sub(self.annotations.len());
            self.annotations.extend(annotations.iter().take(rem).cloned());
        }
        Ok(())
    }

    pub(super) fn reasoning_tokens(&self) -> Option<u64> {
        self.usage["completion_tokens_details"]["reasoning_tokens"]
            .as_u64()
            .or_else(|| self.usage["output_tokens_details"]["reasoning_tokens"].as_u64())
    }
}

pub(super) fn is_sse_content_type(content_type: Option<&str>) -> bool {
    content_type
        .and_then(|value| value.split(';').next())
        .is_some_and(|media| media.trim().eq_ignore_ascii_case("text/event-stream"))
}

pub(super) enum SseLineAction {
    Ignore,
    Done,
    Json(Value),
}

pub(super) fn parse_sse_data_line(line: &[u8]) -> Result<SseLineAction, String> {
    let trimmed_line = line.strip_suffix(b"\n").unwrap_or(line);
    let trimmed_line = trimmed_line.strip_suffix(b"\r").unwrap_or(trimmed_line);
    let Some(data) = trimmed_line.strip_prefix(b"data:") else {
        return Ok(SseLineAction::Ignore);
    };
    let data = String::from_utf8_lossy(data);
    let trimmed = data.trim();
    if trimmed.is_empty() {
        return Ok(SseLineAction::Ignore);
    }
    if trimmed == "[DONE]" {
        return Ok(SseLineAction::Done);
    }
    let value = serde_json::from_str::<Value>(trimmed)
        .map_err(|e| format!("{}: {e}", crate::i18n::tr("Corrupted stream", "Повреждённый поток")))?;
    Ok(SseLineAction::Json(value))
}

pub(super) async fn chat_round(
    model: &AiModelEntry,
    messages: &[Value],
    tools: &mut Vec<Value>,
    max_tokens_override: Option<u32>,
    temperature_override: Option<f32>,
    sink: &mut Sink<'_>,
) -> Result<Round, String> {
    let transport = resolve_ai_transport(model, "agent", "chat/completions", false)?;
    let max_tokens = max_tokens_override.unwrap_or(AGENT_MAX_TOKENS).clamp(64, 16_384);
    let mut body = json!({"model":model.model_name,"messages":messages,"stream":true,"max_tokens":max_tokens,"stream_options":{"include_usage":true}});
    if let Some(temp) = temperature_override.filter(|t| t.is_finite()) {
        body["temperature"] = json!(temp.clamp(0.0, 2.0));
    }
    if !tools.is_empty() {
        body["tools"] = json!(tools);
    }
    if let Some(provider) = model
        .preferred_sub_provider
        .as_deref()
        .filter(|p| !p.trim().is_empty())
    {
        body["provider"] = json!({"order":[provider],"allow_fallbacks":true});
    }
    let mut reasoning = apply_reasoning_effort(&mut body, model);
    apply_body_patch(&mut body, &transport);
    let started = Instant::now();
    let mut response = loop {
        let request = apply_transport_to_request(
            transport.client.post(&transport.endpoint_url),
            &transport,
            true,
        )
        .json(&body)
        .send();
        let response = live(request, sink)
            .await?
            .map_err(|e| e.without_url().to_string())?;
        if response.status().is_success() {
            break response;
        }
        let status = response.status();
        let raw_bytes = live(read_response_bytes_capped(response, MAX_ERROR_BODY_BYTES), sink)
            .await?
            .unwrap_or_default();
        let raw = String::from_utf8_lossy(&raw_bytes).into_owned();
        let message = serde_json::from_str::<Value>(&raw)
            .ok()
            .and_then(|v| v["error"]["message"].as_str().map(String::from))
            .unwrap_or(raw);
        let lower = message.to_lowercase();
        let invalid = matches!(status.as_u16(), 400 | 404 | 422);
        if invalid
            && (lower.contains("stream_options") || lower.contains("include_usage"))
            && body
                .as_object_mut()
                .unwrap()
                .remove("stream_options")
                .is_some()
        {
            continue;
        }
        if invalid
            && lower.contains("stream")
            && lower.contains("support")
            && body["stream"] == true
        {
            body["stream"] = json!(false);
            body.as_object_mut().unwrap().remove("stream_options");
            continue;
        }
        if invalid && reasoning && (lower.contains("reasoning") || lower.contains("temperature")) {
            reasoning = false;
            strip_reasoning_params(&mut body);
            continue;
        }
        if invalid
            && (lower.contains("tool") || lower.contains("web_search") || lower.contains("web_fetch") || lower.contains("openrouter:"))
            && tools.iter().any(|t| t["type"].as_str().is_some_and(|s| s.starts_with("openrouter:")))
        {
            tools.retain(|t| !t["type"].as_str().is_some_and(|s| s.starts_with("openrouter:")));
            tools.extend(client_web_tools());
            body["tools"] = json!(tools);
            emit(
                sink,
                json!({"kind":"phase","text":crate::i18n::tr("Local search tools", "Локальные инструменты поиска")}),
            )?;
            continue;
        }
        if invalid
            && lower.contains("tool")
            && lower.contains("support")
            && messages.iter().all(|m| m["role"] != "tool")
            && body.as_object_mut().unwrap().remove("tools").is_some()
        {
            tools.clear();
            emit(
                sink,
                json!({"kind":"phase","text":crate::i18n::tr("Model replies without tools", "Модель отвечает без инструментов")}),
            )?;
            continue;
        }
        return Err(format!(
            "HTTP {status}: {}",
            message.chars().take(300).collect::<String>()
        ));
    };
    let mut round = Round {
        proxy_used: transport.effective_proxy_label.clone(),
        gateway_label: transport.gateway_label.clone(),
        plugin_id: transport.plugin_id.clone(),
        ..Round::default()
    };
    let event_stream = is_sse_content_type(
        response
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|value| value.to_str().ok()),
    );
    if !event_stream {
        let raw_bytes = live(read_response_bytes_capped(response, MAX_NON_SSE_BODY_BYTES), sink)
            .await??;
        let value: Value = serde_json::from_slice(&raw_bytes)
            .map_err(|e| format!("{}: {e}", crate::i18n::tr("Corrupted response", "Повреждённый ответ")))?;
        round.consume(&value, started, sink)?;
        return Ok(round);
    }
    let mut pending = Vec::new();
    while let Some(chunk) = live(response.chunk(), sink)
        .await?
        .map_err(|e| e.without_url().to_string())?
    {
        if pending.len().saturating_add(chunk.len()) > 4 * 1024 * 1024 {
            return Err(crate::i18n::tr("Provider sent an oversized chunk", "Провайдер прислал слишком большой фрагмент").into());
        }
        pending.extend_from_slice(&chunk);
        let mut consumed = 0;
        for line in pending.split_inclusive(|byte| *byte == b'\n') {
            if line.last() != Some(&b'\n') {
                break;
            }
            consumed += line.len();
            match parse_sse_data_line(line)? {
                SseLineAction::Ignore => {}
                SseLineAction::Done => return Ok(round),
                SseLineAction::Json(value) => round.consume(&value, started, sink)?,
            }
        }
        pending.drain(..consumed);
    }
    if !pending.is_empty() {
        match parse_sse_data_line(&pending)? {
            SseLineAction::Ignore => {}
            SseLineAction::Done => return Ok(round),
            SseLineAction::Json(value) => round.consume(&value, started, sink)?,
        }
    }
    if !round.finished {
        return Err(crate::i18n::tr("Response stream ended unexpectedly", "Поток ответа оборвался").into());
    }
    Ok(round)
}
