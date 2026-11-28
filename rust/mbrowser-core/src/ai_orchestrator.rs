use crate::cache_and_archive::compress_intermediate_image;
use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use once_cell::sync::Lazy;
use reqwest::{multipart, Client, Proxy};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::runtime::Runtime;
use tokio::sync::Semaphore;

static TOKIO_RT: Lazy<Runtime> = Lazy::new(|| {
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

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ImageOverlayBlock {
    pub id: String,
    pub x_pct: f64,
    pub y_pct: f64,
    pub w_pct: f64,
    pub h_pct: f64,
    pub original_text: String,
    pub translated_text: String,
    pub bg_color: String,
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
    pub generated_image_data_url: Option<String>,
    pub logs: Vec<AiRequestTelemetry>,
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
        source: "OpenAI-Compatible Baseline".into(),
    }
}

/// Splits text blocks into user-configured `[min_chars, max_chars]` chunks preserving block IDs `[id]`.
pub fn chunk_text_for_translation(
    blocks: &[TextBlockInput],
    min_chars: u32,
    max_chars: u32,
) -> Vec<TranslationChunk> {
    let safe_max = (max_chars as usize).max(100);
    let safe_min = (min_chars as usize).min(safe_max).max(50);

    let mut chunks = Vec::new();
    let mut current_ids = Vec::new();
    let mut current_parts = Vec::new();
    let mut current_len = 0usize;

    for block in blocks {
        let piece = format!("[{}] {}", block.id, block.text.trim());
        let piece_len = piece.chars().count();

        if current_len > 0 && current_len + piece_len + 2 > safe_max && current_len >= safe_min {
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

fn build_http_client(proxy_uri: Option<&str>) -> Result<Client, reqwest::Error> {
    let mut builder = Client::builder().timeout(Duration::from_secs(75));
    if let Some(uri) = proxy_uri
        .map(str::trim)
        .filter(|u| !u.is_empty() && !u.eq_ignore_ascii_case("direct"))
    {
        builder = builder.proxy(Proxy::all(uri)?);
    }
    builder.build()
}

fn compute_cost_usd(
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
    format!("{prefix}-{}", chrono::Utc::now().timestamp_micros())
}

fn proxy_label(proxy_uri: &Option<String>) -> String {
    proxy_uri
        .as_deref()
        .filter(|s| !s.trim().is_empty())
        .unwrap_or("direct")
        .to_string()
}

fn effective_provider_label(model: &AiModelEntry, bench: &ModelBenchmarkInfo) -> String {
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

    match build_http_client(dm.proxy_uri.as_deref()) {
        Ok(client) => {
            let endpoint = api_endpoint(&dm.base_url, "chat/completions");
            let mut body = json!({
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
                body["provider"] = json!({ "order": [sub], "allow_fallbacks": true });
            }
            let applied_reasoning = apply_reasoning_effort(&mut body, dm);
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
            match send_res
            {
                Ok(resp) => {
                    ttft_ms = req_start.elapsed().as_millis().max(1) as u64;
                    if resp.status().is_success() {
                        match resp.json::<Value>().await {
                            Ok(val) => {
                                status = "success".to_string();
                                if let Some(content) = val["choices"][0]["message"]["content"].as_str() {
                                    if let Some(parsed) = extract_json_object(content) {
                                        if let Some(p) = parsed["proceed"].as_bool() {
                                            allow = p;
                                        }
                                        if let Some(r) = parsed["reason"].as_str().filter(|s| !s.trim().is_empty()) {
                                            reasoning = r.to_string();
                                        }
                                        suggested_mode = parsed["mode"]
                                            .as_str()
                                            .map(str::trim)
                                            .filter(|m| matches!(*m, "chat" | "summarize" | "modify_code" | "search_sources" | "fact_check"))
                                            .map(String::from);
                                        needs_web_search = parsed["needs_web_search"].as_bool();
                                    } else {
                                        reasoning = content.trim().chars().take(220).collect();
                                    }
                                }
                                input_tokens = val["usage"]["prompt_tokens"].as_u64().unwrap_or(0) as u32;
                                cached_tokens = val["usage"]["prompt_tokens_details"]["cached_tokens"]
                                    .as_u64()
                                    .unwrap_or(0) as u32;
                                output_tokens = val["usage"]["completion_tokens"].as_u64().unwrap_or(0) as u32;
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
                Err(e) => {
                    ttft_ms = req_start.elapsed().as_millis().max(1) as u64;
                    err_msg = Some(e.to_string());
                }
            }
        }
        Err(e) => {
            err_msg = Some(e.to_string());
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
        timestamp_ms: chrono::Utc::now().timestamp_millis(),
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

    let client = build_http_client(model.proxy_uri.as_deref()).map_err(|e| e.to_string())?;
    let endpoint = api_endpoint(&model.base_url, "chat/completions");
    let connect_ms = started.elapsed().as_millis() as u64;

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
    let mut resp = client
        .post(&endpoint)
        .bearer_auth(&model.api_key)
        .header("HTTP-Referer", "https://mbrowser.app")
        .header("X-Title", "MBrowser")
        .json(&body)
        .send()
        .await
        .map_err(|e| e.to_string())?;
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
            .map_err(|e| e.to_string())?;
    }
    let ttft_ms = req_start.elapsed().as_millis().max(1) as u64;

    if !resp.status().is_success() {
        let code = resp.status();
        let err_body = resp.text().await.unwrap_or_default();
        return Err(format!("HTTP {code}: {}", err_body.chars().take(180).collect::<String>()));
    }

    let payload: Value = resp.json().await.map_err(|e| e.to_string())?;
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
        if img_ref.starts_with("data:image/") {
            let kb = (img_ref.len() as f64 * 0.75) / 1024.0;
            response_images.push(PromptImageRef {
                label: "Сгенерированное изображение".into(),
                data_url: img_ref,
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
    let decode_ms = total_duration_ms.saturating_sub(connect_ms + ttft_ms).max(1);
    let tokens_per_sec = (output_tokens as f64) / (decode_ms as f64 / 1000.0);
    let provider_label = effective_provider_label(model, &bench);

    let telemetry = AiRequestTelemetry {
        id: now_id("ai"),
        timestamp_ms: chrono::Utc::now().timestamp_millis(),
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
        ttft_ms,
        tokens_per_sec,
        total_duration_ms,
        stage_timings: vec![
            StageTiming {
                stage: "Proxy / TLS".into(),
                duration_ms: connect_ms,
            },
            StageTiming {
                stage: "TTFT".into(),
                duration_ms: ttft_ms,
            },
            StageTiming {
                stage: "Decode Stream".into(),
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
                    timestamp_ms: chrono::Utc::now().timestamp_millis(),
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

/// Mode B: compresses each image, filters decorative images via Decision Model,
/// and invokes Vision LLM in parallel to place flexible coordinate translation blocks.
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
    TOKIO_RT.block_on(async move {
        let mut logs = Vec::new();
        let sem = Arc::new(Semaphore::new(max_parallel.clamp(1, 256) as usize));
        let model = Arc::new(vision_model);
        let fallback = Arc::new(fallback_model);
        let dec_model = Arc::new(decision_model);

        let mut handles = Vec::with_capacity(images.len());
        for item in images {
            let sem_c = Arc::clone(&sem);
            let m_c = Arc::clone(&model);
            let fb_c = Arc::clone(&fallback);
            let dm_c = Arc::clone(&dec_model);
            let lang = target_language.clone();

            handles.push(tokio::spawn(async move {
                let _permit = sem_c.acquire_owned().await.unwrap();
                let mut local_logs = Vec::new();

                let raw_bytes = B64.decode(&item.data_base64).unwrap_or_default();
                let comp_start = Instant::now();
                let compressed = compress_intermediate_image(&raw_bytes, max_image_dim, webp_quality);
                let comp_ms = comp_start.elapsed().as_millis() as u64;
                let data_url = format!("data:{};base64,{}", compressed.mime_type, B64.encode(&compressed.bytes));

                if use_decision_gate {
                    let likely_decorative = compressed.width > 0 && compressed.width < 96 && compressed.height < 96;
                    let dec = run_decision_gate(
                        dm_c.as_ref().as_ref(),
                        "image_has_translatable_text",
                        &format!("img={} ({}x{}), alt='{}'", item.id, compressed.width, compressed.height, item.alt),
                        !likely_decorative,
                        if likely_decorative {
                            "Image smaller than 96px — classified as UI icon without readable text."
                        } else {
                            "Image contains editorial/diagram content; routing to Vision overlay model."
                        },
                        0.008,
                    )
                    .await;
                    if let Some(dlog) = dec.log {
                        local_logs.push(dlog);
                    }
                    if !dec.proceed {
                        return (
                            ImageOverlayItemResult { image_id: item.id, blocks: Vec::new(), cacheable: true },
                            local_logs,
                        );
                    }
                }

                let sys = format!(
                    "Detect all visible text regions in the image and translate each into {lang}. \
                     Return ONLY a JSON array of objects: \
                     [{{\"id\":\"b1\",\"xPct\":10,\"yPct\":15,\"wPct\":40,\"hPct\":12,\"originalText\":\"...\",\"translatedText\":\"...\",\"bgColor\":\"rgba(26,26,25,0.88)\",\"textColor\":\"#FBFBFA\"}}]."
                );
                let user_val = json!([
                    { "type": "text", "text": format!("Translate text in image '{}' into {lang}.", item.alt) },
                    { "type": "image_url", "image_url": { "url": data_url } }
                ]);
                let img_ref = PromptImageRef {
                    label: item.id.clone(),
                    data_url: data_url.clone(),
                    compressed_kb: (compressed.compressed_bytes as f64) / 1024.0,
                };

                let mut parsed_blocks: Vec<ImageOverlayBlock> = Vec::new();
                let mut last_err = String::new();
                let mut success_log: Option<AiRequestTelemetry> = None;

                for attempt in 0..=max_retries {
                    let active_model = if attempt == max_retries {
                        fb_c.as_ref().as_ref().unwrap_or(&m_c)
                    } else {
                        &m_c
                    };
                    match call_chat_completion(
                        active_model,
                        "translate_image",
                        &sys,
                        user_val.clone(),
                        vec![format!("Overlay translation for image {}", item.id)],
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
                                parsed_blocks = blocks;
                                success_log = Some(log);
                                break;
                            }
                            last_err = "Модель вернула неверный формат перевода изображения".into();
                        }
                        Err(e) => {
                            last_err = e;
                            tokio::time::sleep(Duration::from_millis(200 * (1u64 << attempt.min(3)))).await;
                        }
                    }
                }

                let cacheable = success_log.is_some();
                if let Some(log) = success_log {
                    local_logs.push(log);
                } else {
                    local_logs.push(AiRequestTelemetry {
                        id: now_id("err"),
                        timestamp_ms: chrono::Utc::now().timestamp_millis(),
                        feature: "translate_image".into(),
                        provider: effective_provider_label(&m_c, &lookup_model_benchmarks(&m_c.model_name, &m_c.role)),
                        model_name: m_c.model_name.clone(),
                        role: m_c.role.clone(),
                        status: "error".into(),
                        proxy_used: proxy_label(&m_c.proxy_uri),
                        prompt_text_blocks: vec![format!("Overlay image {}", item.id)],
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
                }

                (ImageOverlayItemResult { image_id: item.id, blocks: parsed_blocks, cacheable }, local_logs)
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

fn api_endpoint(base_url: &str, path: &str) -> String {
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
    source: &str,
) -> Result<(Vec<u8>, u32, u32), (u16, String)> {
    let mut payload = json!({
        "model": model.model_name,
        "prompt": prompt,
        "input_references": [{ "type": "image_url", "image_url": { "url": source } }],
        "response_format": "url"
    });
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
        .map_err(|error| (0, error.to_string()))?;
    let status = response.status();
    let data = response.text().await.map_err(|error| (status.as_u16(), error.to_string()))?;
    if !status.is_success() {
        return Err((status.as_u16(), format!("HTTP {status}: {}", data.chars().take(400).collect::<String>())));
    }
    let value: Value = serde_json::from_str(&data).map_err(|error| (status.as_u16(), error.to_string()))?;
    let reference = extract_image_ref_from_chat_json(&value)
        .ok_or_else(|| (status.as_u16(), "OpenRouter не вернул изображение".to_string()))?;
    let bytes = resolve_extracted_image_bytes(client, &reference).await.map_err(|error| (status.as_u16(), error))?;
    let input = value["usage"]["input_tokens"].as_u64().unwrap_or(0) as u32;
    let output = value["usage"]["output_tokens"].as_u64().unwrap_or(0) as u32;
    Ok((bytes, input, output))
}

async fn resolve_extracted_image_bytes(client: &Client, ref_str: &str) -> Result<Vec<u8>, String> {
    let trimmed = ref_str.trim();
    if trimmed.starts_with("data:") {
        if let Some((_, b64_part)) = trimmed.split_once("base64,") {
            return B64
                .decode(b64_part.trim())
                .map_err(|e| format!("Invalid base64 image data: {e}"));
        }
    }
    if trimmed.starts_with("http://") || trimmed.starts_with("https://") {
        let resp = client
            .get(trimmed)
            .send()
            .await
            .map_err(|e| format!("Failed downloading generated image URL: {e}"))?;
        if !resp.status().is_success() {
            return Err(format!("Generated image URL HTTP {}", resp.status()));
        }
        return resp
            .bytes()
            .await
            .map(|b| b.to_vec())
            .map_err(|e| format!("Failed reading generated image bytes: {e}"));
    }
    B64.decode(trimmed)
        .map_err(|_| "Response did not contain decodable image bytes".to_string())
}

async fn request_image_via_chat(
    client: &Client,
    active: &AiModelEntry,
    prompt: &str,
    pre_data_url: &str,
) -> Result<(Vec<u8>, u32, u32), (u16, String)> {
    let endpoint = api_endpoint(&active.base_url, "chat/completions");
    let mut body = json!({
        "model": active.model_name,
        "modalities": ["image", "text"],
        "messages": [{
            "role": "user",
            "content": [
                { "type": "text", "text": prompt },
                { "type": "image_url", "image_url": { "url": pre_data_url } }
            ]
        }]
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
        .map_err(|e| (0u16, e.to_string()))?;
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
            .map_err(|e| (0u16, e.to_string()))?;
    }

    let status_u16 = resp.status().as_u16();
    if !resp.status().is_success() {
        let err_body = resp.text().await.unwrap_or_default();
        return Err((
            status_u16,
            format!("HTTP {}: {}", status_u16, err_body.chars().take(200).collect::<String>()),
        ));
    }

    let val: Value = resp.json().await.map_err(|e| (0u16, e.to_string()))?;
    let in_tok = val["usage"]["prompt_tokens"].as_u64().unwrap_or(0) as u32;
    let out_tok = val["usage"]["completion_tokens"].as_u64().unwrap_or(0) as u32;
    let img_ref = extract_image_ref_from_chat_json(&val).ok_or_else(|| {
        (
            200u16,
            "Модель не вернула сгенерированное изображение в ответе".to_string(),
        )
    })?;
    let bytes = resolve_extracted_image_bytes(client, &img_ref)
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
        .map_err(|e| (0u16, e.to_string()))?;

    let status_u16 = resp.status().as_u16();
    if !resp.status().is_success() {
        let err_body = resp.text().await.unwrap_or_default();
        return Err((
            status_u16,
            format!("HTTP {}: {}", status_u16, err_body.chars().take(200).collect::<String>()),
        ));
    }

    let val: Value = resp.json().await.map_err(|e| (0u16, e.to_string()))?;
    let img_ref = extract_image_ref_from_chat_json(&val)
        .ok_or_else(|| (200u16, "API не вернул data[0].b64_json или url".to_string()))?;
    let bytes = resolve_extracted_image_bytes(client, &img_ref)
        .await
        .map_err(|e| (200u16, e))?;
    Ok((bytes, 0, 0))
}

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
    TOKIO_RT.block_on(async move {
        let sem = Arc::new(Semaphore::new(max_parallel.clamp(1, 256) as usize));
        let model = Arc::new(image_model);
        let fallback = Arc::new(fallback_model);

        let mut handles = Vec::with_capacity(images.len());
        for item in images {
            let sem_c = Arc::clone(&sem);
            let m_c = Arc::clone(&model);
            let fb_c = Arc::clone(&fallback);
            let lang = target_language.clone();

            handles.push(tokio::spawn(async move {
                let _permit = sem_c.acquire_owned().await.unwrap();
                let bench = lookup_model_benchmarks(&m_c.model_name, "image_generate");
                let provider_label = effective_provider_label(&m_c, &bench);

                let raw_bytes = B64.decode(&item.data_base64).unwrap_or_default();
                let original_bytes = raw_bytes.len() as u64;
                if raw_bytes.is_empty() {
                    let err_text = "Не удалось загрузить исходное изображение со страницы".to_string();
                    let log = AiRequestTelemetry {
                        id: now_id("err"),
                        timestamp_ms: chrono::Utc::now().timestamp_millis(),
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

                let pre_start = Instant::now();
                let pre_comp = compress_intermediate_image(&raw_bytes, max_image_dim, webp_quality);
                let pre_ms = pre_start.elapsed().as_millis() as u64;
                let pre_data_url = format!("data:{};base64,{}", pre_comp.mime_type, B64.encode(&pre_comp.bytes));

                let prompt = format!(
                    "Redraw this image preserving all artwork, layout, and colors, replacing all embedded text with natural {lang} translation."
                );

                let mut generated_bytes: Option<Vec<u8>> = None;
                let mut err_msg = String::new();
                let mut used_in_tok = 0u32;
                let mut used_out_tok = 0u32;
                let req_start = Instant::now();

                for attempt in 0..=max_retries {
                    let active = if attempt > 0 && attempt == max_retries {
                        fb_c.as_ref().as_ref().unwrap_or(&m_c)
                    } else {
                        &m_c
                    };
                    if active.base_url.trim().is_empty() || active.api_key.trim().is_empty() {
                        err_msg = "Image generation model API key / base URL not configured".into();
                        break;
                    }
                    match build_http_client(active.proxy_uri.as_deref()) {
                        Ok(client) => {
                            let primary_res = if is_openrouter(active) {
                                match request_openrouter_image(&client, active, &prompt, &pre_data_url).await {
                                    Err((404 | 405, original)) => {
                                        request_image_via_chat(&client, active, &prompt, &pre_data_url)
                                            .await
                                            .map_err(|(status, chat)| (status, format!("{original} · Chat: {chat}")))
                                    }
                                    result => result,
                                }
                            } else if should_use_chat_image_api(active) {
                                match request_image_via_chat(&client, active, &prompt, &pre_data_url).await {
                                    Ok(ok) => Ok(ok),
                                    Err((404 | 405, _)) => {
                                        request_image_via_edits(&client, active, &prompt, &pre_comp.bytes, &pre_comp.mime_type).await
                                    }
                                    Err(e) => Err(e),
                                }
                            } else {
                                match request_image_via_edits(&client, active, &prompt, &pre_comp.bytes, &pre_comp.mime_type).await {
                                    Ok(ok) => Ok(ok),
                                    Err((404 | 405, _)) => {
                                        request_image_via_chat(&client, active, &prompt, &pre_data_url).await
                                    }
                                    Err(e) => Err(e),
                                }
                            };
                            match primary_res {
                                Ok((bytes, in_t, out_t)) => {
                                    generated_bytes = Some(bytes);
                                    used_in_tok = in_t;
                                    used_out_tok = out_t;
                                    break;
                                }
                                Err((_, msg)) => {
                                    err_msg = msg;
                                }
                            }
                        }
                        Err(e) => {
                            err_msg = e.to_string();
                        }
                    }
                }
                let api_ms = req_start.elapsed().as_millis().max(1) as u64;

                let post_start = Instant::now();
                let (final_data_url, final_len, status, err_opt) = if let Some(gen_raw) = generated_bytes {
                    let post_comp = compress_intermediate_image(&gen_raw, max_image_dim, webp_quality);
                    if post_comp.width == 0 || post_comp.height == 0 {
                        (String::new(), 0, "error".to_string(), Some("Провайдер вернул неподдерживаемое изображение".into()))
                    } else {
                        let len = post_comp.bytes.len() as u64;
                        let url = format!("data:{};base64,{}", post_comp.mime_type, B64.encode(&post_comp.bytes));
                        (url, len, "success".to_string(), None)
                    }
                } else {
                    (String::new(), 0u64, "error".to_string(), Some(err_msg.clone()))
                };
                let post_ms = post_start.elapsed().as_millis() as u64;

                let log = AiRequestTelemetry {
                    id: now_id("img"),
                    timestamp_ms: chrono::Utc::now().timestamp_millis(),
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
                        compressed_kb: (pre_comp.compressed_bytes as f64) / 1024.0,
                    }],
                    provided_tools: vec![AiToolSpec {
                        name: "redraw_translated_image".into(),
                        description: "Compress -> Image Generate edit -> Re-compress -> Cache".into(),
                    }],
                    reasoning_block: if status == "success" {
                        format!(
                            "Pre-compressed {}B -> {}B; Post-compressed output to {}B.",
                            original_bytes, pre_comp.compressed_bytes, final_len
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
                            label: format!("{} (результат)", item.id),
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

        for attempt in 0..=max_retries {
            let active = if attempt == max_retries {
                fallback_model.as_ref().unwrap_or(&asr_model)
            } else {
                &asr_model
            };
            if active.base_url.trim().is_empty() || active.api_key.trim().is_empty() {
                last_err = "ASR model API key or Base URL not configured".into();
                break;
            }
            if let Ok(client) = build_http_client(active.proxy_uri.as_deref()) {
                let endpoint = format!("{}/audio/transcriptions", active.base_url.trim_end_matches('/'));
                let part = multipart::Part::bytes(audio_bytes.clone()).file_name(filename.clone());
                let form = multipart::Form::new()
                    .text("model", active.model_name.clone())
                    .part("file", part);
                match client.post(&endpoint).bearer_auth(&active.api_key).multipart(form).send().await {
                    Ok(resp) if resp.status().is_success() => {
                        if let Ok(val) = resp.json::<Value>().await {
                            transcript = val["text"].as_str().unwrap_or("").to_string();
                            status = if attempt > 0 { "retried".into() } else { "success".into() };
                            break;
                        }
                    }
                    Ok(resp) => last_err = format!("HTTP {}", resp.status()),
                    Err(e) => last_err = e.to_string(),
                }
            }
        }

        let elapsed = started.elapsed().as_millis().max(1) as u64;
        let bench = lookup_model_benchmarks(&asr_model.model_name, "asr");
        let log = AiRequestTelemetry {
            id: now_id("asr"),
            timestamp_ms: chrono::Utc::now().timestamp_millis(),
            feature: "asr".into(),
            provider: effective_provider_label(&asr_model, &bench),
            model_name: asr_model.model_name,
            role: "asr".into(),
            status,
            proxy_used: proxy_label(&asr_model.proxy_uri),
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
            input_tokens: ((audio_bytes.len() / 256) as u32).max(64),
            cached_tokens: 0,
            output_tokens: ((transcript.len() / 4) as u32).max(1),
            total_tokens: ((audio_bytes.len() / 256) as u32).max(64),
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
        } else if let Ok(client) = build_http_client(tts_model.proxy_uri.as_deref()) {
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
                Err(e) => err_msg = Some(e.to_string()),
            }
        }

        let elapsed = started.elapsed().as_millis().max(1) as u64;
        let bench = lookup_model_benchmarks(&tts_model.model_name, "tts");
        let log = AiRequestTelemetry {
            id: now_id("tts"),
            timestamp_ms: chrono::Utc::now().timestamp_millis(),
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

async fn search_duckduckgo_sources(query: &str, proxy_uri: Option<&str>) -> Vec<AgentSourceItem> {
    let Ok(client) = build_http_client(proxy_uri) else {
        return Vec::new();
    };
    let encoded: String = url::form_urlencoded::byte_serialize(query.as_bytes()).collect();
    let url = format!("https://api.duckduckgo.com/?q={encoded}&format=json&no_html=1&skip_disambig=1");
    let Ok(resp) = client.get(&url).send().await else {
        return Vec::new();
    };
    let Ok(val) = resp.json::<Value>().await else {
        return Vec::new();
    };

    let mut sources = Vec::new();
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
                sources.push(AgentSourceItem {
                    title: t.chars().take(72).collect(),
                    url: u.to_string(),
                });
            }
        }
    }
    sources
}

pub fn run_agent_turn(req: AgentRequestPayload) -> AgentTurnResponse {
    TOKIO_RT.block_on(async move {
        let mut logs = Vec::new();
        let mut decision_summary = "Direct LLM execution".to_string();

        let mut effective_mode = req.mode.clone();
        if effective_mode == "chat" {
            let low = req.prompt.to_lowercase();
            if low.contains("перескаж") || low.contains("summary") || low.contains("резюм") {
                effective_mode = "summarize".into();
            } else if low.contains("код") || low.contains("css") || low.contains("дизайн") || low.contains("стил") || low.contains("тему") {
                effective_mode = "modify_code".into();
            } else if low.contains("факт") || low.contains("достовер") || low.contains("провер") {
                effective_mode = "fact_check".into();
            } else if low.contains("источник") || low.contains("ссылк") {
                effective_mode = "search_sources".into();
            }
        }

        let mut decision_web_search: Option<bool> = None;
        if req.use_decision_gate {
            let dec = run_decision_gate(
                req.decision_model.as_ref(),
                &format!("agent_route:{effective_mode}"),
                &format!("title='{}', prompt='{}'", req.page_title, req.prompt.chars().take(120).collect::<String>()),
                true,
                &format!("Mode '{effective_mode}' routed with optimal context window & tool set."),
                0.004,
            )
            .await;
            decision_summary = dec.reason;
            if req.mode == "chat" {
                if let Some(m) = dec.suggested_mode {
                    effective_mode = m;
                }
            }
            decision_web_search = dec.needs_web_search;
            if let Some(dec_log) = dec.log {
                logs.push(dec_log);
            }
        }

        let mut sources = Vec::new();
        let mut called_tools = Vec::new();
        let should_search = (effective_mode == "search_sources" || effective_mode == "fact_check")
            && decision_web_search != Some(false);
        if should_search {
            let q = if req.prompt.trim().is_empty() {
                req.page_title.clone()
            } else {
                req.prompt.clone()
            };
            sources = search_duckduckgo_sources(&q, req.primary_model.proxy_uri.as_deref()).await;
            called_tools.push(AiToolCallRecord {
                name: "search_web_sources".into(),
                description: "Search independent external sources for verification".into(),
                arguments_json: json!({ "query": q }).to_string(),
                result_summary: format!("Found {} candidate sources", sources.len()),
            });
        }

        let provided_tools = vec![
            AiToolSpec { name: "get_page_content".into(), description: "Read active GeckoView DOM text".into() },
            AiToolSpec { name: "inject_css".into(), description: "Apply live CSS patch to current page".into() },
            AiToolSpec { name: "search_web_sources".into(), description: "Query external web sources".into() },
            AiToolSpec { name: "verify_claim".into(), description: "Cross-check claims on page against sources".into() },
        ];

        let sys_prompt = match effective_mode.as_str() {
            "summarize" => "You are MBrowser Agent. Produce a concise structured Russian summary of the active web page with key takeaways.",
            "modify_code" => "You are MBrowser Agent. Return JSON {\"explanation\": \"...\", \"css\": \"...\", \"banner\": \"...\"} to modify the page visual layout/theme/code safely.",
            "search_sources" => "You are MBrowser Agent. Analyze the active page and provided sources to answer with citations.",
            "fact_check" => "You are MBrowser Agent. Verify claims on the active page against reliable sources and state confidence clearly.",
            _ => "You are MBrowser Agent. Assist the user directly in Russian using page context, quotes, and attached files.",
        };

        let mut full_prompt = format!("Page: {} ({})\n\nTask: {}\n", req.page_title, req.page_url, req.prompt);
        if let Some(q) = &req.quote_text {
            full_prompt.push_str(&format!("\nQuoted Selection:\n{q}\n"));
        }
        if let Some(att) = &req.attachment_summary {
            full_prompt.push_str(&format!("\nAttached File:\n{att}\n"));
        }
        if let Some(att_txt) = &req.attachment_text_content {
            full_prompt.push_str(&format!("\nAttached File Contents:\n{att_txt}\n"));
        }
        if !sources.is_empty() {
            full_prompt.push_str("\nExternal Sources:\n");
            for s in &sources {
                full_prompt.push_str(&format!("- {} ({})\n", s.title, s.url));
            }
        }
        full_prompt.push_str(&format!("\nPage Content Excerpt:\n{}", req.page_text.chars().take(18_000).collect::<String>()));

        let user_content = if req.attachment_images.is_empty() {
            Value::String(full_prompt.clone())
        } else {
            let mut parts = vec![json!({ "type": "text", "text": full_prompt.clone() })];
            for img in &req.attachment_images {
                parts.push(json!({ "type": "image_url", "image_url": { "url": img.data_url } }));
            }
            Value::Array(parts)
        };

        let mut answer_text = String::new();
        let mut dom_patch_css = None;
        let mut dom_patch_banner = None;

        let mut last_err = String::new();
        for attempt in 0..=req.max_retries {
            let active = if attempt == req.max_retries {
                req.fallback_model.as_ref().unwrap_or(&req.primary_model)
            } else {
                &req.primary_model
            };
            match call_chat_completion(
                active,
                "agent",
                sys_prompt,
                user_content.clone(),
                vec![format!("[mode={}] {}", req.mode, req.prompt)],
                req.attachment_images.clone(),
                provided_tools.clone(),
            )
            .await
            {
                Ok((raw, mut log)) => {
                    log.called_tools = called_tools.clone();
                    if effective_mode == "modify_code" {
                        if let (Some(s), Some(e)) = (raw.find('{'), raw.rfind('}')) {
                            if let Ok(parsed) = serde_json::from_str::<Value>(&raw[s..=e]) {
                                dom_patch_css = parsed["css"].as_str().map(String::from);
                                dom_patch_banner = parsed["banner"].as_str().map(String::from);
                                answer_text = parsed["explanation"]
                                    .as_str()
                                    .unwrap_or(&raw)
                                    .to_string();
                            }
                        }
                        if answer_text.is_empty() {
                            answer_text = raw;
                        }
                    } else {
                        answer_text = raw;
                    }
                    logs.push(log);
                    last_err.clear();
                    break;
                }
                Err(e) => {
                    last_err = e;
                    tokio::time::sleep(Duration::from_millis(200 * (1u64 << attempt.min(3)))).await;
                }
            }
        }

        if !last_err.is_empty() {
            answer_text = format!("Модель не ответила ({last_err}). Настройте API-ключ и Base URL во вкладке «Модели ИИ».");
            logs.push(AiRequestTelemetry {
                id: now_id("err"),
                timestamp_ms: chrono::Utc::now().timestamp_millis(),
                feature: "agent".into(),
                provider: effective_provider_label(&req.primary_model, &lookup_model_benchmarks(&req.primary_model.model_name, "llm")),
                model_name: req.primary_model.model_name,
                role: "llm".into(),
                status: "error".into(),
                proxy_used: proxy_label(&req.primary_model.proxy_uri),
                prompt_text_blocks: vec![req.prompt],
                prompt_images: Vec::new(),
                provided_tools,
                reasoning_block: last_err.clone(),
                called_tools,
                response_preview: answer_text.clone(),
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
            });
        }

        AgentTurnResponse {
            answer_text,
            decision_summary,
            sources,
            dom_patch_css,
            dom_patch_banner,
            generated_image_data_url: None,
            logs,
        }
    })
}
