use mbrowser_plugin_sdk::{
    export_plugin, AdBlockCheckEvent, AdBlockOverrideAction, AdBlockOverrideDecision,
    CleanUrlDecision, CleanUrlEvent, FingerprintEvent, FingerprintPatch, MBrowserPlugin,
    NetworkAction, NetworkRequestDecision, NetworkRequestEvent, PluginCapability, PluginContext,
    PluginHookKind, PluginManifest, PluginMenuItemDto, PluginProxyRuleDto, PluginSettingField,
    PluginSettingKind, ProxyOverrideAction, ProxyResolveDecision, ProxyResolveEvent,
    ResponseHeadersDecision, ResponseHeadersEvent, SettingsChangedEvent, UiActionEvent,
    UiActionResult, UiContributionSnapshot, UiRenderRequest, PLUGIN_API_VERSION,
};
use serde_json::json;
use std::collections::BTreeMap;

pub const PLUGIN_ID: &str = "app.mbrowser.plugin.privacy-shield";

#[derive(Default)]
pub struct PrivacyShieldPlugin;

impl PrivacyShieldPlugin {
    fn split_csv(raw: &str) -> Vec<String> {
        raw.split([',', '\n', ';'])
            .map(|s| s.trim().to_ascii_lowercase())
            .filter(|s| !s.is_empty())
            .collect()
    }

    fn host_of(url: &str) -> String {
        let rest = url
            .split_once("://")
            .map(|(_, r)| r)
            .unwrap_or(url);
        let authority = rest.split(['/', '?', '#', '\\']).next().unwrap_or(rest);
        let host_port = authority.rsplit('@').next().unwrap_or(authority);
        let host = if let Some(after_open) = host_port.strip_prefix('[') {
            after_open.split(']').next().unwrap_or(after_open)
        } else {
            host_port.split(':').next().unwrap_or(host_port)
        };
        host.trim().trim_end_matches('.').to_ascii_lowercase()
    }

    fn host_matches(host: &str, pattern: &str) -> bool {
        let pat = pattern.trim().trim_start_matches("*.").trim_end_matches('.');
        if host.is_empty() || pat.is_empty() {
            return false;
        }
        host == pat || host.ends_with(&format!(".{pat}"))
    }
}

