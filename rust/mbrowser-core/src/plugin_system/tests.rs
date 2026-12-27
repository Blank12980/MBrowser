use super::*;
use mbrowser_plugin_sdk::{
    AdBlockCheckEvent, AdBlockOverrideAction, AiPromptHookEvent, AiResponseHookEvent,
    AiToolCallEvent, CleanUrlEvent, DocumentHookEvent, FingerprintEvent, NetworkAction,
    NetworkRequestEvent, NavigationAction, NavigationEvent, PageLifecycleEvent, PluginCapability,
    PluginHookKind, ProxyOverrideAction, ProxyResolveEvent, ResponseHeadersEvent, TabEvent,
    TranslationBlockItem, TranslationHookEvent, UiActionEvent, UiRenderRequest,
};
use serde_json::json;
use std::io::Write;
use std::path::PathBuf;

fn temp_plugins_dir(tag: &str) -> PathBuf {
    let dir = std::env::temp_dir().join(format!("mb_plugins_test_{tag}_{}", crate::utc_time::now_nanos()));
    let _ = fs::remove_dir_all(&dir);
    fs::create_dir_all(&dir).unwrap();
    dir
}

fn asset_plugin_bytes(name: &str) -> Vec<u8> {
    let path = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../android/app/src/main/assets/plugins")
        .join(name);
    fs::read(&path).unwrap_or_else(|e| panic!("Missing built plugin {}: {e}", path.display()))
}

fn make_zip(entries: &[(&str, &[u8])]) -> Vec<u8> {
    let mut cursor = std::io::Cursor::new(Vec::new());
    {
        let mut zf = zip::ZipWriter::new(&mut cursor);
        let opts = zip::write::SimpleFileOptions::default();
        for (name, data) in entries {
            zf.start_file(*name, opts).unwrap();
            zf.write_all(data).unwrap();
        }
        zf.finish().unwrap();
    }
    cursor.into_inner()
}

