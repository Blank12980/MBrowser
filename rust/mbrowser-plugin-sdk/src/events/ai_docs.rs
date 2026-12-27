use super::HostCommand;
use serde::{Deserialize, Serialize};

// --- AI, Translation & Documents Hooks ---

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiPromptHookEvent {
    #[serde(default)]
    pub mode: String,
    pub prompt: String,
    #[serde(default)]
    pub page_url: String,
    #[serde(default)]
    pub page_title: String,
    #[serde(default)]
    pub is_incognito: bool,
    #[serde(default)]
    pub is_offline: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiPromptHookDecision {
    #[serde(default)]
    pub prompt_override: Option<String>,
    #[serde(default)]
    pub system_addendum: Option<String>,
    #[serde(default)]
    pub extra_context: Option<String>,
    #[serde(default)]
    pub cancel_reason: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiResponseHookEvent {
    #[serde(default)]
    pub mode: String,
    pub answer_text: String,
    #[serde(default)]
    pub page_url: String,
    #[serde(default)]
    pub is_incognito: bool,
    #[serde(default)]
    pub is_offline: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiResponseHookDecision {
    #[serde(default)]
    pub answer_override: Option<String>,
    #[serde(default)]
    pub dom_patch_css: Option<String>,
    #[serde(default)]
    pub dom_patch_banner: Option<String>,
    #[serde(default)]
    pub dom_ops_json: Option<String>,
    #[serde(default)]
    pub commands: Vec<HostCommand>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiToolCallEvent {
    pub tool_name: String,
    #[serde(default)]
    pub arguments_json: String,
    #[serde(default)]
    pub page_url: String,
    #[serde(default)]
    pub page_title: String,
    #[serde(default)]
    pub is_incognito: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiToolCallResult {
    pub ok: bool,
    #[serde(default)]
    pub output: String,
    #[serde(default)]
    pub error: Option<String>,
    #[serde(default)]
    pub commands: Vec<HostCommand>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TranslationBlockItem {
    pub id: String,
    pub text: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TranslationHookEvent {
    pub stage: String,
    #[serde(default)]
    pub source_lang: String,
    #[serde(default)]
    pub target_lang: String,
    #[serde(default)]
    pub page_url: String,
    #[serde(default)]
    pub is_incognito: bool,
    #[serde(default)]
    pub blocks: Vec<TranslationBlockItem>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TranslationHookDecision {
    #[serde(default)]
    pub blocks: Vec<TranslationBlockItem>,
    #[serde(default)]
    pub skip_engine: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DocumentHookEvent {
    pub kind: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub url_or_path: String,
    pub text: String,
    #[serde(default)]
    pub is_incognito: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DocumentHookDecision {
    #[serde(default)]
    pub text_override: Option<String>,
    #[serde(default)]
    pub title_override: Option<String>,
}
