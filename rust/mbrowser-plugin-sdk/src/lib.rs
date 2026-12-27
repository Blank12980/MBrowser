pub mod events;
pub mod host;
pub mod manifest;
pub mod wasm_abi;

pub use events::*;
pub use host::{HostApi, HttpFetchRequest, HttpFetchResponse, PluginContext};
pub use manifest::{
    CapabilityRisk, PluginAiToolDecl, PluginCapability, PluginHookKind, PluginManifest,
    PluginSettingField, PluginSettingKind, SettingSelectOption, HOOK_ADBLOCK_CHECK,
    HOOK_AI_LIST_TOOLS, HOOK_AI_MODEL_CATALOG, HOOK_AI_PROMPT, HOOK_AI_RESPONSE,
    HOOK_AI_ROUTE_SELECT, HOOK_AI_TOOL_CALL, HOOK_AI_TOOL_INTERCEPT, HOOK_AI_TRANSPORT_RESOLVE,
    HOOK_BEFORE_NAVIGATE, HOOK_BEFORE_REQUEST, HOOK_CLEAN_URL, HOOK_DOCUMENT_TEXT,
    HOOK_DOWNLOAD_INTERCEPT, HOOK_FINGERPRINT_POLICY, HOOK_PAGE_EVENT, HOOK_RESOLVE_PROXY,
    HOOK_RESPONSE_HEADERS, HOOK_SETTINGS_CHANGED, HOOK_TAB_EVENT, HOOK_TRANSLATE_BLOCKS,
    HOOK_UI_ACTION, HOOK_UI_RENDER, PLUGIN_API_VERSION,
};

/// Unified plugin interface implemented identically by compile-time native Rust plugins
/// and dynamically loaded `wasm32-unknown-unknown` `.mbplugin` packages.
pub trait MBrowserPlugin: Send + Sync {
    fn manifest(&self) -> PluginManifest;

    fn on_before_request(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &NetworkRequestEvent,
    ) -> NetworkRequestDecision {
        NetworkRequestDecision::default()
    }

    fn on_response_headers(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &ResponseHeadersEvent,
    ) -> ResponseHeadersDecision {
        ResponseHeadersDecision::default()
    }

    fn on_resolve_proxy(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &ProxyResolveEvent,
    ) -> ProxyResolveDecision {
        ProxyResolveDecision::default()
    }

    fn on_adblock_check(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &AdBlockCheckEvent,
    ) -> AdBlockOverrideDecision {
        AdBlockOverrideDecision::default()
    }

    fn on_clean_url(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &CleanUrlEvent,
    ) -> CleanUrlDecision {
        CleanUrlDecision::default()
    }

    fn on_fingerprint_policy(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &FingerprintEvent,
    ) -> FingerprintPatch {
        FingerprintPatch::default()
    }

    fn on_before_navigate(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &NavigationEvent,
    ) -> NavigationDecision {
        NavigationDecision::default()
    }

    fn on_page_event(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &PageLifecycleEvent,
    ) -> PageActionBundle {
        PageActionBundle::default()
    }

    fn on_tab_event(&mut self, _ctx: &PluginContext<'_>, _event: &TabEvent) -> CommandsResult {
        CommandsResult::default()
    }

    fn on_download_intercept(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &DownloadEvent,
    ) -> DownloadDecision {
        DownloadDecision::default()
    }

    fn on_ai_prompt(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &AiPromptHookEvent,
    ) -> AiPromptHookDecision {
        AiPromptHookDecision::default()
    }

    fn on_ai_response(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &AiResponseHookEvent,
    ) -> AiResponseHookDecision {
        AiResponseHookDecision::default()
    }

    fn on_ai_tool_call(
        &mut self,
        _ctx: &PluginContext<'_>,
        event: &AiToolCallEvent,
    ) -> AiToolCallResult {
        AiToolCallResult {
            ok: false,
            output: String::new(),
            error: Some(format!("Unknown plugin tool: {}", event.tool_name)),
            commands: Vec::new(),
        }
    }

