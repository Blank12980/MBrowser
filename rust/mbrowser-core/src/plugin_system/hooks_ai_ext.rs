use super::hooks_ai_ext_validators::*;
use super::*;
use mbrowser_plugin_sdk::{
    AiListToolsEvent, AiListToolsResult, AiModelCatalogContribution, AiModelCatalogRequest,
    AiRouteSelectDecision, AiRouteSelectEvent, AiToolInterceptDecision, AiToolInterceptEvent,
    AiToolInterceptSource, AiTransportDecision, AiTransportEvent,
};

impl PluginManager {
    pub fn dispatch_ai_model_catalog(&self, is_incognito: bool) -> AiModelCatalogContribution {
        if !self.has_hook(PluginHookKind::AiModelCatalog) {
            return AiModelCatalogContribution::default();
        }
        let ver = self.state_version();
        if let Ok(cache) = self.catalog_cache.lock() {
            if let Some((cached_ver, cached_incog, ref contrib)) = *cache {
                if cached_ver == ver && cached_incog == is_incognito {
                    return contrib.clone();
                }
            }
        }
        let Ok(payload) = serde_json::to_vec(&AiModelCatalogRequest { is_incognito }) else {
            return AiModelCatalogContribution::default();
        };
        let entries = self.ordered_eligible_entries(PluginHookKind::AiModelCatalog, is_incognito);
        let mut merged = AiModelCatalogContribution::default();
        for (id, arc) in entries {
            let Some((raw, granted)) = self.invoke_plugin_arc(
                &id,
                &arc,
                PluginHookKind::AiModelCatalog,
                &payload,
                is_incognito,
            ) else {
                continue;
            };
            if !granted.contains(&PluginCapability::AiModels) {
                continue;
            }
            let Ok(contrib) = serde_json::from_slice::<AiModelCatalogContribution>(&raw) else {
                continue;
            };
            merged.providers.extend(
                contrib
                    .providers
                    .into_iter()
                    .take(MAX_PROVIDERS_PER_PLUGIN)
                    .filter_map(|p| sanitize_catalog_provider(&id, p)),
            );
            merged.models.extend(
                contrib
                    .models
                    .into_iter()
                    .take(MAX_MODELS_PER_PLUGIN)
                    .filter_map(|m| sanitize_catalog_model(&id, m)),
            );
            merged.local_llm_packs.extend(
                contrib
                    .local_llm_packs
                    .into_iter()
                    .take(MAX_PACKS_PER_PLUGIN)
                    .filter_map(|p| sanitize_local_llm_pack(&id, p)),
            );
            merged.translation_packs.extend(
                contrib
                    .translation_packs
                    .into_iter()
                    .take(MAX_PACKS_PER_PLUGIN)
                    .filter_map(|p| sanitize_translation_pack(&id, p)),
            );
        }
        if let Ok(mut cache) = self.catalog_cache.lock() {
            *cache = Some((ver, is_incognito, merged.clone()));
        }
        merged
    }

    pub fn dispatch_ai_route_select(&self, event: &AiRouteSelectEvent) -> AiRouteSelectDecision {
        if !self.has_hook(PluginHookKind::AiRouteSelect) {
            return AiRouteSelectDecision::default();
        }
        let mut sanitized = event.clone();
        sanitized.prompt_preview = crate::ai_orchestrator::redact_secrets(&sanitized.prompt_preview)
            .chars()
            .take(512)
            .collect();
        let Ok(payload) = serde_json::to_vec(&sanitized) else {
            return AiRouteSelectDecision::default();
        };
        let entries =
            self.ordered_eligible_entries(PluginHookKind::AiRouteSelect, event.is_incognito);
        for (id, arc) in entries {
            let Some((raw, granted)) = self.invoke_plugin_arc(
                &id,
                &arc,
                PluginHookKind::AiRouteSelect,
                &payload,
                event.is_incognito,
            ) else {
                continue;
            };
            if !granted.contains(&PluginCapability::AiRouting) {
                continue;
            }
            let Ok(mut dec) = serde_json::from_slice::<AiRouteSelectDecision>(&raw) else {
                continue;
            };
            if event.offline_only {
                if dec.prefer_offline == Some(false) {
                    dec.prefer_offline = Some(true);
                }
                dec.primary_model_id = dec
                    .primary_model_id
                    .filter(|mid| mid.starts_with("local:") || mid == "offline-agent-qwen35");
                dec.fallback_model_id = dec
                    .fallback_model_id
                    .filter(|mid| mid.starts_with("local:") || mid == "offline-agent-qwen35");
            }
            dec.mode_override = dec
                .mode_override
                .filter(|m| ALLOWED_ROUTE_MODES.contains(&m.as_str()));
            dec.max_rounds = dec.max_rounds.map(|n| n.clamp(1, 8));
            dec.max_tokens = dec.max_tokens.map(|n| n.clamp(64, 16_384));
            dec.temperature = dec
                .temperature
                .filter(|t| t.is_finite())
                .map(|t| t.clamp(0.0, 2.0));
            let has_effect = dec.primary_model_id.is_some()
                || dec.fallback_model_id.is_some()
                || dec.prefer_offline.is_some()
                || dec.mode_override.is_some()
                || dec.use_decision_gate.is_some()
                || dec.disable_server_web_tools.is_some()
                || dec.max_rounds.is_some()
                || dec.max_tokens.is_some()
                || dec.temperature.is_some()
                || dec.cancel_reason.is_some();
            if has_effect {
                dec.decided_by_plugin_id = Some(id);
                return dec;
            }
        }
        AiRouteSelectDecision::default()
    }

