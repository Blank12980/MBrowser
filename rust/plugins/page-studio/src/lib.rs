use mbrowser_plugin_sdk::{
    export_plugin, CommandsResult, HostCommand, MBrowserPlugin, NavigationAction,
    NavigationDecision, NavigationEvent, PageActionBundle, PageLifecycleEvent, PluginCapability,
    PluginContext, PluginHookKind, PluginManifest, PluginMenuItemDto, PluginSettingField,
    PluginSettingKind, PluginThemeOverrideDto, PluginWidgetCardDto, SettingsChangedEvent,
    TabEvent, UiActionEvent, UiActionResult, UiContributionSnapshot, UiRenderRequest,
    PLUGIN_API_VERSION,
};
use serde_json::json;

pub const PLUGIN_ID: &str = "app.mbrowser.plugin.page-studio";

#[derive(Default)]
pub struct PageStudioPlugin;

impl PageStudioPlugin {
    fn encode_query(q: &str) -> String {
        let mut out = String::with_capacity(q.len() * 2);
        for b in q.bytes() {
            match b {
                b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                    out.push(b as char);
                }
                b' ' => out.push('+'),
                _ => out.push_str(&format!("%{b:02X}")),
            }
        }
        out
    }

    fn focus_css() -> &'static str {
        "body { max-width: 760px !important; margin-left: auto !important; margin-right: auto !important; line-height: 1.65 !important; }"
    }
}