    fn on_ai_model_catalog(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &AiModelCatalogRequest,
    ) -> AiModelCatalogContribution {
        AiModelCatalogContribution::default()
    }

    fn on_ai_route_select(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &AiRouteSelectEvent,
    ) -> AiRouteSelectDecision {
        AiRouteSelectDecision::default()
    }

    fn on_ai_list_tools(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &AiListToolsEvent,
    ) -> AiListToolsResult {
        AiListToolsResult::default()
    }

    fn on_ai_transport_resolve(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &AiTransportEvent,
    ) -> AiTransportDecision {
        AiTransportDecision::default()
    }

    fn on_ai_tool_intercept(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &AiToolInterceptEvent,
    ) -> AiToolInterceptDecision {
        AiToolInterceptDecision::default()
    }

    fn on_translate_blocks(
        &mut self,
        _ctx: &PluginContext<'_>,
        event: &TranslationHookEvent,
    ) -> TranslationHookDecision {
        TranslationHookDecision {
            blocks: event.blocks.clone(),
            skip_engine: false,
        }
    }

    fn on_document_text(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &DocumentHookEvent,
    ) -> DocumentHookDecision {
        DocumentHookDecision::default()
    }

    fn on_ui_render(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &UiRenderRequest,
    ) -> UiContributionSnapshot {
        UiContributionSnapshot::default()
    }

    fn on_ui_action(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &UiActionEvent,
    ) -> UiActionResult {
        UiActionResult::default()
    }

