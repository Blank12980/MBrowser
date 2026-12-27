use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

// --- Network & Privacy Hooks ---

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NetworkRequestEvent {
    pub url: String,
    pub source_url: String,
    #[serde(default)]
    pub method: String,
    #[serde(default)]
    pub resource_type: String,
    #[serde(default)]
    pub tab_id: String,
    #[serde(default)]
    pub is_incognito: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum NetworkAction {
    #[default]
    Allow,
    Block,
    Redirect,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NetworkRequestDecision {
    #[serde(default)]
    pub action: NetworkAction,
    #[serde(default)]
    pub redirect_url: Option<String>,
    #[serde(default)]
    pub reason: Option<String>,
    #[serde(default)]
    pub add_headers: BTreeMap<String, String>,
    #[serde(default)]
    pub remove_headers: Vec<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ResponseHeadersEvent {
    pub url: String,
    #[serde(default)]
    pub status_code: i32,
    #[serde(default)]
    pub resource_type: String,
    #[serde(default)]
    pub is_incognito: bool,
    #[serde(default)]
    pub headers: BTreeMap<String, String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ResponseHeadersDecision {
    #[serde(default)]
    pub add_headers: BTreeMap<String, String>,
    #[serde(default)]
    pub remove_headers: Vec<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProxyResolveEvent {
    pub host: String,
    #[serde(default)]
    pub is_incognito: bool,
    #[serde(default)]
    pub current_proxy_uri: Option<String>,
    #[serde(default)]
    pub current_reason: String,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ProxyOverrideAction {
    #[default]
    Pass,
    OverrideProxy,
    ForceDirect,
    ForceBlock,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProxyResolveDecision {
    #[serde(default)]
    pub action: ProxyOverrideAction,
    #[serde(default)]
    pub proxy_uri: Option<String>,
    #[serde(default)]
    pub isolate_all_subresources: bool,
    #[serde(default)]
    pub reason: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AdBlockCheckEvent {
    pub url: String,
    pub source_url: String,
    #[serde(default)]
    pub resource_type: String,
    #[serde(default)]
    pub currently_blocked: bool,
    #[serde(default)]
    pub current_engine: String,
    #[serde(default)]
    pub is_incognito: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AdBlockOverrideAction {
    #[default]
    Pass,
    ForceBlock,
    ForceAllow,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AdBlockOverrideDecision {
    #[serde(default)]
    pub action: AdBlockOverrideAction,
    #[serde(default)]
    pub reason: Option<String>,
    #[serde(default)]
    pub rule: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CleanUrlEvent {
    pub url: String,
    #[serde(default)]
    pub is_incognito: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CleanUrlDecision {
    #[serde(default)]
    pub url: Option<String>,
    #[serde(default)]
    pub removed_params: Vec<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FingerprintEvent {
    #[serde(default)]
    pub is_incognito: bool,
    #[serde(default)]
    pub desktop_mode: bool,
    #[serde(default)]
    pub user_agent: String,
    #[serde(default)]
    pub accept_language: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FingerprintPatch {
    #[serde(default)]
    pub extra_js: String,
    #[serde(default)]
    pub do_not_track: Option<String>,
    #[serde(default)]
    pub custom_user_agent: Option<String>,
    #[serde(default)]
    pub accept_language: Option<String>,
    #[serde(default)]
    pub extra_headers: BTreeMap<String, String>,
}
