use crate::cache_and_archive::{compress_intermediate_image_with_options, slice_tall_image_for_translation_with_options};
use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use serde_json::json;
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::sync::Semaphore;
use super::{AiModelEntry, AiRequestTelemetry, AiToolSpec, ImageInputItem, ImageOverlayBatchResponse, ImageOverlayBlock, ImageOverlayItemResult, MAX_BASE64_INPUT_BYTES, PromptImageRef, StageTiming, TOKIO_RT, call_chat_completion, effective_provider_label, lookup_model_benchmarks, now_id, proxy_label, run_decision_gate};

pub fn remap_overlay_block_for_tile(
    mut block: ImageOverlayBlock,
    y_start: u32,
    tile_height: u32,
    full_height: u32,
    tile_idx: usize,
) -> ImageOverlayBlock {
    if full_height > 0 && tile_height > 0 {
        let fh = full_height as f64;
        let th = tile_height as f64;
        let ys = y_start as f64;
        block.y_pct = ((ys + (block.y_pct / 100.0) * th) / fh * 100.0).clamp(0.0, 100.0);
        block.h_pct = (((block.h_pct / 100.0) * th) / fh * 100.0).clamp(0.5, 100.0);
    }
    if block.id.is_empty() {
        block.id = format!("b-t{tile_idx}");
    } else {
        block.id = format!("t{tile_idx}-{}", block.id);
    }
    block
}

/// Mode B: compresses each image (and slices tall manga strips into gutter-aligned panels),
/// and invokes Vision LLM in parallel to place coordinate translation blocks.
#[allow(clippy::too_many_arguments)]
pub fn translate_images_overlay_parallel(
    images: Vec<ImageInputItem>,
    target_language: String,
    vision_model: AiModelEntry,
    fallback_model: Option<AiModelEntry>,
    decision_model: Option<AiModelEntry>,
    use_decision_gate: bool,
    max_image_dim: u32,
    webp_quality: u8,
    max_parallel: u32,
    max_retries: u32,
) -> ImageOverlayBatchResponse {
    translate_images_overlay_parallel_with_options(
        images,
        target_language,
        vision_model,
        fallback_model,
        decision_model,
        use_decision_gate,
        max_image_dim,
        webp_quality,
        max_parallel,
        max_retries,
        true,
        "auto".into(),
    )
}

