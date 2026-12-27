use serde::{Deserialize, Deserializer, Serialize};
use serde_json::Value;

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

pub(super) const MAX_BASE64_INPUT_BYTES: usize = 24 * 1024 * 1024;
pub(super) const MAX_ERROR_BODY_BYTES: usize = 64 * 1024;
pub(super) const MAX_JSON_BODY_BYTES: usize = 24 * 1024 * 1024;
pub(super) const MAX_SMALL_JSON_BYTES: usize = 4 * 1024 * 1024;
pub(super) const MAX_TTS_AUDIO_BYTES: usize = 16 * 1024 * 1024;
pub(super) const MAX_DDG_BODY_BYTES: usize = 2 * 1024 * 1024;

pub(crate) async fn read_response_bytes_capped(
    mut response: reqwest::Response,
    max_bytes: usize,
) -> Result<Vec<u8>, String> {
    if response
        .content_length()
        .is_some_and(|len| len > max_bytes as u64)
    {
        return Err(crate::i18n::tr(
            "Response exceeds allowed size limit",
            "Ответ превышает допустимый размер",
        )
        .into());
    }
    let mut out = Vec::new();
    while let Some(chunk) = response
        .chunk()
        .await
        .map_err(|e| e.without_url().to_string())?
    {
        if out.len().saturating_add(chunk.len()) > max_bytes {
            return Err(crate::i18n::tr(
                "Response exceeds allowed size limit",
                "Ответ превышает допустимый размер",
            )
            .into());
        }
        out.extend_from_slice(&chunk);
    }
    Ok(out)
}

pub(super) async fn read_response_text_capped(
    response: reqwest::Response,
    max_bytes: usize,
) -> Result<String, String> {
    let bytes = read_response_bytes_capped(response, max_bytes).await?;
    Ok(String::from_utf8_lossy(&bytes).into_owned())
}

pub(super) async fn read_response_json_capped(
    response: reqwest::Response,
    max_bytes: usize,
) -> Result<Value, String> {
    let bytes = read_response_bytes_capped(response, max_bytes).await?;
    serde_json::from_slice(&bytes).map_err(|e| e.to_string())
}

fn de_f64_lenient<'de, D>(deserializer: D) -> Result<f64, D::Error>
where
    D: Deserializer<'de>,
{
    let v = Value::deserialize(deserializer)?;
    match v {
        Value::Number(n) => Ok(n.as_f64().filter(|f| f.is_finite()).unwrap_or(0.0)),
        Value::String(s) => Ok(s
            .trim()
            .trim_end_matches('%')
            .parse::<f64>()
            .ok()
            .filter(|f| f.is_finite())
            .unwrap_or(0.0)),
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
    #[serde(default)]
    pub is_incognito: bool,
    #[serde(default)]
    pub max_rounds_override: Option<u32>,
    #[serde(default)]
    pub max_tokens_override: Option<u32>,
    #[serde(default)]
    pub temperature_override: Option<f32>,
    #[serde(default)]
    pub disable_server_web_tools: bool,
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
