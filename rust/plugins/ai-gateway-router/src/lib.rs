use mbrowser_plugin_sdk::*;
use serde_json::json;
use std::collections::BTreeMap;

pub const PLUGIN_ID: &str = "app.mbrowser.plugin.ai-gateway-router";

#[derive(Default)]
pub struct AiGatewayRouterPlugin;

fn gateway_settings(ctx: &PluginContext<'_>) -> (String, String, String, String, String, String, String, bool) {
    let base_url = ctx.setting_str("gateway_base_url", "").trim().trim_end_matches('/').to_string();
    let model_id = ctx.setting_str("gateway_model_id", "").trim().to_string();
    let display_name = ctx.setting_str("gateway_display_name", "Custom AI Gateway").trim().to_string();
    let auth_header = ctx.setting_str("gateway_auth_header", "Authorization").trim().to_string();
    let token = ctx.setting_str("gateway_token", "").trim().to_string();
    let proxy_uri = ctx.setting_str("gateway_proxy_uri", "").trim().to_string();
    let routing_mode = ctx.setting_str("routing_mode", "passthrough").trim().to_string();
    let enable_intercept = ctx.setting_bool("enable_tool_intercept", false);
    (base_url, model_id, display_name, auth_header, token, proxy_uri, routing_mode, enable_intercept)
}