impl MBrowserPlugin for PageStudioPlugin {
    fn manifest(&self) -> PluginManifest {
        PluginManifest {
            id: PLUGIN_ID.into(),
            name: "Page Studio".into(),
            version: "1.0.0".into(),
            api_version: PLUGIN_API_VERSION,
            author: "MBrowser Team".into(),
            description: "Omnibox bang shortcuts (!rs, !gh, !w), reading-comfort focus CSS, Start-Page widget, menu actions, and optional accent theme override.".into(),
            description_ru: "Быстрые команды в адресной строке (!rs, !gh, !w), фокус-CSS для чтения, виджет на стартовой, пункты меню и опциональный акцент темы.".into(),
            homepage: "https://github.com/Blank12980/MBrowser".into(),
            min_mbrowser_version: "1.4.4".into(),
            default_priority: 80,
            capabilities: vec![
                PluginCapability::NavigationIntercept,
                PluginCapability::DomWrite,
                PluginCapability::TabsRead,
                PluginCapability::TabsWrite,
                PluginCapability::UiMenu,
                PluginCapability::UiSettings,
                PluginCapability::UiTheme,
                PluginCapability::UiWidgets,
                PluginCapability::SettingsWrite,
                PluginCapability::StorageKv,
            ],
            hooks: vec![
                PluginHookKind::BeforeNavigate,
                PluginHookKind::PageEvent,
                PluginHookKind::TabEvent,
                PluginHookKind::UiRender,
                PluginHookKind::UiAction,
                PluginHookKind::SettingsChanged,
            ],
            settings_schema: vec![
                PluginSettingField {
                    key: "enable_bangs".into(),
                    label: "Enable omnibox !bang shortcuts".into(),
                    label_ru: "Включить команды !bang в адресной строке".into(),
                    description: "Supports !rs, !gh, !w, and custom bang below.".into(),
                    description_ru: "Поддерживает !rs, !gh, !w и пользовательскую команду ниже.".into(),
                    kind: PluginSettingKind::Toggle,
                    default_value: json!(true),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "auto_focus_css".into(),
                    label: "Auto-apply reading focus CSS".into(),
                    label_ru: "Автоматически применять фокус-CSS".into(),
                    description: "Applies narrow comfortable reading width on loaded pages.".into(),
                    description_ru: "Ограничивает ширину колонки для комфортного чтения.".into(),
                    kind: PluginSettingKind::Toggle,
                    default_value: json!(false),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "custom_bang".into(),
                    label: "Custom bang keyword".into(),
                    label_ru: "Пользовательская команда".into(),
                    description: "Example: !mdn".into(),
                    description_ru: "Например: !mdn".into(),
                    kind: PluginSettingKind::Text,
                    default_value: json!("!mdn"),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "custom_bang_url".into(),
                    label: "Custom bang URL template".into(),
                    label_ru: "Шаблон URL команды".into(),
                    description: "Use {query} placeholder.".into(),
                    description_ru: "Используйте подстановку {query}.".into(),
                    kind: PluginSettingKind::Text,
                    default_value: json!("https://developer.mozilla.org/en-US/search?q={query}"),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "accent_override".into(),
                    label: "Theme accent override (HEX)".into(),
                    label_ru: "Акцент темы (HEX)".into(),
                    description: "Leave empty to keep browser theme accent (e.g. #2B6E5C).".into(),
                    description_ru: "Оставьте пустым для стандартного акцента (напр. #2B6E5C).".into(),
                    kind: PluginSettingKind::Text,
                    default_value: json!(""),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
            ],
            ai_tools: Vec::new(),
            memory_limit_mb: Some(8),
            fuel_limit: Some(2_000_000),
        }
    }

    fn on_before_navigate(
        &mut self,
        ctx: &PluginContext<'_>,
        event: &NavigationEvent,
    ) -> NavigationDecision {
        if !ctx.setting_bool("enable_bangs", true) {
            return NavigationDecision::default();
        }
        let trimmed = event.input.trim();
        let Some((prefix, rest)) = trimmed.split_once(' ') else {
            return NavigationDecision::default();
        };
        let query = rest.trim();
        if query.is_empty() {
            return NavigationDecision::default();
        }
        let enc = Self::encode_query(query);
        let custom_bang = ctx.setting_str("custom_bang", "!mdn").trim().to_ascii_lowercase();
        let custom_tpl = ctx.setting_str(
            "custom_bang_url",
            "https://developer.mozilla.org/en-US/search?q={query}",
        );
        let target = match prefix.to_ascii_lowercase().as_str() {
            "!rs" => Some(format!("https://docs.rs/releases/search?query={enc}")),
            "!gh" => Some(format!("https://github.com/search?q={enc}")),
            "!w" => Some(format!("https://en.wikipedia.org/w/index.php?search={enc}")),
            other
                if !custom_bang.is_empty()
                    && other == custom_bang
                    && custom_tpl.contains("{query}")
                    && (custom_tpl.to_ascii_lowercase().starts_with("https://")
                        || custom_tpl.to_ascii_lowercase().starts_with("http://")) =>
            {
                Some(custom_tpl.replace("{query}", &enc))
            }
            _ => None,
        };
        if let Some(url) = target {
            ctx.kv_inc_u64("bang_uses");
            ctx.log_info(&format!("Rewrote {prefix} shortcut"));
            NavigationDecision {
                action: NavigationAction::RewriteUrl,
                url: Some(url),
                banner: Some(format!("Page Studio: {prefix}")),
                ..Default::default()
            }
        } else {
            NavigationDecision::default()
        }
    }

    fn on_page_event(
        &mut self,
        ctx: &PluginContext<'_>,
        event: &PageLifecycleEvent,
    ) -> PageActionBundle {
        if event.stage == "loaded" && ctx.setting_bool("auto_focus_css", false) {
            ctx.kv_inc_u64("focus_applied");
            return PageActionBundle {
                css: Self::focus_css().into(),
                banner: "Page Studio focus layout".into(),
                ..Default::default()
            };
        }
        PageActionBundle::default()
    }

    fn on_tab_event(&mut self, ctx: &PluginContext<'_>, event: &TabEvent) -> CommandsResult {
        if event.kind == "created" {
            ctx.kv_inc_u64("tabs_created");
        }
        CommandsResult::default()
    }

    fn on_ui_render(
        &mut self,
        ctx: &PluginContext<'_>,
        _event: &UiRenderRequest,
    ) -> UiContributionSnapshot {
        let bangs = ctx.kv_get_u64("bang_uses");
        let tabs = ctx.kv_get_u64("tabs_created");
        let accent = ctx.setting_str("accent_override", "").trim().to_string();
        let valid_hex = accent.len() == 7
            && accent.starts_with('#')
            && accent.as_bytes()[1..].iter().all(u8::is_ascii_hexdigit);
        let theme_override = valid_hex.then(|| PluginThemeOverrideDto {
            accent_color_hex: accent,
            plugin_id: PLUGIN_ID.into(),
        });
        UiContributionSnapshot {
            menu_items: vec![
                PluginMenuItemDto {
                    plugin_id: PLUGIN_ID.into(),
                    action_id: "apply_focus_css".into(),
                    label: "Apply reading focus CSS".into(),
                    label_ru: "Применить фокус-CSS для чтения".into(),
                    subtitle: "Comfortable centered column".into(),
                    subtitle_ru: "Удобная узкая колонка по центру".into(),
                    icon: "reader".into(),
                    badge: "CSS".into(),
                },
                PluginMenuItemDto {
                    plugin_id: PLUGIN_ID.into(),
                    action_id: "open_rust_docs".into(),
                    label: "Open Rust docs".into(),
                    label_ru: "Открыть документацию Rust".into(),
                    subtitle: "docs.rs in a new tab".into(),
                    subtitle_ru: "docs.rs в новой вкладке".into(),
                    icon: "book".into(),
                    badge: "".into(),
                },
            ],
            widgets: vec![PluginWidgetCardDto {
                plugin_id: PLUGIN_ID.into(),
                widget_id: "bang-cheatsheet".into(),
                title: "Page Studio".into(),
                title_ru: "Page Studio".into(),
                body: format!("Try !rs, !gh, !w · Shortcuts used: {bangs} · Tabs: {tabs}"),
                body_ru: format!("Попробуйте !rs, !gh, !w · Команд: {bangs} · Вкладок: {tabs}"),
                badge: "WASM".into(),
                action_id: "open_rust_docs".into(),
                action_label: "Open docs.rs".into(),
                action_label_ru: "Открыть docs.rs".into(),
            }],
            theme_override,
            extra_cosmetic_css: String::new(),
            proxy_rules: Vec::new(),
        }
    }

    fn on_ui_action(&mut self, ctx: &PluginContext<'_>, event: &UiActionEvent) -> UiActionResult {
        match event.action_id.as_str() {
            "apply_focus_css" => {
                ctx.kv_inc_u64("focus_applied");
                UiActionResult {
                    toast: Some("Reading focus CSS applied".into()),
                    toast_tone: "positive".into(),
                    commands: Vec::new(),
                    dom_patch: Some(PageActionBundle {
                        css: Self::focus_css().into(),
                        banner: "Page Studio focus layout".into(),
                        ..Default::default()
                    }),
                    refresh_ui: false,
                }
            }
            "open_rust_docs" => UiActionResult {
                toast: Some("Opening docs.rs".into()),
                toast_tone: "neutral".into(),
                commands: vec![HostCommand::OpenTab {
                    url: "https://docs.rs".into(),
                    incognito: event.is_incognito,
                }],
                dom_patch: None,
                refresh_ui: false,
            },
            _ => UiActionResult::default(),
        }
    }

    fn on_settings_changed(&mut self, ctx: &PluginContext<'_>, _event: &SettingsChangedEvent) {
        ctx.log_info("Page Studio settings updated");
    }
}

export_plugin!(PageStudioPlugin);

#[cfg(test)]
mod tests {
    use super::*;
    use mbrowser_plugin_sdk::{HostApi, HttpFetchRequest, HttpFetchResponse};
    use std::cell::RefCell;
    use std::collections::BTreeMap;

