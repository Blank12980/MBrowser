use serde_json::Value;
use std::sync::Arc;
use std::time::Duration;
use tokio::sync::Semaphore;
use super::{AiModelEntry, AiRequestTelemetry, AiToolSpec, TOKIO_RT, TextBlockInput, TextTranslationBatchResponse, TranslatedBlockResult, TranslationChunk, call_chat_completion, effective_provider_label, lookup_model_benchmarks, now_id, proxy_label, run_decision_gate};

/// Splits text blocks into user-configured `[min_chars, max_chars]` chunks preserving block IDs `[id]`.
pub fn chunk_text_for_translation(
    blocks: &[TextBlockInput],
    min_chars: u32,
    max_chars: u32,
) -> Vec<TranslationChunk> {
    let safe_max = (max_chars as usize).max(100);
    let _safe_min = (min_chars as usize).min(safe_max).max(50);

    let mut chunks = Vec::new();
    let mut current_ids = Vec::new();
    let mut current_parts = Vec::new();
    let mut current_len = 0usize;

    for block in blocks {
        let piece = format!("[{}] {}", block.id, block.text.trim());
        let piece_len = piece.chars().count();

        if current_len > 0 && current_len + piece_len + 2 > safe_max {
            chunks.push(TranslationChunk {
                chunk_index: chunks.len(),
                block_ids: std::mem::take(&mut current_ids),
                text: current_parts.join("\n\n"),
                char_count: current_len,
            });
            current_parts.clear();
            current_len = 0;
        }

        if piece_len > safe_max {
            if !current_parts.is_empty() {
                chunks.push(TranslationChunk {
                    chunk_index: chunks.len(),
                    block_ids: std::mem::take(&mut current_ids),
                    text: current_parts.join("\n\n"),
                    char_count: current_len,
                });
                current_parts.clear();
                current_len = 0;
            }
            let chars: Vec<char> = piece.chars().collect();
            for slice in chars.chunks(safe_max) {
                let s: String = slice.iter().collect();
                let len = s.chars().count();
                chunks.push(TranslationChunk {
                    chunk_index: chunks.len(),
                    block_ids: vec![block.id.clone()],
                    text: s,
                    char_count: len,
                });
            }
        } else {
            current_ids.push(block.id.clone());
            if !current_parts.is_empty() {
                current_len += 2;
            }
            current_parts.push(piece);
            current_len += piece_len;
        }
    }

    if !current_parts.is_empty() {
        chunks.push(TranslationChunk {
            chunk_index: chunks.len(),
            block_ids: current_ids,
            text: current_parts.join("\n\n"),
            char_count: current_len,
        });
    }

    chunks
}


fn parse_translated_blocks(raw: &str, fallback_blocks: &[TextBlockInput]) -> Vec<TranslatedBlockResult> {
    let mut out = Vec::new();
    let mut current_id: Option<String> = None;
    let mut buf = String::new();

    for line in raw.lines() {
        let trimmed = line.trim();
        if trimmed.starts_with('[') {
            if let Some(close) = trimmed.find(']') {
                let id_candidate = &trimmed[1..close];
                if fallback_blocks.iter().any(|b| b.id == id_candidate) {
                    if let Some(prev_id) = current_id.take() {
                        out.push(TranslatedBlockResult {
                            id: prev_id,
                            translated_text: buf.trim().to_string(),
                        });
                        buf.clear();
                    }
                    current_id = Some(id_candidate.to_string());
                    let rest = trimmed[close + 1..].trim();
                    if !rest.is_empty() {
                        buf.push_str(rest);
                    }
                    continue;
                }
            }
        }
        if current_id.is_some() {
            if !buf.is_empty() {
                buf.push('\n');
            }
            buf.push_str(line);
        }
    }

    if let Some(last_id) = current_id {
        out.push(TranslatedBlockResult {
            id: last_id,
            translated_text: buf.trim().to_string(),
        });
    }

    if out.is_empty() && fallback_blocks.len() == 1 {
        out.push(TranslatedBlockResult {
            id: fallback_blocks[0].id.clone(),
            translated_text: raw.trim().to_string(),
        });
    }

    out
}

