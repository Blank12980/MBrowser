use crate::cache_and_archive::{compress_intermediate_image_with_options, slice_tall_image_for_translation_with_options, stitch_vertical_tiles};
use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::sync::Semaphore;
use super::{AiModelEntry, AiRequestTelemetry, AiToolSpec, ImageInputItem, ImageRedrawBatchResponse, ImageRedrawItemResult, MAX_BASE64_INPUT_BYTES, PromptImageRef, StageTiming, TOKIO_RT, compute_cost_usd, effective_provider_label, is_openrouter, lookup_model_benchmarks, model_http_client, now_id, proxy_label, request_image_via_chat, request_image_via_edits, request_openrouter_image, should_use_chat_image_api};

#[allow(clippy::too_many_arguments)]
pub fn translate_images_redraw_parallel(
    images: Vec<ImageInputItem>,
    target_language: String,
    image_model: AiModelEntry,
    fallback_model: Option<AiModelEntry>,
    max_image_dim: u32,
    webp_quality: u8,
    max_parallel: u32,
    max_retries: u32,
) -> ImageRedrawBatchResponse {
    translate_images_redraw_parallel_with_options(
        images,
        target_language,
        image_model,
        fallback_model,
        max_image_dim,
        webp_quality,
        max_parallel,
        max_retries,
        true,
        "auto".into(),
    )
}