    #[derive(Default)]
    struct TestHost {
        kv: RefCell<BTreeMap<String, String>>,
        settings: BTreeMap<String, serde_json::Value>,
        logs: RefCell<Vec<(String, String)>>,
    }

    impl HostApi for TestHost {
        fn kv_get(&self, key: &str) -> Option<String> {
            self.kv.borrow().get(key).cloned()
        }
        fn kv_set(&self, key: &str, value: &str) -> bool {
            self.kv.borrow_mut().insert(key.into(), value.into());
            true
        }
        fn kv_delete(&self, key: &str) -> bool {
            self.kv.borrow_mut().remove(key).is_some()
        }
        fn kv_list(&self, prefix: &str) -> Vec<String> {
            self.kv.borrow().keys().filter(|k| k.starts_with(prefix)).cloned().collect()
        }
        fn setting_value(&self, key: &str) -> Option<serde_json::Value> {
            self.settings.get(key).cloned()
        }
        fn log(&self, level: &str, message: &str) {
            self.logs.borrow_mut().push((level.into(), message.into()));
        }
        fn now_ms(&self) -> i64 {
            1_700_000_000_000
        }
        fn http_fetch(&self, _req: &HttpFetchRequest) -> HttpFetchResponse {
            HttpFetchResponse::default()
        }
        fn browser_query(&self, _query: &str, _arg_json: &str) -> Option<serde_json::Value> {
            None
        }
    }

    #[test]
    fn manifest_and_query_encoding() {
        let plugin = PageStudioPlugin;
        assert_eq!(plugin.manifest().id, PLUGIN_ID);
        assert_eq!(PageStudioPlugin::encode_query("hello world+rust"), "hello+world%2Brust");
        assert_eq!(PageStudioPlugin::encode_query("привет"), "%D0%BF%D1%80%D0%B8%D0%B2%D0%B5%D1%82");
    }

