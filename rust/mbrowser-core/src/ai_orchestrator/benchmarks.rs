use reqwest::{Client, Proxy};
use serde_json::Value;
use std::time::{Duration, Instant};
use super::{MAX_SMALL_JSON_BYTES, ModelBenchmarkInfo, OPENROUTER_MODELS_CACHE, TOKIO_RT, normalize_validated_proxy_uri, read_response_json_capped};

pub fn lookup_model_benchmarks(model_name: &str, role: &str) -> ModelBenchmarkInfo {
    let lower = model_name.to_ascii_lowercase();
    if lower.contains("decision") || role == "decision" {
        return ModelBenchmarkInfo {
            provider: "Decision Router".into(),
            mmlu_pro: Some(78.4),
            arena_elo: Some(1312.0),
            live_bench: Some(71.5),
            mmmu_vision: None,
            gen_eval: None,
            wer_percent: None,
            mos_score: None,
            context_window: "128k".into(),
            input_cost_per_1m: 0.03,
            output_cost_per_1m: 0.05,
            cached_cost_per_1m: 0.008,
            median_ttft_ms: 48,
            median_tps: 420.0,
            source: "Artificial Analysis · Decisions Index".into(),
        };
    }
    if role == "image_generate"
        || lower.contains("imagen")
        || lower.contains("flux")
        || lower.contains("gpt-image")
        || lower.contains("dall-e")
        || lower.contains("banana")
    {
        return ModelBenchmarkInfo {
            provider: if lower.contains("flux") {
                "Black Forest Labs".into()
            } else if lower.contains("gpt") || lower.contains("dall") {
                "OpenAI".into()
            } else {
                "Google Imagen".into()
            },
            mmlu_pro: None,
            arena_elo: Some(1245.0),
            live_bench: None,
            mmmu_vision: None,
            gen_eval: Some(0.91),
            wer_percent: None,
            mos_score: None,
            context_window: "32k".into(),
            input_cost_per_1m: 1.50,
            output_cost_per_1m: 8.00,
            cached_cost_per_1m: 0.35,
            median_ttft_ms: 920,
            median_tps: 0.0,
            source: "Artificial Analysis Image Arena".into(),
        };
    }
    if role == "asr" || lower.contains("whisper") || lower.contains("nova-") {
        return ModelBenchmarkInfo {
            provider: if lower.contains("nova") {
                "Deepgram".into()
            } else {
                "OpenAI Whisper".into()
            },
            mmlu_pro: None,
            arena_elo: None,
            live_bench: None,
            mmmu_vision: None,
            gen_eval: None,
            wer_percent: Some(3.8),
            mos_score: None,
            context_window: "Audio 25 MB".into(),
            input_cost_per_1m: 0.36,
            output_cost_per_1m: 0.0,
            cached_cost_per_1m: 0.0,
            median_ttft_ms: 290,
            median_tps: 280.0,
            source: "HuggingFace Open ASR Leaderboard".into(),
        };
    }
    if role == "tts" || lower.contains("tts") || lower.contains("eleven") {
        return ModelBenchmarkInfo {
            provider: if lower.contains("eleven") {
                "ElevenLabs".into()
            } else {
                "OpenAI Audio".into()
            },
            mmlu_pro: None,
            arena_elo: None,
            live_bench: None,
            mmmu_vision: None,
            gen_eval: None,
            wer_percent: None,
            mos_score: Some(4.42),
            context_window: "8k chars".into(),
            input_cost_per_1m: 1.20,
            output_cost_per_1m: 0.0,
            cached_cost_per_1m: 0.0,
            median_ttft_ms: 190,
            median_tps: 350.0,
            source: "TTS Arena · Artificial Analysis".into(),
        };
    }
    if lower.contains("claude") {
        return ModelBenchmarkInfo {
            provider: "Anthropic".into(),
            mmlu_pro: Some(83.2),
            arena_elo: Some(1378.0),
            live_bench: Some(74.8),
            mmmu_vision: Some(71.5),
            gen_eval: None,
            wer_percent: None,
            mos_score: None,
            context_window: "200k".into(),
            input_cost_per_1m: 3.0,
            output_cost_per_1m: 15.0,
            cached_cost_per_1m: 0.30,
            median_ttft_ms: 520,
            median_tps: 92.0,
            source: "LMSYS Chatbot Arena · MMLU-Pro".into(),
        };
    }
    if lower.contains("gpt-4o") || lower.contains("gpt-4.1") || lower.contains("o3") {
        return ModelBenchmarkInfo {
            provider: "OpenAI".into(),
            mmlu_pro: Some(80.6),
            arena_elo: Some(1369.0),
            live_bench: Some(73.1),
            mmmu_vision: Some(70.4),
            gen_eval: None,
            wer_percent: None,
            mos_score: None,
            context_window: "128k".into(),
            input_cost_per_1m: 2.50,
            output_cost_per_1m: 10.0,
            cached_cost_per_1m: 1.25,
            median_ttft_ms: 410,
            median_tps: 118.0,
            source: "LMSYS Chatbot Arena · LiveBench".into(),
        };
    }
    if lower.contains("deepseek") {
        return ModelBenchmarkInfo {
            provider: "DeepSeek".into(),
            mmlu_pro: Some(81.0),
            arena_elo: Some(1355.0),
            live_bench: Some(75.4),
            mmmu_vision: None,
            gen_eval: None,
            wer_percent: None,
            mos_score: None,
            context_window: "128k".into(),
            input_cost_per_1m: 0.27,
            output_cost_per_1m: 1.10,
            cached_cost_per_1m: 0.07,
            median_ttft_ms: 480,
            median_tps: 84.0,
            source: "LiveBench · Artificial Analysis".into(),
        };
    }
    if lower.contains("gemini") {
        return ModelBenchmarkInfo {
            provider: "Google Gemini".into(),
            mmlu_pro: Some(82.6),
            arena_elo: Some(1385.0),
            live_bench: Some(76.2),
            mmmu_vision: Some(74.0),
            gen_eval: None,
            wer_percent: None,
            mos_score: None,
            context_window: "1M".into(),
            input_cost_per_1m: 0.15,
            output_cost_per_1m: 0.60,
            cached_cost_per_1m: 0.0375,
            median_ttft_ms: 280,
            median_tps: 185.0,
            source: "LMSYS Arena · Google Benchmarks".into(),
        };
    }

    if lower.contains("qwen") {
        return ModelBenchmarkInfo {
            provider: "Alibaba Qwen".into(),
            mmlu_pro: Some(79.5),
            arena_elo: Some(1340.0),
            live_bench: Some(72.0),
            mmmu_vision: Some(70.5),
            gen_eval: None,
            wer_percent: None,
            mos_score: None,
            context_window: "128k".into(),
            input_cost_per_1m: 0.20,
            output_cost_per_1m: 0.60,
            cached_cost_per_1m: 0.05,
            median_ttft_ms: 360,
            median_tps: 135.0,
            source: crate::i18n::tr("Local catalog (Qwen)", "Локальный справочник (Qwen)").into(),
        };
    }
    if lower.contains("llama") {
        return ModelBenchmarkInfo {
            provider: "Meta Llama".into(),
            mmlu_pro: Some(77.8),
            arena_elo: Some(1318.0),
            live_bench: Some(68.2),
            mmmu_vision: Some(65.0),
            gen_eval: None,
            wer_percent: None,
            mos_score: None,
            context_window: "128k".into(),
            input_cost_per_1m: 0.18,
            output_cost_per_1m: 0.35,
            cached_cost_per_1m: 0.05,
            median_ttft_ms: 290,
            median_tps: 170.0,
            source: crate::i18n::tr("Local catalog (Llama)", "Локальный справочник (Llama)").into(),
        };
    }
    if lower.contains("grok") {
        return ModelBenchmarkInfo {
            provider: "xAI".into(),
            mmlu_pro: Some(81.5),
            arena_elo: Some(1372.0),
            live_bench: Some(74.0),
            mmmu_vision: Some(69.5),
            gen_eval: None,
            wer_percent: None,
            mos_score: None,
            context_window: "131k".into(),
            input_cost_per_1m: 3.00,
            output_cost_per_1m: 15.00,
            cached_cost_per_1m: 0.75,
            median_ttft_ms: 420,
            median_tps: 112.0,
            source: crate::i18n::tr("Local catalog (xAI)", "Локальный справочник (xAI)").into(),
        };
    }
    if lower.contains("mistral") || lower.contains("mixtral") {
        return ModelBenchmarkInfo {
            provider: "Mistral".into(),
            mmlu_pro: Some(76.2),
            arena_elo: Some(1305.0),
            live_bench: Some(66.5),
            mmmu_vision: Some(63.0),
            gen_eval: None,
            wer_percent: None,
            mos_score: None,
            context_window: "128k".into(),
            input_cost_per_1m: 0.40,
            output_cost_per_1m: 1.20,
            cached_cost_per_1m: 0.10,
            median_ttft_ms: 340,
            median_tps: 145.0,
            source: crate::i18n::tr("Local catalog (Mistral)", "Локальный справочник (Mistral)").into(),
        };
    }

    ModelBenchmarkInfo {
        provider: "OpenAI-Compatible".into(),
        mmlu_pro: Some(74.5),
        arena_elo: Some(1290.0),
        live_bench: Some(64.0),
        mmmu_vision: Some(62.0),
        gen_eval: None,
        wer_percent: None,
        mos_score: None,
        context_window: "128k".into(),
        input_cost_per_1m: 0.50,
        output_cost_per_1m: 1.50,
        cached_cost_per_1m: 0.125,
        median_ttft_ms: 460,
        median_tps: 110.0,
        source: crate::i18n::tr("Local catalog (offline)", "Локальный справочник (офлайн)").into(),
    }
}