#[allow(clippy::too_many_arguments)]
pub fn translate_images_redraw_parallel_with_options(
    images: Vec<ImageInputItem>,
    target_language: String,
    image_model: AiModelEntry,
    fallback_model: Option<AiModelEntry>,
    max_image_dim: u32,
    webp_quality: u8,
    max_parallel: u32,
    max_retries: u32,
    compression_enabled: bool,
    compression_format: String,
) -> ImageRedrawBatchResponse {
    let max_retries = max_retries.min(5);
    TOKIO_RT.block_on(async move {
        let sem = Arc::new(Semaphore::new(max_parallel.clamp(1, 256) as usize));
        let model = Arc::new(image_model);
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
                let bench = lookup_model_benchmarks(&m_c.model_name, "image_generate");
                let provider_label = effective_provider_label(&m_c, &bench);

                let raw_bytes = if item.data_base64.len() > MAX_BASE64_INPUT_BYTES {
                    Vec::new()
                } else {
                    B64.decode(&item.data_base64).unwrap_or_default()
                };
                let original_bytes = raw_bytes.len() as u64;
                if raw_bytes.is_empty() {
                    let err_text = crate::i18n::tr(
                        "Failed to load source image from page",
                        "Не удалось загрузить исходное изображение со страницы",
                    ).to_string();
                    let log = AiRequestTelemetry {
                        id: now_id("err"),
                        timestamp_ms: crate::utc_time::now_millis(),
                        feature: "translate_image".into(),
                        provider: provider_label,
                        model_name: m_c.model_name.clone(),
                        role: "image_generate".into(),
                        status: "error".into(),
                        proxy_used: proxy_label(&m_c.proxy_uri),
                        prompt_text_blocks: Vec::new(),
                        prompt_images: Vec::new(),
                        provided_tools: Vec::new(),
                        reasoning_block: err_text.clone(),
                        called_tools: Vec::new(),
                        response_preview: err_text.clone(),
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
                        error_message: Some(err_text),
                    };
                    return (
                        ImageRedrawItemResult {
                            image_id: item.id,
                            data_url: String::new(),
                            original_bytes: 0,
                            compressed_bytes: 0,
                            from_cache: false,
                        },
                        log,
                    );
                }

                let fmt_pre = Arc::clone(&fmt_c);
                let (tile_inputs, full_w, full_h, first_pre_bytes, first_pre_mime, is_sliced, pre_ms) =
                    tokio::task::spawn_blocking(move || {
                        let pre_start = Instant::now();
                        let sliced_tiles = if let Some(decoded) = crate::cache_and_archive::decode_image_bounded(&raw_bytes) {
                            let ratio = decoded.height() as f32 / decoded.width().max(1) as f32;
                            if ratio > 2.2 && decoded.height() > 1600 {
                                slice_tall_image_for_translation_with_options(
                                    &decoded,
                                    max_image_dim,
                                    webp_quality,
                                    &fmt_pre,
                                    compression_enabled,
                                )
                            } else {
                                Vec::new()
                            }
                        } else {
                            Vec::new()
                        };
                        let sliced = sliced_tiles.len() > 1;
                        if sliced {
                            let fw = sliced_tiles[0].full_width;
                            let fh = sliced_tiles[0].full_height;
                            let fb = sliced_tiles[0].bytes.clone();
                            let fm = sliced_tiles[0].mime_type.clone();
                            let list: Vec<(u32, u32, Vec<u8>, String)> = sliced_tiles
                                .into_iter()
                                .map(|t| (t.y_start, t.height, t.bytes, t.mime_type))
                                .collect();
                            (list, fw, fh, fb, fm, true, pre_start.elapsed().as_millis() as u64)
                        } else {
                            let pre_comp = compress_intermediate_image_with_options(
                                &raw_bytes,
                                max_image_dim,
                                webp_quality,
                                compression_enabled,
                                &fmt_pre,
                            );
                            let fw = pre_comp.width;
                            let fh = pre_comp.height;
                            let fb = pre_comp.bytes.clone();
                            let fm = pre_comp.mime_type.clone();
                            (
                                vec![(0, fh, pre_comp.bytes, pre_comp.mime_type)],
                                fw,
                                fh,
                                fb,
                                fm,
                                false,
                                pre_start.elapsed().as_millis() as u64,
                            )
                        }
                    })
                    .await
                    .unwrap_or_else(|_| (Vec::new(), 0, 0, Vec::new(), String::new(), false, 0));
                let pre_data_url = format!("data:{first_pre_mime};base64,{}", B64.encode(&first_pre_bytes));
                let pre_comp_len = first_pre_bytes.len() as u64;

                let prompt = format!(
                    "Redraw this image preserving all artwork, layout, and colors, replacing all embedded text with natural {lang} translation."
                );

                let expected_tiles = tile_inputs.len();
                let req_start = Instant::now();
                let mut tile_jobs = Vec::with_capacity(expected_tiles);
                for (y_start, tile_h, tile_bytes, tile_mime) in tile_inputs {
                    let sem_t = Arc::clone(&sem_c);
                    let m_t = Arc::clone(&m_c);
                    let fb_t = Arc::clone(&fb_c);
                    let prompt_t = prompt.clone();
                    tile_jobs.push(tokio::spawn(async move {
                        let _permit = sem_t.acquire_owned().await.unwrap();
                        let tile_data_url = format!("data:{tile_mime};base64,{}", B64.encode(&tile_bytes));
                        let mut gen_bytes: Option<Vec<u8>> = None;
                        let mut err_msg = String::new();
                        let mut in_t = 0u32;
                        let mut out_t = 0u32;

                        let mut used_model_name = m_t.model_name.clone();
                        let mut used_provider_label = effective_provider_label(&m_t, &lookup_model_benchmarks(&m_t.model_name, "image_generate"));
                        let mut used_proxy_uri = m_t.proxy_uri.clone();
                        let mut candidates: Vec<&AiModelEntry> = Vec::with_capacity(max_retries as usize + 2);
                        for _ in 0..=max_retries {
                            candidates.push(&m_t);
                        }
                        if let Some(fb) = fb_t.as_ref() {
                            candidates.push(fb);
                        }

                        for (attempt_idx, active) in candidates.into_iter().enumerate() {
                            used_model_name = active.model_name.clone();
                            used_provider_label = effective_provider_label(active, &lookup_model_benchmarks(&active.model_name, "image_generate"));
                            used_proxy_uri = active.proxy_uri.clone();
                            if active.base_url.trim().is_empty() || active.api_key.trim().is_empty() {
                                err_msg = "Image generation model API key / base URL not configured".into();
                                continue;
                            }
                            match model_http_client(active, false) {
                                Ok(client) => {
                                    let primary_res = if is_openrouter(active) {
                                        match request_openrouter_image(&client, active, &prompt_t, &[&tile_data_url]).await {
                                            Err((400 | 404 | 405, original)) => {
                                                request_image_via_chat(&client, active, &prompt_t, &[&tile_data_url])
                                                    .await
                                                    .map_err(|(status, chat)| (status, format!("{original} · Chat: {chat}")))
                                            }
                                            result => result,
                                        }
                                    } else if should_use_chat_image_api(active) {
                                        match request_image_via_chat(&client, active, &prompt_t, &[&tile_data_url]).await {
                                            Ok(ok) => Ok(ok),
                                            Err((400 | 404 | 405, _)) => {
                                                request_image_via_edits(&client, active, &prompt_t, &tile_bytes, &tile_mime).await
                                            }
                                            Err(e) => Err(e),
                                        }
                                    } else {
                                        match request_image_via_edits(&client, active, &prompt_t, &tile_bytes, &tile_mime).await {
                                            Ok(ok) => Ok(ok),
                                            Err((400 | 404 | 405, _)) => {
                                                request_image_via_chat(&client, active, &prompt_t, &[&tile_data_url]).await
                                            }
                                            Err(e) => Err(e),
                                        }
                                    };
                                    match primary_res {
                                        Ok((bytes, it, ot)) => {
                                            gen_bytes = Some(bytes);
                                            in_t = it;
                                            out_t = ot;
                                            break;
                                        }
                                        Err((status, msg)) => {
                                            err_msg = msg;
                                            if err_msg.contains("Kill Switch") || err_msg.contains("Invalid proxy") {
                                                break;
                                            }
                                            if attempt_idx < max_retries as usize {
                                                let wait_ms = if status == 429 { 2500 } else { 600 * (1u64 << attempt_idx.min(3)) };
                                                tokio::time::sleep(Duration::from_millis(wait_ms)).await;
                                            }
                                        }
                                    }
                                }
                                Err(e) => {
                                    err_msg = e;
                                    if err_msg.contains("Kill Switch") || err_msg.contains("Invalid proxy") {
                                        break;
                                    }
                                }
                            }
                        }
                        (y_start, tile_h, gen_bytes, in_t, out_t, err_msg, used_model_name, used_provider_label, used_proxy_uri)
                    }));
                }

                let mut generated_tiles: Vec<(u32, u32, Vec<u8>)> = Vec::new();
                let mut err_msg = String::new();
                let mut used_in_tok = 0u32;
                let mut used_out_tok = 0u32;
                let mut logged_model_name = m_c.model_name.clone();
                let mut logged_provider_label = provider_label;
                let mut logged_proxy_uri = m_c.proxy_uri.clone();
                for j in tile_jobs {
                    if let Ok((ys, th, bytes_opt, it, ot, em, um, up, uproxy)) = j.await {
                        used_in_tok = used_in_tok.saturating_add(it);
                        used_out_tok = used_out_tok.saturating_add(ot);
                        logged_model_name = um;
                        logged_provider_label = up;
                        logged_proxy_uri = uproxy;
                        if let Some(b) = bytes_opt {
                            generated_tiles.push((ys, th, b));
                        } else if err_msg.is_empty() {
                            err_msg = em;
                        }
                    }
                }
                let api_ms = req_start.elapsed().as_millis().max(1) as u64;

                let post_start = Instant::now();
                let fmt_post = Arc::clone(&fmt_c);
                let err_for_post = err_msg.clone();
                let (final_data_url, final_len, status, err_opt) = tokio::task::spawn_blocking(move || {
                    let partial_tile_failure = is_sliced && generated_tiles.len() < expected_tiles;
                    let combined_raw = if generated_tiles.is_empty() || partial_tile_failure {
                        None
                    } else if !is_sliced && generated_tiles.len() == 1 {
                        Some(generated_tiles.remove(0).2)
                    } else if generated_tiles.len() > 1 || is_sliced {
                        let expected_decoded = generated_tiles.len();
                        let decoded_tiles: Vec<(u32, u32, image::DynamicImage)> = generated_tiles
                            .into_iter()
                            .filter_map(|(ys, th, b)| {
                                crate::cache_and_archive::decode_image_bounded(&b).map(|img| (ys, th, img))
                            })
                            .collect();
                        if decoded_tiles.len() < expected_decoded || decoded_tiles.is_empty() {
                            None
                        } else {
                            let stitched = stitch_vertical_tiles(&decoded_tiles, full_w.max(1), full_h.max(1));
                            let mut buf = std::io::Cursor::new(Vec::new());
                            if stitched.write_to(&mut buf, image::ImageFormat::Png).is_ok() {
                                Some(buf.into_inner())
                            } else {
                                None
                            }
                        }
                    } else {
                        None
                    };
                    if let Some(gen_raw) = combined_raw {
                        let post_comp = compress_intermediate_image_with_options(
                            &gen_raw,
                            max_image_dim,
                            webp_quality,
                            compression_enabled,
                            &fmt_post,
                        );
                        if post_comp.width == 0 || post_comp.height == 0 {
                            (
                                String::new(),
                                0,
                                "error".to_string(),
                                Some(crate::i18n::tr("Provider returned an unsupported image", "Провайдер вернул неподдерживаемое изображение").into()),
                            )
                        } else {
                            let len = post_comp.bytes.len() as u64;
                            let url = format!("data:{};base64,{}", post_comp.mime_type, B64.encode(&post_comp.bytes));
                            (url, len, "success".to_string(), None)
                        }
                    } else {
                        let fallback_err = if partial_tile_failure {
                            crate::i18n::tr(
                                "Failed to redraw one or more image tiles",
                                "Не удалось перерисовать часть фрагментов изображения",
                            )
                            .to_string()
                        } else {
                            String::new()
                        };
                        let message = if err_for_post.trim().is_empty() {
                            fallback_err
                        } else {
                            err_for_post
                        };
                        (String::new(), 0u64, "error".to_string(), Some(message))
                    }
                })
                .await
                .unwrap_or_else(|_| (
                    String::new(),
                    0u64,
                    "error".to_string(),
                    Some(crate::i18n::tr("Image processing error", "Ошибка обработки изображения").into()),
                ));
                let post_ms = post_start.elapsed().as_millis() as u64;

                let log = AiRequestTelemetry {
                    id: now_id("img"),
                    timestamp_ms: crate::utc_time::now_millis(),
                    feature: "translate_image".into(),
                    provider: logged_provider_label,
                    model_name: logged_model_name,
                    role: "image_generate".into(),
                    status: status.clone(),
                    proxy_used: proxy_label(&logged_proxy_uri),
                    prompt_text_blocks: vec![prompt],
                    prompt_images: vec![PromptImageRef {
                        label: format!("{} (pre-compressed)", item.id),
                        data_url: pre_data_url,
                        compressed_kb: (pre_comp_len as f64) / 1024.0,
                    }],
                    provided_tools: vec![AiToolSpec {
                        name: "redraw_translated_image".into(),
                        description: "Compress -> Image Generate edit -> Re-compress -> Cache".into(),
                    }],
                    reasoning_block: if status == "success" {
                        format!(
                            "Pre-compressed {}B -> {}B; Post-compressed output to {}B.",
                            original_bytes, pre_comp_len, final_len
                        )
                    } else {
                        err_msg.clone()
                    },
                    called_tools: Vec::new(),
                    response_preview: if status == "success" {
                        format!("Translated & compressed to {final_len} B")
                    } else {
                        err_msg.clone()
                    },
                    response_images: if status == "success" && !final_data_url.is_empty() {
                        vec![PromptImageRef {
                            label: format!("{} ({})", item.id, crate::i18n::tr("result", "результат")),
                            data_url: final_data_url.clone(),
                            compressed_kb: (final_len as f64) / 1024.0,
                        }]
                    } else {
                        Vec::new()
                    },
                    input_tokens: used_in_tok,
                    cached_tokens: 0,
                    output_tokens: used_out_tok,
                    total_tokens: used_in_tok.saturating_add(used_out_tok),
                    cost_usd: if status == "success" {
                        compute_cost_usd(&bench, used_in_tok, 0, used_out_tok)
                    } else {
                        0.0
                    },
                    decision_savings_usd: 0.0,
                    ttft_ms: api_ms,
                    tokens_per_sec: 0.0,
                    total_duration_ms: pre_ms + api_ms + post_ms,
                    stage_timings: vec![
                        StageTiming { stage: "Pre-Compress".into(), duration_ms: pre_ms },
                        StageTiming { stage: "Image Gen API".into(), duration_ms: api_ms },
                        StageTiming { stage: "Post-Compress & Cache".into(), duration_ms: post_ms },
                    ],
                    error_message: err_opt,
                };

                (
                    ImageRedrawItemResult {
                        image_id: item.id,
                        data_url: final_data_url,
                        original_bytes,
                        compressed_bytes: final_len,
                        from_cache: false,
                    },
                    log,
                )
            }));
        }

        let mut results = Vec::new();
        let mut logs = Vec::new();
        for h in handles {
            if let Ok((r, l)) = h.await {
                results.push(r);
                logs.push(l);
            }
        }
        ImageRedrawBatchResponse { results, logs }
    })
}