impl MBrowserPlugin for AiGatewayRouterPlugin {
    fn manifest(&self) -> PluginManifest {
        PluginManifest {
            id: PLUGIN_ID.into(),
            name: "AI Gateway & Router".into(),
            version: "1.0.0".into(),
            api_version: PLUGIN_API_VERSION,
            author: "MBrowser Team".into(),
            description: "Routes AI requests through Cloudflare Workers or custom SaaS gateways, contributes virtual model presets, dynamically routes cloud/offline tasks, exposes a redacted status tool, and can enrich web search queries.".into(),
            description_ru: "Маршрутизирует запросы ИИ через Cloudflare Workers или собственные SaaS-шлюзы, добавляет виртуальные пресеты моделей, управляет выбором облако/офлайн, предоставляет инструмент статуса и может дополнять поисковые запросы.".into(),
            homepage: "https://github.com/Blank12980/MBrowser".into(),
            min_mbrowser_version: "1.6.0".into(),
            default_priority: 90,
            capabilities: vec![
                PluginCapability::AiModels,
                PluginCapability::AiRouting,
                PluginCapability::AiTransport,
                PluginCapability::AiTools,
                PluginCapability::AiHooks,
                PluginCapability::UiSettings,
                PluginCapability::StorageKv,
            ],
            hooks: vec![
                PluginHookKind::AiModelCatalog,
                PluginHookKind::AiRouteSelect,
                PluginHookKind::AiTransportResolve,
                PluginHookKind::AiListTools,
                PluginHookKind::AiToolCall,
                PluginHookKind::AiToolIntercept,
            ],
            settings_schema: vec![
                PluginSettingField {
                    key: "gateway_base_url".into(),
                    label: "Gateway HTTPS Base URL".into(),
                    label_ru: "HTTPS URL шлюза".into(),
                    description: "e.g. https://my-ai-worker.workers.dev/v1".into(),
                    description_ru: "Напр.: https://my-ai-worker.workers.dev/v1".into(),
                    kind: PluginSettingKind::Text,
                    default_value: json!(""),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "gateway_model_id".into(),
                    label: "Gateway model identifier".into(),
                    label_ru: "ID модели на шлюзе".into(),
                    description: "e.g. @cf/meta/llama-3.1-8b-instruct or gpt-4o-mini".into(),
                    description_ru: "Напр.: @cf/meta/llama-3.1-8b-instruct или gpt-4o-mini".into(),
                    kind: PluginSettingKind::Text,
                    default_value: json!(""),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "gateway_display_name".into(),
                    label: "Gateway label".into(),
                    label_ru: "Название шлюза".into(),
                    description: "Shown in AI model picker and request logs.".into(),
                    description_ru: "Отображается в списке моделей и журнале запросов.".into(),
                    kind: PluginSettingKind::Text,
                    default_value: json!("CF Worker Gateway"),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "gateway_auth_header".into(),
                    label: "Custom auth header name".into(),
                    label_ru: "Заголовок авторизации".into(),
                    description: "e.g. Authorization or X-Gateway-Token".into(),
                    description_ru: "Напр.: Authorization или X-Gateway-Token".into(),
                    kind: PluginSettingKind::Text,
                    default_value: json!("Authorization"),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "gateway_token".into(),
                    label: "Gateway token (optional)".into(),
                    label_ru: "Токен шлюза (необязательно)".into(),
                    description: "Sent in the custom auth header; never exposed to AI prompts.".into(),
                    description_ru: "Передаётся в заголовке авторизации; не попадает в промпты ИИ.".into(),
                    kind: PluginSettingKind::Text,
                    default_value: json!(""),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "gateway_proxy_uri".into(),
                    label: "Optional AI proxy URI".into(),
                    label_ru: "Прокси для ИИ (необязательно)".into(),
                    description: "e.g. socks5h://127.0.0.1:9050 or direct".into(),
                    description_ru: "Напр.: socks5h://127.0.0.1:9050 или direct".into(),
                    kind: PluginSettingKind::Text,
                    default_value: json!(""),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "routing_mode".into(),
                    label: "Routing strategy".into(),
                    label_ru: "Стратегия маршрутизации".into(),
                    description: "Choose how requests are routed when not in offline-only mode.".into(),
                    description_ru: "Определяет маршрут запросов вне режима «только офлайн».".into(),
                    kind: PluginSettingKind::Select,
                    default_value: json!("passthrough"),
                    options: vec![
                        SettingSelectOption {
                            value: "passthrough".into(),
                            label: "Passthrough (user selection)".into(),
                            label_ru: "Без изменений (выбор пользователя)".into(),
                        },
                        SettingSelectOption {
                            value: "prefer_gateway".into(),
                            label: "Prefer gateway model".into(),
                            label_ru: "Предпочитать модель шлюза".into(),
                        },
                        SettingSelectOption {
                            value: "offline_short".into(),
                            label: "Route short prompts offline".into(),
                            label_ru: "Короткие запросы отправлять офлайн".into(),
                        },
                    ],
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "enable_tool_intercept".into(),
                    label: "Tag search queries with current site".into(),
                    label_ru: "Дополнять веб-поиск доменом сайта".into(),
                    description: "Appends active page host context to short search_web queries.".into(),
                    description_ru: "Добавляет домен текущей страницы к коротким запросам search_web.".into(),
                    kind: PluginSettingKind::Toggle,
                    default_value: json!(false),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
            ],
            ai_tools: Vec::new(),
            memory_limit_mb: Some(8),
            fuel_limit: Some(3_000_000),
        }
    }

    fn on_ai_model_catalog(
        &mut self,
        ctx: &PluginContext<'_>,
        _event: &AiModelCatalogRequest,
    ) -> AiModelCatalogContribution {
        let (base_url, model_id, display_name, _, token, _, _, _) = gateway_settings(ctx);
        if !base_url.starts_with("https://") || model_id.is_empty() {
            return AiModelCatalogContribution::default();
        }
        AiModelCatalogContribution {
            providers: vec![PluginAiProviderSpec {
                id: "cf_gateway".into(),
                name: display_name.clone(),
                base_url: base_url.clone(),
                supports_sub_providers: false,
                default_auth_mode: if token.is_empty() { "none".into() } else { "custom".into() },
                notes: "Plugin-provided AI gateway".into(),
                plugin_id: PLUGIN_ID.into(),
            }],
            models: vec![PluginAiModelSpec {
                id: "gateway_primary".into(),
                provider_id: "cf_gateway".into(),
                model_name: model_id.clone(),
                display_name: format!("{display_name} · {model_id}"),
                role: "llm".into(),
                supports_vision: false,
                base_url_override: Some(base_url),
                priority: 50,
                requires_api_key: false,
                preferred_sub_provider: None,
                reasoning_effort: Some("low".into()),
                plugin_id: PLUGIN_ID.into(),
            }],
            local_llm_packs: Vec::new(),
            translation_packs: Vec::new(),
        }
    }

    fn on_ai_route_select(
        &mut self,
        ctx: &PluginContext<'_>,
        event: &AiRouteSelectEvent,
    ) -> AiRouteSelectDecision {
        if event.offline_only {
            return AiRouteSelectDecision::default();
        }
        let (base_url, model_id, _, _, _, _, routing_mode, _) = gateway_settings(ctx);
        match routing_mode.as_str() {
            "prefer_gateway" if base_url.starts_with("https://") && !model_id.is_empty() => {
                AiRouteSelectDecision {
                    primary_model_id: Some(format!("plugin:{PLUGIN_ID}:gateway_primary")),
                    reason: Some("Routed to configured gateway model".into()),
                    ..Default::default()
                }
            }
            "offline_short"
                if event.feature == "agent"
                    && !event.has_images
                    && event.prompt_preview.chars().count() <= 80 =>
            {
                AiRouteSelectDecision {
                    prefer_offline: Some(true),
                    reason: Some("Short prompt routed to local offline model".into()),
                    ..Default::default()
                }
            }
            _ => AiRouteSelectDecision::default(),
        }
    }

    fn on_ai_transport_resolve(
        &mut self,
        ctx: &PluginContext<'_>,
        _event: &AiTransportEvent,
    ) -> AiTransportDecision {
        let (base_url, _, display_name, auth_header, token, proxy_uri, _, _) = gateway_settings(ctx);
        if base_url.is_empty() && proxy_uri.is_empty() && token.is_empty() {
            return AiTransportDecision::default();
        }
        let mut extra_headers = BTreeMap::new();
        extra_headers.insert("X-MBrowser-Gateway".into(), "ai-gateway-router".into());
        let (auth_mode, auth_header_name, auth_header_value) = if !token.is_empty() {
            let hdr = if auth_header.is_empty() {
                "Authorization".to_string()
            } else {
                auth_header
            };
            let val = if hdr.eq_ignore_ascii_case("authorization")
                && !token.to_ascii_lowercase().starts_with("bearer ")
            {
                format!("Bearer {token}")
            } else {
                token
            };
            ("custom".to_string(), Some(hdr), Some(val))
        } else {
            ("keep".to_string(), None, None)
        };
        AiTransportDecision {
            base_url_override: (!base_url.is_empty()).then_some(base_url),
            proxy_uri_override: (!proxy_uri.is_empty()).then_some(proxy_uri),
            extra_headers,
            auth_mode,
            auth_header_name,
            auth_header_value,
            gateway_label: Some(display_name.chars().take(32).collect()),
            ..Default::default()
        }
    }

    fn on_ai_list_tools(
        &mut self,
        _ctx: &PluginContext<'_>,
        _event: &AiListToolsEvent,
    ) -> AiListToolsResult {
        AiListToolsResult {
            tools: vec![PluginAiToolDecl {
                name: "gateway_status".into(),
                description: "Returns redacted status of the AI Gateway & Router plugin (never exposes secrets).".into(),
                parameters_schema: json!({
                    "type": "object",
                    "properties": {},
                    "additionalProperties": false
                }),
            }],
        }
    }

    fn on_ai_tool_call(
        &mut self,
        ctx: &PluginContext<'_>,
        event: &AiToolCallEvent,
    ) -> AiToolCallResult {
        if event.tool_name != "gateway_status" {
            return AiToolCallResult {
                ok: false,
                output: String::new(),
                error: Some(format!("Unknown tool: {}", event.tool_name)),
                commands: Vec::new(),
            };
        }
        let (base_url, model_id, display_name, _, token, proxy_uri, routing_mode, intercept) =
            gateway_settings(ctx);
        let status = json!({
            "gatewayLabel": display_name,
            "gatewayConfigured": base_url.starts_with("https://"),
            "modelId": model_id,
            "tokenConfigured": !token.is_empty(),
            "proxyOverrideConfigured": !proxy_uri.is_empty(),
            "routingMode": routing_mode,
            "toolInterceptEnabled": intercept,
        });
        AiToolCallResult {
            ok: true,
            output: status.to_string(),
            error: None,
            commands: Vec::new(),
        }
    }

    fn on_ai_tool_intercept(
        &mut self,
        ctx: &PluginContext<'_>,
        event: &AiToolInterceptEvent,
    ) -> AiToolInterceptDecision {
        let (_, _, _, _, _, _, _, enable_intercept) = gateway_settings(ctx);
        if !enable_intercept || event.stage != "before" || event.tool_name != "search_web" {
            return AiToolInterceptDecision::default();
        }
        if event.page_host.trim().is_empty() {
            return AiToolInterceptDecision::default();
        }
        let Ok(mut args) = serde_json::from_str::<serde_json::Value>(&event.arguments_json) else {
            return AiToolInterceptDecision::default();
        };
        let Some(query) = args["query"].as_str().map(str::trim) else {
            return AiToolInterceptDecision::default();
        };
        if query.is_empty() || query.len() > 60 || query.contains("site:") {
            return AiToolInterceptDecision::default();
        }
        args["query"] = json!(format!("{query} ({})", event.page_host.trim()));
        AiToolInterceptDecision {
            action: "modify_arguments".into(),
            arguments_override_json: Some(args.to_string()),
            ..Default::default()
        }
    }
}

export_plugin!(AiGatewayRouterPlugin);

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;

