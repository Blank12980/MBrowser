use serde::{Deserialize, Serialize};
use serde_json::Value;

/// Current binary/JSON plugin ABI and API contract version.
pub const PLUGIN_API_VERSION: u32 = 2;

pub const HOOK_BEFORE_REQUEST: u64 = 1 << 0;
pub const HOOK_RESPONSE_HEADERS: u64 = 1 << 1;
pub const HOOK_RESOLVE_PROXY: u64 = 1 << 2;
pub const HOOK_ADBLOCK_CHECK: u64 = 1 << 3;
pub const HOOK_CLEAN_URL: u64 = 1 << 4;
pub const HOOK_FINGERPRINT_POLICY: u64 = 1 << 5;
pub const HOOK_BEFORE_NAVIGATE: u64 = 1 << 6;
pub const HOOK_PAGE_EVENT: u64 = 1 << 7;
pub const HOOK_TAB_EVENT: u64 = 1 << 8;
pub const HOOK_DOWNLOAD_INTERCEPT: u64 = 1 << 9;
pub const HOOK_AI_PROMPT: u64 = 1 << 10;
pub const HOOK_AI_RESPONSE: u64 = 1 << 11;
pub const HOOK_AI_TOOL_CALL: u64 = 1 << 12;
pub const HOOK_TRANSLATE_BLOCKS: u64 = 1 << 13;
pub const HOOK_DOCUMENT_TEXT: u64 = 1 << 14;
pub const HOOK_UI_RENDER: u64 = 1 << 15;
pub const HOOK_UI_ACTION: u64 = 1 << 16;
pub const HOOK_SETTINGS_CHANGED: u64 = 1 << 17;
pub const HOOK_AI_MODEL_CATALOG: u64 = 1 << 18;
pub const HOOK_AI_ROUTE_SELECT: u64 = 1 << 19;
pub const HOOK_AI_LIST_TOOLS: u64 = 1 << 20;
pub const HOOK_AI_TRANSPORT_RESOLVE: u64 = 1 << 21;
pub const HOOK_AI_TOOL_INTERCEPT: u64 = 1 << 22;

/// All supported plugin hook points across MBrowser subsystems.
/// Integer discriminants are stable across the WASM ABI and Kotlin JNI bridge.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
#[repr(i32)]
pub enum PluginHookKind {
    BeforeRequest = 1,
    ResponseHeaders = 2,
    ResolveProxy = 3,
    AdblockCheck = 4,
    CleanUrl = 5,
    FingerprintPolicy = 6,
    BeforeNavigate = 7,
    PageEvent = 8,
    TabEvent = 9,
    DownloadIntercept = 10,
    AiPrompt = 11,
    AiResponse = 12,
    AiToolCall = 13,
    TranslateBlocks = 14,
    DocumentText = 15,
    UiRender = 16,
    UiAction = 17,
    SettingsChanged = 18,
    AiModelCatalog = 19,
    AiRouteSelect = 20,
    AiListTools = 21,
    AiTransportResolve = 22,
    AiToolIntercept = 23,
}

