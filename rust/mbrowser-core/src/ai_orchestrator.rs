use crate::cache_and_archive::{
    compress_intermediate_image, compress_intermediate_image_with_options,
    slice_tall_image_for_translation, stitch_vertical_tiles,
};
use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use once_cell::sync::Lazy;
use reqwest::{multipart, Client, Proxy};
use serde::{Deserialize, Deserializer, Serialize};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::VecDeque;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use tokio::runtime::Runtime;
use tokio::sync::Semaphore;

type OpenRouterModelsCacheEntry = Option<(Instant, Vec<Value>)>;

static OPENROUTER_MODELS_CACHE: Lazy<Mutex<OpenRouterModelsCacheEntry>> =
    Lazy::new(|| Mutex::new(None));

pub(crate) static TOKIO_RT: Lazy<Runtime> = Lazy::new(|| {
    tokio::runtime::Builder::new_multi_thread()
        .worker_threads(4)
        .enable_all()
        .build()
        .expect("Failed to initialize Tokio runtime")
});

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ModelBenchmarkInfo {
    pub provider: String,
    pub mmlu_pro: Option<f64>,
    pub arena_elo: Option<f64>,
    pub live_bench: Option<f64>,
    pub mmmu_vision: Option<f64>,
    pub gen_eval: Option<f64>,
    pub wer_percent: Option<f64>,
    pub mos_score: Option<f64>,
    pub context_window: String,
    pub input_cost_per_1m: f64,
    pub output_cost_per_1m: f64,
    pub cached_cost_per_1m: f64,
    pub median_ttft_ms: u64,
    pub median_tps: f64,
    pub source: String,
}