#[allow(clippy::too_many_arguments)]
pub fn translate_images_overlay_parallel_with_options(
    images: Vec<ImageInputItem>,
    target_language: String,
    vision_model: AiModelEntry,
    fallback_model: Option<AiModelEntry>,
    decision_model: Option<AiModelEntry>,
    use_decision_gate: bool,
    max_image_dim: u32,
    webp_quality: u8,
    max_parallel: u32,
    max_retries: u32,
    compression_enabled: bool,
    compression_format: String,
) -> ImageOverlayBatchResponse {
    let max_retries = max_retries.min(5);
    TOKIO_RT.block_on(async move {
        let mut logs = Vec::new();
        if use_decision_gate && !images.is_empty() {
            let dec = run_decision_gate(
                decision_model.as_ref(),
                "needs_image_translation",
                &format!("images={}, target={target_language}", images.len()),
                true,
                "Evaluating whether images require overlay translation.",
                0.008,
            )
            .await;
            if let Some(dlog) = dec.log {
                logs.push(dlog);
            }
            if !dec.proceed {
                return ImageOverlayBatchResponse {
                    results: images
                        .into_iter()
                        .map(|img| ImageOverlayItemResult {
                            image_id: img.id,
                            blocks: Vec::new(),
                            cacheable: false,
                        })
                        .collect(),
                    logs,
                };
            }
        }
        let sem = Arc::new(Semaphore::new(max_parallel.clamp(1, 256) as usize));
        let model = Arc::new(vision_model);
        let fallback = Arc::new(fallback_model);
        let format_pref = Arc::new(compression_format);

        let mut handles = Vec::with_capacity(images.len());
        for item in images {
            let sem_c = Arc::clone(&sem);
            let m_c = Arc::clone(&model);
            let fb_c = Arc::clone(&fallback);
            let fmt_c = Arc::clone(&format_pref);
            let lang = target_language.clone();

            handles.push(tokio::spawn(async move {
                let mut local_logs = Vec::new();
                let fmt_clone = Arc::clone(&fmt_c);
                let (tile_inputs, decode_err, comp_ms) = tokio::task::spawn_blocking(move || {
                    let comp_start = Instant::now();
                    if item.data_base64.len() > MAX_BASE64_INPUT_BYTES {
                        return (
                            Vec::new(),
                            Some("Image base64 payload exceeds size limit".to_string()),
                            comp_start.elapsed().as_millis() as u64,
                        );
                    }
                    let Ok(raw_bytes) = B64.decode(&item.data_base64) else {
                        return (
                            Vec::new(),
                            Some("Invalid base64 image input".to_string()),
                            comp_start.elapsed().as_millis() as u64,
                        );
                    };
                    let Some(decoded) = crate::cache_and_archive::decode_image_bounded(&raw_bytes) else {
                        return (
                            Vec::new(),
                            Some("Undecodable image bytes".to_string()),
                            comp_start.elapsed().as_millis() as u64,
                        );
                    };
                    let ratio = decoded.height() as f32 / decoded.width().max(1) as f32;
                    let tiles = if ratio > 2.2 && decoded.height() > 1600 {
                        slice_tall_image_for_translation_with_options(
                            &decoded,
                            max_image_dim,
                            webp_quality,
                            &fmt_clone,
                            compression_enabled,
                        )
                    } else {
                        Vec::new()
                    };
                    let inputs: Vec<(u32, u32, u32, Vec<u8>, String)> = if tiles.is_empty() {
                        let compressed = compress_intermediate_image_with_options(
                            &raw_bytes,
                            max_image_dim,
                            webp_quality,
                            compression_enabled,
                            &fmt_clone,
                        );
                        vec![(0, compressed.height.max(1), compressed.height.max(1), compressed.bytes, compressed.mime_type)]
                    } else {
                        tiles
                            .into_iter()
                            .map(|t| (t.y_start, t.height, t.full_height, t.bytes, t.mime_type))
                            .collect()
                    };
                    (inputs, None, comp_start.elapsed().as_millis() as u64)
                })
                .await
                .unwrap_or_else(|_| (Vec::new(), Some("Image preprocessing task failed".to_string()), 0));

                if let Some(err_text) = decode_err {
                    local_logs.push(AiRequestTelemetry {
                        id: now_id("err"),
                        timestamp_ms: crate::utc_time::now_millis(),
                        feature: "translate_image".into(),
                        provider: effective_provider_label(&m_c, &lookup_model_benchmarks(&m_c.model_name, &m_c.role)),
                        model_name: m_c.model_name.clone(),
                        role: m_c.role.clone(),
                        status: "error".into(),
                        proxy_used: proxy_label(&m_c.proxy_uri),
                        prompt_text_blocks: vec![format!("Overlay image {}", item.id)],
                        prompt_images: Vec::new(),
                        provided_tools: Vec::new(),
                        reasoning_block: err_text.clone(),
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
                        total_duration_ms: comp_ms,
                        stage_timings: vec![StageTiming { stage: "Image Compress".into(), duration_ms: comp_ms }],
                        error_message: Some(err_text),
                    });
                    return (
                        ImageOverlayItemResult {
                            image_id: item.id,
                            blocks: Vec::new(),
                            cacheable: false,
                        },
                        local_logs,
                    );
                }

                let sys = format!(
                    "Detect all visible text regions in the image and translate each into {lang}. \
                     Return ONLY a JSON array of objects: \
                     [{{\"id\":\"b1\",\"xPct\":10,\"yPct\":15,\"wPct\":40,\"hPct\":12,\"originalText\":\"...\",\"translatedText\":\"...\",\"bgColor\":\"rgba(26,26,25,0.88)\",\"textColor\":\"#FBFBFA\"}}]."
                );

                let mut tile_handles = Vec::with_capacity(tile_inputs.len());
                for (tile_idx, (y_start, tile_h, full_h, t_bytes, t_mime)) in tile_inputs.into_iter().enumerate() {
                    let sem_t = Arc::clone(&sem_c);
                    let m_t = Arc::clone(&m_c);
                    let fb_t = Arc::clone(&fb_c);
                    let sys_t = sys.clone();
                    let lang_t = lang.clone();
                    let item_id = item.id.clone();
                    let item_alt = item.alt.clone();

                    tile_handles.push(tokio::spawn(async move {
                        let _permit = sem_t.acquire_owned().await.unwrap();
                        let data_url = format!("data:{t_mime};base64,{}", B64.encode(&t_bytes));
                        let user_val = json!([
                            { "type": "text", "text": format!("Translate text in image '{}' into {lang_t}.", item_alt) },
                            { "type": "image_url", "image_url": { "url": data_url } }
                        ]);
                        let img_ref = PromptImageRef {
                            label: if tile_idx == 0 { item_id.clone() } else { format!("{item_id}#part{}", tile_idx + 1) },
                            data_url: data_url.clone(),
                            compressed_kb: (t_bytes.len() as f64) / 1024.0,
                        };

                        let mut parsed_blocks: Vec<ImageOverlayBlock> = Vec::new();
                        let mut last_err = String::new();
                        let mut success_log: Option<AiRequestTelemetry> = None;
                        let mut last_model: &AiModelEntry = &m_t;

                        for attempt in 0..=max_retries {
                            last_model = &m_t;
                            match call_chat_completion(
                                &m_t,
                                "translate_image",
                                &sys_t,
                                user_val.clone(),
                                vec![format!("Overlay translation for image {} (part {})", item_id, tile_idx + 1)],
                                vec![img_ref.clone()],
                                vec![AiToolSpec {
                                    name: "place_translation_blocks".into(),
                                    description: "Return percentage coordinates (xPct,yPct,wPct,hPct) for translated text blocks".into(),
                                }],
                            )
                            .await
                            {
                                Ok((raw, mut log)) => {
                                    log.stage_timings.insert(0, StageTiming { stage: "Image Compress".into(), duration_ms: comp_ms });
                                    let parsed = raw.find('[').zip(raw.rfind(']'))
                                        .and_then(|(start, end)| raw.get(start..=end))
                                        .and_then(|array| serde_json::from_str::<Vec<ImageOverlayBlock>>(array).ok());
                                    if let Some(blocks) = parsed {
                                        parsed_blocks = blocks
                                            .into_iter()
                                            .filter(|b| !b.translated_text.trim().is_empty())
                                            .map(|b| remap_overlay_block_for_tile(b, y_start, tile_h, full_h, tile_idx))
                                            .collect();
                                        success_log = Some(log);
                                        break;
                                    }
                                    last_err = crate::i18n::tr(
                                        "Model returned an invalid image translation format",
                                        "Модель вернула неверный формат перевода изображения",
                                    ).into();
                                }
                                Err(e) => {
                                    let is_429 = e.contains("429");
                                    last_err = e;
                                    if last_err.contains("Kill Switch") || last_err.contains("Invalid proxy") {
                                        break;
                                    }
                                    if attempt < max_retries {
                                        let wait_ms = if is_429 { 2500 } else { 600 * (1u64 << attempt.min(3)) };
                                        tokio::time::sleep(Duration::from_millis(wait_ms)).await;
                                    }
                                }
                            }
                        }

                        if success_log.is_none() {
                            if let Some(fb) = fb_t.as_ref() {
                                last_model = fb;
                                match call_chat_completion(
                                    fb,
                                    "translate_image",
                                    &sys_t,
                                    user_val.clone(),
                                    vec![format!("Overlay translation for image {} (part {})", item_id, tile_idx + 1)],
                                    vec![img_ref.clone()],
                                    vec![AiToolSpec {
                                        name: "place_translation_blocks".into(),
                                        description: "Return percentage coordinates (xPct,yPct,wPct,hPct) for translated text blocks".into(),
                                    }],
                                )
                                .await
                                {
                                    Ok((raw, mut log)) => {
                                        log.status = "fallback".into();
                                        log.stage_timings.insert(0, StageTiming { stage: "Image Compress".into(), duration_ms: comp_ms });
                                        let parsed = raw.find('[').zip(raw.rfind(']'))
                                            .and_then(|(start, end)| raw.get(start..=end))
                                            .and_then(|array| serde_json::from_str::<Vec<ImageOverlayBlock>>(array).ok());
                                        if let Some(blocks) = parsed {
                                            parsed_blocks = blocks
                                                .into_iter()
                                                .filter(|b| !b.translated_text.trim().is_empty())
                                                .map(|b| remap_overlay_block_for_tile(b, y_start, tile_h, full_h, tile_idx))
                                                .collect();
                                            success_log = Some(log);
                                        } else {
                                            last_err = crate::i18n::tr(
                                                "Model returned an invalid image translation format",
                                                "Модель вернула неверный формат перевода изображения",
                                            ).into();
                                        }
                                    }
                                    Err(e) => {
                                        last_err = e;
                                    }
                                }
                            }
                        }

                        let ok = success_log.is_some();
                        let log = success_log.unwrap_or_else(|| AiRequestTelemetry {
                            id: now_id("err"),
                            timestamp_ms: crate::utc_time::now_millis(),
                            feature: "translate_image".into(),
                            provider: effective_provider_label(last_model, &lookup_model_benchmarks(&last_model.model_name, &last_model.role)),
                            model_name: last_model.model_name.clone(),
                            role: last_model.role.clone(),
                            status: "error".into(),
                            proxy_used: proxy_label(&last_model.proxy_uri),
                            prompt_text_blocks: vec![format!("Overlay image {}", item_id)],
                            prompt_images: vec![img_ref],
                            provided_tools: Vec::new(),
                            reasoning_block: last_err.clone(),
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
                            total_duration_ms: comp_ms,
                            stage_timings: vec![StageTiming { stage: "Image Compress".into(), duration_ms: comp_ms }],
                            error_message: Some(last_err),
                        });
                        (parsed_blocks, ok, log)
                    }));
                }

                let mut all_blocks = Vec::new();
                let mut any_ok = false;
                for th in tile_handles {
                    if let Ok((blocks, ok, log)) = th.await {
                        all_blocks.extend(blocks);
                        any_ok |= ok;
                        local_logs.push(log);
                    }
                }

                (
                    ImageOverlayItemResult {
                        image_id: item.id,
                        blocks: all_blocks,
                        cacheable: any_ok,
                    },
                    local_logs,
                )
            }));
        }

        let mut results = Vec::new();
        for h in handles {
            if let Ok((res, l)) = h.await {
                results.push(res);
                logs.extend(l);
            }
        }

        ImageOverlayBatchResponse { results, logs }
    })
}