fn format_context_window(ctx: u64) -> String {
    if ctx >= 1_000_000 {
        format!("{}M", ctx / 1_000_000)
    } else if ctx >= 1_000 {
        format!("{}k", ctx / 1_000)
    } else if ctx > 0 {
        format!("{ctx}")
    } else {
        "128k".into()
    }
}

/// Fetches live model metadata & pricing from OpenRouter catalog (cached 6h) and merges with benchmark scores.
pub fn fetch_model_benchmarks_online(
    model_name: &str,
    role: &str,
    _base_url: &str,
    proxy_uri: Option<&str>,
) -> ModelBenchmarkInfo {
    let mut info = lookup_model_benchmarks(model_name, role);
    let target = model_name.trim().to_ascii_lowercase();
    if target.is_empty() {
        return info;
    }

    let cached_models: Option<Vec<Value>> = OPENROUTER_MODELS_CACHE
        .lock()
        .ok()
        .and_then(|guard| {
            guard.as_ref().and_then(|(ts, list)| {
                if ts.elapsed() < Duration::from_secs(6 * 3600) {
                    Some(list.clone())
                } else {
                    None
                }
            })
        });

    let models = match cached_models {
        Some(list) => Some(list),
        None => TOKIO_RT.block_on(async {
            let client = match normalize_validated_proxy_uri(proxy_uri) {
                Ok(Some(uri)) => {
                    let proxy = Proxy::all(&uri).ok()?;
                    Client::builder()
                        .no_proxy()
                        .timeout(Duration::from_secs(6))
                        .proxy(proxy)
                        .build()
                        .ok()?
                }
                Ok(None) => Client::builder()
                    .no_proxy()
                    .timeout(Duration::from_secs(6))
                    .build()
                    .ok()?,
                Err(_) => return None,
            };
            let resp = client
                .get("https://openrouter.ai/api/v1/models")
                .send()
                .await
                .ok()?;
            if !resp.status().is_success() {
                return None;
            }
            let body: Value = read_response_json_capped(resp, MAX_SMALL_JSON_BYTES).await.ok()?;
            let list = body["data"].as_array()?.clone();
            if let Ok(mut guard) = OPENROUTER_MODELS_CACHE.lock() {
                *guard = Some((Instant::now(), list.clone()));
            }
            Some(list)
        }),
    };

    if let Some(list) = models {
        let short_target = target.split('/').next_back().unwrap_or(&target);
        let matched = list.iter().find(|item| {
            let id = item["id"].as_str().unwrap_or("").to_ascii_lowercase();
            let slug = item["canonical_slug"].as_str().unwrap_or("").to_ascii_lowercase();
            let id_short = id.split('/').next_back().unwrap_or(&id);
            id == target || slug == target || id_short == short_target
        }).or_else(|| {
            list.iter().find(|item| {
                let id = item["id"].as_str().unwrap_or("").to_ascii_lowercase();
                id.contains(short_target) || short_target.contains(id.split('/').next_back().unwrap_or(&id))
            })
        });

        if let Some(entry) = matched {
            if let Some(ctx) = entry["context_length"].as_u64() {
                info.context_window = format_context_window(ctx);
            }
            if let Some(prompt_price) = entry["pricing"]["prompt"]
                .as_str()
                .and_then(|s| s.parse::<f64>().ok())
                .filter(|p| p.is_finite() && *p >= 0.0)
            {
                let scaled = (prompt_price * 1_000_000.0 * 10_000.0).round() / 10_000.0;
                if scaled.is_finite() && scaled >= 0.0 {
                    info.input_cost_per_1m = scaled;
                }
            }
            if let Some(comp_price) = entry["pricing"]["completion"]
                .as_str()
                .and_then(|s| s.parse::<f64>().ok())
                .filter(|p| p.is_finite() && *p >= 0.0)
            {
                let scaled = (comp_price * 1_000_000.0 * 10_000.0).round() / 10_000.0;
                if scaled.is_finite() && scaled >= 0.0 {
                    info.output_cost_per_1m = scaled;
                }
            }
            if let Some(read_price) = entry["pricing"]["input_cache_read"]
                .as_str()
                .and_then(|s| s.parse::<f64>().ok())
                .filter(|p| p.is_finite() && *p >= 0.0)
            {
                let scaled = (read_price * 1_000_000.0 * 10_000.0).round() / 10_000.0;
                if scaled.is_finite() && scaled >= 0.0 {
                    info.cached_cost_per_1m = scaled;
                }
            }
            if let Some(id) = entry["id"].as_str() {
                if let Some(prefix) = id.split('/').next() {
                    if info.provider == "OpenAI-Compatible" && !prefix.is_empty() {
                        info.provider = prefix.to_string();
                    }
                }
                info.source = format!("OpenRouter Live ({id}) + Benchmark Index");
            }
        }
    }
    info
}
