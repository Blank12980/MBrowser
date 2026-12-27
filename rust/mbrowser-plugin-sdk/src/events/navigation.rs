use super::HostCommand;
use serde::{Deserialize, Serialize};

// --- Navigation, DOM, Tabs & Downloads Hooks ---

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NavigationEvent {
    pub input: String,
    #[serde(default)]
    pub tab_id: String,
    #[serde(default)]
    pub is_incognito: bool,
    #[serde(default)]
    pub source: String,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum NavigationAction {
    #[default]
    Allow,
    Cancel,
    RewriteUrl,
    OpenNewTab,
    SearchQuery,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NavigationDecision {
    #[serde(default)]
    pub action: NavigationAction,
    #[serde(default)]
    pub url: Option<String>,
    #[serde(default)]
    pub query: Option<String>,
    #[serde(default)]
    pub incognito: bool,
    #[serde(default)]
    pub banner: Option<String>,
    #[serde(default)]
    pub commands: Vec<HostCommand>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PageLifecycleEvent {
    pub stage: String,
    #[serde(default)]
    pub tab_id: String,
    #[serde(default)]
    pub url: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub host: String,
    #[serde(default)]
    pub is_incognito: bool,
    #[serde(default)]
    pub selection_text: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PageActionBundle {
    #[serde(default)]
    pub css: String,
    #[serde(default)]
    pub banner: String,
    #[serde(default)]
    pub dom_ops_json: String,
    #[serde(default)]
    pub js: String,
    #[serde(default)]
    pub js_owner_plugin_id: Option<String>,
    #[serde(default)]
    pub commands: Vec<HostCommand>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TabEvent {
    pub kind: String,
    #[serde(default)]
    pub tab_id: String,
    #[serde(default)]
    pub url: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub is_incognito: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CommandsResult {
    #[serde(default)]
    pub commands: Vec<HostCommand>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadEvent {
    pub url: String,
    #[serde(default)]
    pub filename_hint: String,
    #[serde(default)]
    pub source_url: String,
    #[serde(default)]
    pub is_incognito: bool,
    #[serde(default)]
    pub expected_bytes: i64,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DownloadAction {
    #[default]
    Allow,
    Block,
    Modify,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadDecision {
    #[serde(default)]
    pub action: DownloadAction,
    #[serde(default)]
    pub url: Option<String>,
    #[serde(default)]
    pub filename: Option<String>,
    #[serde(default)]
    pub reason: Option<String>,
}
