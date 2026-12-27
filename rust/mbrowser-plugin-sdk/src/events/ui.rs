use super::{HostCommand, PageActionBundle};
use serde::{Deserialize, Serialize};
use serde_json::Value;

// --- Declarative UI Hooks ---

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UiRenderRequest {
    #[serde(default)]
    pub active_url: String,
    #[serde(default)]
    pub active_title: String,
    #[serde(default)]
    pub is_incognito: bool,
    #[serde(default)]
    pub lang: String,
    #[serde(default)]
    pub is_dark_theme: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginMenuItemDto {
    pub plugin_id: String,
    pub action_id: String,
    pub label: String,
    #[serde(default)]
    pub label_ru: String,
    #[serde(default)]
    pub subtitle: String,
    #[serde(default)]
    pub subtitle_ru: String,
    #[serde(default)]
    pub icon: String,
    #[serde(default)]
    pub badge: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginWidgetCardDto {
    pub plugin_id: String,
    pub widget_id: String,
    pub title: String,
    #[serde(default)]
    pub title_ru: String,
    #[serde(default)]
    pub body: String,
    #[serde(default)]
    pub body_ru: String,
    #[serde(default)]
    pub badge: String,
    #[serde(default)]
    pub action_id: String,
    #[serde(default)]
    pub action_label: String,
    #[serde(default)]
    pub action_label_ru: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginThemeOverrideDto {
    #[serde(default)]
    pub accent_color_hex: String,
    #[serde(default)]
    pub plugin_id: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginProxyRuleDto {
    pub domain_pattern: String,
    pub proxy_uri: String,
    #[serde(default)]
    pub proxy_all_subresources: bool,
    #[serde(default)]
    pub plugin_id: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UiContributionSnapshot {
    #[serde(default)]
    pub menu_items: Vec<PluginMenuItemDto>,
    #[serde(default)]
    pub widgets: Vec<PluginWidgetCardDto>,
    #[serde(default)]
    pub theme_override: Option<PluginThemeOverrideDto>,
    #[serde(default)]
    pub extra_cosmetic_css: String,
    #[serde(default)]
    pub proxy_rules: Vec<PluginProxyRuleDto>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UiActionEvent {
    pub action_id: String,
    #[serde(default)]
    pub payload_json: String,
    #[serde(default)]
    pub tab_id: String,
    #[serde(default)]
    pub active_url: String,
    #[serde(default)]
    pub active_title: String,
    #[serde(default)]
    pub is_incognito: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UiActionResult {
    #[serde(default)]
    pub toast: Option<String>,
    #[serde(default)]
    pub toast_tone: String,
    #[serde(default)]
    pub commands: Vec<HostCommand>,
    #[serde(default)]
    pub dom_patch: Option<PageActionBundle>,
    #[serde(default)]
    pub refresh_ui: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SettingsChangedEvent {
    #[serde(default)]
    pub settings: Value,
}