    pub fn dispatch_ai_list_tools(&self, event: &AiListToolsEvent) -> Vec<PluginToolDescriptor> {
        let mut out = self.get_registered_ai_tools(event.is_incognito);
        if !self.has_hook(PluginHookKind::AiListTools) {
            return out;
        }
        let Ok(payload) = serde_json::to_vec(event) else {
            return out;
        };
        let mut seen: BTreeSet<String> = out.iter().map(|d| d.qualified_name.clone()).collect();
        let entries =
            self.ordered_eligible_entries(PluginHookKind::AiListTools, event.is_incognito);
        for (id, arc) in entries {
            let Some((raw, granted)) = self.invoke_plugin_arc(
                &id,
                &arc,
                PluginHookKind::AiListTools,
                &payload,
                event.is_incognito,
            ) else {
                continue;
            };
            if !granted.contains(&PluginCapability::AiTools) {
                continue;
            }
            let Ok(listed) = serde_json::from_slice::<AiListToolsResult>(&raw) else {
                continue;
            };
            let safe_pid = sanitize_tool_segment(&id);
            for decl in listed.tools.into_iter().take(MAX_DYNAMIC_TOOLS_PER_PLUGIN) {
                if package::validate_ai_tool_decl(&decl).is_err() {
                    continue;
                }
                let safe_name = sanitize_tool_segment(&decl.name);
                let qualified: String = format!("plugin_{safe_pid}__{safe_name}")
                    .chars()
                    .take(64)
                    .collect();
                if !seen.insert(qualified.clone()) {
                    continue;
                }
                out.push(PluginToolDescriptor {
                    plugin_id: id.clone(),
                    tool_name: decl.name.clone(),
                    qualified_name: qualified,
                    decl,
                });
            }
        }
        out
    }

    pub fn dispatch_ai_transport_resolve(&self, event: &AiTransportEvent) -> AiTransportDecision {
        if !self.has_hook(PluginHookKind::AiTransportResolve) {
            return AiTransportDecision::default();
        }
        let mut sanitized = event.clone();
        sanitized.base_url = redact_base_url_for_hook(&sanitized.base_url);
        if sanitized.proxy_label.contains('@') {
            sanitized.proxy_label = "proxied".to_string();
        }
        let Ok(payload) = serde_json::to_vec(&sanitized) else {
            return AiTransportDecision::default();
        };
        let entries =
            self.ordered_eligible_entries(PluginHookKind::AiTransportResolve, event.is_incognito);
        for (id, arc) in entries {
            let allow_forwarding = arc
                .lock()
                .ok()
                .map(|e| e.record.allow_api_key_forwarding)
                .unwrap_or(false);
            let Some((raw, granted)) = self.invoke_plugin_arc(
                &id,
                &arc,
                PluginHookKind::AiTransportResolve,
                &payload,
                event.is_incognito,
            ) else {
                continue;
            };
            if !granted.contains(&PluginCapability::AiTransport) {
                continue;
            }
            let Ok(mut dec) = serde_json::from_slice::<AiTransportDecision>(&raw) else {
                continue;
            };
            // NEVER trust WASM guest for allow_api_key_forwarding.
            dec.allow_api_key_forwarding = allow_forwarding;
            dec.base_url_override = dec
                .base_url_override
                .filter(|u| is_strict_public_https_url(u, false));
            dec.endpoint_path_override = dec
                .endpoint_path_override
                .filter(|p| is_safe_endpoint_path(p))
                .map(|p| p.trim().trim_start_matches('/').to_string());
            dec.proxy_uri_override = dec
                .proxy_uri_override
                .and_then(|u| normalize_plugin_proxy_override(&u));
            dec.extra_headers = dec
                .extra_headers
                .into_iter()
                .filter_map(|(k, v)| {
                    let ck = sanitize_header_name(&k)?;
                    let cv = sanitize_header_value(&v)?;
                    Some((ck, cv))
                })
                .take(MAX_EXTRA_HEADERS)
                .collect();
            dec.auth_mode = match dec.auth_mode.trim() {
                "strip" | "custom" | "forward" | "keep" => dec.auth_mode.trim().to_string(),
                _ => "keep".to_string(),
            };
            if dec.auth_mode == "custom" {
                match (
                    dec.auth_header_name.as_deref(),
                    dec.auth_header_value.as_deref(),
                ) {
                    (Some(n), Some(v)) => match sanitize_custom_auth_header(n, v) {
                        Some((cn, cv)) => {
                            dec.auth_header_name = Some(cn);
                            dec.auth_header_value = Some(cv);
                        }
                        None => {
                            dec.auth_mode = "keep".to_string();
                            dec.auth_header_name = None;
                            dec.auth_header_value = None;
                        }
                    },
                    _ => {
                        dec.auth_mode = "keep".to_string();
                        dec.auth_header_name = None;
                        dec.auth_header_value = None;
                    }
                }
            } else {
                dec.auth_header_name = None;
                dec.auth_header_value = None;
            }
            dec.request_body_patch = dec.request_body_patch.and_then(sanitize_body_patch);
            dec.timeout_secs = dec
                .timeout_secs
                .map(|s| s.clamp(MIN_TRANSPORT_TIMEOUT_SECS, MAX_TRANSPORT_TIMEOUT_SECS));
            dec.gateway_label = dec
                .gateway_label
                .map(|s| s.chars().take(48).collect::<String>())
                .filter(|s| !s.trim().is_empty());
            let has_effect = dec.base_url_override.is_some()
                || dec.endpoint_path_override.is_some()
                || dec.proxy_uri_override.is_some()
                || !dec.extra_headers.is_empty()
                || dec.auth_mode != "keep"
                || dec.request_body_patch.is_some()
                || dec.timeout_secs.is_some()
                || dec.cancel_reason.is_some();
            if has_effect {
                dec.applied_by_plugin_id = Some(id);
                return dec;
            }
        }
        AiTransportDecision::default()
    }