impl PluginHookKind {
    pub const ALL: &'static [PluginHookKind] = &[
        Self::BeforeRequest,
        Self::ResponseHeaders,
        Self::ResolveProxy,
        Self::AdblockCheck,
        Self::CleanUrl,
        Self::FingerprintPolicy,
        Self::BeforeNavigate,
        Self::PageEvent,
        Self::TabEvent,
        Self::DownloadIntercept,
        Self::AiPrompt,
        Self::AiResponse,
        Self::AiToolCall,
        Self::TranslateBlocks,
        Self::DocumentText,
        Self::UiRender,
        Self::UiAction,
        Self::SettingsChanged,
        Self::AiModelCatalog,
        Self::AiRouteSelect,
        Self::AiListTools,
        Self::AiTransportResolve,
        Self::AiToolIntercept,
    ];

    pub fn from_i32(id: i32) -> Option<Self> {
        match id {
            1 => Some(Self::BeforeRequest),
            2 => Some(Self::ResponseHeaders),
            3 => Some(Self::ResolveProxy),
            4 => Some(Self::AdblockCheck),
            5 => Some(Self::CleanUrl),
            6 => Some(Self::FingerprintPolicy),
            7 => Some(Self::BeforeNavigate),
            8 => Some(Self::PageEvent),
            9 => Some(Self::TabEvent),
            10 => Some(Self::DownloadIntercept),
            11 => Some(Self::AiPrompt),
            12 => Some(Self::AiResponse),
            13 => Some(Self::AiToolCall),
            14 => Some(Self::TranslateBlocks),
            15 => Some(Self::DocumentText),
            16 => Some(Self::UiRender),
            17 => Some(Self::UiAction),
            18 => Some(Self::SettingsChanged),
            19 => Some(Self::AiModelCatalog),
            20 => Some(Self::AiRouteSelect),
            21 => Some(Self::AiListTools),
            22 => Some(Self::AiTransportResolve),
            23 => Some(Self::AiToolIntercept),
            _ => None,
        }
    }

    pub fn from_wire_name(name: &str) -> Option<Self> {
        match name.trim() {
            "before_request" => Some(Self::BeforeRequest),
            "response_headers" => Some(Self::ResponseHeaders),
            "resolve_proxy" => Some(Self::ResolveProxy),
            "adblock_check" => Some(Self::AdblockCheck),
            "clean_url" => Some(Self::CleanUrl),
            "fingerprint_policy" => Some(Self::FingerprintPolicy),
            "before_navigate" => Some(Self::BeforeNavigate),
            "page_event" => Some(Self::PageEvent),
            "tab_event" => Some(Self::TabEvent),
            "download_intercept" => Some(Self::DownloadIntercept),
            "ai_prompt" => Some(Self::AiPrompt),
            "ai_response" => Some(Self::AiResponse),
            "ai_tool_call" => Some(Self::AiToolCall),
            "translate_blocks" => Some(Self::TranslateBlocks),
            "document_text" => Some(Self::DocumentText),
            "ui_render" => Some(Self::UiRender),
            "ui_action" => Some(Self::UiAction),
            "settings_changed" => Some(Self::SettingsChanged),
            "ai_model_catalog" => Some(Self::AiModelCatalog),
            "ai_route_select" => Some(Self::AiRouteSelect),
            "ai_list_tools" => Some(Self::AiListTools),
            "ai_transport_resolve" => Some(Self::AiTransportResolve),
            "ai_tool_intercept" => Some(Self::AiToolIntercept),
            _ => None,
        }
    }

    pub fn id(self) -> i32 {
        self as i32
    }

    pub fn bit(self) -> u64 {
        match self {
            Self::BeforeRequest => HOOK_BEFORE_REQUEST,
            Self::ResponseHeaders => HOOK_RESPONSE_HEADERS,
            Self::ResolveProxy => HOOK_RESOLVE_PROXY,
            Self::AdblockCheck => HOOK_ADBLOCK_CHECK,
            Self::CleanUrl => HOOK_CLEAN_URL,
            Self::FingerprintPolicy => HOOK_FINGERPRINT_POLICY,
            Self::BeforeNavigate => HOOK_BEFORE_NAVIGATE,
            Self::PageEvent => HOOK_PAGE_EVENT,
            Self::TabEvent => HOOK_TAB_EVENT,
            Self::DownloadIntercept => HOOK_DOWNLOAD_INTERCEPT,
            Self::AiPrompt => HOOK_AI_PROMPT,
            Self::AiResponse => HOOK_AI_RESPONSE,
            Self::AiToolCall => HOOK_AI_TOOL_CALL,
            Self::TranslateBlocks => HOOK_TRANSLATE_BLOCKS,
            Self::DocumentText => HOOK_DOCUMENT_TEXT,
            Self::UiRender => HOOK_UI_RENDER,
            Self::UiAction => HOOK_UI_ACTION,
            Self::SettingsChanged => HOOK_SETTINGS_CHANGED,
            Self::AiModelCatalog => HOOK_AI_MODEL_CATALOG,
            Self::AiRouteSelect => HOOK_AI_ROUTE_SELECT,
            Self::AiListTools => HOOK_AI_LIST_TOOLS,
            Self::AiTransportResolve => HOOK_AI_TRANSPORT_RESOLVE,
            Self::AiToolIntercept => HOOK_AI_TOOL_INTERCEPT,
        }
    }

    /// Capabilities that satisfy executing this hook. Returning an empty slice means
    /// the hook is always allowed when the plugin is enabled.
    pub fn required_capabilities(self) -> &'static [PluginCapability] {
        match self {
            Self::BeforeRequest => &[
                PluginCapability::NetworkIntercept,
                PluginCapability::NetworkHeaders,
            ],
            Self::ResponseHeaders => &[PluginCapability::NetworkHeaders],
            Self::ResolveProxy => &[PluginCapability::ProxyOverride],
            Self::AdblockCheck => &[PluginCapability::AdblockOverride],
            Self::CleanUrl => &[PluginCapability::NetworkIntercept],
            Self::FingerprintPolicy => &[PluginCapability::FingerprintOverride],
            Self::BeforeNavigate => &[PluginCapability::NavigationIntercept],
            Self::PageEvent => &[
                PluginCapability::DomRead,
                PluginCapability::DomWrite,
                PluginCapability::DomJs,
            ],
            Self::TabEvent => &[PluginCapability::TabsRead, PluginCapability::TabsWrite],
            Self::DownloadIntercept => &[PluginCapability::DownloadsIntercept],
            Self::AiPrompt | Self::AiResponse => &[PluginCapability::AiHooks],
            Self::AiToolCall | Self::AiListTools => &[PluginCapability::AiTools],
            Self::AiModelCatalog => &[PluginCapability::AiModels],
            Self::AiRouteSelect => &[PluginCapability::AiRouting],
            Self::AiTransportResolve => &[PluginCapability::AiTransport],
            Self::AiToolIntercept => &[PluginCapability::AiTools, PluginCapability::AiHooks],
            Self::TranslateBlocks => &[PluginCapability::TranslationHooks],
            Self::DocumentText => &[PluginCapability::DocumentsHooks],
            Self::UiRender | Self::UiAction => &[
                PluginCapability::UiMenu,
                PluginCapability::UiSettings,
                PluginCapability::UiTheme,
                PluginCapability::UiWidgets,
            ],
            Self::SettingsChanged => &[],
        }
    }

    /// When true, all capabilities returned by `required_capabilities` must be granted.
    pub fn requires_all_capabilities(self) -> bool {
        matches!(self, Self::AiToolIntercept)
    }
}

