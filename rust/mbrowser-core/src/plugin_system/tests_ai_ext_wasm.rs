use super::PluginManager;
use mbrowser_plugin_sdk::{
    AiListToolsEvent, AiRouteSelectEvent, AiToolCallEvent, AiToolInterceptEvent, AiTransportEvent,
};
use serde_json::json;
use std::collections::BTreeMap;

#[test]
fn real_wasm_ai_gateway_router_loads_and_executes_v2_hooks() {
    let manifest_dir = std::path::PathBuf::from(env!("CARGO_MANIFEST_DIR"));
    let pkg_path = manifest_dir
        .join("../../android/app/src/main/assets/plugins/ai-gateway-router.mbplugin");
    let pkg_bytes = std::fs::read(&pkg_path).expect("ai-gateway-router.mbplugin must exist");

    let mgr = PluginManager::new();
    let inspection = mgr.inspect_package(&pkg_bytes);
    assert!(inspection.valid, "Inspection failed: {:?}", inspection.error);
    let m = inspection.manifest.expect("manifest");
    assert_eq!(m.id, "app.mbrowser.plugin.ai-gateway-router");
    assert_eq!(m.api_version, 2);

    let info = mgr
        .install_package(&pkg_bytes, m.capabilities.clone(), false, "test")
        .expect("install v2 wasm");
    assert!(!info.allow_api_key_forwarding, "must default to false");

    let settings = BTreeMap::from([
        ("gateway_base_url".into(), json!("https://ai-gw.example.workers.dev/v1")),
        ("gateway_model_id".into(), json!("@cf/meta/llama-3.1-8b-instruct")),
        ("gateway_display_name".into(), json!("CF Test GW")),
        ("gateway_auth_header".into(), json!("X-GW-Key")),
        ("gateway_token".into(), json!("tok-super-secret")),
        ("routing_mode".into(), json!("prefer_gateway")),
        ("enable_tool_intercept".into(), json!(true)),
    ]);
    mgr.update_plugin_settings(&m.id, settings).expect("settings");

    let catalog = mgr.dispatch_ai_model_catalog(false);
    assert_eq!(catalog.providers.len(), 1);
    assert_eq!(catalog.models.len(), 1);
    assert!(!catalog.models[0].requires_api_key);

    let route = mgr.dispatch_ai_route_select(&AiRouteSelectEvent {
        feature: "agent".into(),
        mode: "chat".into(),
        offline_only: false,
        ..Default::default()
    });
    assert_eq!(
        route.primary_model_id.as_deref(),
        Some("plugin:app.mbrowser.plugin.ai-gateway-router:gateway_primary")
    );

    let transport = mgr.dispatch_ai_transport_resolve(&AiTransportEvent {
        feature: "agent".into(),
        base_url: "https://api.openai.com/v1".into(),
        has_api_key: true,
        ..Default::default()
    });
    assert_eq!(
        transport.base_url_override.as_deref(),
        Some("https://ai-gw.example.workers.dev/v1")
    );
    assert_eq!(transport.auth_mode, "custom");
    assert_eq!(transport.auth_header_name.as_deref(), Some("X-GW-Key"));
    assert_eq!(transport.auth_header_value.as_deref(), Some("tok-super-secret"));
    assert!(!transport.allow_api_key_forwarding);

    let tools = mgr.dispatch_ai_list_tools(&AiListToolsEvent::default());
    assert_eq!(tools.len(), 1);
    let (res, pid) = mgr.dispatch_ai_tool_call_attributed(&AiToolCallEvent {
        tool_name: tools[0].qualified_name.clone(),
        ..Default::default()
    });
    assert!(res.ok, "{:?}", res.error);
    assert_eq!(pid.as_deref(), Some("app.mbrowser.plugin.ai-gateway-router"));
    assert!(!res.output.contains("tok-super-secret"));

    let ic = mgr.dispatch_ai_tool_intercept(&AiToolInterceptEvent {
        stage: "before".into(),
        tool_name: "search_web".into(),
        arguments_json: r#"{"query":"docs"}"#.into(),
        page_host: "example.org".into(),
        ..Default::default()
    });
    assert_eq!(ic.action, "modify_arguments");
    assert!(ic.arguments_override_json.unwrap().contains("example.org"));
}