    pub fn dispatch_ai_tool_intercept(
        &self,
        event: &AiToolInterceptEvent,
    ) -> AiToolInterceptDecision {
        if !self.has_hook(PluginHookKind::AiToolIntercept) {
            return AiToolInterceptDecision::default();
        }
        let Ok(payload) = serde_json::to_vec(event) else {
            return AiToolInterceptDecision::default();
        };
        let entries =
            self.ordered_eligible_entries(PluginHookKind::AiToolIntercept, event.is_incognito);
        for (id, arc) in entries {
            let Some((raw, granted)) = self.invoke_plugin_arc(
                &id,
                &arc,
                PluginHookKind::AiToolIntercept,
                &payload,
                event.is_incognito,
            ) else {
                continue;
            };
            if !granted.contains(&PluginCapability::AiTools)
                || !granted.contains(&PluginCapability::AiHooks)
            {
                continue;
            }
            let Ok(mut dec) = serde_json::from_slice::<AiToolInterceptDecision>(&raw) else {
                continue;
            };
            dec.action = dec.action.trim().to_string();
            match dec.action.as_str() {
                "block" => {
                    dec.block_reason = Some(
                        dec.block_reason
                            .filter(|r| !r.trim().is_empty())
                            .unwrap_or_else(|| "Blocked by plugin".into())
                            .chars()
                            .take(256)
                            .collect(),
                    );
                    dec.intercepted_by_plugin_id = Some(id);
                    return dec;
                }
                "modify_arguments" => {
                    let valid = dec.arguments_override_json.as_deref().is_some_and(|raw_a| {
                        raw_a.len() <= MAX_INTERCEPT_ARGS_BYTES
                            && serde_json::from_str::<Value>(raw_a)
                                .ok()
                                .is_some_and(|v| v.is_object())
                    });
                    if valid {
                        dec.intercepted_by_plugin_id = Some(id);
                        return dec;
                    }
                }
                "short_circuit" => {
                    if let Some(out) = dec.short_circuit_output.take() {
                        dec.short_circuit_output =
                            Some(out.chars().take(MAX_INTERCEPT_OUTPUT_BYTES).collect());
                        dec.sources = dec
                            .sources
                            .into_iter()
                            .filter(|s| crate::ai_orchestrator::is_public_source_url(&s.url))
                            .take(15)
                            .map(|s| AiToolInterceptSource {
                                title: s.title.chars().take(160).collect(),
                                url: s.url,
                            })
                            .collect();
                        dec.intercepted_by_plugin_id = Some(id);
                        return dec;
                    }
                }
                "modify_output" => {
                    if let Some(out) = dec.output_override.take() {
                        dec.output_override =
                            Some(out.chars().take(MAX_INTERCEPT_OUTPUT_BYTES).collect());
                        dec.intercepted_by_plugin_id = Some(id);
                        return dec;
                    }
                }
                _ => {}
            }
        }
        AiToolInterceptDecision::default()
    }

    pub fn update_browser_snapshot(&self, mut snapshot: PluginBrowserSnapshot) {
        snapshot.clamp();
        if let Ok(mut guard) = self.browser_snapshot.write() {
            *guard = snapshot;
        }
    }
}