    #[test]
    fn navigation_bangs_custom_validation_and_disable_flag() {
        let mut plugin = PageStudioPlugin;
        let host = TestHost::default();
        let ctx = PluginContext::new(&host);

        assert_eq!(
            plugin.on_before_navigate(&ctx, &NavigationEvent { input: "!rs tokio spawn".into(), ..Default::default() }).url.as_deref(),
            Some("https://docs.rs/releases/search?query=tokio+spawn")
        );
        assert_eq!(
            plugin.on_before_navigate(&ctx, &NavigationEvent { input: "!gh mbrowser".into(), ..Default::default() }).url.as_deref(),
            Some("https://github.com/search?q=mbrowser")
        );
        assert_eq!(
            plugin.on_before_navigate(&ctx, &NavigationEvent { input: "!w rust lang".into(), ..Default::default() }).url.as_deref(),
            Some("https://en.wikipedia.org/w/index.php?search=rust+lang")
        );
        assert_eq!(
            plugin.on_before_navigate(&ctx, &NavigationEvent { input: "!mdn fetch api".into(), ..Default::default() }).url.as_deref(),
            Some("https://developer.mozilla.org/en-US/search?q=fetch+api")
        );
        assert_eq!(ctx.kv_get_u64("bang_uses"), 4);

        assert_eq!(plugin.on_before_navigate(&ctx, &NavigationEvent { input: "!rs   ".into(), ..Default::default() }).action, NavigationAction::Allow);
        assert_eq!(plugin.on_before_navigate(&ctx, &NavigationEvent { input: "plain-word".into(), ..Default::default() }).action, NavigationAction::Allow);
        assert_eq!(plugin.on_before_navigate(&ctx, &NavigationEvent { input: "!other test".into(), ..Default::default() }).action, NavigationAction::Allow);

        // Unsafe javascript: custom bang template must be rejected.
        let unsafe_host = TestHost {
            settings: BTreeMap::from([
                ("custom_bang".into(), json!("!xss")),
                ("custom_bang_url".into(), json!("javascript:alert({query})")),
            ]),
            ..Default::default()
        };
        let unsafe_ctx = PluginContext::new(&unsafe_host);
        assert_eq!(plugin.on_before_navigate(&unsafe_ctx, &NavigationEvent { input: "!xss 1".into(), ..Default::default() }).action, NavigationAction::Allow);

        // Disabled bangs toggle returns Allow.
        let disabled_host = TestHost {
            settings: BTreeMap::from([("enable_bangs".into(), json!(false))]),
            ..Default::default()
        };
        let disabled_ctx = PluginContext::new(&disabled_host);
        assert_eq!(plugin.on_before_navigate(&disabled_ctx, &NavigationEvent { input: "!rs serde".into(), ..Default::default() }).action, NavigationAction::Allow);
    }

    #[test]
    fn page_tab_ui_render_actions_and_settings_changed() {
        let mut plugin = PageStudioPlugin;
        let host = TestHost {
            settings: BTreeMap::from([
                ("auto_focus_css".into(), json!(true)),
                ("accent_override".into(), json!("#2B6E5C")),
            ]),
            ..Default::default()
        };
        let ctx = PluginContext::new(&host);

        let bundle = plugin.on_page_event(&ctx, &PageLifecycleEvent { stage: "loaded".into(), ..Default::default() });
        assert!(bundle.css.contains("760px"));
        assert!(plugin.on_page_event(&ctx, &PageLifecycleEvent { stage: "loading".into(), ..Default::default() }).css.is_empty());

        plugin.on_tab_event(&ctx, &TabEvent { kind: "created".into(), ..Default::default() });
        plugin.on_tab_event(&ctx, &TabEvent { kind: "closed".into(), ..Default::default() });
        assert_eq!(ctx.kv_get_u64("tabs_created"), 1);

        let snap = plugin.on_ui_render(&ctx, &UiRenderRequest::default());
        assert_eq!(snap.menu_items.len(), 2);
        assert_eq!(snap.widgets.len(), 1);
        assert_eq!(snap.theme_override.unwrap().accent_color_hex, "#2B6E5C");

        let bad_hex_host = TestHost {
            settings: BTreeMap::from([("accent_override".into(), json!("#XYZ123"))]),
            ..Default::default()
        };
        assert!(plugin.on_ui_render(&PluginContext::new(&bad_hex_host), &UiRenderRequest::default()).theme_override.is_none());

        let css_res = plugin.on_ui_action(&ctx, &UiActionEvent { action_id: "apply_focus_css".into(), ..Default::default() });
        assert!(css_res.dom_patch.unwrap().css.contains("760px"));
        let open_res = plugin.on_ui_action(&ctx, &UiActionEvent { action_id: "open_rust_docs".into(), is_incognito: true, ..Default::default() });
        assert_eq!(open_res.commands, vec![HostCommand::OpenTab { url: "https://docs.rs".into(), incognito: true }]);
        assert!(plugin.on_ui_action(&ctx, &UiActionEvent { action_id: "none".into(), ..Default::default() }).toast.is_none());

        plugin.on_settings_changed(&ctx, &SettingsChangedEvent::default());
        assert!(host.logs.borrow().iter().any(|(_, m)| m.contains("updated")));
    }
}