    fn on_settings_changed(&mut self, _ctx: &PluginContext<'_>, _event: &SettingsChangedEvent) {}
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use std::cell::RefCell;
    use std::collections::BTreeMap;

    #[derive(Default)]
    struct MockHost {
        kv: RefCell<BTreeMap<String, String>>,
        settings: BTreeMap<String, serde_json::Value>,
        logs: RefCell<Vec<(String, String)>>,
        fail_kv_set: bool,
    }

    impl HostApi for MockHost {
        fn kv_get(&self, key: &str) -> Option<String> {
            self.kv.borrow().get(key).cloned()
        }
        fn kv_set(&self, key: &str, value: &str) -> bool {
            if self.fail_kv_set {
                return false;
            }
            self.kv.borrow_mut().insert(key.into(), value.into());
            true
        }
        fn kv_delete(&self, key: &str) -> bool {
            self.kv.borrow_mut().remove(key).is_some()
        }
        fn kv_list(&self, prefix: &str) -> Vec<String> {
            self.kv
                .borrow()
                .keys()
                .filter(|k| k.starts_with(prefix))
                .cloned()
                .collect()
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

    #[derive(Default)]
    struct SamplePlugin;

    impl MBrowserPlugin for SamplePlugin {
        fn manifest(&self) -> PluginManifest {
            PluginManifest {
                id: "app.mbrowser.sample".into(),
                name: "Sample".into(),
                version: "1.0.0".into(),
                api_version: PLUGIN_API_VERSION,
                author: "MBrowser".into(),
                description: "Sample".into(),
                description_ru: "Пример".into(),
                homepage: String::new(),
                min_mbrowser_version: "1.4.4".into(),
                default_priority: 100,
                capabilities: vec![PluginCapability::NetworkIntercept, PluginCapability::StorageKv],
                hooks: vec![PluginHookKind::CleanUrl, PluginHookKind::BeforeRequest],
                settings_schema: Vec::new(),
                ai_tools: Vec::new(),
                memory_limit_mb: None,
                fuel_limit: None,
            }
        }

        fn on_clean_url(&mut self, ctx: &PluginContext<'_>, event: &CleanUrlEvent) -> CleanUrlDecision {
            let count = ctx.kv_inc_u64("cleaned");
            if count > 0 && event.url.contains("trk=1") {
                CleanUrlDecision {
                    url: Some(event.url.replace("?trk=1", "")),
                    removed_params: vec!["trk".into()],
                }
            } else {
                CleanUrlDecision::default()
            }
        }
    }

    export_plugin!(SamplePlugin);

    #[test]
    fn hook_ids_and_bits_are_unique_and_reversible() {
        let mut seen_bits = 0u64;
        for hook in PluginHookKind::ALL {
            assert_eq!(PluginHookKind::from_i32(hook.id()), Some(*hook));
            let bit = hook.bit();
            assert_eq!(bit.count_ones(), 1);
            assert_eq!(seen_bits & bit, 0);
            seen_bits |= bit;
        }
        assert_eq!(PluginHookKind::from_i32(999), None);
    }

    #[test]
    fn capability_wire_names_roundtrip_and_risk_tiers_are_defined() {
        for cap in PluginCapability::ALL {
            let serialized = serde_json::to_string(cap).unwrap();
            assert_eq!(serialized, format!("\"{}\"", cap.wire_name()));
            let parsed: PluginCapability = serde_json::from_str(&serialized).unwrap();
            assert_eq!(parsed, *cap);
            let _ = cap.risk_tier();
        }
        assert_eq!(PluginCapability::DomJs.risk_tier(), CapabilityRisk::High);
        assert_eq!(PluginCapability::AiTransport.risk_tier(), CapabilityRisk::High);
        assert_eq!(PluginCapability::StorageKv.risk_tier(), CapabilityRisk::Standard);
        assert_eq!(PluginCapability::AiTools.risk_tier(), CapabilityRisk::Elevated);
        assert_eq!(PluginCapability::AiModels.risk_tier(), CapabilityRisk::Elevated);
        assert_eq!(PluginCapability::AiRouting.risk_tier(), CapabilityRisk::Elevated);
        assert!(PluginHookKind::AiToolIntercept.requires_all_capabilities());
        assert!(!PluginHookKind::BeforeRequest.requires_all_capabilities());
    }

    #[test]
    fn dispatch_and_host_context_roundtrip() {
        let host = MockHost {
            kv: RefCell::new(BTreeMap::new()),
            settings: BTreeMap::from([
                ("enabled".into(), json!(true)),
                ("prefix".into(), json!("ok")),
                ("limit".into(), json!(42.5)),
            ]),
            logs: RefCell::new(Vec::new()),
            fail_kv_set: false,
        };
        let ctx = PluginContext::new(&host);
        assert!(ctx.setting_bool("enabled", false));
        assert_eq!(ctx.setting_str("prefix", ""), "ok");
        assert_eq!(ctx.setting_f64("limit", 0.0), 42.5);

        let mut plugin = SamplePlugin;
        let payload = serde_json::to_vec(&CleanUrlEvent {
            url: "https://example.org/?trk=1".into(),
            is_incognito: false,
        })
        .unwrap();
        let raw_out = wasm_abi::dispatch_plugin_hook(&mut plugin, &ctx, PluginHookKind::CleanUrl, &payload);
        let decision: CleanUrlDecision = serde_json::from_slice(&raw_out).unwrap();
        assert_eq!(decision.url.as_deref(), Some("https://example.org/"));
        assert_eq!(ctx.kv_get_u64("cleaned"), 1);
    }

    #[test]
    fn host_command_tagged_serde_roundtrip() {
        let cmd = HostCommand::InjectDomPatch {
            tab_id: "tab-1".into(),
            css: "body{color:black}".into(),
            banner: "Applied".into(),
            dom_ops_json: "[]".into(),
            js: String::new(),
        };
        let json_str = serde_json::to_string(&cmd).unwrap();
        assert!(json_str.contains("\"kind\":\"inject_dom_patch\""));
        let decoded: HostCommand = serde_json::from_str(&json_str).unwrap();
        assert_eq!(decoded, cmd);
    }

    #[test]
    fn pack_unpack_ptr_len_preserves_values() {
        let packed = wasm_abi::pack_ptr_len(123_456, 789);
        assert_eq!(wasm_abi::unpack_ptr_len(packed), (123_456, 789));
    }

    #[test]
    fn alloc_and_leak_vec_exact_layout_and_error_handling() {
        assert_eq!(wasm_abi::alloc_bytes(0), 0);
        assert_eq!(wasm_abi::alloc_bytes(-16), 0);
        assert_eq!(wasm_abi::leak_vec_packed(Vec::new()), 0);
        assert_eq!(wasm_abi::read_owned_utf8(0), None);
        #[cfg(target_pointer_width = "32")]
        {
            let ptr = wasm_abi::alloc_bytes(32);
            assert_ne!(ptr, 0);
            unsafe { wasm_abi::dealloc_bytes(ptr, 32) };

            let mut spare = Vec::with_capacity(128);
            spare.extend_from_slice(b"hello");
            let packed = wasm_abi::leak_vec_packed(spare);
            assert_ne!(packed, 0);
            assert_eq!(wasm_abi::read_owned_utf8(packed).as_deref(), Some("hello"));
        }
    }

    #[test]
    fn dispatch_logs_invalid_payload_and_kv_inc_respects_write_failure() {
        let host = MockHost {
            kv: RefCell::new(BTreeMap::from([("cnt".into(), "7".into())])),
            settings: BTreeMap::new(),
            logs: RefCell::new(Vec::new()),
            fail_kv_set: true,
        };
        let ctx = PluginContext::new(&host);
        assert_eq!(ctx.kv_inc_u64("cnt"), 7);

        let mut plugin = SamplePlugin;
        let out = wasm_abi::dispatch_plugin_hook(&mut plugin, &ctx, PluginHookKind::CleanUrl, b"{bad json");
        assert_eq!(out, b"{}");
        let logs = host.logs.borrow();
        assert_eq!(logs.len(), 1);
        assert_eq!(logs[0].0, "ERROR");
        assert!(logs[0].1.contains("CleanUrl"));
    }

    #[test]
    fn plugin_context_defaults_and_all_18_hooks_dispatch() {
        let host = MockHost {
            kv: RefCell::new(BTreeMap::from([("alpha_1".into(), "12".into()), ("beta".into(), "x".into())])),
            settings: BTreeMap::from([
                ("b_yes".into(), json!("yes")),
                ("b_no".into(), json!("0")),
                ("b_bad".into(), json!("maybe")),
                ("s_num".into(), json!(99)),
                ("s_bool".into(), json!(true)),
                ("f_str".into(), json!("3.5")),
                ("f_bad".into(), json!("nan?")),
            ]),
            logs: RefCell::new(Vec::new()),
            fail_kv_set: false,
        };
        let ctx = PluginContext::new(&host);
        assert_eq!(ctx.kv_get("alpha_1").as_deref(), Some("12"));
        assert_eq!(ctx.kv_get_u64("alpha_1"), 12);
        assert_eq!(ctx.kv_get_u64("missing"), 0);
        assert_eq!(ctx.kv_list("alpha_"), vec!["alpha_1"]);
        assert!(ctx.kv_set("alpha_2", "5"));
        assert!(ctx.kv_delete("alpha_2"));
        assert!(!ctx.kv_delete("alpha_2"));
        assert!(ctx.setting_bool("b_yes", false));
        assert!(!ctx.setting_bool("b_no", true));
        assert!(ctx.setting_bool("b_bad", true));
        assert_eq!(ctx.setting_str("s_num", ""), "99");
        assert_eq!(ctx.setting_str("s_bool", ""), "true");
        assert_eq!(ctx.setting_str("missing", "def"), "def");
        assert_eq!(ctx.setting_f64("f_str", 0.0), 3.5);
        assert_eq!(ctx.setting_f64("f_bad", 9.0), 9.0);
        assert_eq!(ctx.now_ms(), 1_700_000_000_000);
        assert!(!ctx.http_fetch(&HttpFetchRequest {
            url: "https://example.org".into(),
            method: "GET".into(),
            headers: BTreeMap::new(),
            body: None,
        }).ok);
        assert!(ctx.browser_query("tabs", "{}").is_none());
        ctx.log_info("i");
        ctx.log_warn("w");
        ctx.log_error("e");
        assert_eq!(host.logs.borrow().len(), 3);

        let mut plugin = SamplePlugin;
        let payloads: Vec<(PluginHookKind, Vec<u8>)> = vec![
            (PluginHookKind::BeforeRequest, serde_json::to_vec(&NetworkRequestEvent::default()).unwrap()),
            (PluginHookKind::ResponseHeaders, serde_json::to_vec(&ResponseHeadersEvent::default()).unwrap()),
            (PluginHookKind::ResolveProxy, serde_json::to_vec(&ProxyResolveEvent::default()).unwrap()),
            (PluginHookKind::AdblockCheck, serde_json::to_vec(&AdBlockCheckEvent::default()).unwrap()),
            (PluginHookKind::CleanUrl, serde_json::to_vec(&CleanUrlEvent::default()).unwrap()),
            (PluginHookKind::FingerprintPolicy, serde_json::to_vec(&FingerprintEvent::default()).unwrap()),
            (PluginHookKind::BeforeNavigate, serde_json::to_vec(&NavigationEvent::default()).unwrap()),
            (PluginHookKind::PageEvent, serde_json::to_vec(&PageLifecycleEvent::default()).unwrap()),
            (PluginHookKind::TabEvent, serde_json::to_vec(&TabEvent::default()).unwrap()),
            (PluginHookKind::DownloadIntercept, serde_json::to_vec(&DownloadEvent::default()).unwrap()),
            (PluginHookKind::AiPrompt, serde_json::to_vec(&AiPromptHookEvent::default()).unwrap()),
            (PluginHookKind::AiResponse, serde_json::to_vec(&AiResponseHookEvent::default()).unwrap()),
            (PluginHookKind::AiToolCall, serde_json::to_vec(&AiToolCallEvent { tool_name: "nope".into(), ..Default::default() }).unwrap()),
            (PluginHookKind::AiModelCatalog, serde_json::to_vec(&AiModelCatalogRequest::default()).unwrap()),
            (PluginHookKind::AiRouteSelect, serde_json::to_vec(&AiRouteSelectEvent::default()).unwrap()),
            (PluginHookKind::AiListTools, serde_json::to_vec(&AiListToolsEvent::default()).unwrap()),
            (PluginHookKind::AiTransportResolve, serde_json::to_vec(&AiTransportEvent::default()).unwrap()),
            (PluginHookKind::AiToolIntercept, serde_json::to_vec(&AiToolInterceptEvent::default()).unwrap()),
            (PluginHookKind::TranslateBlocks, serde_json::to_vec(&TranslationHookEvent::default()).unwrap()),
            (PluginHookKind::DocumentText, serde_json::to_vec(&DocumentHookEvent::default()).unwrap()),
            (PluginHookKind::UiRender, serde_json::to_vec(&UiRenderRequest::default()).unwrap()),
            (PluginHookKind::UiAction, serde_json::to_vec(&UiActionEvent::default()).unwrap()),
            (PluginHookKind::SettingsChanged, serde_json::to_vec(&SettingsChangedEvent::default()).unwrap()),
        ];
        assert_eq!(payloads.len(), PluginHookKind::ALL.len());
        for (hook, bytes) in payloads {
            let wire = serde_json::to_string(&hook).unwrap();
            let wire_clean = wire.trim_matches('"');
            assert_eq!(PluginHookKind::from_wire_name(wire_clean), Some(hook));
            let _ = hook.required_capabilities();
            let out = wasm_abi::dispatch_plugin_hook(&mut plugin, &ctx, hook, &bytes);
            assert!(serde_json::from_slice::<serde_json::Value>(&out).is_ok());
        }
        assert_eq!(PluginHookKind::from_wire_name("invalid_hook"), None);
        // Invalid SettingsChanged payload logs error and returns {}
        assert_eq!(wasm_abi::dispatch_plugin_hook(&mut plugin, &ctx, PluginHookKind::SettingsChanged, b"bad"), b"{}");
    }
}
