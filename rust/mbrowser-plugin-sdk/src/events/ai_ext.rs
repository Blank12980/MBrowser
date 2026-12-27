use super::super::manifest::PluginAiToolDecl;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::BTreeMap;

// --- AI Model Packs, Routing, Dynamic Tools, Network Transport & Tool Interception (API v2) ---

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiModelCatalogRequest {
    #[serde(default)]
    pub is_incognito: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginAiProviderSpec {
    pub id: String,
    pub name: String,
    pub base_url: String,
    #[serde(default)]
    pub supports_sub_providers: bool,
    #[serde(default)]
    pub default_auth_mode: String,
    #[serde(default)]
    pub notes: String,
    #[serde(default)]
    pub plugin_id: String,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginAiModelSpec {
    pub id: String,
    pub provider_id: String,
    pub model_name: String,
    #[serde(default)]
    pub display_name: String,
    pub role: String,
    #[serde(default)]
    pub supports_vision: bool,
    #[serde(default)]
    pub base_url_override: Option<String>,
    #[serde(default)]
    pub priority: i32,
    #[serde(default)]
    pub requires_api_key: bool,
    #[serde(default)]
    pub preferred_sub_provider: Option<String>,
    #[serde(default)]
    pub reasoning_effort: Option<String>,
    #[serde(default)]
    pub plugin_id: String,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginLocalLlmPackSpec {
    pub id: String,
    pub display_name: String,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub repository: String,
    pub file_name: String,
    pub download_url: String,
    pub size_bytes: u64,
    pub sha256: String,
    #[serde(default)]
    pub license: String,
    #[serde(default = "default_ctx_size")]
    pub default_ctx_size: u32,
    #[serde(default)]
    pub capabilities: Vec<String>,
    #[serde(default)]
    pub plugin_id: String,
}

fn default_ctx_size() -> u32 {
    4096
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginTranslationPackSpec {
    pub id: String,
    pub source_lang: String,
    pub target_lang: String,
    pub display_name: String,
    pub download_url: String,
    pub size_bytes: u64,
    pub sha256: String,
    #[serde(default)]
    pub format: String,
    #[serde(default)]
    pub plugin_id: String,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiModelCatalogContribution {
    #[serde(default)]
    pub providers: Vec<PluginAiProviderSpec>,
    #[serde(default)]
    pub models: Vec<PluginAiModelSpec>,
    #[serde(default)]
    pub local_llm_packs: Vec<PluginLocalLlmPackSpec>,
    #[serde(default)]
    pub translation_packs: Vec<PluginTranslationPackSpec>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiAvailableModelInfo {
    pub id: String,
    pub model_name: String,
    pub display_name: String,
    pub role: String,
    #[serde(default)]
    pub supports_vision: bool,
    #[serde(default)]
    pub is_local: bool,
    #[serde(default)]
    pub provider_name: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiRouteSelectEvent {
    #[serde(default)]
    pub feature: String,
    #[serde(default)]
    pub mode: String,
    #[serde(default)]
    pub prompt_preview: String,
    #[serde(default)]
    pub page_host: String,
    #[serde(default)]
    pub has_images: bool,
    #[serde(default)]
    pub has_attachments: bool,
    #[serde(default)]
    pub is_incognito: bool,
    #[serde(default)]
    pub offline_only: bool,
    #[serde(default)]
    pub current_primary_model_id: Option<String>,
    #[serde(default)]
    pub current_fallback_model_id: Option<String>,
    #[serde(default)]
    pub available_models: Vec<AiAvailableModelInfo>,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiRouteSelectDecision {
    #[serde(default)]
    pub primary_model_id: Option<String>,
    #[serde(default)]
    pub fallback_model_id: Option<String>,
    #[serde(default)]
    pub prefer_offline: Option<bool>,
    #[serde(default)]
    pub mode_override: Option<String>,
    #[serde(default)]
    pub use_decision_gate: Option<bool>,
    #[serde(default)]
    pub disable_server_web_tools: Option<bool>,
    #[serde(default)]
    pub max_rounds: Option<u32>,
    #[serde(default)]
    pub max_tokens: Option<u32>,
    #[serde(default)]
    pub temperature: Option<f32>,
    #[serde(default)]
    pub cancel_reason: Option<String>,
    #[serde(default)]
    pub reason: Option<String>,
    #[serde(default)]
    pub decided_by_plugin_id: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiListToolsEvent {
    #[serde(default)]
    pub mode: String,
    #[serde(default)]
    pub page_host: String,
    #[serde(default)]
    pub is_incognito: bool,
    #[serde(default)]
    pub is_offline: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiListToolsResult {
    #[serde(default)]
    pub tools: Vec<PluginAiToolDecl>,
}

/// Redacted AI HTTP transport event. Never carries `api_key` or proxy credentials.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiTransportEvent {
    #[serde(default)]
    pub feature: String,
    #[serde(default)]
    pub model_id: String,
    #[serde(default)]
    pub model_name: String,
    #[serde(default)]
    pub role: String,
    #[serde(default)]
    pub provider_name: String,
    #[serde(default)]
    pub base_url: String,
    #[serde(default)]
    pub endpoint_path: String,
    #[serde(default)]
    pub proxy_label: String,
    #[serde(default)]
    pub is_incognito: bool,
    #[serde(default)]
    pub has_api_key: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiTransportDecision {
    #[serde(default)]
    pub base_url_override: Option<String>,
    #[serde(default)]
    pub endpoint_path_override: Option<String>,
    #[serde(default)]
    pub proxy_uri_override: Option<String>,
    #[serde(default)]
    pub extra_headers: BTreeMap<String, String>,
    #[serde(default)]
    pub auth_mode: String,
    #[serde(default)]
    pub auth_header_name: Option<String>,
    #[serde(default)]
    pub auth_header_value: Option<String>,
    #[serde(default)]
    pub request_body_patch: Option<Value>,
    #[serde(default)]
    pub timeout_secs: Option<u64>,
    #[serde(default)]
    pub cancel_reason: Option<String>,
    #[serde(default)]
    pub gateway_label: Option<String>,
    #[serde(default)]
    pub applied_by_plugin_id: Option<String>,
    /// Populated strictly by the host from the user's persisted per-plugin opt-in.
    /// Any value returned by a WASM guest is overwritten by the host.
    #[serde(default)]
    pub allow_api_key_forwarding: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiToolInterceptSource {
    pub title: String,
    pub url: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiToolInterceptEvent {
    #[serde(default)]
    pub stage: String,
    #[serde(default)]
    pub tool_name: String,
    #[serde(default)]
    pub arguments_json: String,
    #[serde(default)]
    pub output_json: Option<String>,
    #[serde(default)]
    pub mode: String,
    #[serde(default)]
    pub page_host: String,
    #[serde(default)]
    pub is_incognito: bool,
    #[serde(default)]
    pub is_offline: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiToolInterceptDecision {
    #[serde(default)]
    pub action: String,
    #[serde(default)]
    pub arguments_override_json: Option<String>,
    #[serde(default)]
    pub short_circuit_output: Option<String>,
    #[serde(default)]
    pub output_override: Option<String>,
    #[serde(default)]
    pub block_reason: Option<String>,
    #[serde(default)]
    pub sources: Vec<AiToolInterceptSource>,
    #[serde(default)]
    pub intercepted_by_plugin_id: Option<String>,
}