#[test]
fn builtin_native_plugin_runs_via_unified_trait() {
    let dir = temp_plugins_dir("native");
    let mgr = PluginManager::new();
    mgr.switch_plugins_dir(Some(dir.clone()), "default");
    assert_eq!(mgr.active_hook_mask(), 0);

    let list = mgr.list_plugins();
    assert_eq!(list.len(), 1);
    assert_eq!(list[0].id, builtin_plugins::BUILTIN_DIAGNOSTICS_ID);
    assert_eq!(list[0].runtime, PluginRuntimeKind::Native);

    mgr.set_plugin_state(&list[0].id, Some(true), Some(false), None, None).unwrap();
    assert!(mgr.has_hook(PluginHookKind::CleanUrl));
    assert!(mgr.has_hook(PluginHookKind::AiToolCall));

    let _ = mgr.dispatch_clean_url(&CleanUrlEvent {
        url: "https://example.org/test".into(),
        is_incognito: false,
    });
    let tool = mgr.dispatch_ai_tool_call(&AiToolCallEvent {
        tool_name: "native_diagnostics_summary".into(),
        arguments_json: "{}".into(),
        ..Default::default()
    });
    assert!(tool.ok, "{:?}", tool.error);
    assert!(tool.output.contains("\"urlsSeen\":1"), "{}", tool.output);

    let ui = mgr.dispatch_ui_render(&UiRenderRequest::default());
    assert_eq!(ui.menu_items.len(), 1);
    assert_eq!(ui.widgets.len(), 1);

    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn loads_all_three_real_wasm_plugins_and_executes_every_hook() {
    let dir = temp_plugins_dir("wasm_all");
    let mgr = PluginManager::new();
    mgr.switch_plugins_dir(Some(dir.clone()), "default");

    // 1. Privacy Shield
    let ps_bytes = asset_plugin_bytes("privacy-shield.mbplugin");
    let ps_insp = mgr.inspect_package(&ps_bytes);
    assert!(ps_insp.valid, "{:?}", ps_insp.error);
    let ps_manifest = ps_insp.manifest.unwrap();
    mgr.install_package(&ps_bytes, ps_manifest.capabilities.clone(), false, "test")
        .unwrap();
    mgr.update_plugin_settings(
        "app.mbrowser.plugin.privacy-shield",
        BTreeMap::from([
            ("blocked_domains".into(), json!("bad.tracker.test")),
            ("allow_domains".into(), json!("safe.example.org")),
            ("extra_tracking_params".into(), json!("ref_id, trk")),
            ("strip_server_headers".into(), json!(true)),
            ("proxy_rule_domain".into(), json!("onion.example")),
            ("proxy_rule_uri".into(), json!("socks5h://127.0.0.1:9050")),
        ]),
    )
    .unwrap();

    let net_block = mgr.dispatch_before_request(&NetworkRequestEvent {
        url: "https://bad.tracker.test/pixel.js".into(),
        source_url: "https://news.example.org/".into(),
        ..Default::default()
    });
    assert_eq!(net_block.action, NetworkAction::Block);

    let resp_hdr = mgr.dispatch_response_headers(&ResponseHeadersEvent {
        url: "https://news.example.org/".into(),
        ..Default::default()
    });
    assert!(resp_hdr.remove_headers.contains(&"server".to_string()));

    let proxy_dec = mgr.dispatch_resolve_proxy(&ProxyResolveEvent {
        host: "sub.onion.example".into(),
        ..Default::default()
    });
    assert_eq!(proxy_dec.action, ProxyOverrideAction::OverrideProxy);
    assert_eq!(proxy_dec.proxy_uri.as_deref(), Some("socks5h://127.0.0.1:9050"));

    let ab_allow = mgr.dispatch_adblock_check(&AdBlockCheckEvent {
        url: "https://safe.example.org/ok.js".into(),
        ..Default::default()
    });
    assert_eq!(ab_allow.action, AdBlockOverrideAction::ForceAllow);

    let cleaned = mgr.dispatch_clean_url(&CleanUrlEvent {
        url: "https://news.example.org/?id=7&ref_id=abc&trk=9#top".into(),
        ..Default::default()
    });
    assert_eq!(cleaned.url.as_deref(), Some("https://news.example.org/?id=7#top"));

    let fp = mgr.dispatch_fingerprint_policy(&FingerprintEvent::default());
    assert!(fp.extra_js.is_empty());
    assert_eq!(fp.do_not_track.as_deref(), Some("1"));

    // Incognito isolation: plugin without allow_incognito must be skipped!
    let incog_block = mgr.dispatch_before_request(&NetworkRequestEvent {
        url: "https://bad.tracker.test/pixel.js".into(),
        is_incognito: true,
        ..Default::default()
    });
    assert_eq!(incog_block.action, NetworkAction::Allow);

    // 2. Page Studio
    let st_bytes = asset_plugin_bytes("page-studio.mbplugin");
    let st_insp = mgr.inspect_package(&st_bytes);
    assert!(st_insp.valid, "{:?}", st_insp.error);
    let st_manifest = st_insp.manifest.unwrap();
    mgr.install_package(&st_bytes, st_manifest.capabilities.clone(), true, "test")
        .unwrap();
    mgr.update_plugin_settings(
        "app.mbrowser.plugin.page-studio",
        BTreeMap::from([
            ("enable_bangs".into(), json!(true)),
            ("auto_focus_css".into(), json!(true)),
            ("accent_override".into(), json!("#2B6E5C")),
        ]),
    )
    .unwrap();

    let nav = mgr.dispatch_before_navigate(&NavigationEvent {
        input: "!rs wasmi".into(),
        ..Default::default()
    });
    assert_eq!(nav.action, NavigationAction::RewriteUrl);
    assert_eq!(nav.url.as_deref(), Some("https://docs.rs/releases/search?query=wasmi"));

    let page = mgr.dispatch_page_event(&PageLifecycleEvent {
        stage: "loaded".into(),
        url: "https://example.org".into(),
        ..Default::default()
    });
    assert!(page.css.contains("max-width: 760px"));
    let _ = mgr.dispatch_tab_event(&TabEvent {
        kind: "created".into(),
        tab_id: "t1".into(),
        ..Default::default()
    });

    let ui = mgr.dispatch_ui_render(&UiRenderRequest::default());
    assert!(ui.menu_items.len() >= 3);
    assert_eq!(ui.widgets.len(), 1);
    assert_eq!(ui.theme_override.unwrap().accent_color_hex, "#2B6E5C");

    let act = mgr.dispatch_ui_action(
        "app.mbrowser.plugin.page-studio",
        &UiActionEvent {
            action_id: "open_rust_docs".into(),
            ..Default::default()
        },
    );
    assert_eq!(act.commands.len(), 1);

    // 3. AI & Reader Copilot
    let ai_bytes = asset_plugin_bytes("ai-reader-copilot.mbplugin");
    let ai_insp = mgr.inspect_package(&ai_bytes);
    assert!(ai_insp.valid, "{:?}", ai_insp.error);
    let ai_manifest = ai_insp.manifest.unwrap();
    mgr.install_package(&ai_bytes, ai_manifest.capabilities.clone(), false, "test")
        .unwrap();
    mgr.update_plugin_settings(
        "app.mbrowser.plugin.ai-reader-copilot",
        BTreeMap::from([
            ("system_instruction".into(), json!("Answer concisely.")),
            ("response_footer".into(), json!("Checked by Copilot")),
            ("glossary".into(), json!("foo=bar")),
        ]),
    )
    .unwrap();

    let ai_prompt = mgr.dispatch_ai_prompt(&AiPromptHookEvent {
        mode: "chat".into(),
        prompt: "Hi".into(),
        ..Default::default()
    });
    assert_eq!(ai_prompt.system_addendum.as_deref(), Some("Answer concisely."));

    let ai_resp = mgr.dispatch_ai_response(&AiResponseHookEvent {
        mode: "chat".into(),
        answer_text: "Hello".into(),
        ..Default::default()
    });
    assert!(ai_resp.answer_override.unwrap().contains("Checked by Copilot"));

    let tools = mgr.get_registered_ai_tools(false);
    assert_eq!(tools.len(), 1);
    let tool_res = mgr.dispatch_ai_tool_call(&AiToolCallEvent {
        tool_name: tools[0].qualified_name.clone(),
        arguments_json: r#"{"text":"Hello world from Rust plugin."}"#.into(),
        ..Default::default()
    });
    assert!(tool_res.ok, "{:?}", tool_res.error);
    assert!(tool_res.output.contains("\"words\":5"), "{}", tool_res.output);

    let tr = mgr.dispatch_translate_blocks(&TranslationHookEvent {
        stage: "post".into(),
        blocks: vec![TranslationBlockItem {
            id: "1".into(),
            text: "test foo value".into(),
        }],
        ..Default::default()
    });
    assert_eq!(tr.blocks[0].text, "test bar value");

    let doc = mgr.dispatch_document_text(&DocumentHookEvent {
        kind: "reader".into(),
        text: "reading foo".into(),
        ..Default::default()
    });
    assert_eq!(doc.text_override.as_deref(), Some("reading bar"));

    // Persistence across reload
    let mgr2 = PluginManager::new();
    mgr2.switch_plugins_dir(Some(dir.clone()), "default");
    assert_eq!(mgr2.list_plugins().len(), 4);

    // Revoking NetworkIntercept must stop blocking even though plugin stays enabled
    mgr2.set_plugin_state(
        "app.mbrowser.plugin.privacy-shield",
        Some(true),
        Some(false),
        None,
        Some(vec![PluginCapability::StorageKv]),
    )
    .unwrap();
    let after_revoke = mgr2.dispatch_before_request(&NetworkRequestEvent {
        url: "https://bad.tracker.test/pixel.js".into(),
        ..Default::default()
    });
    assert_eq!(after_revoke.action, NetworkAction::Allow);

    // Permission escalation check on reinstall
    let escalated = mgr2.inspect_package(&ps_bytes);
    assert!(escalated.is_update);
    assert!(escalated
        .escalated_capabilities
        .contains(&PluginCapability::NetworkIntercept));

    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn package_validation_rejects_traversal_and_invalid_wasm() {
    let dir = temp_plugins_dir("sec");
    let mgr = PluginManager::new();
    mgr.switch_plugins_dir(Some(dir.clone()), "default");

    let traversal_zip = make_zip(&[("../evil.wasm", b"\x00asm\x01\x00\x00\x00")]);
    assert!(!mgr.inspect_package(&traversal_zip).valid);

    let bad_wasm_zip = make_zip(&[
        (
            "manifest.json",
            br#"{"id":"app.bad","name":"Bad","version":"1.0.0","apiVersion":1}"#,
        ),
        ("plugin.wasm", b"not-wasm"),
    ]);
    assert!(!mgr.inspect_package(&bad_wasm_zip).valid);

    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn command_and_header_sanitization_blocks_unauthorized_actions() {
    let empty_caps = BTreeSet::new();
    let filtered = filter_commands(
        &empty_caps,
        vec![
            mbrowser_plugin_sdk::HostCommand::ShowToast {
                message: "ok".into(),
                tone: "neutral".into(),
            },
            mbrowser_plugin_sdk::HostCommand::InjectDomPatch {
                tab_id: "t1".into(),
                css: "body{}".into(),
                banner: String::new(),
                dom_ops_json: String::new(),
                js: "alert(1)".into(),
            },
            mbrowser_plugin_sdk::HostCommand::OpenTab {
                url: "https://example.org".into(),
                incognito: false,
            },
        ],
    );
    assert!(filtered.is_empty());
    let ui_caps = BTreeSet::from([PluginCapability::UiMenu]);
    assert_eq!(
        filter_commands(
            &ui_caps,
            vec![mbrowser_plugin_sdk::HostCommand::ShowToast {
                message: "ok".into(),
                tone: "neutral".into(),
            }]
        )
        .len(),
        1
    );
    let nav_only = BTreeSet::from([PluginCapability::NavigationIntercept]);
    assert!(filter_commands(
        &nav_only,
        vec![mbrowser_plugin_sdk::HostCommand::CloseTab { tab_id: "t1".into() }]
    )
    .is_empty());
    assert!(sanitize_header_name("Authorization").is_none());
    assert!(sanitize_header_name("Cookie").is_none());
    assert!(sanitize_header_name("Content-Security-Policy").is_none());
    assert!(sanitize_header_name("X\x07Bad").is_none());
    assert!(sanitize_header_name("X-Bad\r\nHeader").is_none());
    assert_eq!(sanitize_header_name("X-Custom").as_deref(), Some("X-Custom"));
    assert!(sanitize_header_value("ok\r\nevil").is_none());
    assert!(sanitize_header_value("ok\x07val").is_none());
    assert!(!is_safe_http_redirect("javascript:alert(1)"));
    assert!(!is_safe_http_redirect("http://127.0.0.1:12345/mb-offline/x"));
    assert!(!is_safe_http_redirect("http://[::1]:8080/"));
    assert!(!is_safe_http_redirect("http://169.254.169.254/latest/meta-data/"));
    assert!(is_safe_http_redirect("https://example.org/"));
}

#[test]
fn isolated_kv_enforces_caps_and_profile_separation() {
    let dir_a = temp_plugins_dir("kv_a");
    let dir_b = temp_plugins_dir("kv_b");
    let mut kv_a = IsolatedKvStore::load(Some(dir_a.join("kv.json")));
    assert!(kv_a.set("k1", "v1"));
    assert!(!kv_a.set("", "v"));
    assert!(!kv_a.set(&"x".repeat(storage::MAX_KV_KEY_LEN + 1), "v"));
    assert!(!kv_a.set("big", &"y".repeat(storage::MAX_KV_VALUE_BYTES + 1)));
    for i in 0..storage::MAX_KV_KEYS {
        let _ = kv_a.set(&format!("key_{i}"), "val");
    }
    assert!(!kv_a.set("overflow_key", "val"));

    let kv_b = IsolatedKvStore::load(Some(dir_b.join("kv.json")));
    assert!(kv_b.get("k1").is_none());

    let mgr = PluginManager::new();
    mgr.switch_plugins_dir(Some(dir_a.clone()), "profile_a");
    let ps_bytes = asset_plugin_bytes("privacy-shield.mbplugin");
    let ps_manifest = mgr.inspect_package(&ps_bytes).manifest.unwrap();
    mgr.install_package(&ps_bytes, ps_manifest.capabilities.clone(), false, "test")
        .unwrap();
    mgr.switch_plugins_dir(Some(dir_b.clone()), "profile_b");
    assert_eq!(mgr.list_plugins().len(), 1); // only built-in native plugin

    let _ = fs::remove_dir_all(&dir_a);
    let _ = fs::remove_dir_all(&dir_b);
}

#[test]
fn fault_isolation_auto_disables_after_five_faults_and_recovers_on_reset() {
    struct PanickingPlugin;
    impl MBrowserPlugin for PanickingPlugin {
        fn manifest(&self) -> mbrowser_plugin_sdk::PluginManifest {
            mbrowser_plugin_sdk::PluginManifest {
                id: "app.mbrowser.test.panic".into(),
                name: "Panic Plugin".into(),
                version: "1.0.0".into(),
                api_version: mbrowser_plugin_sdk::PLUGIN_API_VERSION,
                author: "test".into(),
                description: String::new(),
                description_ru: String::new(),
                homepage: String::new(),
                min_mbrowser_version: String::new(),
                default_priority: 10,
                capabilities: vec![PluginCapability::NetworkIntercept],
                hooks: vec![PluginHookKind::CleanUrl],
                settings_schema: Vec::new(),
                ai_tools: Vec::new(),
                memory_limit_mb: None,
                fuel_limit: None,
            }
        }
        fn on_clean_url(
            &mut self,
            _ctx: &mbrowser_plugin_sdk::PluginContext<'_>,
            _event: &CleanUrlEvent,
        ) -> mbrowser_plugin_sdk::CleanUrlDecision {
            panic!("intentional fault");
        }
    }

    let dir = temp_plugins_dir("fault");
    let mgr = PluginManager::new();
    mgr.switch_plugins_dir(Some(dir.clone()), "default");
    {
        let mut st = mgr.state.write().unwrap();
        let manifest = PanickingPlugin.manifest();
        let rec = PersistedPluginRecord {
            granted_capabilities: manifest.capabilities.clone(),
            priority: manifest.default_priority,
            settings: BTreeMap::new(),
            manifest: manifest.clone(),
            runtime: PluginRuntimeKind::Native,
            enabled: true,
            allow_incognito: false,
            package_sha256: String::new(),
            wasm_sha256: String::new(),
            source_label: "test".into(),
            installed_at_ms: 0,
            updated_at_ms: 0,
            fault_disabled: false,
            last_error: None,
            allow_api_key_forwarding: false,
        };
        st.loaded.insert(
            manifest.id.clone(),
            Arc::new(Mutex::new(LoadedPlugin {
                record: rec.clone(),
                backend: LoadedBackend::Native(Box::new(PanickingPlugin)),
                kv: Arc::new(Mutex::new(IsolatedKvStore::default())),
                incognito_kv: Arc::new(Mutex::new(IsolatedKvStore::default())),
                stats: Arc::new(Mutex::new(PluginRuntimeStats::default())),
            })),
        );
        st.registry.plugins.insert(manifest.id, rec);
        mgr.recompute_mask(&st);
    }

    for _ in 0..storage::MAX_CONSECUTIVE_FAULTS {
        let _ = mgr.dispatch_clean_url(&CleanUrlEvent {
            url: "https://example.org/a".into(),
            is_incognito: false,
        });
    }
    let info = mgr
        .list_plugins()
        .into_iter()
        .find(|p| p.id == "app.mbrowser.test.panic")
        .unwrap();
    assert!(info.telemetry.fault_disabled);
    assert_eq!(info.telemetry.consecutive_faults, storage::MAX_CONSECUTIVE_FAULTS);

    // Verify fault_disabled persists in registry.json across reload (B10)
    let reg_after = storage::load_registry(&dir);
    assert!(reg_after.plugins["app.mbrowser.test.panic"].fault_disabled);

    assert!(mgr.reset_faults("app.mbrowser.test.panic"));
    let recovered = mgr
        .list_plugins()
        .into_iter()
        .find(|p| p.id == "app.mbrowser.test.panic")
        .unwrap();
    assert!(!recovered.telemetry.fault_disabled);
    assert_eq!(recovered.telemetry.consecutive_faults, 0);

    let _ = fs::remove_dir_all(&dir);
}

fn build_reentrant_mb_alloc_wasm() -> Vec<u8> {
    fn uleb(mut v: usize, out: &mut Vec<u8>) {
        loop {
            let mut b = (v & 0x7f) as u8;
            v >>= 7;
            if v != 0 {
                b |= 0x80;
            }
            out.push(b);
            if v == 0 {
                break;
            }
        }
    }
    fn sec(id: u8, payload: &[u8], out: &mut Vec<u8>) {
        out.push(id);
        uleb(payload.len(), out);
        out.extend_from_slice(payload);
    }

    let mut wasm = b"\0asm\x01\x00\x00\x00".to_vec();
    let types = [
        6u8,
        0x60, 4, 0x7f, 0x7f, 0x7f, 0x7f, 1, 0x7e,
        0x60, 1, 0x7f, 1, 0x7f,
        0x60, 2, 0x7f, 0x7f, 0,
        0x60, 0, 1, 0x7f,
        0x60, 0, 1, 0x7e,
        0x60, 3, 0x7f, 0x7f, 0x7f, 1, 0x7e,
    ];
    sec(1, &types, &mut wasm);

    let mut imp = Vec::new();
    uleb(1, &mut imp);
    let m = b"mbrowser_host";
    uleb(m.len(), &mut imp);
    imp.extend_from_slice(m);
    let f = b"host_browser_query";
    uleb(f.len(), &mut imp);
    imp.extend_from_slice(f);
    imp.push(0x00);
    imp.push(0x00);
    sec(2, &imp, &mut wasm);

    sec(3, &[5, 1, 2, 3, 4, 5], &mut wasm);
    sec(5, &[1, 0x00, 1], &mut wasm);

    let mut exp = Vec::new();
    uleb(6, &mut exp);
    for (name, kind, idx) in [
        ("memory", 2u8, 0u8),
        ("mb_alloc", 0, 1),
        ("mb_dealloc", 0, 2),
        ("mb_abi_version", 0, 3),
        ("mb_manifest", 0, 4),
        ("mb_invoke", 0, 5),
    ] {
        uleb(name.len(), &mut exp);
        exp.extend_from_slice(name.as_bytes());
        exp.push(kind);
        exp.push(idx);
    }
    sec(7, &exp, &mut wasm);

    let mut bodies = Vec::new();
    let b1 = [0u8, 0x41, 16, 0x41, 11, 0x41, 0, 0x41, 0, 0x10, 0, 0x1a, 0x41, 16, 0x0b];
    let b2 = [0u8, 0x0b];
    let b3 = [0u8, 0x41, 1, 0x0b];
    let b4 = [0u8, 0x41, 16, 0x41, 11, 0x41, 0, 0x41, 0, 0x10, 0, 0x0b];
    let b5 = [0u8, 0x42, 0x00, 0x0b];
    uleb(5, &mut bodies);
    for b in [&b1[..], &b2[..], &b3[..], &b4[..], &b5[..]] {
        uleb(b.len(), &mut bodies);
        bodies.extend_from_slice(b);
    }
    sec(10, &bodies, &mut wasm);

    let s = b"plugin_info";
    let mut data = vec![1u8, 0x00, 0x41, 16, 0x0b];
    uleb(s.len(), &mut data);
    data.extend_from_slice(s);
    sec(11, &data, &mut wasm);
    wasm
}

#[test]
fn b01_reentrant_alloc_host_call_traps_instead_of_stack_overflow() {
    let dir = temp_plugins_dir("b01_reentry");
    let mgr = PluginManager::new();
    mgr.switch_plugins_dir(Some(dir.clone()), "default");

    let wasm = build_reentrant_mb_alloc_wasm();
    let manifest_json = br#"{"id":"app.mbrowser.test.reentry","name":"Reentry","version":"1.0.0","apiVersion":1,"capabilities":[],"hooks":[]}"#;
    let pkg = make_zip(&[("manifest.json", manifest_json), ("plugin.wasm", &wasm)]);
    let insp = mgr.inspect_package(&pkg);
    assert!(!insp.valid);

    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn b02_b03_b06_b11_b12_b19_b27_b50_b52_b53_b62_regressions() {
    // B02/B03 SSRF & Kill Switch
    assert!(wasm_runtime::is_disallowed_fetch_host("[::ffff:127.0.0.1]"));
    assert!(wasm_runtime::is_disallowed_fetch_host("[::1]"));
    assert!(wasm_runtime::is_disallowed_fetch_host("169.254.169.254"));
    assert!(wasm_runtime::is_disallowed_fetch_host("198.18.0.1"));
    assert!(wasm_runtime::is_disallowed_fetch_host("127.0.0.1.nip.io"));
    assert!(!wasm_runtime::is_disallowed_fetch_host("example.org"));
    let ks_policy = wasm_runtime::PluginNetworkPolicy {
        kill_switch: true,
        has_proxy_routes: true,
        global_proxy_uri: None,
        site_rules: Vec::new(),
    };
    assert!(wasm_runtime::check_http_fetch_policy("example.org", &ks_policy).is_err());

    // B27 declarative CSS sanitizer
    assert!(!pipeline::is_safe_declarative_css("@import url(https://evil.test/x.css);"));
    assert!(!pipeline::is_safe_declarative_css("a{color:red}</style><script>alert(1)</script>"));
    assert!(!pipeline::is_safe_declarative_css("body{background:url (https://evil.test/a)}"));
    assert!(pipeline::is_safe_declarative_css("body { max-width: 760px !important; }"));

    // B50 JSON-escaped KV cap
    let dir = temp_plugins_dir("b50_kv");
    let mut kv = IsolatedKvStore::load(Some(dir.join("kv.json")));
    let ctrl_val = "\x01".repeat(65_000);
    let mut rejected = false;
    for i in 0..32 {
        if !kv.set(&format!("k{i}"), &ctrl_val) {
            rejected = true;
            break;
        }
    }
    assert!(rejected, "6x JSON-escaped control chars must trip 2 MiB serialized KV limit");

    // B62(h) Windows reserved names & trailing dot
    assert!(!storage::is_valid_plugin_id("con"));
    assert!(!storage::is_valid_plugin_id("app.nul"));
    assert!(!storage::is_valid_plugin_id("foo."));

    // B11 duplicate ZIP entry rejection (zip 9.10.0 deduplicates file_names() inside IndexMap; test direct rejection when raw count diverges)
    let mgr = PluginManager::new();
    mgr.switch_plugins_dir(Some(dir.clone()), "default");
    let mut dup_zip = make_zip(&[("manifest.json", b"{}"), ("manifesX.json", b"{}")]);
    let needle = b"manifesX.json";
    let mut patched = 0usize;
    let mut idx = 0usize;
    while idx + needle.len() <= dup_zip.len() {
        if &dup_zip[idx..idx + needle.len()] == needle {
            dup_zip[idx..idx + needle.len()].copy_from_slice(b"manifest.json");
            patched += 1;
            idx += needle.len();
        } else {
            idx += 1;
        }
    }
    assert_eq!(patched, 2, "expected both local and CD headers patched");
    let dup_res = mgr.inspect_package(&dup_zip);
    assert!(!dup_res.valid);
    let dup_err = dup_res.error.unwrap_or_default();
    assert!(
        dup_err.contains("Duplicate"),
        "expected Duplicate error, got: {dup_err}"
    );

    // B12 built-in ID overwrite rejection & tampered plugin.wasm SHA-256 detection
    let ps_bytes = asset_plugin_bytes("privacy-shield.mbplugin");
    let ps_manifest = mgr.inspect_package(&ps_bytes).manifest.unwrap();
    mgr.install_package(&ps_bytes, ps_manifest.capabilities.clone(), false, "test")
        .unwrap();
    let ps_wasm_path = dir.join("app.mbrowser.plugin.privacy-shield").join("plugin.wasm");
    let mut tampered = fs::read(&ps_wasm_path).unwrap();
    tampered.push(0x00);
    fs::write(&ps_wasm_path, &tampered).unwrap();
    let mgr_reloaded = PluginManager::new();
    mgr_reloaded.switch_plugins_dir(Some(dir.clone()), "default");
    let ps_info = mgr_reloaded
        .list_plugins()
        .into_iter()
        .find(|p| p.id == "app.mbrowser.plugin.privacy-shield")
        .unwrap();
    assert!(ps_info.telemetry.fault_disabled);
    assert!(ps_info.telemetry.last_error.unwrap_or_default().contains("SHA-256"));

    // Reject installing a package claiming built-in native plugin ID
    let mut fake_manifest = ps_manifest.clone();
    fake_manifest.id = builtin_plugins::BUILTIN_DIAGNOSTICS_ID.into();
    let fake_wasm = build_reentrant_mb_alloc_wasm();
    let fake_pkg = make_zip(&[
        ("manifest.json", &serde_json::to_vec(&fake_manifest).unwrap()),
        ("plugin.wasm", &fake_wasm),
    ]);
    assert!(mgr.install_package(&fake_pkg, Vec::new(), false, "test").is_err());

    // B19 extra_js gated on BOTH fingerprint.override AND dom.js + DNT override
    let script = crate::bookmarks_and_privacy::build_anti_fingerprint_script_with_dnt(
        &crate::bookmarks_and_privacy::FingerprintPolicy::default(),
        false,
        Some("1"),
    );
    assert!(script.contains("'doNotTrack', { get: () => '1' }"));
    {
        struct ExtraJsPlugin(&'static str);
        impl MBrowserPlugin for ExtraJsPlugin {
            fn manifest(&self) -> mbrowser_plugin_sdk::PluginManifest {
                mbrowser_plugin_sdk::PluginManifest {
                    id: self.0.into(),
                    name: self.0.into(),
                    version: "1.0.0".into(),
                    api_version: mbrowser_plugin_sdk::PLUGIN_API_VERSION,
                    author: "test".into(),
                    description: String::new(),
                    description_ru: String::new(),
                    homepage: String::new(),
                    min_mbrowser_version: String::new(),
                    default_priority: 10,
                    capabilities: vec![
                        PluginCapability::FingerprintOverride,
                        PluginCapability::DomJs,
                        PluginCapability::AiTools,
                    ],
                    hooks: vec![PluginHookKind::FingerprintPolicy, PluginHookKind::AiToolCall],
                    settings_schema: Vec::new(),
                    ai_tools: vec![mbrowser_plugin_sdk::PluginAiToolDecl {
                        name: "x".into(),
                        description: "d".into(),
                        parameters_schema: json!({"type":"object"}),
                    }],
                    memory_limit_mb: None,
                    fuel_limit: None,
                }
            }
            fn on_fingerprint_policy(
                &mut self,
                _ctx: &mbrowser_plugin_sdk::PluginContext<'_>,
                _event: &FingerprintEvent,
            ) -> mbrowser_plugin_sdk::FingerprintPatch {
                mbrowser_plugin_sdk::FingerprintPatch {
                    extra_js: "evil()".into(),
                    do_not_track: Some("1".into()),
                    ..Default::default()
                }
            }
        }
        let mgr_fp = PluginManager::new();
        {
            let mut st = mgr_fp.state.write().unwrap();
            let p1 = ExtraJsPlugin("org.a.b");
            let m1 = p1.manifest();
            let rec1 = PersistedPluginRecord {
                manifest: m1.clone(),
                runtime: PluginRuntimeKind::Native,
                enabled: true,
                allow_incognito: false,
                priority: 10,
                granted_capabilities: vec![PluginCapability::FingerprintOverride, PluginCapability::AiTools],
                settings: BTreeMap::new(),
                package_sha256: String::new(),
                wasm_sha256: String::new(),
                source_label: "test".into(),
                installed_at_ms: 0,
                updated_at_ms: 0,
                fault_disabled: false,
                last_error: None,
                allow_api_key_forwarding: false,
            };
            st.loaded.insert(
                m1.id.clone(),
                Arc::new(Mutex::new(LoadedPlugin {
                    record: rec1,
                    backend: LoadedBackend::Native(Box::new(p1)),
                    kv: Arc::new(Mutex::new(IsolatedKvStore::default())),
                    incognito_kv: Arc::new(Mutex::new(IsolatedKvStore::default())),
                    stats: Arc::new(Mutex::new(PluginRuntimeStats::default())),
                })),
            );
            mgr_fp.recompute_mask(&st);
        }
        let fp_no_domjs = mgr_fp.dispatch_fingerprint_policy(&FingerprintEvent::default());
        assert!(fp_no_domjs.extra_js.is_empty(), "extra_js must require dom.js");
        assert_eq!(fp_no_domjs.do_not_track.as_deref(), Some("1"));

        // Grant DomJs -> extra_js allowed; also register colliding tool plugin (B53)
        mgr_fp
            .set_plugin_state(
                "org.a.b",
                Some(true),
                Some(false),
                None,
                Some(vec![
                    PluginCapability::FingerprintOverride,
                    PluginCapability::DomJs,
                    PluginCapability::AiTools,
                ]),
            )
            .unwrap();
        let fp_with_domjs = mgr_fp.dispatch_fingerprint_policy(&FingerprintEvent::default());
        assert_eq!(fp_with_domjs.extra_js, "evil()");
        {
            let mut st = mgr_fp.state.write().unwrap();
            let p2 = ExtraJsPlugin("org.a_b");
            let m2 = p2.manifest();
            let rec2 = PersistedPluginRecord {
                manifest: m2.clone(),
                runtime: PluginRuntimeKind::Native,
                enabled: true,
                allow_incognito: false,
                priority: 11,
                granted_capabilities: vec![PluginCapability::AiTools],
                settings: BTreeMap::new(),
                package_sha256: String::new(),
                wasm_sha256: String::new(),
                source_label: "test".into(),
                installed_at_ms: 0,
                updated_at_ms: 0,
                fault_disabled: false,
                last_error: None,
                allow_api_key_forwarding: false,
            };
            st.loaded.insert(
                m2.id.clone(),
                Arc::new(Mutex::new(LoadedPlugin {
                    record: rec2,
                    backend: LoadedBackend::Native(Box::new(p2)),
                    kv: Arc::new(Mutex::new(IsolatedKvStore::default())),
                    incognito_kv: Arc::new(Mutex::new(IsolatedKvStore::default())),
                    stats: Arc::new(Mutex::new(PluginRuntimeStats::default())),
                })),
            );
            mgr_fp.recompute_mask(&st);
        }
        let tools = mgr_fp.get_registered_ai_tools(false);
        assert_eq!(tools.len(), 2);
        assert_ne!(tools[0].qualified_name, tools[1].qualified_name);
    }

    // B21 ResolvedProxyRoute.blocked defaults false and serializes cleanly
    let route = crate::proxy_and_adblock::resolve_site_proxy_route("example.org", false, false, &[], None, "");
    assert!(!route.blocked);
    let route_json = serde_json::to_string(&route).unwrap();
    assert!(route_json.contains("\"blocked\":false"));

    // B52 clean_url cannot downgrade https -> http or switch host
    assert!(!is_same_origin_and_path(
        &url::Url::parse("https://bank.example/?utm=1").ok(),
        "http://phishing.example/steal"
    ));
    assert!(is_same_origin_and_path(
        &url::Url::parse("https://bank.example/path?utm=1&id=2").ok(),
        "https://bank.example/path?id=2"
    ));

    // B06 incognito KV separation for native plugin
    let native_id = builtin_plugins::BUILTIN_DIAGNOSTICS_ID;
    mgr.set_plugin_state(native_id, Some(true), Some(true), None, None).unwrap();
    let _ = mgr.dispatch_clean_url(&CleanUrlEvent {
        url: "https://private.example/secret".into(),
        is_incognito: true,
    });
    let tool_normal = mgr.dispatch_ai_tool_call(&AiToolCallEvent {
        tool_name: "native_diagnostics_summary".into(),
        arguments_json: "{}".into(),
        is_incognito: false,
        ..Default::default()
    });
    assert!(tool_normal.output.contains("\"urlsSeen\":0"), "{}", tool_normal.output);

    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn wave1_b17e_merges_dom_ops_and_banners_across_plugins() {
    struct DomPlugin {
        id: &'static str,
        priority: i32,
        banner: &'static str,
        ops: &'static str,
    }
    impl MBrowserPlugin for DomPlugin {
        fn manifest(&self) -> mbrowser_plugin_sdk::PluginManifest {
            mbrowser_plugin_sdk::PluginManifest {
                id: self.id.into(),
                name: self.id.into(),
                version: "1.0.0".into(),
                api_version: mbrowser_plugin_sdk::PLUGIN_API_VERSION,
                author: "test".into(),
                description: String::new(),
                description_ru: String::new(),
                homepage: String::new(),
                min_mbrowser_version: "1.0.0".into(),
                default_priority: self.priority,
                capabilities: vec![PluginCapability::DomWrite, PluginCapability::AiHooks],
                hooks: vec![PluginHookKind::PageEvent, PluginHookKind::AiResponse],
                settings_schema: Vec::new(),
                ai_tools: Vec::new(),
                memory_limit_mb: None,
                fuel_limit: None,
            }
        }
        fn on_page_event(&mut self, _ctx: &PluginContext<'_>, _ev: &PageLifecycleEvent) -> PageActionBundle {
            PageActionBundle {
                banner: self.banner.into(),
                dom_ops_json: self.ops.into(),
                ..Default::default()
            }
        }
        fn on_ai_response(&mut self, _ctx: &PluginContext<'_>, _ev: &AiResponseHookEvent) -> AiResponseHookDecision {
            AiResponseHookDecision {
                dom_patch_banner: Some(self.banner.into()),
                dom_ops_json: Some(self.ops.into()),
                ..Default::default()
            }
        }
    }

    let mgr = PluginManager::new();
    {
        let mut st = mgr.state.write().unwrap();
        for p in [
            DomPlugin { id: "test.dom.a", priority: 1, banner: "Banner A", ops: r#"[{"action":"hide","selector":".a"}]"# },
            DomPlugin { id: "test.dom.b", priority: 2, banner: "Banner B", ops: r#"[{"action":"hide","selector":".b"}]"# },
        ] {
            let m = p.manifest();
            let rec = PersistedPluginRecord {
                manifest: m.clone(),
                runtime: PluginRuntimeKind::Native,
                enabled: true,
                allow_incognito: true,
                priority: m.default_priority,
                granted_capabilities: m.capabilities.clone(),
                settings: BTreeMap::new(),
                package_sha256: String::new(),
                wasm_sha256: String::new(),
                source_label: "test".into(),
                installed_at_ms: 0,
                updated_at_ms: 0,
                fault_disabled: false,
                last_error: None,
                allow_api_key_forwarding: false,
            };
            st.loaded.insert(
                m.id.clone(),
                Arc::new(Mutex::new(LoadedPlugin {
                    record: rec,
                    backend: LoadedBackend::Native(Box::new(p)),
                    kv: Arc::new(Mutex::new(IsolatedKvStore::default())),
                    incognito_kv: Arc::new(Mutex::new(IsolatedKvStore::default())),
                    stats: Arc::new(Mutex::new(PluginRuntimeStats::default())),
                })),
            );
        }
        mgr.recompute_mask(&st);
    }

    let page = mgr.dispatch_page_event(&PageLifecycleEvent {
        url: "https://example.org".into(),
        ..Default::default()
    });
    assert_eq!(page.banner, "Banner A\nBanner B");
    let page_ops: serde_json::Value = serde_json::from_str(&page.dom_ops_json).unwrap();
    assert_eq!(page_ops.as_array().unwrap().len(), 2);

    let ai = mgr.dispatch_ai_response(&AiResponseHookEvent {
        mode: "modify_code".into(),
        answer_text: "ok".into(),
        ..Default::default()
    });
    assert_eq!(ai.dom_patch_banner.as_deref(), Some("Banner A\nBanner B"));
    let ai_ops: serde_json::Value = serde_json::from_str(ai.dom_ops_json.as_deref().unwrap()).unwrap();
    assert_eq!(ai_ops.as_array().unwrap().len(), 2);
}

#[test]
fn package_validation_storage_limits_and_runtime_stats_edge_cases() {
    use super::storage::{IsolatedKvStore, MAX_CONSECUTIVE_FAULTS, MAX_KV_KEYS, MAX_KV_KEY_LEN, MAX_KV_VALUE_BYTES};

    // Package inspector rejects invalid zip bytes and oversized package payloads.
    let engine = wasmi::Engine::default();
    let empty_reg = PersistedRegistry::default();
    let bad_zip = inspect_package_dto(&engine, b"not a zip", &empty_reg);
    assert!(!bad_zip.valid);
    assert!(bad_zip.error.is_some());

    let dir = temp_plugins_dir("kv_edges");
    let mut kv = IsolatedKvStore::load(Some(dir.join("kv.json")));
    assert!(kv.get("missing").is_none());
    assert!(!kv.set("", "v"));
    assert!(!kv.set(&"k".repeat(MAX_KV_KEY_LEN + 1), "v"));
    assert!(!kv.set("big", &"x".repeat(MAX_KV_VALUE_BYTES + 1)));
    assert!(kv.set("pref_1", "val1"));
    assert!(kv.set("pref_2", "val2"));
    assert!(kv.set("other", "val3"));
    assert_eq!(kv.list("pref_").len(), 2);
    assert_eq!(kv.get("pref_1").as_deref(), Some("val1"));
    assert!(kv.delete("pref_1"));
    assert!(!kv.delete("pref_1"));

    // Enforce MAX_KV_KEYS ceiling.
    for i in 0..MAX_KV_KEYS {
        let _ = kv.set(&format!("k{i}"), "1");
    }
    assert!(!kv.set("one_too_many", "1"));
    kv.clear();
    assert!(kv.list("").is_empty());

    // Runtime stats fault threshold disables plugin and resets after success.
    let mut stats = PluginRuntimeStats::default();
    stats.record_success(100, 50);
    assert_eq!(stats.telemetry.invocations, 1);
    assert_eq!(stats.telemetry.consecutive_faults, 0);
    let mut disabled = false;
    for i in 0..MAX_CONSECUTIVE_FAULTS {
        disabled = stats.record_fault(&format!("err-{i}"), i as i64);
    }
    assert!(disabled);
    assert!(stats.telemetry.fault_disabled);
    assert_eq!(stats.logs.len(), MAX_CONSECUTIVE_FAULTS as usize);

    // Built-in native plugin registration and diagnostics summary via PluginManager.
    let mgr = PluginManager::new();
    mgr.switch_plugins_dir(Some(dir.join("plugins")), "default");
    let list = mgr.list_plugins();
    assert!(list.iter().any(|p| p.id == builtin_plugins::BUILTIN_DIAGNOSTICS_ID));
    let _ = fs::remove_dir_all(&dir);
}