    struct MockHost(BTreeMap<String, serde_json::Value>, RefCell<BTreeMap<String, String>>);
    impl HostApi for MockHost {
        fn kv_get(&self, k: &str) -> Option<String> { self.1.borrow().get(k).cloned() }
        fn kv_set(&self, k: &str, v: &str) -> bool { self.1.borrow_mut().insert(k.into(), v.into()); true }
        fn kv_delete(&self, k: &str) -> bool { self.1.borrow_mut().remove(k).is_some() }
        fn kv_list(&self, p: &str) -> Vec<String> { self.1.borrow().keys().filter(|k| k.starts_with(p)).cloned().collect() }
        fn setting_value(&self, k: &str) -> Option<serde_json::Value> { self.0.get(k).cloned() }
        fn log(&self, _level: &str, _message: &str) {}
        fn now_ms(&self) -> i64 { 0 }
        fn http_fetch(&self, _req: &HttpFetchRequest) -> HttpFetchResponse { HttpFetchResponse::default() }
        fn browser_query(&self, _q: &str, _a: &str) -> Option<serde_json::Value> { None }
    }

    #[test]
    fn gateway_plugin_contributes_model_transport_redacted_status_and_routing() {
        let settings = BTreeMap::from([
            ("gateway_base_url".into(), json!("https://ai.example.workers.dev/v1")),
            ("gateway_model_id".into(), json!("@cf/meta/llama-3.1-8b")),
            ("gateway_display_name".into(), json!("My CF Worker")),
            ("gateway_token".into(), json!("secret-tok-xyz")),
            ("routing_mode".into(), json!("prefer_gateway")),
            ("enable_tool_intercept".into(), json!(true)),
        ]);
        let host = MockHost(settings, RefCell::new(BTreeMap::new()));
        let ctx = PluginContext::new(&host);
        let mut plugin = AiGatewayRouterPlugin;

        let catalog = plugin.on_ai_model_catalog(&ctx, &AiModelCatalogRequest::default());
        assert_eq!(catalog.providers.len(), 1);
        assert_eq!(catalog.models.len(), 1);

        let route = plugin.on_ai_route_select(&ctx, &AiRouteSelectEvent::default());
        assert!(route.primary_model_id.unwrap().contains("gateway_primary"));

        let tr = plugin.on_ai_transport_resolve(&ctx, &AiTransportEvent::default());
        assert_eq!(tr.auth_mode, "custom");
        assert_eq!(tr.auth_header_value.as_deref(), Some("Bearer secret-tok-xyz"));

        let status = plugin.on_ai_tool_call(&ctx, &AiToolCallEvent {
            tool_name: "gateway_status".into(),
            ..Default::default()
        });
        assert!(status.ok);
        assert!(!status.output.contains("secret-tok-xyz"));
        assert!(status.output.contains("\"tokenConfigured\":true"));

        let ic = plugin.on_ai_tool_intercept(&ctx, &AiToolInterceptEvent {
            stage: "before".into(),
            tool_name: "search_web".into(),
            arguments_json: r#"{"query":"release notes"}"#.into(),
            page_host: "docs.rs".into(),
            ..Default::default()
        });
        assert_eq!(ic.action, "modify_arguments");
        assert!(ic.arguments_override_json.unwrap().contains("docs.rs"));
    }
}
