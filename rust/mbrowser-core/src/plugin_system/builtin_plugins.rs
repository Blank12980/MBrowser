use mbrowser_plugin_sdk::{
    AiToolCallEvent, AiToolCallResult, CleanUrlDecision, CleanUrlEvent, MBrowserPlugin,
    PluginAiToolDecl, PluginCapability, PluginContext, PluginHookKind, PluginManifest,
    PluginMenuItemDto, PluginSettingField, PluginSettingKind, PluginWidgetCardDto, UiActionEvent,
    UiActionResult, UiContributionSnapshot, UiRenderRequest, PLUGIN_API_VERSION,
};
use serde_json::json;

pub const BUILTIN_DIAGNOSTICS_ID: &str = "app.mbrowser.builtin.diagnostics";

/// Example compile-time native Rust plugin registered directly in `MBrowserKernel`
/// using the exact same `MBrowserPlugin` trait as dynamic WASM `.mbplugin` packages.
#[derive(Default)]
pub struct CoreDiagnosticsNativePlugin;

impl MBrowserPlugin for CoreDiagnosticsNativePlugin {
    fn manifest(&self) -> PluginManifest {
        PluginManifest {
            id: BUILTIN_DIAGNOSTICS_ID.into(),
            name: "Core Diagnostics (Native Rust)".into(),
            version: "1.0.0".into(),
            api_version: PLUGIN_API_VERSION,
            author: "MBrowser Team".into(),
            description: "Built-in native Rust plugin showcasing zero-overhead SDK hooks, URL counters, Start-Page widget, and AI diagnostics tool.".into(),
            description_ru: "Встроенный нативный Rust-плагин: счётчики очистки URL, виджет на стартовой, пункт меню и инструмент ИИ-агента.".into(),
            homepage: "https://github.com/Blank12980/MBrowser".into(),
            min_mbrowser_version: "1.4.4".into(),
            default_priority: 900,
            capabilities: vec![
                PluginCapability::NetworkIntercept,
                PluginCapability::AiTools,
                PluginCapability::UiMenu,
                PluginCapability::UiWidgets,
                PluginCapability::UiSettings,
                PluginCapability::StorageKv,
            ],
            hooks: vec![
                PluginHookKind::CleanUrl,
                PluginHookKind::AiToolCall,
                PluginHookKind::UiRender,
                PluginHookKind::UiAction,
            ],
            settings_schema: vec![PluginSettingField {
                key: "show_widget".into(),
                label: "Show Start-Page diagnostics card".into(),
                label_ru: "Показывать виджет на стартовой".into(),
                description: "Displays URL cleaning stats from the native Rust plugin.".into(),
                description_ru: "Показывает статистику очищенных URL от нативного Rust-плагина.".into(),
                kind: PluginSettingKind::Toggle,
                default_value: json!(true),
                options: Vec::new(),
                min: None,
                max: None,
            }],
            ai_tools: vec![PluginAiToolDecl {
                name: "native_diagnostics_summary".into(),
                description: "Returns counters recorded by the built-in native Rust diagnostics plugin.".into(),
                parameters_schema: json!({
                    "type": "object",
                    "properties": {},
                    "additionalProperties": false
                }),
            }],
            memory_limit_mb: None,
            fuel_limit: None,
        }
    }

    fn on_clean_url(&mut self, ctx: &PluginContext<'_>, event: &CleanUrlEvent) -> CleanUrlDecision {
        let count = ctx.kv_inc_u64("urls_seen");
        if count % 25 == 0 {
            ctx.log_info(&format!("Inspected {count} URLs (latest url len={})", event.url.len()));
        }
        CleanUrlDecision::default()
    }

    fn on_ai_tool_call(
        &mut self,
        ctx: &PluginContext<'_>,
        event: &AiToolCallEvent,
    ) -> AiToolCallResult {
        if event.tool_name != "native_diagnostics_summary" {
            return AiToolCallResult {
                ok: false,
                output: String::new(),
                error: Some(format!("Unsupported tool: {}", event.tool_name)),
                commands: Vec::new(),
            };
        }
        let seen = ctx.kv_get_u64("urls_seen");
        let clicks = ctx.kv_get_u64("menu_clicks");
        AiToolCallResult {
            ok: true,
            output: json!({
                "plugin": BUILTIN_DIAGNOSTICS_ID,
                "runtime": "native",
                "urlsSeen": seen,
                "menuClicks": clicks,
                "timestampMs": ctx.now_ms(),
            })
            .to_string(),
            error: None,
            commands: Vec::new(),
        }
    }

    fn on_ui_render(
        &mut self,
        ctx: &PluginContext<'_>,
        _event: &UiRenderRequest,
    ) -> UiContributionSnapshot {
        let seen = ctx.kv_get_u64("urls_seen");
        let mut widgets = Vec::new();
        if ctx.setting_bool("show_widget", true) {
            widgets.push(PluginWidgetCardDto {
                plugin_id: BUILTIN_DIAGNOSTICS_ID.into(),
                widget_id: "native-diag-card".into(),
                title: "Native Rust Plugin".into(),
                title_ru: "Нативный Rust-плагин".into(),
                body: format!("URLs inspected: {seen}"),
                body_ru: format!("Проверено URL: {seen}"),
                badge: "NATIVE".into(),
                action_id: "reset_stats".into(),
                action_label: "Reset counters".into(),
                action_label_ru: "Сбросить счётчики".into(),
            });
        }
        UiContributionSnapshot {
            menu_items: vec![PluginMenuItemDto {
                plugin_id: BUILTIN_DIAGNOSTICS_ID.into(),
                action_id: "show_stats".into(),
                label: "Native plugin stats".into(),
                label_ru: "Статистика Rust-плагина".into(),
                subtitle: format!("{seen} URLs inspected"),
                subtitle_ru: format!("Проверено URL: {seen}"),
                icon: "shield".into(),
                badge: "RS".into(),
            }],
            widgets,
            theme_override: None,
            extra_cosmetic_css: String::new(),
            proxy_rules: Vec::new(),
        }
    }

    fn on_ui_action(&mut self, ctx: &PluginContext<'_>, event: &UiActionEvent) -> UiActionResult {
        match event.action_id.as_str() {
            "reset_stats" => {
                ctx.kv_set("urls_seen", "0");
                ctx.kv_set("menu_clicks", "0");
                ctx.log_info("Counters reset by user");
                UiActionResult {
                    toast: Some("Native plugin counters reset".into()),
                    toast_tone: "positive".into(),
                    commands: Vec::new(),
                    dom_patch: None,
                    refresh_ui: true,
                }
            }
            "show_stats" => {
                ctx.kv_inc_u64("menu_clicks");
                let seen = ctx.kv_get_u64("urls_seen");
                UiActionResult {
                    toast: Some(format!("Native Rust plugin inspected {seen} URLs")),
                    toast_tone: "neutral".into(),
                    commands: Vec::new(),
                    dom_patch: None,
                    refresh_ui: true,
                }
            }
            _ => UiActionResult::default(),
        }
    }
}

pub fn builtin_native_plugins() -> Vec<Box<dyn MBrowserPlugin>> {
    vec![Box::new(CoreDiagnosticsNativePlugin)]
}