/// Risk level shown to users during installation and permission review.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum CapabilityRisk {
    Standard,
    Elevated,
    High,
}

/// Granular capabilities controlling every host hook, query, and command.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
pub enum PluginCapability {
    #[serde(rename = "network.intercept")]
    NetworkIntercept,
    #[serde(rename = "network.headers")]
    NetworkHeaders,
    #[serde(rename = "proxy.override")]
    ProxyOverride,
    #[serde(rename = "adblock.override")]
    AdblockOverride,
    #[serde(rename = "fingerprint.override")]
    FingerprintOverride,
    #[serde(rename = "dom.read")]
    DomRead,
    #[serde(rename = "dom.write")]
    DomWrite,
    #[serde(rename = "dom.js")]
    DomJs,
    #[serde(rename = "navigation.intercept")]
    NavigationIntercept,
    #[serde(rename = "tabs.read")]
    TabsRead,
    #[serde(rename = "tabs.write")]
    TabsWrite,
    #[serde(rename = "bookmarks.read")]
    BookmarksRead,
    #[serde(rename = "bookmarks.write")]
    BookmarksWrite,
    #[serde(rename = "downloads.intercept")]
    DownloadsIntercept,
    #[serde(rename = "settings.read")]
    SettingsRead,
    #[serde(rename = "settings.write")]
    SettingsWrite,
    #[serde(rename = "ai.hooks")]
    AiHooks,
    #[serde(rename = "ai.tools")]
    AiTools,
    #[serde(rename = "ai.models")]
    AiModels,
    #[serde(rename = "ai.routing")]
    AiRouting,
    #[serde(rename = "ai.transport")]
    AiTransport,
    #[serde(rename = "translation.hooks")]
    TranslationHooks,
    #[serde(rename = "documents.hooks")]
    DocumentsHooks,
    #[serde(rename = "ui.menu")]
    UiMenu,
    #[serde(rename = "ui.settings")]
    UiSettings,
    #[serde(rename = "ui.theme")]
    UiTheme,
    #[serde(rename = "ui.widgets")]
    UiWidgets,
    #[serde(rename = "storage.kv")]
    StorageKv,
    #[serde(rename = "http.fetch")]
    HttpFetch,
}