#[allow(clippy::too_many_arguments)]
pub fn translate_text_blocks_parallel(
    blocks: Vec<TextBlockInput>,
    target_language: String,
    primary_model: AiModelEntry,
    fallback_model: Option<AiModelEntry>,
    decision_model: Option<AiModelEntry>,
    use_decision_gate: bool,
    min_chars: u32,
    max_chars: u32,
    max_parallel: u32,
    max_retries: u32,
) -> TextTranslationBatchResponse {
    let max_retries = max_retries.min(5);
    TOKIO_RT.block_on(async move {
        let mut logs = Vec::new();
        if blocks.is_empty() {
            return TextTranslationBatchResponse {
                blocks: Vec::new(),
                logs,
                skipped_by_decision: false,
            };
        }

        let sample: String = blocks
            .iter()
            .take(4)
            .map(|b| b.text.as_str())
            .collect::<Vec<_>>()
            .join(" ");

        if use_decision_gate {
            let cyrillic_count = sample.chars().filter(|c| ('А'..='я').contains(c)).count();
            let already_target = target_language.eq_ignore_ascii_case("ru")
                && cyrillic_count > sample.chars().count() / 2;
            let dec = run_decision_gate(
                decision_model.as_ref(),
                "needs_page_translation",
                &format!("target={target_language}, sample={}", sample.chars().take(160).collect::<String>()),
                !already_target,
                if already_target {
                    "Page text already matches target Russian script; skipping LLM translation pool."
                } else {
                    "Source script differs from target language; dispatching parallel 25k-30k chunk translation."
                },
                0.012,
            )
            .await;
            if let Some(dlog) = dec.log {
                logs.push(dlog);
            }
            if !dec.proceed {
                return TextTranslationBatchResponse {
                    blocks: blocks
                        .into_iter()
                        .map(|b| TranslatedBlockResult {
                            id: b.id,
                            translated_text: b.text,
                        })
                        .collect(),
                    logs,
                    skipped_by_decision: true,
                };
            }
        }

        let chunks = chunk_text_for_translation(&blocks, min_chars, max_chars);
        let sem = Arc::new(Semaphore::new(max_parallel.clamp(1, 256) as usize));
        let primary = Arc::new(primary_model);
        let fallback = Arc::new(fallback_model);
        let blocks_arc = Arc::new(blocks);

        let mut handles = Vec::with_capacity(chunks.len());
        for chunk in chunks {
            let sem_c = Arc::clone(&sem);
            let p_c = Arc::clone(&primary);
            let f_c = Arc::clone(&fallback);
            let b_c = Arc::clone(&blocks_arc);
            let lang = target_language.clone();
            let chunk_idx = chunk.chunk_index;

            handles.push(tokio::spawn(async move {
                let _permit = sem_c.acquire_owned().await.unwrap();
                let sys = format!(
                    "Translate every [block_id] segment accurately into {lang}. Keep each [block_id] prefix intact and preserve tone. Output only translated [block_id] segments."
                );
                let chunk_blocks: Vec<TextBlockInput> = b_c
                    .iter()
                    .filter(|b| chunk.block_ids.contains(&b.id))
                    .cloned()
                    .collect();

                let mut last_err = String::new();
                for attempt in 0..=max_retries {
                    match call_chat_completion(
                        &p_c,
                        "translate_text",
                        &sys,
                        Value::String(chunk.text.clone()),
                        vec![chunk.text.chars().take(320).collect()],
                        Vec::new(),
                        vec![AiToolSpec {
                            name: "translate_chunk".into(),
                            description: "25k-30k char parallel page chunk translation".into(),
                        }],
                    )
                    .await
                    {
                        Ok((raw, mut log)) => {
                            if attempt > 0 {
                                log.status = "retried".into();
                            }
                            let parsed = parse_translated_blocks(&raw, &chunk_blocks);
                            return (chunk_idx, parsed, log);
                        }
                        Err(e) => {
                            last_err = e;
                            if last_err.contains("Kill Switch") || last_err.contains("Invalid proxy") {
                                break;
                            }
                            if attempt < max_retries {
                                tokio::time::sleep(Duration::from_millis(200 * (1u64 << attempt.min(3)))).await;
                            }
                        }
                    }
                }

                if let Some(fb) = f_c.as_ref() {
                    if let Ok((raw, mut log)) = call_chat_completion(
                        fb,
                        "translate_text",
                        &sys,
                        Value::String(chunk.text.clone()),
                        vec![chunk.text.chars().take(320).collect()],
                        Vec::new(),
                        Vec::new(),
                    )
                    .await
                    {
                        log.status = "fallback".into();
                        let parsed = parse_translated_blocks(&raw, &chunk_blocks);
                        return (chunk_idx, parsed, log);
                    }
                }

                let err_log = AiRequestTelemetry {
                    id: now_id("err"),
                    timestamp_ms: crate::utc_time::now_millis(),
                    feature: "translate_text".into(),
                    provider: effective_provider_label(&p_c, &lookup_model_benchmarks(&p_c.model_name, &p_c.role)),
                    model_name: p_c.model_name.clone(),
                    role: p_c.role.clone(),
                    status: "error".into(),
                    proxy_used: proxy_label(&p_c.proxy_uri),
                    prompt_text_blocks: vec![chunk.text.chars().take(240).collect()],
                    prompt_images: Vec::new(),
                    provided_tools: Vec::new(),
                    reasoning_block: format!("Failed after {max_retries} retries: {last_err}"),
                    called_tools: Vec::new(),
                    response_preview: String::new(),
                    response_images: Vec::new(),
                    input_tokens: 0,
                    cached_tokens: 0,
                    output_tokens: 0,
                    total_tokens: 0,
                    cost_usd: 0.0,
                    decision_savings_usd: 0.0,
                    ttft_ms: 0,
                    tokens_per_sec: 0.0,
                    total_duration_ms: 0,
                    stage_timings: Vec::new(),
                    error_message: Some(last_err),
                };
                (chunk_idx, Vec::new(), err_log)
            }));
        }

        let mut chunk_outputs: Vec<(usize, Vec<TranslatedBlockResult>)> = Vec::new();
        for h in handles {
            if let Ok((chunk_idx, chunk_res, log)) = h.await {
                chunk_outputs.push((chunk_idx, chunk_res));
                logs.push(log);
            }
        }
        chunk_outputs.sort_by_key(|(idx, _)| *idx);
        let mut all_blocks: Vec<TranslatedBlockResult> = Vec::new();
        let mut idx_by_id: std::collections::HashMap<String, usize> = std::collections::HashMap::new();
        for (_, chunk_res) in chunk_outputs {
            for item in chunk_res {
                if let Some(&pos) = idx_by_id.get(&item.id) {
                    if !all_blocks[pos].translated_text.is_empty() && !item.translated_text.is_empty() {
                        all_blocks[pos].translated_text.push(' ');
                    }
                    all_blocks[pos].translated_text.push_str(&item.translated_text);
                } else {
                    idx_by_id.insert(item.id.clone(), all_blocks.len());
                    all_blocks.push(item);
                }
            }
        }

        TextTranslationBatchResponse {
            blocks: all_blocks,
            logs,
            skipped_by_decision: false,
        }
    })
}