fn default_reasoning_effort() -> Option<String> {
    Some("low".to_string())
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiModelEntry {
    pub id: String,
    pub name: String,
    pub role: String, // "llm" | "image_generate" | "decision" | "asr" | "tts"
    pub base_url: String,
    pub api_key: String,
    pub model_name: String,
    pub supports_vision: bool,
    pub proxy_uri: Option<String>,
    #[serde(default)]
    pub connection_scope: Option<String>,
    pub priority: i32,
    #[serde(default)]
    pub preferred_sub_provider: Option<String>,
    #[serde(default)]
    pub provider_name: Option<String>,
    #[serde(default = "default_reasoning_effort")]
    pub reasoning_effort: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StageTiming {
    pub stage: String,
    pub duration_ms: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiToolSpec {
    pub name: String,
    pub description: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiToolCallRecord {
    pub name: String,
    pub description: String,
    pub arguments_json: String,
    pub result_summary: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PromptImageRef {
    pub label: String,
    pub data_url: String,
    pub compressed_kb: f64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiRequestTelemetry {
    pub id: String,
    pub timestamp_ms: i64,
    pub feature: String,
    pub provider: String,
    pub model_name: String,
    pub role: String,
    pub status: String,
    pub proxy_used: String,
    pub prompt_text_blocks: Vec<String>,
    pub prompt_images: Vec<PromptImageRef>,
    pub provided_tools: Vec<AiToolSpec>,
    pub reasoning_block: String,
    pub called_tools: Vec<AiToolCallRecord>,
    pub response_preview: String,
    #[serde(default)]
    pub response_images: Vec<PromptImageRef>,
    pub input_tokens: u32,
    pub cached_tokens: u32,
    pub output_tokens: u32,
    pub total_tokens: u32,
    pub cost_usd: f64,
    pub decision_savings_usd: f64,
    pub ttft_ms: u64,
    pub tokens_per_sec: f64,
    pub total_duration_ms: u64,
    pub stage_timings: Vec<StageTiming>,
    pub error_message: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TextBlockInput {
    pub id: String,
    pub text: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TranslationChunk {
    pub chunk_index: usize,
    pub block_ids: Vec<String>,
    pub text: String,
    pub char_count: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TranslatedBlockResult {
    pub id: String,
    pub translated_text: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TextTranslationBatchResponse {
    pub blocks: Vec<TranslatedBlockResult>,
    pub logs: Vec<AiRequestTelemetry>,
    pub skipped_by_decision: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ImageInputItem {
    pub id: String,
    pub host: String,
    pub mime_type: String,
    pub data_base64: String,
    pub alt: String,
}

fn de_f64_lenient<'de, D>(deserializer: D) -> Result<f64, D::Error>
where
    D: Deserializer<'de>,
{
    let v = Value::deserialize(deserializer)?;
    match v {
        Value::Number(n) => Ok(n.as_f64().unwrap_or(0.0)),
        Value::String(s) => Ok(s.trim().trim_end_matches('%').parse::<f64>().unwrap_or(0.0)),
        _ => Ok(0.0),
    }
}

fn default_bg_color() -> String {
    "rgba(26,26,25,0.88)".into()
}

fn default_text_color() -> String {
    "#FBFBFA".into()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ImageOverlayBlock {
    #[serde(default)]
    pub id: String,
    #[serde(default, deserialize_with = "de_f64_lenient")]
    pub x_pct: f64,
    #[serde(default, deserialize_with = "de_f64_lenient")]
    pub y_pct: f64,
    #[serde(default, deserialize_with = "de_f64_lenient")]
    pub w_pct: f64,
    #[serde(default, deserialize_with = "de_f64_lenient")]
    pub h_pct: f64,
    #[serde(default)]
    pub original_text: String,
    #[serde(default)]
    pub translated_text: String,
    #[serde(default = "default_bg_color")]
    pub bg_color: String,
    #[serde(default = "default_text_color")]
    pub text_color: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ImageOverlayItemResult {
    pub image_id: String,
    pub blocks: Vec<ImageOverlayBlock>,
    pub cacheable: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ImageOverlayBatchResponse {
    pub results: Vec<ImageOverlayItemResult>,
    pub logs: Vec<AiRequestTelemetry>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ImageRedrawItemResult {
    pub image_id: String,
    pub data_url: String,
    pub original_bytes: u64,
    pub compressed_bytes: u64,
    pub from_cache: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ImageRedrawBatchResponse {
    pub results: Vec<ImageRedrawItemResult>,
    pub logs: Vec<AiRequestTelemetry>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AsrResponse {
    pub transcript: String,
    pub logs: Vec<AiRequestTelemetry>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TtsResponse {
    pub audio_base64: String,
    pub mime_type: String,
    pub logs: Vec<AiRequestTelemetry>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AgentSourceItem {
    pub title: String,
    pub url: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AgentRequestPayload {
    pub mode: String, // "summarize" | "modify_code" | "search_sources" | "fact_check" | "chat"
    pub prompt: String,
    pub page_title: String,
    pub page_url: String,
    pub page_text: String,
    #[serde(default)]
    pub page_dom_summary: String,
    #[serde(default)]
    pub history: Vec<Value>,
    #[serde(default)]
    pub primary_vision: bool,
    #[serde(default)]
    pub fallback_vision: bool,
    pub quote_text: Option<String>,
    pub attachment_summary: Option<String>,
    #[serde(default)]
    pub attachment_images: Vec<PromptImageRef>,
    #[serde(default)]
    pub attachment_text_content: Option<String>,
    pub primary_model: AiModelEntry,
    pub fallback_model: Option<AiModelEntry>,
    pub decision_model: Option<AiModelEntry>,
    pub image_model: Option<AiModelEntry>,
    pub use_decision_gate: bool,
    pub max_retries: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AgentTurnResponse {
    pub answer_text: String,
    pub decision_summary: String,
    pub sources: Vec<AgentSourceItem>,
    pub dom_patch_css: Option<String>,
    pub dom_patch_banner: Option<String>,
    #[serde(default)]
    pub dom_ops_json: Option<String>,
    #[serde(default)]
    pub dom_patch_js: Option<String>,
    pub generated_image_data_url: Option<String>,
    pub logs: Vec<AiRequestTelemetry>,
    pub reasoning_tokens: Option<u64>,
    pub reasoning_text: String,
    pub tool_events: Vec<Value>,
    pub error: Option<String>,
}

/// Automatic benchmark lookup for any added AI model.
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
            let body: Value = resp.json().await.ok()?;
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
            if let Some(prompt_price) = entry["pricing"]["prompt"].as_str().and_then(|s| s.parse::<f64>().ok()) {
                if prompt_price >= 0.0 {
                    info.input_cost_per_1m = (prompt_price * 1_000_000.0 * 10_000.0).round() / 10_000.0;
                }
            }
            if let Some(comp_price) = entry["pricing"]["completion"].as_str().and_then(|s| s.parse::<f64>().ok()) {
                if comp_price >= 0.0 {
                    info.output_cost_per_1m = (comp_price * 1_000_000.0 * 10_000.0).round() / 10_000.0;
                }
            }
            if let Some(read_price) = entry["pricing"]["input_cache_read"].as_str().and_then(|s| s.parse::<f64>().ok()) {
                if read_price >= 0.0 {
                    info.cached_cost_per_1m = (read_price * 1_000_000.0 * 10_000.0).round() / 10_000.0;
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

fn build_http_client(proxy_uri: Option<&str>) -> Result<Client, String> {
    new_http_client(proxy_uri, false)
}

fn new_http_client(proxy_uri: Option<&str>, translation: bool) -> Result<Client, String> {
    let mut builder = Client::builder()
        .timeout(Duration::from_secs(120))
        .pool_idle_timeout(Duration::from_secs(60))
        .pool_max_idle_per_host(4)
        .no_proxy();
    if translation {
        builder = builder
            .redirect(reqwest::redirect::Policy::none())
            .retry(reqwest::retry::never());
    }
    if let Some(uri) = normalize_validated_proxy_uri(proxy_uri)? {
        let proxy = Proxy::all(&uri).map_err(|e| e.without_url().to_string())?;
        builder = builder.proxy(proxy);
    }
    builder.build().map_err(|e| e.without_url().to_string())
}

#[derive(PartialEq, Eq)]
struct HttpPoolKey {
    scope: String,
    incognito: bool,
    origin: String,
    proxy: Option<String>,
    translation: bool,
}

static MODEL_HTTP_CLIENTS: Lazy<Mutex<VecDeque<(HttpPoolKey, Client, Instant)>>> =
    Lazy::new(|| Mutex::new(VecDeque::new()));

pub(crate) fn model_http_client(
    model: &AiModelEntry,
    translation: bool,
) -> Result<Client, String> {
    let proxy = model.proxy_uri.as_deref().map(str::trim);
    let raw_scope = model
        .connection_scope
        .as_deref()
        .map(str::trim)
        .filter(|scope| !scope.is_empty())
        .unwrap_or("default");
    let incognito = raw_scope.starts_with("incog");
    let effective_scope = if incognito {
        format!("{raw_scope}:{}", model.id)
    } else {
        raw_scope.to_string()
    };
    let Ok(url) = reqwest::Url::parse(model.base_url.trim()) else {
        return new_http_client(proxy, translation);
    };
    let key = HttpPoolKey {
        scope: effective_scope,
        incognito,
        origin: url.origin().ascii_serialization(),
        proxy: proxy.map(str::to_owned),
        translation,
    };
    let Ok(mut clients) = MODEL_HTTP_CLIENTS.lock() else {
        return new_http_client(proxy, translation);
    };
    let now = Instant::now();
    clients.retain(|(_, _, last_use)| now.duration_since(*last_use) < Duration::from_secs(120));
    if let Some(index) = clients.iter().position(|(cached, _, _)| cached == &key) {
        let (key, client, _) = clients.remove(index).expect("cached client index");
        clients.push_back((key, client.clone(), now));
        return Ok(client);
    }
    let client = new_http_client(proxy, translation)?;
    if clients.len() >= 16 {
        clients.pop_front();
    }
    clients.push_back((key, client.clone(), now));
    Ok(client)
}

pub(crate) fn compute_cost_usd(
    bench: &ModelBenchmarkInfo,
    input_tokens: u32,
    cached_tokens: u32,
    output_tokens: u32,
) -> f64 {
    let uncached = input_tokens.saturating_sub(cached_tokens) as f64;
    (uncached / 1_000_000.0) * bench.input_cost_per_1m
        + (cached_tokens as f64 / 1_000_000.0) * bench.cached_cost_per_1m
        + (output_tokens as f64 / 1_000_000.0) * bench.output_cost_per_1m
}

fn now_id(prefix: &str) -> String {
    format!("{prefix}-{}", crate::utc_time::now_micros())
}

pub(crate) fn proxy_label(proxy_uri: &Option<String>) -> String {
    let Some(raw) = proxy_uri.as_deref().map(str::trim).filter(|s| !s.is_empty()) else {
        return "direct".to_string();
    };
    if raw.eq_ignore_ascii_case("direct") {
        return "direct".to_string();
    }
    if let Ok(mut parsed) = reqwest::Url::parse(raw) {
        let _ = parsed.set_username("");
        let _ = parsed.set_password(None);
        return parsed.to_string();
    }
    if let Some((_, tail)) = raw.rsplit_once('@') {
        if let Some((scheme, _)) = raw.split_once("://") {
            return format!("{scheme}://{tail}");
        }
        return tail.to_string();
    }
    raw.to_string()
}

pub(crate) fn generate_turn_nonce() -> String {
    static COUNTER: AtomicU64 = AtomicU64::new(1);
    let seq = COUNTER.fetch_add(1, Ordering::Relaxed);
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let pid = std::process::id();
    let stack_hint = &seq as *const u64 as usize;
    let mut hasher = Sha256::new();
    hasher.update(nanos.to_le_bytes());
    hasher.update(seq.to_le_bytes());
    hasher.update(pid.to_le_bytes());
    hasher.update(stack_hint.to_le_bytes());
    let digest = hasher.finalize();
    digest[..16].iter().map(|b| format!("{b:02x}")).collect()
}

fn is_preceded_by_auth_header(chars: &[char], idx: usize) -> bool {
    let mut end = idx;
    while end > 0 && matches!(chars[end - 1], ' ' | '\t') {
        end -= 1;
    }
    let header = "authorization:";
    if end < header.len() {
        return false;
    }
    matches_ascii_ci(chars, end - header.len(), header)
}

fn looks_like_basic_credential(token: &[char]) -> bool {
    if token.len() < 12 {
        return false;
    }
    let has_digit = token.iter().any(|c| c.is_ascii_digit());
    let has_b64_punct = token.iter().any(|c| matches!(c, '+' | '/' | '=' | '_' | '-'));
    let has_upper = token.iter().any(|c| c.is_ascii_uppercase());
    let has_lower = token.iter().any(|c| c.is_ascii_lowercase());
    has_digit || has_b64_punct || (has_upper && has_lower && token[0].is_ascii_lowercase())
}

fn scan_url_userinfo_end(chars: &[char], start: usize) -> Option<usize> {
    if !matches_ascii(chars, start, "://") {
        return None;
    }
    let auth_start = start + 3;
    let mut pos = auth_start;
    let mut last_at = None;
    while pos < chars.len() && !matches!(chars[pos], '/' | '?' | '#' | '"' | '\'' | ')') && !chars[pos].is_whitespace() {
        if chars[pos] == '@' {
            last_at = Some(pos);
        }
        pos += 1;
    }
    last_at.filter(|at| *at > auth_start)
}

pub(crate) fn redact_secrets(input: &str) -> String {
    if input.is_empty() {
        return String::new();
    }
    let mut out = String::with_capacity(input.len());
    let chars: Vec<char> = input.chars().collect();
    let len = chars.len();
    let mut i = 0usize;
    while i < len {
        // 0) URL userinfo credentials (scheme://user:pass@host)
        if chars[i] == ':' {
            if let Some(at_idx) = scan_url_userinfo_end(&chars, i) {
                out.push_str("://[REDACTED]@");
                i = at_idx + 1;
                continue;
            }
        }
        // 1) Bearer / Basic headers
        let at_word_start = i == 0 || !chars[i - 1].is_ascii_alphanumeric();
        if at_word_start && (matches_ascii_ci(&chars, i, "bearer") || matches_ascii_ci(&chars, i, "basic")) {
            let is_bearer = matches_ascii_ci(&chars, i, "bearer");
            let kw_len = if is_bearer { 6 } else { 5 };
            let mut ws_end = i + kw_len;
            while ws_end < len && matches!(chars[ws_end], ' ' | '\t') {
                ws_end += 1;
            }
            if ws_end > i + kw_len && ws_end < len {
                let mut tok_end = ws_end;
                while tok_end < len
                    && !chars[tok_end].is_whitespace()
                    && !matches!(chars[tok_end], ',' | ';' | '"' | '\'' | ')')
                {
                    tok_end += 1;
                }
                let should_redact = is_bearer
                    || is_preceded_by_auth_header(&chars, i)
                    || looks_like_basic_credential(&chars[ws_end..tok_end]);
                if should_redact && tok_end > ws_end {
                    let prefix: String = chars[i..ws_end].iter().collect();
                    out.push_str(&prefix);
                    out.push_str("[REDACTED]");
                    i = tok_end;
                    continue;
                }
            }
        }
        // 2) JWT tokens (eyJ... . eyJ... . sig)
        if chars[i] == 'e' && matches_ascii(&chars, i, "eyJ") {
            let end = scan_token_chars(&chars, i);
            let candidate: String = chars[i..end].iter().collect();
            if candidate.split('.').count() == 3 && candidate.len() >= 24 {
                out.push_str("[REDACTED_JWT]");
                i = end;
                continue;
            }
        }
        // 3) Prefixed API keys (sk-, AIza, ghp_, gho_, AKIA, xoxb/p/a/r/s-)
        if is_api_key_prefix(&chars, i) {
            let mut end = i;
            while end < len && (chars[end].is_ascii_alphanumeric() || matches!(chars[end], '_' | '-')) {
                end += 1;
            }
            if end - i >= 16 {
                out.push_str("[REDACTED_KEY]");
                i = end;
                continue;
            }
        }
        // 4) Sensitive query/fragment parameters
        if matches!(chars[i], '?' | '&' | '#') {
            if let Some(eq_rel) = find_sensitive_query_param(&chars, i + 1) {
                let prefix: String = chars[i..=i + 1 + eq_rel].iter().collect();
                out.push_str(&prefix);
                out.push_str("[REDACTED]");
                i = i + 1 + eq_rel + 1;
                while i < len && !matches!(chars[i], '&' | '#' | '"' | '\'' | ')') && !chars[i].is_whitespace() {
                    i += 1;
                }
                continue;
            }
        }
        out.push(chars[i]);
        i += 1;
    }
    out
}

fn matches_ascii(chars: &[char], idx: usize, pat: &str) -> bool {
    let p: Vec<char> = pat.chars().collect();
    idx + p.len() <= chars.len() && chars[idx..idx + p.len()] == p[..]
}

fn matches_ascii_ci(chars: &[char], idx: usize, pat: &str) -> bool {
    let p: Vec<char> = pat.chars().collect();
    idx + p.len() <= chars.len()
        && chars[idx..idx + p.len()]
            .iter()
            .zip(p.iter())
            .all(|(a, b)| a.eq_ignore_ascii_case(b))
}

fn scan_token_chars(chars: &[char], start: usize) -> usize {
    let mut end = start;
    while end < chars.len()
        && (chars[end].is_ascii_alphanumeric() || matches!(chars[end], '_' | '-' | '.'))
    {
        end += 1;
    }
    end
}

fn is_api_key_prefix(chars: &[char], idx: usize) -> bool {
    let is_start = idx == 0 || !chars[idx - 1].is_ascii_alphanumeric();
    if !is_start {
        return false;
    }
    matches_ascii(chars, idx, "sk-")
        || matches_ascii(chars, idx, "AIza")
        || matches_ascii(chars, idx, "ghp_")
        || matches_ascii(chars, idx, "gho_")
        || matches_ascii(chars, idx, "AKIA")
        || matches_ascii(chars, idx, "xoxb-")
        || matches_ascii(chars, idx, "xoxp-")
        || matches_ascii(chars, idx, "xoxa-")
        || matches_ascii(chars, idx, "xoxr-")
        || matches_ascii(chars, idx, "xoxs-")
}

fn find_sensitive_query_param(chars: &[char], start: usize) -> Option<usize> {
    let mut eq = start;
    while eq < chars.len() && eq - start <= 24 && chars[eq] != '=' {
        if !chars[eq].is_ascii_alphanumeric() && chars[eq] != '_' && chars[eq] != '-' {
            return None;
        }
        eq += 1;
    }
    if eq >= chars.len() || chars[eq] != '=' {
        return None;
    }
    let name: String = chars[start..eq].iter().collect::<String>().to_ascii_lowercase();
    if matches!(
        name.as_str(),
        "token" | "key" | "secret" | "auth" | "password" | "passwd" | "session" | "sig" | "access_token" | "api_key"
    ) {
        Some(eq - start)
    } else {
        None
    }
}

pub(crate) fn public_ip(ip: std::net::IpAddr) -> bool {
    match ip {
        std::net::IpAddr::V4(ip) => {
            let [a, b, c, _] = ip.octets();
            !(a == 0
                || a == 10
                || a == 127
                || a >= 224
                || a == 100 && (64..128).contains(&b)
                || a == 169 && b == 254
                || a == 172 && (16..32).contains(&b)
                || a == 192 && (b == 168 || b == 0 || b == 88 && c == 99)
                || a == 198 && (b == 18 || b == 19 || b == 51 && c == 100)
                || a == 203 && b == 0 && c == 113)
        }
        std::net::IpAddr::V6(ip) => {
            if let Some(mapped_v4) = ip.to_ipv4_mapped() {
                return public_ip(std::net::IpAddr::V4(mapped_v4));
            }
            if ip.is_loopback() || ip.is_unspecified() || ip.is_multicast() {
                return false;
            }
            let s = ip.segments();
            (0x2000..0x4000).contains(&s[0])
                && s[0] != 0x2002
                && !(s[0] == 0x2001 && (s[1] <= 0x01ff || s[1] == 0xdb8))
                && s[0] != 0x3fff
        }
    }
}

fn has_domain_or_subdomain(lower: &str, suffix: &str) -> bool {
    lower == suffix || lower.ends_with(&format!(".{suffix}"))
}

fn is_disallowed_internal_host(host: &str) -> bool {
    let lower = host.trim_end_matches('.').to_ascii_lowercase();
    lower.is_empty()
        || !lower.contains('.')
        || lower == "localhost"
        || lower.ends_with(".localhost")
        || lower.ends_with(".local")
        || lower.ends_with(".internal")
        || lower.ends_with(".home.arpa")
        || lower.ends_with(".corp")
        || lower.ends_with(".intranet")
        || lower.ends_with(".lan")
        || lower.ends_with(".onion")
        || lower.ends_with(".i2p")
        || has_domain_or_subdomain(&lower, "nip.io")
        || has_domain_or_subdomain(&lower, "sslip.io")
        || has_domain_or_subdomain(&lower, "xip.io")
        || has_domain_or_subdomain(&lower, "localtest.me")
        || has_domain_or_subdomain(&lower, "lvh.me")
        || has_domain_or_subdomain(&lower, "vcap.me")
        || has_domain_or_subdomain(&lower, "localho.st")
        || lower.parse::<std::net::IpAddr>().is_ok()
        || lower.starts_with("0x")
        || lower.chars().all(|ch| ch.is_ascii_digit() || ch == '.')
}

pub(crate) fn normalize_validated_proxy_uri(proxy_uri: Option<&str>) -> Result<Option<String>, String> {
    let Some(trimmed) = proxy_uri
        .map(str::trim)
        .filter(|u| !u.is_empty() && !u.eq_ignore_ascii_case("direct"))
    else {
        return Ok(None);
    };
    if trimmed.eq_ignore_ascii_case("blocked://kill-switch") {
        return Err(crate::i18n::tr(
            "Network request blocked by proxy Kill Switch",
            "Сетевой запрос заблокирован Kill Switch прокси",
        )
        .into());
    }
    if crate::proxy_and_adblock::parse_proxy_uri(trimmed).is_none() {
        return Err(crate::i18n::tr(
            "Invalid proxy configuration",
            "Неверная конфигурация прокси",
        )
        .into());
    }
    if trimmed
        .as_bytes()
        .get(..9)
        .is_some_and(|p| p.eq_ignore_ascii_case(b"socks5://"))
    {
        return Ok(Some(format!("socks5h://{}", &trimmed[9..])));
    }
    if trimmed
        .as_bytes()
        .get(..9)
        .is_some_and(|p| p.eq_ignore_ascii_case(b"socks4://"))
    {
        return Ok(Some(format!("socks4a://{}", &trimmed[9..])));
    }
    Ok(Some(trimmed.to_string()))
}

pub(crate) fn validate_public_https_url(raw: &str) -> Result<(reqwest::Url, String), String> {
    let url = reqwest::Url::parse(raw)
        .map_err(|_| crate::i18n::tr("Invalid page URL", "Неверный адрес страницы"))?;
    let domain = url
        .domain()
        .filter(|host| !host.ends_with('.'))
        .map(str::to_owned)
        .ok_or_else(|| crate::i18n::tr("A public domain is required", "Нужен публичный домен"))?;
    if is_disallowed_internal_host(&domain) {
        return Err(crate::i18n::tr("Site address is not public", "Адрес сайта не является публичным").into());
    }
    if url.scheme() != "https"
        || !url.username().is_empty()
        || url.password().is_some()
        || url.port().is_some()
    {
        return Err(crate::i18n::tr("Only public HTTPS pages are allowed", "Доступны публичные страницы HTTPS").into());
    }
    Ok((url, domain))
}

pub(crate) fn is_public_source_url(raw: &str) -> bool {
    let Ok(url) = reqwest::Url::parse(raw) else {
        return false;
    };
    if !matches!(url.scheme(), "https" | "http") || !url.username().is_empty() || url.password().is_some() {
        return false;
    }
    url.domain().is_some_and(|host| !is_disallowed_internal_host(host))
}

pub(crate) fn effective_provider_label(model: &AiModelEntry, bench: &ModelBenchmarkInfo) -> String {
    let base = model
        .provider_name
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(String::from)
        .unwrap_or_else(|| {
            let url = model.base_url.to_ascii_lowercase();
            if url.contains("openrouter.ai") {
                "OpenRouter".to_string()
            } else if url.contains("api.openai.com") {
                "OpenAI".to_string()
            } else if url.contains("generativelanguage.googleapis.com") {
                "Google Gemini".to_string()
            } else if url.contains("api.deepseek.com") {
                "DeepSeek".to_string()
            } else if url.contains("api.anthropic.com") {
                "Anthropic".to_string()
            } else {
                bench.provider.clone()
            }
        });
    match model
        .preferred_sub_provider
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        Some(sub) => format!("{base} -> {sub}"),
        None => base,
    }
}

pub fn extract_json_object(raw: &str) -> Option<Value> {
    let trimmed = raw.trim();
    if let Ok(v) = serde_json::from_str::<Value>(trimmed) {
        if v.is_object() {
            return Some(v);
        }
    }
    if let (Some(start), Some(end)) = (trimmed.find('{'), trimmed.rfind('}')) {
        if end > start {
            if let Ok(v) = serde_json::from_str::<Value>(&trimmed[start..=end]) {
                if v.is_object() {
                    return Some(v);
                }
            }
        }
    }
    None
}

pub fn extract_image_ref_from_chat_json(val: &Value) -> Option<String> {
    let msg = &val["choices"][0]["message"];
    if let Some(images) = msg["images"].as_array() {
        for img in images {
            for candidate in [
                img["image_url"]["url"].as_str(),
                img["imageUrl"]["url"].as_str(),
                img["url"].as_str(),
                img["b64_json"].as_str(),
            ] {
                if let Some(s) = candidate.filter(|s| !s.trim().is_empty()) {
                    return Some(s.to_string());
                }
            }
        }
    }
    if let Some(arr) = msg["content"].as_array() {
        for part in arr {
            for candidate in [
                part["image_url"]["url"].as_str(),
                part["imageUrl"]["url"].as_str(),
                part["url"].as_str(),
                part["b64_json"].as_str(),
            ] {
                if let Some(s) = candidate.filter(|s| !s.trim().is_empty()) {
                    return Some(s.to_string());
                }
            }
            if let Some(b64) = part["inline_data"]["data"].as_str().filter(|s| !s.is_empty()) {
                let mime = part["inline_data"]["mime_type"].as_str().unwrap_or("image/png");
                return Some(format!("data:{mime};base64,{b64}"));
            }
        }
    }
    if let Some(s) = msg["content"].as_str() {
        if let Some(idx) = s.find("data:image/") {
            let tail = &s[idx..];
            let end = tail
                .find(|c: char| c.is_whitespace() || c == ')' || c == '"' || c == '\'')
                .unwrap_or(tail.len());
            return Some(tail[..end].to_string());
        }
    }
    if let Some(b64) = val["data"][0]["b64_json"].as_str().filter(|s| !s.is_empty()) {
        return Some(b64.to_string());
    }
    if let Some(u) = val["data"][0]["url"].as_str().filter(|s| !s.is_empty()) {
        return Some(u.to_string());
    }
    None
}

pub fn model_supports_reasoning(model: &AiModelEntry) -> bool {
    if model.role == "asr" || model.role == "tts" || model.model_name.trim().is_empty() {
        return false;
    }
    let full = model.model_name.trim().to_ascii_lowercase();
    let slug = full.rsplit('/').next().unwrap_or(&full);
    if ["whisper", "tts", "dall-e", "flux", "imagen", "embedding", "moderation"]
        .iter()
        .any(|kw| slug.contains(kw))
    {
        return false;
    }
    slug == "o1"
        || slug.starts_with("o1-")
        || slug == "o3"
        || slug.starts_with("o3-")
        || slug == "o4"
        || slug.starts_with("o4-")
        || slug == "gpt-5"
        || slug.starts_with("gpt-5-")
        || slug.starts_with("gpt-5.")
        || slug.contains("codex")
        || slug.starts_with("gemini-2.5")
        || slug.starts_with("gemini-3")
        || slug.starts_with("gemini-4")
        || slug.contains("thinking")
        || slug.contains("claude-3-7")
        || slug.contains("claude-3.7")
        || slug.contains("claude-4")
        || slug.contains("claude-sonnet-4")
        || slug.contains("claude-opus-4")
        || slug.contains("claude-haiku-4")
        || slug.contains("deepseek-r1")
        || slug.contains("deepseek-r2")
        || slug.contains("deepseek-reasoner")
        || slug.contains("deepseek-v3.1")
        || slug.contains("deepseek-v3.2")
        || slug.contains("qwq")
        || slug.starts_with("qwen3")
        || slug.contains("grok-3-mini")
        || slug.contains("grok-4")
        || slug.contains("kimi-k2-thinking")
        || slug.starts_with("glm-4.5")
        || slug.starts_with("glm-4.6")
        || slug.starts_with("glm-4.7")
        || slug.starts_with("glm-5")
        || slug.starts_with("minimax-m1")
        || slug.starts_with("minimax-m2")
        || slug.contains("reasoner")
        || slug.contains("reasoning")
        || slug.contains("think")
}

fn is_openai_fixed_temperature_reasoning(model_name: &str) -> bool {
    let full = model_name.trim().to_ascii_lowercase();
    let slug = full.rsplit('/').next().unwrap_or(&full);
    slug == "o1"
        || slug.starts_with("o1-")
        || slug == "o3"
        || slug.starts_with("o3-")
        || slug == "o4"
        || slug.starts_with("o4-")
        || slug == "gpt-5"
        || slug.starts_with("gpt-5-")
        || slug.starts_with("gpt-5.")
}

pub fn apply_reasoning_effort(body: &mut Value, model: &AiModelEntry) -> bool {
    if !model_supports_reasoning(model) {
        return false;
    }
    let effort = model
        .reasoning_effort
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("low")
        .to_ascii_lowercase();
    if effort == "auto" {
        return false;
    }
    let normalized = match effort.as_str() {
        "low" | "medium" | "high" | "none" | "minimal" => effort.as_str(),
        _ => "low",
    };
    if is_openrouter(model) {
        if normalized == "none" {
            body["reasoning"] = json!({ "enabled": false });
        } else {
            body["reasoning"] = json!({ "effort": normalized });
        }
    } else {
        body["reasoning_effort"] = json!(normalized);
        if is_openai_fixed_temperature_reasoning(&model.model_name) {
            if let Some(obj) = body.as_object_mut() {
                obj.remove("temperature");
            }
        }
    }
    true
}

fn strip_reasoning_params(body: &mut Value) {
    if let Some(obj) = body.as_object_mut() {
        obj.remove("reasoning");
        obj.remove("reasoning_effort");
    }
}

fn extract_reasoning_text(msg: &Value) -> String {
    for key in ["reasoning_content", "reasoning"] {
        if let Some(s) = msg[key].as_str().map(str::trim).filter(|s| !s.is_empty()) {
            return s.to_string();
        }
    }
    if let Some(arr) = msg["reasoning_details"].as_array() {
        let joined: Vec<&str> = arr
            .iter()
            .filter_map(|item| {
                item["text"]
                    .as_str()
                    .or_else(|| item["summary"].as_str())
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
            })
            .collect();
        if !joined.is_empty() {
            return joined.join("\n");
        }
    }
    String::new()
}

pub struct DecisionOutcome {
    pub proceed: bool,
    pub reason: String,
    pub suggested_mode: Option<String>,
    pub needs_web_search: Option<bool>,
    pub log: Option<AiRequestTelemetry>,
}

fn is_native_decision_model(model: &AiModelEntry) -> bool {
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

async fn run_decision_gate(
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
    if dm.base_url.trim().is_empty() || dm.api_key.trim().is_empty() {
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
    let dm_proxy = dm.proxy_uri.clone();
    let bench = lookup_model_benchmarks(&dm_name, "decision");
    let provider_label = effective_provider_label(dm, &bench);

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

    match model_http_client(dm, false) {
        Ok(client) => {
            let mut native = is_native_decision_model(dm);
            let mut endpoint = if native { decision_endpoint(&dm.base_url) } else { api_endpoint(&dm.base_url, "chat/completions") };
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

            let mut req_start = Instant::now();
            let send_res = match client
                .post(&endpoint)
                .bearer_auth(&dm.api_key)
                .header("HTTP-Referer", "https://mbrowser.app")
                .header("X-Title", "MBrowser")
                .json(&body)
                .send()
                .await
            {
                Ok(resp) if applied_reasoning && matches!(resp.status().as_u16(), 400 | 422) => {
                    strip_reasoning_params(&mut body);
                    req_start = Instant::now();
                    client
                        .post(&endpoint)
                        .bearer_auth(&dm.api_key)
                        .header("HTTP-Referer", "https://mbrowser.app")
                        .header("X-Title", "MBrowser")
                        .json(&body)
                        .send()
                        .await
                }
                other => other,
            };
            let send_res = match send_res {
                Ok(resp) if !resp.status().is_success() => {
                    let code = resp.status();
                    let txt = resp.text().await.unwrap_or_default();
                    let txt_lower = txt.to_ascii_lowercase();
                    if !native && code.as_u16() == 400 && (txt_lower.contains("/api/alpha/decisions") || txt_lower.contains("decisions model")) {
                        native = true;
                        endpoint = decision_endpoint(&dm.base_url);
                        body = native_body();
                        req_start = Instant::now();
                        match client
                            .post(&endpoint)
                            .bearer_auth(&dm.api_key)
                            .header("HTTP-Referer", "https://mbrowser.app")
                            .header("X-Title", "MBrowser")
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
                        match resp.json::<Value>().await {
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
                                input_tokens = usage["input_tokens"].as_u64().or_else(|| usage["prompt_tokens"].as_u64()).unwrap_or(0) as u32;
                                cached_tokens = usage["prompt_tokens_details"]["cached_tokens"].as_u64().unwrap_or(0) as u32;
                                output_tokens = usage["output_tokens"].as_u64().or_else(|| usage["completion_tokens"].as_u64()).unwrap_or(0) as u32;
                            }
                            Err(e) => {
                                err_msg = Some(format!("JSON decode error: {e}"));
                            }
                        }
                    } else {
                        let code = resp.status();
                        let txt = resp.text().await.unwrap_or_default();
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
        proxy_used: proxy_label(&dm_proxy),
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
        total_tokens: input_tokens + output_tokens,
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

async fn call_chat_completion(
    model: &AiModelEntry,
    feature: &str,
    system_prompt: &str,
    user_content: Value,
    prompt_text_preview: Vec<String>,
    prompt_images: Vec<PromptImageRef>,
    provided_tools: Vec<AiToolSpec>,
) -> Result<(String, AiRequestTelemetry), String> {
    let started = Instant::now();
    if model.base_url.trim().is_empty() || model.api_key.trim().is_empty() {
        return Err("API key or Base URL not configured for model".into());
    }

    let client = model_http_client(model, false)?;
    let endpoint = api_endpoint(&model.base_url, "chat/completions");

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

    let mut req_start = Instant::now();
    let preparation_ms = started.elapsed().as_millis() as u64;
    let mut resp = client
        .post(&endpoint)
        .bearer_auth(&model.api_key)
        .header("HTTP-Referer", "https://mbrowser.app")
        .header("X-Title", "MBrowser")
        .json(&body)
        .send()
        .await
        .map_err(|e| e.without_url().to_string())?;
    if applied_reasoning && matches!(resp.status().as_u16(), 400 | 422) {
        strip_reasoning_params(&mut body);
        req_start = Instant::now();
        resp = client
            .post(&endpoint)
            .bearer_auth(&model.api_key)
            .header("HTTP-Referer", "https://mbrowser.app")
            .header("X-Title", "MBrowser")
            .json(&body)
            .send()
            .await
            .map_err(|e| e.without_url().to_string())?;
    }
    let headers_ms = req_start.elapsed().as_millis() as u64;
    let body_started = Instant::now();

    if !resp.status().is_success() {
        let code = resp.status();
        let err_body = resp.text().await.unwrap_or_default();
        return Err(format!("HTTP {code}: {}", err_body.chars().take(180).collect::<String>()));
    }

    let payload: Value = resp.json().await.map_err(|e| e.without_url().to_string())?;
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

    let input_tokens = payload["usage"]["prompt_tokens"].as_u64().unwrap_or(0) as u32;
    let cached_tokens = payload["usage"]["prompt_tokens_details"]["cached_tokens"]
        .as_u64()
        .unwrap_or(0) as u32;
    let output_tokens = payload["usage"]["completion_tokens"]
        .as_u64()
        .unwrap_or((text.len() / 4).max(1) as u64) as u32;
    let total_tokens = input_tokens + output_tokens;

    let bench = lookup_model_benchmarks(&model.model_name, &model.role);
    let cost_usd = compute_cost_usd(&bench, input_tokens, cached_tokens, output_tokens);
    let decode_ms = body_started.elapsed().as_millis().max(1) as u64;
    let tokens_per_sec = (output_tokens as f64) / (decode_ms as f64 / 1000.0);
    let provider_label = effective_provider_label(model, &bench);

    let telemetry = AiRequestTelemetry {
        id: now_id("ai"),
        timestamp_ms: crate::utc_time::now_millis(),
        feature: feature.into(),
        provider: provider_label,
        model_name: model.model_name.clone(),
        role: model.role.clone(),
        status: "success".into(),
        proxy_used: proxy_label(&model.proxy_uri),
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
                            return (parsed, log);
                        }
                        Err(e) => {
                            last_err = e;
                            tokio::time::sleep(Duration::from_millis(200 * (1u64 << attempt.min(3)))).await;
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
                        return (parsed, log);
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
                (Vec::new(), err_log)
            }));
        }

        let mut all_blocks = Vec::new();
        for h in handles {
            if let Ok((chunk_res, log)) = h.await {
                all_blocks.extend(chunk_res);
                logs.push(log);
            }
        }

        TextTranslationBatchResponse {
            blocks: all_blocks,
            logs,
            skipped_by_decision: false,
        }
    })
}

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
    _decision_model: Option<AiModelEntry>,
    _use_decision_gate: bool,
    max_image_dim: u32,
    webp_quality: u8,
    max_parallel: u32,
    max_retries: u32,
    compression_enabled: bool,
    compression_format: String,
) -> ImageOverlayBatchResponse {
    TOKIO_RT.block_on(async move {
        let mut logs = Vec::new();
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
                let (tile_inputs, comp_ms) = tokio::task::spawn_blocking(move || {
                    let comp_start = Instant::now();
                    let raw_bytes = B64.decode(&item.data_base64).unwrap_or_default();
                    let tiles = if let Some(decoded) = crate::cache_and_archive::decode_image_bounded(&raw_bytes) {
                        let ratio = decoded.height() as f32 / decoded.width().max(1) as f32;
                        if ratio > 2.2 && decoded.height() > 1600 {
                            slice_tall_image_for_translation(&decoded, max_image_dim, webp_quality, &fmt_clone)
                        } else {
                            Vec::new()
                        }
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
                    (inputs, comp_start.elapsed().as_millis() as u64)
                })
                .await
                .unwrap_or_else(|_| (Vec::new(), 0));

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

                        for attempt in 0..=max_retries {
                            let active_model = if attempt > 0 && attempt == max_retries {
                                fb_t.as_ref().as_ref().unwrap_or(&m_t)
                            } else {
                                &m_t
                            };
                            match call_chat_completion(
                                active_model,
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
                                    let wait_ms = if is_429 { 2500 } else { 600 * (1u64 << attempt.min(3)) };
                                    tokio::time::sleep(Duration::from_millis(wait_ms)).await;
                                }
                            }
                        }

                        let ok = success_log.is_some();
                        let log = success_log.unwrap_or_else(|| AiRequestTelemetry {
                            id: now_id("err"),
                            timestamp_ms: crate::utc_time::now_millis(),
                            feature: "translate_image".into(),
                            provider: effective_provider_label(&m_t, &lookup_model_benchmarks(&m_t.model_name, &m_t.role)),
                            model_name: m_t.model_name.clone(),
                            role: m_t.role.clone(),
                            status: "error".into(),
                            proxy_used: proxy_label(&m_t.proxy_uri),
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

/// Mode C & Point-Translate Image:
/// Compresses source and translated images and calls the selected image editing backend.
fn is_openrouter(active: &AiModelEntry) -> bool {
    reqwest::Url::parse(active.base_url.trim())
        .ok()
        .and_then(|url| url.host_str().map(str::to_owned))
        .is_some_and(|host| host == "openrouter.ai")
}

pub(crate) fn api_endpoint(base_url: &str, path: &str) -> String {
    let base = base_url.trim().trim_end_matches('/');
    let base = ["/chat/completions", "/images/edits", "/images/generations", "/images"]
        .iter()
        .find_map(|suffix| base.strip_suffix(suffix))
        .unwrap_or(base);
    let base = match base {
        "https://openrouter.ai" => "https://openrouter.ai/api/v1",
        "https://api.openai.com" => "https://api.openai.com/v1",
        _ => base,
    };
    format!("{base}/{path}")
}

fn should_use_chat_image_api(active: &AiModelEntry) -> bool {
    active.base_url.to_ascii_lowercase().contains("generativelanguage.googleapis.com")
        || active.model_name.contains('/')
}

async fn request_openrouter_image(
    client: &Client,
    model: &AiModelEntry,
    prompt: &str,
    sources: &[&str],
) -> Result<(Vec<u8>, u32, u32), (u16, String)> {
    let mut payload = json!({
        "model": model.model_name,
        "prompt": prompt,
        "response_format": "url"
    });
    if !sources.is_empty() {
        payload["input_references"] = json!(sources.iter().map(|url|
            json!({"type":"image_url", "image_url":{"url":url}})
        ).collect::<Vec<_>>());
    }
    if let Some(provider) = model.preferred_sub_provider.as_deref().filter(|value| !value.trim().is_empty()) {
        payload["provider"] = json!({ "order": [provider], "allow_fallbacks": true });
    }
    let response = client
        .post(api_endpoint(&model.base_url, "images"))
        .bearer_auth(&model.api_key)
        .header("HTTP-Referer", "https://mbrowser.app")
        .header("X-Title", "MBrowser")
        .json(&payload)
        .send()
        .await
        .map_err(|error| (0, error.without_url().to_string()))?;
    let status = response.status();
    let data = response.text().await.map_err(|error| (status.as_u16(), error.without_url().to_string()))?;
    if !status.is_success() {
        return Err((status.as_u16(), format!("HTTP {status}: {}", data.chars().take(400).collect::<String>())));
    }
    let value: Value = serde_json::from_str(&data).map_err(|error| (status.as_u16(), error.to_string()))?;
    let reference = extract_image_ref_from_chat_json(&value)
        .ok_or_else(|| (status.as_u16(), crate::i18n::tr("OpenRouter did not return an image", "OpenRouter не вернул изображение").to_string()))?;
    let bytes = resolve_extracted_image_bytes(client, &reference, model.proxy_uri.as_deref())
        .await
        .map_err(|error| (status.as_u16(), error))?;
    let input = value["usage"]["input_tokens"].as_u64().unwrap_or(0) as u32;
    let output = value["usage"]["output_tokens"].as_u64().unwrap_or(0) as u32;
    Ok((bytes, input, output))
}

async fn resolve_extracted_image_bytes(
    _client: &Client,
    ref_str: &str,
    proxy_uri: Option<&str>,
) -> Result<Vec<u8>, String> {
    const MAX_EXTRACTED_IMAGE_BYTES: usize = 16 * 1024 * 1024;
    let trimmed = ref_str.trim();
    if trimmed.starts_with("data:") {
        if let Some((_, b64_part)) = trimmed.split_once("base64,") {
            return B64
                .decode(b64_part.trim())
                .map_err(|e| format!("Invalid base64 image data: {e}"));
        }
    }
    if trimmed.starts_with("http://") || trimmed.starts_with("https://") {
        let (parsed_url, domain) = validate_public_https_url(trimmed)?;
        let effective_proxy = normalize_validated_proxy_uri(proxy_uri)?;
        let bounded_client = if let Some(proxy) = effective_proxy {
            Client::builder()
                .no_proxy()
                .proxy(Proxy::all(&proxy).map_err(|e| e.without_url().to_string())?)
                .redirect(reqwest::redirect::Policy::none())
                .timeout(Duration::from_secs(20))
                .build()
                .map_err(|e| e.without_url().to_string())?
        } else {
            let addrs: Vec<_> = tokio::net::lookup_host((domain.as_str(), 443))
                .await
                .map_err(|_| crate::i18n::tr("Failed to resolve image address", "Не удалось разрешить адрес изображения").to_string())?
                .collect();
            if addrs.is_empty() || addrs.iter().any(|addr| !public_ip(addr.ip())) {
                return Err(crate::i18n::tr("Image address is not public", "Адрес изображения не является публичным").to_string());
            }
            Client::builder()
                .no_proxy()
                .resolve_to_addrs(&domain, &addrs)
                .redirect(reqwest::redirect::Policy::none())
                .timeout(Duration::from_secs(20))
                .build()
                .map_err(|e| e.without_url().to_string())?
        };
        let mut resp = bounded_client
            .get(parsed_url)
            .send()
            .await
            .map_err(|e| format!("Failed downloading generated image URL: {}", e.without_url()))?;
        if !resp.status().is_success() {
            return Err(format!("Generated image URL HTTP {}", resp.status()));
        }
        if resp.content_length().is_some_and(|len| len > MAX_EXTRACTED_IMAGE_BYTES as u64) {
            return Err("Generated image exceeds 16 MiB limit".to_string());
        }
        let mut out = Vec::new();
        while let Some(chunk) = resp
            .chunk()
            .await
            .map_err(|e| format!("Failed reading generated image bytes: {}", e.without_url()))?
        {
            if out.len().saturating_add(chunk.len()) > MAX_EXTRACTED_IMAGE_BYTES {
                return Err("Generated image exceeds 16 MiB limit".to_string());
            }
            out.extend_from_slice(&chunk);
        }
        return Ok(out);
    }
    B64.decode(trimmed)
        .map_err(|_| "Response did not contain decodable image bytes".to_string())
}

async fn request_image_via_chat(
    client: &Client,
    active: &AiModelEntry,
    prompt: &str,
    sources: &[&str],
) -> Result<(Vec<u8>, u32, u32), (u16, String)> {
    let endpoint = api_endpoint(&active.base_url, "chat/completions");
    let content = multimodal_content(prompt, sources);
    let mut body = json!({
        "model": active.model_name,
        "modalities": ["image", "text"],
        "messages": [{"role": "user", "content": content}]
    });
    if let Some(sub) = active
        .preferred_sub_provider
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        body["provider"] = json!({ "order": [sub], "allow_fallbacks": true });
    }
    let applied_reasoning = apply_reasoning_effort(&mut body, active);

    let mut resp = client
        .post(&endpoint)
        .bearer_auth(&active.api_key)
        .header("HTTP-Referer", "https://mbrowser.app")
        .header("X-Title", "MBrowser")
        .json(&body)
        .send()
        .await
        .map_err(|e| (0u16, e.without_url().to_string()))?;
    if applied_reasoning && matches!(resp.status().as_u16(), 400 | 422) {
        strip_reasoning_params(&mut body);
        resp = client
            .post(&endpoint)
            .bearer_auth(&active.api_key)
            .header("HTTP-Referer", "https://mbrowser.app")
            .header("X-Title", "MBrowser")
            .json(&body)
            .send()
            .await
            .map_err(|e| (0u16, e.without_url().to_string()))?;
    }

    let status_u16 = resp.status().as_u16();
    if !resp.status().is_success() {
        let err_body = resp.text().await.unwrap_or_default();
        return Err((
            status_u16,
            format!("HTTP {}: {}", status_u16, err_body.chars().take(200).collect::<String>()),
        ));
    }

    let val: Value = resp.json().await.map_err(|e| (0u16, e.without_url().to_string()))?;
    let in_tok = val["usage"]["prompt_tokens"].as_u64().unwrap_or(0) as u32;
    let out_tok = val["usage"]["completion_tokens"].as_u64().unwrap_or(0) as u32;
    let img_ref = extract_image_ref_from_chat_json(&val).ok_or_else(|| {
        (
            200u16,
            crate::i18n::tr(
                "Model did not return a generated image",
                "Модель не вернула сгенерированное изображение в ответе",
            ).to_string(),
        )
    })?;
    let bytes = resolve_extracted_image_bytes(client, &img_ref, active.proxy_uri.as_deref())
        .await
        .map_err(|e| (200u16, e))?;
    Ok((bytes, in_tok, out_tok))
}

async fn request_image_via_edits(
    client: &Client,
    active: &AiModelEntry,
    prompt: &str,
    pre_comp_bytes: &[u8],
    pre_mime: &str,
) -> Result<(Vec<u8>, u32, u32), (u16, String)> {
    let endpoint = api_endpoint(&active.base_url, "images/edits");
    let filename = match pre_mime {
        "image/jpeg" => "input.jpg",
        "image/png" => "input.png",
        "image/webp" => "input.webp",
        _ => "input",
    };
    let part = multipart::Part::bytes(pre_comp_bytes.to_vec())
        .file_name(filename)
        .mime_str(pre_mime)
        .unwrap_or_else(|_| multipart::Part::bytes(pre_comp_bytes.to_vec()));
    let form = multipart::Form::new()
        .text("model", active.model_name.clone())
        .text("prompt", prompt.to_string())
        .text("response_format", "b64_json")
        .part("image", part);
    let resp = client
        .post(&endpoint)
        .bearer_auth(&active.api_key)
        .header("HTTP-Referer", "https://mbrowser.app")
        .header("X-Title", "MBrowser")
        .multipart(form)
        .send()
        .await
        .map_err(|e| (0u16, e.without_url().to_string()))?;

    let status_u16 = resp.status().as_u16();
    if !resp.status().is_success() {
        let err_body = resp.text().await.unwrap_or_default();
        return Err((
            status_u16,
            format!("HTTP {}: {}", status_u16, err_body.chars().take(200).collect::<String>()),
        ));
    }

    let val: Value = resp.json().await.map_err(|e| (0u16, e.without_url().to_string()))?;
    let img_ref = extract_image_ref_from_chat_json(&val)
        .ok_or_else(|| (200u16, crate::i18n::tr("API did not return data[0].b64_json or url", "API не вернул data[0].b64_json или url").to_string()))?;
    let bytes = resolve_extracted_image_bytes(client, &img_ref, active.proxy_uri.as_deref())
        .await
        .map_err(|e| (200u16, e))?;
    Ok((bytes, 0, 0))
}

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

                let raw_bytes = B64.decode(&item.data_base64).unwrap_or_default();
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
                                slice_tall_image_for_translation(&decoded, max_image_dim, webp_quality, &fmt_pre)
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

                        for attempt in 0..=max_retries {
                            let active = if attempt > 0 && attempt == max_retries {
                                fb_t.as_ref().as_ref().unwrap_or(&m_t)
                            } else {
                                &m_t
                            };
                            if active.base_url.trim().is_empty() || active.api_key.trim().is_empty() {
                                err_msg = "Image generation model API key / base URL not configured".into();
                                break;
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
                                            if attempt < max_retries {
                                                let wait_ms = if status == 429 { 2500 } else { 600 * (1u64 << attempt.min(3)) };
                                                tokio::time::sleep(Duration::from_millis(wait_ms)).await;
                                            }
                                        }
                                    }
                                }
                                Err(e) => {
                                    err_msg = e;
                                }
                            }
                        }
                        (y_start, tile_h, gen_bytes, in_t, out_t, err_msg)
                    }));
                }

                let mut generated_tiles: Vec<(u32, u32, Vec<u8>)> = Vec::new();
                let mut err_msg = String::new();
                let mut used_in_tok = 0u32;
                let mut used_out_tok = 0u32;
                for j in tile_jobs {
                    if let Ok((ys, th, bytes_opt, it, ot, em)) = j.await {
                        used_in_tok += it;
                        used_out_tok += ot;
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
                    provider: provider_label,
                    model_name: m_c.model_name.clone(),
                    role: "image_generate".into(),
                    status: status.clone(),
                    proxy_used: proxy_label(&m_c.proxy_uri),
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
                    total_tokens: used_in_tok + used_out_tok,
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
    TOKIO_RT.block_on(async move {
        let started = Instant::now();
        let mut last_err = String::new();
        let mut transcript = String::new();
        let mut status = "error".to_string();
        let mut used_model = asr_model.clone();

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
                if active.base_url.trim().is_empty() || active.api_key.trim().is_empty() {
                    last_err = "ASR model API key or Base URL not configured".into();
                    continue;
                }
                used_model = (*active).clone();
                match model_http_client(active, false) {
                    Ok(client) => {
                        let endpoint = api_endpoint(&active.base_url, "audio/transcriptions");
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
                        match client.post(&endpoint).bearer_auth(&active.api_key).multipart(form).send().await {
                            Ok(resp) if resp.status().is_success() => {
                                match resp.json::<Value>().await {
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
        let input_tokens = ((audio_bytes.len() / 256) as u32).max(64);
        let output_tokens = if transcript.is_empty() { 0 } else { ((transcript.len() / 4) as u32).max(1) };
        let log = AiRequestTelemetry {
            id: now_id("asr"),
            timestamp_ms: crate::utc_time::now_millis(),
            feature: "asr".into(),
            provider: effective_provider_label(&used_model, &bench),
            model_name: used_model.model_name.clone(),
            role: "asr".into(),
            status,
            proxy_used: proxy_label(&used_model.proxy_uri),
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
            total_tokens: input_tokens + output_tokens,
            cost_usd: 0.002,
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

        if tts_model.base_url.trim().is_empty() || tts_model.api_key.trim().is_empty() {
            err_msg = Some("TTS model API key or Base URL not configured".into());
        } else if let Ok(client) = model_http_client(&tts_model, false) {
            let endpoint = format!("{}/audio/speech", tts_model.base_url.trim_end_matches('/'));
            let body = json!({
                "model": tts_model.model_name,
                "input": text,
                "voice": "alloy",
                "response_format": "mp3"
            });
            match client.post(&endpoint).bearer_auth(&tts_model.api_key).json(&body).send().await {
                Ok(resp) if resp.status().is_success() => {
                    if let Ok(bytes) = resp.bytes().await {
                        audio_b64 = B64.encode(&bytes);
                        status = "success".into();
                    }
                }
                Ok(resp) => err_msg = Some(format!("HTTP {}", resp.status())),
                Err(e) => err_msg = Some(e.without_url().to_string()),
            }
        }

        let elapsed = started.elapsed().as_millis().max(1) as u64;
        let bench = lookup_model_benchmarks(&tts_model.model_name, "tts");
        let log = AiRequestTelemetry {
            id: now_id("tts"),
            timestamp_ms: crate::utc_time::now_millis(),
            feature: "tts".into(),
            provider: effective_provider_label(&tts_model, &bench),
            model_name: tts_model.model_name,
            role: "tts".into(),
            status,
            proxy_used: proxy_label(&tts_model.proxy_uri),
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
            input_tokens: (text.len() / 4) as u32,
            cached_tokens: 0,
            output_tokens: 0,
            total_tokens: (text.len() / 4) as u32,
            cost_usd: 0.001,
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
            .split("href=")
            .nth(1)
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

async fn search_duckduckgo_sources(query: &str, proxy_uri: Option<&str>) -> Vec<AgentSourceItem> {
    let Ok(client) = build_http_client(proxy_uri) else {
        return Vec::new();
    };
    let encoded: String = url::form_urlencoded::byte_serialize(query.as_bytes()).collect();
    let mut sources = Vec::new();

    let api_url = format!("https://api.duckduckgo.com/?q={encoded}&format=json&no_html=1&skip_disambig=1");
    if let Ok(resp) = client
        .get(&api_url)
        .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
        .send()
        .await
    {
        if let Ok(val) = resp.json::<Value>().await {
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
                if let Ok(html) = resp.text().await {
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
    sources
}

fn multimodal_content(text: &str, images: &[&str]) -> Value {
    if images.is_empty() {
        return json!(text);
    }
    let mut parts = vec![json!({"type":"text", "text":text})];
    parts.extend(images.iter().map(|url| json!({"type":"image_url", "image_url":{"url":url}})));
    json!(parts)
}

#[path = "agent_turn.rs"]
mod agent_turn;
pub use agent_turn::run_agent_turn;

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{BufRead, BufReader, Read, Write};
    use std::net::TcpListener;

    #[test]
    fn model_clients_reuse_connections_within_a_profile() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let base = format!("http://{}", listener.local_addr().unwrap());
        let mut model: AiModelEntry = serde_json::from_value(json!({
            "id": "pooled", "name": "Local", "modelName": "local", "role": "llm",
            "apiKey": "k", "baseUrl": base, "supportsVision": false, "priority": 1,
            "connectionScope": "pool-test-profile"
        })).unwrap();
        let server = std::thread::spawn(move || {
            for count in [2, 1] {
                let (socket, _) = listener.accept().unwrap();
                socket.set_read_timeout(Some(Duration::from_secs(4))).unwrap();
                let mut reader = BufReader::new(socket);
                for _ in 0..count {
                    let mut line = String::new();
                    assert!(reader.read_line(&mut line).unwrap() > 0);
                    assert!(line.starts_with("GET / HTTP/1.1"));
                    loop {
                        line.clear();
                        assert!(reader.read_line(&mut line).unwrap() > 0);
                        if line == "\r\n" { break; }
                    }
                    reader.get_mut().write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok").unwrap();
                }
            }
        });
        TOKIO_RT.block_on(async {
            for scope in ["pool-test-profile", "pool-test-profile", "another-profile"] {
                model.connection_scope = Some(scope.into());
                let body = model_http_client(&model, false).unwrap()
                    .get(&model.base_url).timeout(Duration::from_secs(5)).send().await.unwrap()
                    .text().await.unwrap();
                assert_eq!(body, "ok");
            }
        });
        server.join().unwrap();
    }

    #[test]
    fn native_decision_model_detection_covers_decider_models() {
        let mut entry: AiModelEntry = serde_json::from_value(json!({
            "id": "d1",
            "name": "Decider",
            "modelName": "perplexity/pplx-decider-flash-v1.2",
            "role": "decision",
            "apiKey": "k",
            "baseUrl": "https://openrouter.ai/api/v1",
            "supportsVision": false,
            "priority": 1
        }))
        .unwrap();
        assert!(is_native_decision_model(&entry));

        entry.model_name = "cloudflare/clef-v1".into();
        assert!(is_native_decision_model(&entry));

        entry.model_name = "typesafe/jev-router".into();
        assert!(is_native_decision_model(&entry));

        entry.model_name = "openai/gpt-4o-mini".into();
        assert!(!is_native_decision_model(&entry));
    }

    #[test]
    fn parse_ddg_html_results_decodes_uddg_redirects_and_snippets() {
        let html = r##"
            <div class="result results_links">
                <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.org%2Fdocs%3Fa%3D1&amp;rut=abc">Example <b>Docs</b></a>
                <a class="result__snippet" href="#">Official reference &amp; overview</a>
            </div>
        "##;
        let parsed = parse_ddg_html_results(html);
        assert_eq!(parsed.len(), 1);
        assert_eq!(parsed[0].0, "Example Docs");
        assert_eq!(parsed[0].1, "https://example.org/docs?a=1");
        assert_eq!(parsed[0].2, "Official reference & overview");
    }

    #[test]
    fn decision_gate_retries_on_decisions_endpoint_after_http_400() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let base = format!("http://{}/api/v1", listener.local_addr().unwrap());
        let server = std::thread::spawn(move || {
            for idx in 0..2 {
                let (mut socket, _) = listener.accept().unwrap();
                let mut reader = BufReader::new(&mut socket);
                let mut req_line = String::new();
                reader.read_line(&mut req_line).unwrap();
                let mut len = 0usize;
                loop {
                    let mut h = String::new();
                    reader.read_line(&mut h).unwrap();
                    if h.trim().is_empty() {
                        break;
                    }
                    if let Some(v) = h.to_ascii_lowercase().strip_prefix("content-length:") {
                        len = v.trim().parse().unwrap_or(0);
                    }
                }
                let mut buf = vec![0u8; len];
                reader.read_exact(&mut buf).unwrap();
                if idx == 0 {
                    assert!(req_line.starts_with("POST /api/v1/chat/completions "));
                    let err = r#"{"error":{"message":"This is a decisions model. Use the /api/alpha/decisions endpoint instead."}}"#;
                    write!(
                        socket,
                        "HTTP/1.1 400 Bad Request\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{err}",
                        err.len()
                    )
                    .unwrap();
                } else {
                    assert!(req_line.starts_with("POST /api/alpha/decisions "));
                    let ok = r#"{"answers":{"mode":{"choice":"search_sources"},"needs_web_search":{"choice":"yes"}}}"#;
                    write!(
                        socket,
                        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{ok}",
                        ok.len()
                    )
                    .unwrap();
                }
            }
        });

        let dm: AiModelEntry = serde_json::from_value(json!({
            "id": "d2",
            "name": "Custom Decision",
            "modelName": "custom/routing-gate-v1",
            "role": "decision",
            "apiKey": "test-key",
            "baseUrl": base,
            "supportsVision": false,
            "priority": 1
        }))
        .unwrap();

        let outcome = TOKIO_RT.block_on(run_decision_gate(
            Some(&dm),
            "agent_route:find_sources",
            "Найди официальную документацию",
            true,
            "heuristic",
            0.0,
        ));
        server.join().unwrap();
        assert_eq!(outcome.suggested_mode.as_deref(), Some("search_sources"));
        assert_eq!(outcome.needs_web_search, Some(true));
    }

    #[test]
    fn lenient_overlay_block_parses_partial_fields_and_remaps_tile_coordinates() {
        let raw = r#"[{"xPct":"10.5","yPct":50,"wPct":"40%","hPct":20,"translatedText":"Привет"}]"#;
        let blocks: Vec<ImageOverlayBlock> = serde_json::from_str(raw).unwrap();
        assert_eq!(blocks.len(), 1);
        assert_eq!(blocks[0].x_pct, 10.5);
        assert_eq!(blocks[0].bg_color, "rgba(26,26,25,0.88)");
        let mapped = remap_overlay_block_for_tile(blocks[0].clone(), 1200, 1200, 4800, 1);
        assert!((mapped.y_pct - 37.5).abs() < 0.01);
        assert!((mapped.h_pct - 5.0).abs() < 0.01);
    }

    #[test]
    fn chunk_text_for_translation_never_exceeds_safe_max() {
        let blocks = vec![
            TextBlockInput { id: "a".into(), text: "x".repeat(60) },
            TextBlockInput { id: "b".into(), text: "y".repeat(60) },
        ];
        let chunks = chunk_text_for_translation(&blocks, 100, 100);
        assert_eq!(chunks.len(), 2);
        assert!(chunks.iter().all(|c| c.char_count <= 100));
    }

    #[test]
    fn asr_tries_primary_before_fallback_even_with_zero_retries() {
        use std::io::Write;
        use std::net::TcpListener;
        use std::sync::atomic::{AtomicBool, Ordering};
        use std::sync::Arc;

        let primary_srv = TcpListener::bind("127.0.0.1:0").unwrap();
        let fallback_srv = TcpListener::bind("127.0.0.1:0").unwrap();
        let p_url = format!("http://{}/v1", primary_srv.local_addr().unwrap());
        let f_url = format!("http://{}/v1", fallback_srv.local_addr().unwrap());
        let primary_hit = Arc::new(AtomicBool::new(false));
        let primary_hit_clone = primary_hit.clone();

        fn read_http_req(sock: &mut std::net::TcpStream) {
            use std::io::BufRead;
            let _ = sock.set_read_timeout(Some(std::time::Duration::from_secs(3)));
            let mut reader = std::io::BufReader::new(sock.try_clone().unwrap());
            let mut content_len = 0usize;
            loop {
                let mut line = String::new();
                if reader.read_line(&mut line).unwrap_or(0) == 0 || line.trim().is_empty() {
                    break;
                }
                if let Some(v) = line.to_ascii_lowercase().strip_prefix("content-length:") {
                    content_len = v.trim().parse().unwrap_or(0);
                }
            }
            if content_len > 0 {
                let mut body = vec![0u8; content_len];
                let _ = std::io::Read::read_exact(&mut reader, &mut body);
            }
        }

        let t1 = std::thread::spawn(move || {
            let (mut sock, _) = primary_srv.accept().unwrap();
            primary_hit_clone.store(true, Ordering::SeqCst);
            read_http_req(&mut sock);
            let _ = sock.write_all(b"HTTP/1.1 500 Internal Server Error\r\nContent-Length: 5\r\nConnection: close\r\n\r\nerror");
            let _ = sock.flush();
        });
        let t2 = std::thread::spawn(move || {
            let (mut sock, _) = fallback_srv.accept().unwrap();
            read_http_req(&mut sock);
            let body = r#"{"text":"ok-fallback"}"#;
            let resp = format!("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}", body.len());
            let _ = sock.write_all(resp.as_bytes());
            let _ = sock.flush();
        });

        let primary: AiModelEntry = serde_json::from_value(serde_json::json!({
            "id": "p",
            "name": "primary",
            "modelName": "whisper-1",
            "role": "asr",
            "apiKey": "k1",
            "baseUrl": p_url,
            "supportsVision": false,
            "priority": 1
        }))
        .unwrap();
        let fallback: AiModelEntry = serde_json::from_value(serde_json::json!({
            "id": "f",
            "name": "fallback",
            "modelName": "whisper-1",
            "role": "asr",
            "apiKey": "k1",
            "baseUrl": f_url,
            "supportsVision": false,
            "priority": 2
        }))
        .unwrap();

        let res = transcribe_audio_asr(
            b"RIFF\x00\x00\x00\x00WAVEfmt ".to_vec(),
            "clip.wav".into(),
            primary,
            Some(fallback),
            0,
        );
        t1.join().unwrap();
        t2.join().unwrap();
        assert!(primary_hit.load(Ordering::SeqCst));
        assert_eq!(res.transcript, "ok-fallback");
        assert!(res.logs.iter().any(|l| l.status == "retried"));
    }

    #[test]
    fn ssrf_host_and_proxy_uri_validation_reject_reflection_domains_and_enforce_socks5h() {
        for bad in [
            "https://127.0.0.1.nip.io/secret",
            "https://10-0-0-1.sslip.io/admin",
            "https://foo.xip.io/",
            "https://sub.localtest.me/",
            "https://a.lvh.me/",
            "https://a.vcap.me/",
            "https://a.localho.st/",
            "https://hidden.onion/",
            "https://127.0.0.1/",
            "http://example.com/",
        ] {
            assert!(validate_public_https_url(bad).is_err(), "expected rejection for {bad}");
        }
        assert!(validate_public_https_url("https://example.com/docs").is_ok());
        assert_eq!(normalize_validated_proxy_uri(None).unwrap(), None);
        assert_eq!(normalize_validated_proxy_uri(Some("direct")).unwrap(), None);
        assert!(normalize_validated_proxy_uri(Some("blocked://kill-switch")).is_err());
        assert!(normalize_validated_proxy_uri(Some("ftp://1.2.3.4:21")).is_err());
        assert_eq!(
            normalize_validated_proxy_uri(Some("socks5://127.0.0.1:9050")).unwrap(),
            Some("socks5h://127.0.0.1:9050".to_string())
        );
        assert_eq!(
            normalize_validated_proxy_uri(Some("socks4://127.0.0.1:1080")).unwrap(),
            Some("socks4a://127.0.0.1:1080".to_string())
        );
        assert!(normalize_validated_proxy_uri(Some("socks5xyz://127.0.0.1:1080")).is_err());
        // Multi-byte UTF-8 near byte index 9 must not panic.
        assert!(normalize_validated_proxy_uri(Some("https://иван:pass@proxy.example:443")).is_ok());
        assert!(normalize_validated_proxy_uri(Some("https://прокси.рф:443")).is_ok());
        assert!(normalize_validated_proxy_uri(Some("http://aя.example:8080")).is_ok());
        // new_http_client must fail closed on kill switch and invalid proxies.
        assert!(new_http_client(Some("blocked://kill-switch"), false).is_err());
        assert!(new_http_client(Some("ftp://1.2.3.4:21"), false).is_err());
        assert!(new_http_client(Some("socks5://127.0.0.1:9050"), false).is_ok());
    }

    #[test]
    fn redact_secrets_preserves_plain_english_and_catches_bypasses() {
        assert_eq!(
            redact_secrets("Explain basic Rust ownership"),
            "Explain basic Rust ownership"
        );
        assert_eq!(redact_secrets("Basic settings"), "Basic settings");
        let bearer = redact_secrets("Authorization: Bearer  tok_secret123");
        assert!(!bearer.contains("tok_secret123"), "bearer leaked: {bearer}");
        let basic = redact_secrets("Authorization: Basic dXNlcjpwYXNz");
        assert!(!basic.contains("dXNlcjpwYXNz"), "basic leaked: {basic}");
        let frag = redact_secrets("https://app.test/cb#access_token=secret123&x=1");
        assert!(!frag.contains("secret123"), "fragment leaked: {frag}");
        let userinfo = redact_secrets("https://alice@corp:pass@proxy.test/api");
        assert!(!userinfo.contains("pass"), "userinfo leaked: {userinfo}");
        assert!(userinfo.contains("proxy.test/api"), "host dropped: {userinfo}");
    }
}