impl PluginCapability {
    pub const ALL: &'static [PluginCapability] = &[
        Self::NetworkIntercept,
        Self::NetworkHeaders,
        Self::ProxyOverride,
        Self::AdblockOverride,
        Self::FingerprintOverride,
        Self::DomRead,
        Self::DomWrite,
        Self::DomJs,
        Self::NavigationIntercept,
        Self::TabsRead,
        Self::TabsWrite,
        Self::BookmarksRead,
        Self::BookmarksWrite,
        Self::DownloadsIntercept,
        Self::SettingsRead,
        Self::SettingsWrite,
        Self::AiHooks,
        Self::AiTools,
        Self::AiModels,
        Self::AiRouting,
        Self::AiTransport,
        Self::TranslationHooks,
        Self::DocumentsHooks,
        Self::UiMenu,
        Self::UiSettings,
        Self::UiTheme,
        Self::UiWidgets,
        Self::StorageKv,
        Self::HttpFetch,
    ];

    pub fn wire_name(self) -> &'static str {
        match self {
            Self::NetworkIntercept => "network.intercept",
            Self::NetworkHeaders => "network.headers",
            Self::ProxyOverride => "proxy.override",
            Self::AdblockOverride => "adblock.override",
            Self::FingerprintOverride => "fingerprint.override",
            Self::DomRead => "dom.read",
            Self::DomWrite => "dom.write",
            Self::DomJs => "dom.js",
            Self::NavigationIntercept => "navigation.intercept",
            Self::TabsRead => "tabs.read",
            Self::TabsWrite => "tabs.write",
            Self::BookmarksRead => "bookmarks.read",
            Self::BookmarksWrite => "bookmarks.write",
            Self::DownloadsIntercept => "downloads.intercept",
            Self::SettingsRead => "settings.read",
            Self::SettingsWrite => "settings.write",
            Self::AiHooks => "ai.hooks",
            Self::AiTools => "ai.tools",
            Self::AiModels => "ai.models",
            Self::AiRouting => "ai.routing",
            Self::AiTransport => "ai.transport",
            Self::TranslationHooks => "translation.hooks",
            Self::DocumentsHooks => "documents.hooks",
            Self::UiMenu => "ui.menu",
            Self::UiSettings => "ui.settings",
            Self::UiTheme => "ui.theme",
            Self::UiWidgets => "ui.widgets",
            Self::StorageKv => "storage.kv",
            Self::HttpFetch => "http.fetch",
        }
    }

    pub fn risk_tier(self) -> CapabilityRisk {
        match self {
            Self::NetworkIntercept
            | Self::NetworkHeaders
            | Self::ProxyOverride
            | Self::DomJs
            | Self::HttpFetch
            | Self::FingerprintOverride
            | Self::AiTransport => CapabilityRisk::High,
            Self::AdblockOverride
            | Self::DomRead
            | Self::DomWrite
            | Self::NavigationIntercept
            | Self::TabsWrite
            | Self::BookmarksWrite
            | Self::DownloadsIntercept
            | Self::SettingsWrite
            | Self::AiHooks
            | Self::AiTools
            | Self::AiModels
            | Self::AiRouting
            | Self::TranslationHooks
            | Self::DocumentsHooks => CapabilityRisk::Elevated,
            Self::TabsRead
            | Self::BookmarksRead
            | Self::SettingsRead
            | Self::UiMenu
            | Self::UiSettings
            | Self::UiTheme
            | Self::UiWidgets
            | Self::StorageKv => CapabilityRisk::Standard,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum PluginSettingKind {
    Toggle,
    Text,
    MultilineText,
    Number,
    Select,
    ActionButton,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SettingSelectOption {
    pub value: String,
    pub label: String,
    #[serde(default)]
    pub label_ru: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginSettingField {
    pub key: String,
    pub label: String,
    #[serde(default)]
    pub label_ru: String,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub description_ru: String,
    pub kind: PluginSettingKind,
    #[serde(default)]
    pub default_value: Value,
    #[serde(default)]
    pub options: Vec<SettingSelectOption>,
    #[serde(default)]
    pub min: Option<f64>,
    #[serde(default)]
    pub max: Option<f64>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginAiToolDecl {
    pub name: String,
    pub description: String,
    #[serde(default = "default_tool_schema")]
    pub parameters_schema: Value,
}

fn default_tool_schema() -> Value {
    serde_json::json!({
        "type": "object",
        "properties": {},
        "additionalProperties": false
    })
}

fn default_priority() -> i32 {
    100
}

fn default_api_version() -> u32 {
    PLUGIN_API_VERSION
}

/// Plugin metadata, declared capabilities, hook subscriptions, settings UI schema, and AI tools.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginManifest {
    pub id: String,
    pub name: String,
    pub version: String,
    #[serde(default = "default_api_version")]
    pub api_version: u32,
    #[serde(default)]
    pub author: String,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub description_ru: String,
    #[serde(default)]
    pub homepage: String,
    #[serde(default)]
    pub min_mbrowser_version: String,
    #[serde(default = "default_priority")]
    pub default_priority: i32,
    #[serde(default)]
    pub capabilities: Vec<PluginCapability>,
    #[serde(default)]
    pub hooks: Vec<PluginHookKind>,
    #[serde(default)]
    pub settings_schema: Vec<PluginSettingField>,
    #[serde(default)]
    pub ai_tools: Vec<PluginAiToolDecl>,
    #[serde(default)]
    pub memory_limit_mb: Option<u32>,
    #[serde(default)]
    pub fuel_limit: Option<u64>,
}

impl PluginManifest {
    pub fn hook_mask(&self) -> u64 {
        self.hooks.iter().fold(0u64, |acc, h| acc | h.bit())
    }
}