impl MBrowserPlugin for PrivacyShieldPlugin {
    fn manifest(&self) -> PluginManifest {
        PluginManifest {
            id: PLUGIN_ID.into(),
            name: "Privacy Shield".into(),
            version: "1.0.0".into(),
            api_version: PLUGIN_API_VERSION,
            author: "MBrowser Team".into(),
            description: "Custom domain blocker/allowlist, extra tracking parameter stripper, header sanitizer, proxy override rule, and declarative DoNotTrack policy.".into(),
            description_ru: "Собственный блок-лист и белый список доменов, очистка лишних трекер-параметров, фильтрация заголовков, правило прокси и политика DoNotTrack.".into(),
            homepage: "https://github.com/Blank12980/MBrowser".into(),
            min_mbrowser_version: "1.4.4".into(),
            default_priority: 50,
            capabilities: vec![
                PluginCapability::NetworkIntercept,
                PluginCapability::NetworkHeaders,
                PluginCapability::ProxyOverride,
                PluginCapability::AdblockOverride,
                PluginCapability::FingerprintOverride,
                PluginCapability::UiMenu,
                PluginCapability::UiSettings,
                PluginCapability::StorageKv,
            ],
            hooks: vec![
                PluginHookKind::BeforeRequest,
                PluginHookKind::ResponseHeaders,
                PluginHookKind::ResolveProxy,
                PluginHookKind::AdblockCheck,
                PluginHookKind::CleanUrl,
                PluginHookKind::FingerprintPolicy,
                PluginHookKind::UiRender,
                PluginHookKind::UiAction,
                PluginHookKind::SettingsChanged,
            ],
            settings_schema: vec![
                PluginSettingField {
                    key: "blocked_domains".into(),
                    label: "Blocked domains".into(),
                    label_ru: "Блокируемые домены".into(),
                    description: "Comma-separated domains to block at network and AdBlock level.".into(),
                    description_ru: "Домены через запятую для блокировки на уровне сети и AdBlock.".into(),
                    kind: PluginSettingKind::MultilineText,
                    default_value: json!("telemetry.example, tracker.local.test"),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "allow_domains".into(),
                    label: "Allowlisted domains".into(),
                    label_ru: "Белый список доменов".into(),
                    description: "Domains exempt from AdBlock checks.".into(),
                    description_ru: "Домены-исключения из проверок AdBlock.".into(),
                    kind: PluginSettingKind::Text,
                    default_value: json!(""),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "extra_tracking_params".into(),
                    label: "Extra tracking query params".into(),
                    label_ru: "Дополнительные трекинг-параметры".into(),
                    description: "Stripped from cleaned URLs (comma-separated).".into(),
                    description_ru: "Удаляются при очистке ссылок (через запятую).".into(),
                    kind: PluginSettingKind::Text,
                    default_value: json!("ref_id, trk, share_id"),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "strip_server_headers".into(),
                    label: "Strip Server / X-Powered-By headers".into(),
                    label_ru: "Удалять заголовки Server и X-Powered-By".into(),
                    description: "Removes fingerprinting response headers.".into(),
                    description_ru: "Скрывает заголовки сервера в ответах.".into(),
                    kind: PluginSettingKind::Toggle,
                    default_value: json!(true),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "force_do_not_track".into(),
                    label: "Force navigator.doNotTrack = '1'".into(),
                    label_ru: "Принудительно включать navigator.doNotTrack".into(),
                    description: "Uses the declarative fingerprint policy without arbitrary JS.".into(),
                    description_ru: "Использует декларативную политику без произвольного JS.".into(),
                    kind: PluginSettingKind::Toggle,
                    default_value: json!(true),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "proxy_rule_domain".into(),
                    label: "Custom proxy domain".into(),
                    label_ru: "Домен для правила прокси".into(),
                    description: "Optional domain pattern routed through proxy URI below.".into(),
                    description_ru: "Необязательный шаблон домена для перенаправления через прокси ниже.".into(),
                    kind: PluginSettingKind::Text,
                    default_value: json!(""),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "proxy_rule_uri".into(),
                    label: "Custom proxy URI".into(),
                    label_ru: "URI прокси".into(),
                    description: "e.g. socks5h://127.0.0.1:9050".into(),
                    description_ru: "Например: socks5h://127.0.0.1:9050".into(),
                    kind: PluginSettingKind::Text,
                    default_value: json!(""),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "reset_stats".into(),
                    label: "Reset counters".into(),
                    label_ru: "Сбросить счётчики".into(),
                    description: "Clears blocked and cleaned URL counters.".into(),
                    description_ru: "Обнуляет статистику блокировок и очисток URL.".into(),
                    kind: PluginSettingKind::ActionButton,
                    default_value: json!("reset_stats"),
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

    fn on_before_request(
        &mut self,
        ctx: &PluginContext<'_>,
        event: &NetworkRequestEvent,
    ) -> NetworkRequestDecision {
        let host = Self::host_of(&event.url);
        let allowed = Self::split_csv(&ctx.setting_str("allow_domains", ""));
        if allowed.iter().any(|p| Self::host_matches(&host, p)) {
            return NetworkRequestDecision::default();
        }
        let blocked = Self::split_csv(&ctx.setting_str("blocked_domains", ""));
        if blocked.iter().any(|p| Self::host_matches(&host, p)) {
            ctx.kv_inc_u64("blocked_count");
            ctx.log_info(&format!("Blocked request to {host}"));
            return NetworkRequestDecision {
                action: NetworkAction::Block,
                reason: Some(format!("Privacy Shield blocked {host}")),
                ..Default::default()
            };
        }
        NetworkRequestDecision::default()
    }

    fn on_response_headers(
        &mut self,
        ctx: &PluginContext<'_>,
        _event: &ResponseHeadersEvent,
    ) -> ResponseHeadersDecision {
        if !ctx.setting_bool("strip_server_headers", true) {
            return ResponseHeadersDecision::default();
        }
        ResponseHeadersDecision {
            add_headers: BTreeMap::new(),
            remove_headers: vec!["server".into(), "x-powered-by".into()],
        }
    }

    fn on_resolve_proxy(
        &mut self,
        ctx: &PluginContext<'_>,
        event: &ProxyResolveEvent,
    ) -> ProxyResolveDecision {
        let domain = ctx.setting_str("proxy_rule_domain", "").trim().to_ascii_lowercase();
        let uri = ctx.setting_str("proxy_rule_uri", "").trim().to_string();
        if !domain.is_empty() && !uri.is_empty() && Self::host_matches(&event.host.to_ascii_lowercase(), &domain) {
            return ProxyResolveDecision {
                action: ProxyOverrideAction::OverrideProxy,
                proxy_uri: Some(uri),
                isolate_all_subresources: true,
                reason: Some("Privacy Shield custom proxy rule".into()),
            };
        }
        ProxyResolveDecision::default()
    }

    fn on_adblock_check(
        &mut self,
        ctx: &PluginContext<'_>,
        event: &AdBlockCheckEvent,
    ) -> AdBlockOverrideDecision {
        let host = Self::host_of(&event.url);
        let allowed = Self::split_csv(&ctx.setting_str("allow_domains", ""));
        if allowed.iter().any(|p| Self::host_matches(&host, p)) {
            return AdBlockOverrideDecision {
                action: AdBlockOverrideAction::ForceAllow,
                reason: Some(format!("Allowlisted by Privacy Shield: {host}")),
                rule: None,
            };
        }
        let blocked = Self::split_csv(&ctx.setting_str("blocked_domains", ""));
        if blocked.iter().any(|p| Self::host_matches(&host, p)) {
            ctx.kv_inc_u64("blocked_count");
            return AdBlockOverrideDecision {
                action: AdBlockOverrideAction::ForceBlock,
                reason: Some(format!("Blocked by Privacy Shield: {host}")),
                rule: Some(format!("||{host}^")),
            };
        }
        AdBlockOverrideDecision::default()
    }

    fn on_clean_url(&mut self, ctx: &PluginContext<'_>, event: &CleanUrlEvent) -> CleanUrlDecision {
        let extra = Self::split_csv(&ctx.setting_str("extra_tracking_params", "ref_id, trk, share_id"));
        if extra.is_empty() {
            return CleanUrlDecision::default();
        }
        let (base_and_query, frag) = match event.url.split_once('#') {
            Some((left, right)) => (left, Some(right)),
            None => (event.url.as_str(), None),
        };
        let Some((base, query)) = base_and_query.split_once('?') else {
            return CleanUrlDecision::default();
        };
        let mut kept = Vec::new();
        let mut removed = Vec::new();
        for pair in query.split('&') {
            if pair.is_empty() {
                continue;
            }
            let key = pair.split('=').next().unwrap_or(pair).to_ascii_lowercase();
            if extra.iter().any(|p| p == &key) {
                removed.push(pair.to_string());
            } else {
                kept.push(pair);
            }
        }
        if removed.is_empty() {
            return CleanUrlDecision::default();
        }
        ctx.kv_inc_u64("cleaned_count");
        let mut rebuilt = base.to_string();
        if !kept.is_empty() {
            rebuilt.push('?');
            rebuilt.push_str(&kept.join("&"));
        }
        if let Some(f) = frag {
            rebuilt.push('#');
            rebuilt.push_str(f);
        }
        CleanUrlDecision {
            url: Some(rebuilt),
            removed_params: removed,
        }
    }

    fn on_fingerprint_policy(
        &mut self,
        ctx: &PluginContext<'_>,
        _event: &FingerprintEvent,
    ) -> FingerprintPatch {
        if !ctx.setting_bool("force_do_not_track", true) {
            return FingerprintPatch::default();
        }
        FingerprintPatch {
            do_not_track: Some("1".into()),
            ..Default::default()
        }
    }

    fn on_ui_render(
        &mut self,
        ctx: &PluginContext<'_>,
        _event: &UiRenderRequest,
    ) -> UiContributionSnapshot {
        let blocked = ctx.kv_get_u64("blocked_count");
        let cleaned = ctx.kv_get_u64("cleaned_count");
        let domain = ctx.setting_str("proxy_rule_domain", "").trim().to_string();
        let uri = ctx.setting_str("proxy_rule_uri", "").trim().to_string();
        let mut proxy_rules = Vec::new();
        if !domain.is_empty() && !uri.is_empty() {
            proxy_rules.push(PluginProxyRuleDto {
                domain_pattern: domain,
                proxy_uri: uri,
                proxy_all_subresources: true,
                plugin_id: PLUGIN_ID.into(),
            });
        }
        UiContributionSnapshot {
            menu_items: vec![PluginMenuItemDto {
                plugin_id: PLUGIN_ID.into(),
                action_id: "show_summary".into(),
                label: "Privacy Shield stats".into(),
                label_ru: "Статистика Privacy Shield".into(),
                subtitle: format!("Blocked: {blocked} · Cleaned: {cleaned}"),
                subtitle_ru: format!("Заблокировано: {blocked} · Очищено: {cleaned}"),
                icon: "shield".into(),
                badge: blocked.to_string(),
            }],
            widgets: Vec::new(),
            theme_override: None,
            extra_cosmetic_css: String::new(),
            proxy_rules,
        }
    }

    fn on_ui_action(&mut self, ctx: &PluginContext<'_>, event: &UiActionEvent) -> UiActionResult {
        match event.action_id.as_str() {
            "reset_stats" => {
                ctx.kv_set("blocked_count", "0");
                ctx.kv_set("cleaned_count", "0");
                ctx.log_info("Counters reset");
                UiActionResult {
                    toast: Some("Privacy Shield counters reset".into()),
                    toast_tone: "positive".into(),
                    commands: Vec::new(),
                    dom_patch: None,
                    refresh_ui: true,
                }
            }
            "show_summary" => {
                let blocked = ctx.kv_get_u64("blocked_count");
                let cleaned = ctx.kv_get_u64("cleaned_count");
                let msg = format!("Privacy Shield: {blocked} blocked, {cleaned} URLs cleaned");
                UiActionResult {
                    toast: Some(msg),
                    toast_tone: "neutral".into(),
                    commands: Vec::new(),
                    dom_patch: None,
                    refresh_ui: false,
                }
            }
            _ => UiActionResult::default(),
        }
    }

    fn on_settings_changed(&mut self, ctx: &PluginContext<'_>, _event: &SettingsChangedEvent) {
        ctx.log_info("Privacy Shield settings updated");
    }
}

export_plugin!(PrivacyShieldPlugin);

#[cfg(test)]
mod tests {
    use super::*;
    use mbrowser_plugin_sdk::{HostApi, HttpFetchRequest, HttpFetchResponse};
    use std::cell::RefCell;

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
    fn manifest_and_host_parsing_helpers() {
        let plugin = PrivacyShieldPlugin;
        let m = plugin.manifest();
        assert_eq!(m.id, PLUGIN_ID);
        assert_eq!(m.api_version, PLUGIN_API_VERSION);
        assert!(!m.settings_schema.is_empty());

        assert_eq!(PrivacyShieldPlugin::host_of("https://user:pass@Sub.Example.COM.:8443/path?q=1"), "sub.example.com");
        assert_eq!(PrivacyShieldPlugin::host_of("http://[::1]:8080/api"), "::1");
        assert_eq!(PrivacyShieldPlugin::host_of("tracker.test/x"), "tracker.test");
        assert_eq!(PrivacyShieldPlugin::split_csv("a.com, b.com\n;c.com "), vec!["a.com", "b.com", "c.com"]);

        assert!(PrivacyShieldPlugin::host_matches("sub.example.com", "*.example.com."));
        assert!(PrivacyShieldPlugin::host_matches("example.com", "example.com"));
        assert!(!PrivacyShieldPlugin::host_matches("badexample.com", "example.com"));
        assert!(!PrivacyShieldPlugin::host_matches("", "example.com"));
    }

    #[test]
    fn network_adblock_headers_proxy_and_fingerprint_hooks() {
        let mut plugin = PrivacyShieldPlugin;
        let host = TestHost {
            settings: BTreeMap::from([
                ("blocked_domains".into(), json!("tracker.example, ads.example")),
                ("allow_domains".into(), json!("ok.tracker.example")),
                ("strip_server_headers".into(), json!(true)),
                ("force_do_not_track".into(), json!(true)),
                ("proxy_rule_domain".into(), json!("onion.example")),
                ("proxy_rule_uri".into(), json!("socks5h://127.0.0.1:9050")),
            ]),
            ..Default::default()
        };
        let ctx = PluginContext::new(&host);

        let blocked = plugin.on_before_request(&ctx, &NetworkRequestEvent {
            url: "https://sub.tracker.example/pixel.gif".into(),
            ..Default::default()
        });
        assert_eq!(blocked.action, NetworkAction::Block);
        assert_eq!(ctx.kv_get_u64("blocked_count"), 1);

        let allowed = plugin.on_before_request(&ctx, &NetworkRequestEvent {
            url: "https://ok.tracker.example/keep.js".into(),
            ..Default::default()
        });
        assert_eq!(allowed.action, NetworkAction::Allow);

        let pass = plugin.on_before_request(&ctx, &NetworkRequestEvent {
            url: "https://clean.example/".into(),
            ..Default::default()
        });
        assert_eq!(pass.action, NetworkAction::Allow);

        let hdrs = plugin.on_response_headers(&ctx, &ResponseHeadersEvent::default());
        assert_eq!(hdrs.remove_headers, vec!["server", "x-powered-by"]);

        let prx = plugin.on_resolve_proxy(&ctx, &ProxyResolveEvent {
            host: "sub.onion.example".into(),
            ..Default::default()
        });
        assert_eq!(prx.action, ProxyOverrideAction::OverrideProxy);
        assert_eq!(prx.proxy_uri.as_deref(), Some("socks5h://127.0.0.1:9050"));
        assert!(prx.isolate_all_subresources);

        let prx_pass = plugin.on_resolve_proxy(&ctx, &ProxyResolveEvent {
            host: "normal.example".into(),
            ..Default::default()
        });
        assert_eq!(prx_pass.action, ProxyOverrideAction::Pass);

        assert_eq!(plugin.on_adblock_check(&ctx, &AdBlockCheckEvent {
            url: "https://ok.tracker.example/x".into(),
            ..Default::default()
        }).action, AdBlockOverrideAction::ForceAllow);
        assert_eq!(plugin.on_adblock_check(&ctx, &AdBlockCheckEvent {
            url: "https://ads.example/banner".into(),
            ..Default::default()
        }).action, AdBlockOverrideAction::ForceBlock);
        assert_eq!(ctx.kv_get_u64("blocked_count"), 2);
        assert_eq!(plugin.on_adblock_check(&ctx, &AdBlockCheckEvent {
            url: "https://news.example/".into(),
            ..Default::default()
        }).action, AdBlockOverrideAction::Pass);

        assert_eq!(plugin.on_fingerprint_policy(&ctx, &FingerprintEvent::default()).do_not_track.as_deref(), Some("1"));

        let off_host = TestHost {
            settings: BTreeMap::from([
                ("strip_server_headers".into(), json!(false)),
                ("force_do_not_track".into(), json!(false)),
                ("extra_tracking_params".into(), json!("")),
            ]),
            ..Default::default()
        };
        let off_ctx = PluginContext::new(&off_host);
        assert!(plugin.on_response_headers(&off_ctx, &ResponseHeadersEvent::default()).remove_headers.is_empty());
        assert_eq!(plugin.on_fingerprint_policy(&off_ctx, &FingerprintEvent::default()).do_not_track, None);
        assert_eq!(plugin.on_clean_url(&off_ctx, &CleanUrlEvent { url: "https://a.example/?trk=1".into(), is_incognito: false }).url, None);
    }

    #[test]
    fn clean_url_ui_render_actions_and_settings_changed() {
        let mut plugin = PrivacyShieldPlugin;
        let host = TestHost {
            settings: BTreeMap::from([
                ("proxy_rule_domain".into(), json!("priv.example")),
                ("proxy_rule_uri".into(), json!("socks5h://127.0.0.1:9050")),
            ]),
            ..Default::default()
        };
        let ctx = PluginContext::new(&host);

        let cleaned = plugin.on_clean_url(&ctx, &CleanUrlEvent {
            url: "https://example.org/p?keep=1&&trk=abc&share_id=9#sec".into(),
            is_incognito: false,
        });
        assert_eq!(cleaned.url.as_deref(), Some("https://example.org/p?keep=1#sec"));
        assert_eq!(cleaned.removed_params, vec!["trk=abc", "share_id=9"]);
        assert_eq!(ctx.kv_get_u64("cleaned_count"), 1);

        let all_stripped = plugin.on_clean_url(&ctx, &CleanUrlEvent {
            url: "https://example.org/p?ref_id=7".into(),
            is_incognito: false,
        });
        assert_eq!(all_stripped.url.as_deref(), Some("https://example.org/p"));

        assert_eq!(plugin.on_clean_url(&ctx, &CleanUrlEvent {
            url: "https://example.org/no-query".into(),
            is_incognito: false,
        }).url, None);
        assert_eq!(plugin.on_clean_url(&ctx, &CleanUrlEvent {
            url: "https://example.org/?foo=bar".into(),
            is_incognito: false,
        }).url, None);

        let snap = plugin.on_ui_render(&ctx, &UiRenderRequest::default());
        assert_eq!(snap.menu_items.len(), 1);
        assert_eq!(snap.proxy_rules.len(), 1);
        assert!(snap.menu_items[0].subtitle.contains("Cleaned: 2"));

        let summary = plugin.on_ui_action(&ctx, &UiActionEvent { action_id: "show_summary".into(), ..Default::default() });
        assert!(summary.toast.unwrap().contains("2 URLs cleaned"));
        let reset = plugin.on_ui_action(&ctx, &UiActionEvent { action_id: "reset_stats".into(), ..Default::default() });
        assert!(reset.refresh_ui);
        assert_eq!(ctx.kv_get_u64("cleaned_count"), 0);
        assert!(plugin.on_ui_action(&ctx, &UiActionEvent { action_id: "unknown".into(), ..Default::default() }).toast.is_none());

        plugin.on_settings_changed(&ctx, &SettingsChangedEvent::default());
        assert!(host.logs.borrow().iter().any(|(_, m)| m.contains("updated")));
    }
}
