use super::*;

impl PluginManager {
    pub fn dispatch_ui_render(&self, event: &UiRenderRequest) -> UiContributionSnapshot {
        if !self.has_hook(PluginHookKind::UiRender) {
            return UiContributionSnapshot::default();
        }
        let Ok(payload) = serde_json::to_vec(event) else {
            return UiContributionSnapshot::default();
        };
        let entries = self.ordered_eligible_entries(PluginHookKind::UiRender, event.is_incognito);
        let mut merged = UiContributionSnapshot::default();
        for (id, arc) in entries {
            let Some((raw, granted)) =
                self.invoke_plugin_arc(&id, &arc, PluginHookKind::UiRender, &payload, event.is_incognito)
            else {
                continue;
            };
            let Ok(snap) = serde_json::from_slice::<UiContributionSnapshot>(&raw) else {
                continue;
            };
            if granted.contains(&PluginCapability::UiMenu) {
                for mut item in snap.menu_items {
                    item.plugin_id = id.clone();
                    merged.menu_items.push(item);
                }
            }
            if granted.contains(&PluginCapability::UiWidgets) {
                for mut w in snap.widgets {
                    w.plugin_id = id.clone();
                    merged.widgets.push(w);
                }
            }
            if granted.contains(&PluginCapability::UiTheme) {
                if let Some(mut theme) = snap.theme_override {
                    let hex = theme.accent_color_hex.trim();
                    if is_valid_hex_color(hex) {
                        theme.accent_color_hex = hex.to_string();
                        theme.plugin_id = id.clone();
                        merged.theme_override = Some(theme);
                    }
                }
            }
            if granted.contains(&PluginCapability::DomWrite)
                && !snap.extra_cosmetic_css.trim().is_empty()
                && is_safe_declarative_css(&snap.extra_cosmetic_css)
            {
                if !merged.extra_cosmetic_css.is_empty() {
                    merged.extra_cosmetic_css.push('\n');
                }
                merged.extra_cosmetic_css.push_str(&snap.extra_cosmetic_css);
            }
            if granted.contains(&PluginCapability::ProxyOverride) {
                for mut rule in snap.proxy_rules {
                    let pat = rule.domain_pattern.trim();
                    if !pat.is_empty()
                        && pat.len() <= 253
                        && !pat.chars().any(char::is_control)
                        && crate::proxy_and_adblock::parse_proxy_uri(&rule.proxy_uri).is_some()
                    {
                        rule.plugin_id = id.clone();
                        merged.proxy_rules.push(rule);
                    }
                }
            }
        }
        merged
    }

    pub fn dispatch_ui_action(&self, plugin_id: &str, event: &UiActionEvent) -> UiActionResult {
        let Ok(payload) = serde_json::to_vec(event) else {
            return UiActionResult::default();
        };
        let entry_arc = self
            .state
            .read()
            .unwrap_or_else(|p| p.into_inner())
            .loaded
            .get(plugin_id)
            .cloned();
        let Some(entry_arc) = entry_arc else {
            return UiActionResult::default();
        };
        let Some((raw, granted)) = self.invoke_plugin_arc(
            plugin_id,
            &entry_arc,
            PluginHookKind::UiAction,
            &payload,
            event.is_incognito,
        ) else {
            return UiActionResult::default();
        };
        let mut res: UiActionResult = serde_json::from_slice(&raw).unwrap_or_default();
        res.commands = filter_commands(&granted, res.commands);
        if let Some(ref mut patch) = res.dom_patch {
            filter_dom_patch(&granted, patch);
        }
        res
    }

    pub fn dispatch_hook_json(&self, hook_name: &str, payload_json: &str) -> String {
        let Some(hook) = PluginHookKind::from_wire_name(hook_name) else {
            return "{}".into();
        };
        let raw_bytes = payload_json.as_bytes();
        match hook {
            PluginHookKind::BeforeRequest => {
                serde_json::from_slice::<NetworkRequestEvent>(raw_bytes)
                    .ok()
                    .and_then(|ev| serde_json::to_string(&self.dispatch_before_request(&ev)).ok())
            }
            PluginHookKind::ResponseHeaders => {
                serde_json::from_slice::<ResponseHeadersEvent>(raw_bytes)
                    .ok()
                    .and_then(|ev| serde_json::to_string(&self.dispatch_response_headers(&ev)).ok())
            }
            PluginHookKind::ResolveProxy => {
                serde_json::from_slice::<ProxyResolveEvent>(raw_bytes)
                    .ok()
                    .and_then(|ev| serde_json::to_string(&self.dispatch_resolve_proxy(&ev)).ok())
            }
            PluginHookKind::AdblockCheck => {
                serde_json::from_slice::<AdBlockCheckEvent>(raw_bytes)
                    .ok()
                    .and_then(|ev| serde_json::to_string(&self.dispatch_adblock_check(&ev)).ok())
            }
            PluginHookKind::CleanUrl => serde_json::from_slice::<CleanUrlEvent>(raw_bytes)
                .ok()
                .and_then(|ev| serde_json::to_string(&self.dispatch_clean_url(&ev)).ok()),
            PluginHookKind::FingerprintPolicy => {
                serde_json::from_slice::<FingerprintEvent>(raw_bytes)
                    .ok()
                    .and_then(|ev| {
                        serde_json::to_string(&self.dispatch_fingerprint_policy(&ev)).ok()
                    })
            }
            PluginHookKind::BeforeNavigate => {
                serde_json::from_slice::<NavigationEvent>(raw_bytes)
                    .ok()
                    .and_then(|ev| serde_json::to_string(&self.dispatch_before_navigate(&ev)).ok())
            }
            PluginHookKind::PageEvent => serde_json::from_slice::<PageLifecycleEvent>(raw_bytes)
                .ok()
                .and_then(|ev| serde_json::to_string(&self.dispatch_page_event(&ev)).ok()),
            PluginHookKind::TabEvent => serde_json::from_slice::<TabEvent>(raw_bytes)
                .ok()
                .and_then(|ev| serde_json::to_string(&self.dispatch_tab_event(&ev)).ok()),
            PluginHookKind::DownloadIntercept => {
                serde_json::from_slice::<DownloadEvent>(raw_bytes)
                    .ok()
                    .and_then(|ev| {
                        serde_json::to_string(&self.dispatch_download_intercept(&ev)).ok()
                    })
            }
            PluginHookKind::AiPrompt => serde_json::from_slice::<AiPromptHookEvent>(raw_bytes)
                .ok()
                .and_then(|ev| serde_json::to_string(&self.dispatch_ai_prompt(&ev)).ok()),
            PluginHookKind::AiResponse => serde_json::from_slice::<AiResponseHookEvent>(raw_bytes)
                .ok()
                .and_then(|ev| serde_json::to_string(&self.dispatch_ai_response(&ev)).ok()),
            PluginHookKind::AiToolCall => serde_json::from_slice::<AiToolCallEvent>(raw_bytes)
                .ok()
                .and_then(|ev| serde_json::to_string(&self.dispatch_ai_tool_call(&ev)).ok()),
            PluginHookKind::TranslateBlocks => {
                serde_json::from_slice::<TranslationHookEvent>(raw_bytes)
                    .ok()
                    .and_then(|ev| serde_json::to_string(&self.dispatch_translate_blocks(&ev)).ok())
            }
            PluginHookKind::DocumentText => serde_json::from_slice::<DocumentHookEvent>(raw_bytes)
                .ok()
                .and_then(|ev| serde_json::to_string(&self.dispatch_document_text(&ev)).ok()),
            PluginHookKind::UiRender => serde_json::from_slice::<UiRenderRequest>(raw_bytes)
                .ok()
                .and_then(|ev| serde_json::to_string(&self.dispatch_ui_render(&ev)).ok()),
            PluginHookKind::UiAction => {
                #[derive(serde::Deserialize)]
                #[serde(rename_all = "camelCase")]
                struct TargetUiAction {
                    plugin_id: String,
                    #[serde(flatten)]
                    event: UiActionEvent,
                }
                serde_json::from_slice::<TargetUiAction>(raw_bytes)
                    .ok()
                    .and_then(|ev| {
                        serde_json::to_string(&self.dispatch_ui_action(&ev.plugin_id, &ev.event))
                            .ok()
                    })
            }
            PluginHookKind::SettingsChanged => Some("{}".into()),
            PluginHookKind::AiModelCatalog => serde_json::from_slice::<mbrowser_plugin_sdk::AiModelCatalogRequest>(raw_bytes)
                .ok()
                .and_then(|ev| serde_json::to_string(&self.dispatch_ai_model_catalog(ev.is_incognito)).ok()),
            PluginHookKind::AiRouteSelect => serde_json::from_slice::<mbrowser_plugin_sdk::AiRouteSelectEvent>(raw_bytes)
                .ok()
                .and_then(|ev| serde_json::to_string(&self.dispatch_ai_route_select(&ev)).ok()),
            PluginHookKind::AiListTools => serde_json::from_slice::<mbrowser_plugin_sdk::AiListToolsEvent>(raw_bytes)
                .ok()
                .and_then(|ev| {
                    let tools: Vec<_> = self
                        .dispatch_ai_list_tools(&ev)
                        .into_iter()
                        .map(|d| {
                            serde_json::json!({
                                "pluginId": d.plugin_id,
                                "toolName": d.tool_name,
                                "qualifiedName": d.qualified_name,
                                "description": d.decl.description,
                                "parametersSchema": d.decl.parameters_schema,
                            })
                        })
                        .collect();
                    serde_json::to_string(&tools).ok()
                }),
            PluginHookKind::AiTransportResolve => serde_json::from_slice::<mbrowser_plugin_sdk::AiTransportEvent>(raw_bytes)
                .ok()
                .and_then(|ev| serde_json::to_string(&self.dispatch_ai_transport_resolve(&ev)).ok()),
            PluginHookKind::AiToolIntercept => serde_json::from_slice::<mbrowser_plugin_sdk::AiToolInterceptEvent>(raw_bytes)
                .ok()
                .and_then(|ev| serde_json::to_string(&self.dispatch_ai_tool_intercept(&ev)).ok()),
        }
        .unwrap_or_else(|| "{}".into())
    }
}
