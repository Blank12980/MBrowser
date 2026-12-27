use super::*;

impl PluginManager {
    pub fn dispatch_before_request(&self, event: &NetworkRequestEvent) -> NetworkRequestDecision {
        if !self.has_hook(PluginHookKind::BeforeRequest) {
            return NetworkRequestDecision::default();
        }
        let Ok(payload) = serde_json::to_vec(event) else {
            return NetworkRequestDecision::default();
        };
        let entries = self.ordered_eligible_entries(PluginHookKind::BeforeRequest, event.is_incognito);
        let mut merged = NetworkRequestDecision::default();
        let mut add_ci: BTreeMap<String, (String, String)> = BTreeMap::new();
        let mut rem_ci: BTreeMap<String, String> = BTreeMap::new();
        for (id, arc) in entries {
            let Some((raw, granted)) =
                self.invoke_plugin_arc(&id, &arc, PluginHookKind::BeforeRequest, &payload, event.is_incognito)
            else {
                continue;
            };
            let Ok(dec) = serde_json::from_slice::<NetworkRequestDecision>(&raw) else {
                continue;
            };
            if granted.contains(&PluginCapability::NetworkIntercept) {
                match dec.action {
                    NetworkAction::Block => {
                        merged.action = NetworkAction::Block;
                        merged.reason = dec.reason;
                        merged.add_headers.clear();
                        merged.remove_headers.clear();
                        return merged;
                    }
                    NetworkAction::Redirect => {
                        if let Some(ref target) = dec.redirect_url {
                            if is_safe_http_redirect(target) {
                                merged.action = NetworkAction::Redirect;
                                merged.redirect_url = Some(target.clone());
                                merged.reason = dec.reason;
                                // Clear earlier header mutations so they never leak to redirect targets.
                                add_ci.clear();
                                rem_ci.clear();
                                continue;
                            }
                        }
                    }
                    NetworkAction::Allow => {}
                }
            }
            if granted.contains(&PluginCapability::NetworkHeaders)
                && merged.action != NetworkAction::Redirect
            {
                for (k, v) in dec.add_headers {
                    if add_ci.len() >= MAX_MERGED_HEADERS {
                        break;
                    }
                    if let (Some(ck), Some(cv)) = (sanitize_header_name(&k), sanitize_header_value(&v)) {
                        add_ci.insert(ck.to_ascii_lowercase(), (ck, cv));
                    }
                }
                for k in dec.remove_headers {
                    if rem_ci.len() >= MAX_MERGED_HEADERS {
                        break;
                    }
                    if let Some(ck) = sanitize_header_name(&k) {
                        rem_ci.insert(ck.to_ascii_lowercase(), ck);
                    }
                }
            }
        }
        merged.add_headers = add_ci.into_values().collect();
        merged.remove_headers = rem_ci.into_values().collect();
        merged
    }

    pub fn dispatch_response_headers(
        &self,
        event: &ResponseHeadersEvent,
    ) -> ResponseHeadersDecision {
        if !self.has_hook(PluginHookKind::ResponseHeaders) {
            return ResponseHeadersDecision::default();
        }
        let Ok(payload) = serde_json::to_vec(event) else {
            return ResponseHeadersDecision::default();
        };
        let entries =
            self.ordered_eligible_entries(PluginHookKind::ResponseHeaders, event.is_incognito);
        let mut add_ci: BTreeMap<String, (String, String)> = BTreeMap::new();
        let mut rem_ci: BTreeMap<String, String> = BTreeMap::new();
        for (id, arc) in entries {
            let Some((raw, granted)) = self.invoke_plugin_arc(
                &id,
                &arc,
                PluginHookKind::ResponseHeaders,
                &payload,
                event.is_incognito,
            ) else {
                continue;
            };
            if !granted.contains(&PluginCapability::NetworkHeaders) {
                continue;
            }
            let Ok(dec) = serde_json::from_slice::<ResponseHeadersDecision>(&raw) else {
                continue;
            };
            for (k, v) in dec.add_headers {
                if add_ci.len() >= MAX_MERGED_HEADERS {
                    break;
                }
                if let (Some(ck), Some(cv)) = (sanitize_header_name(&k), sanitize_header_value(&v)) {
                    add_ci.insert(ck.to_ascii_lowercase(), (ck, cv));
                }
            }
            for k in dec.remove_headers {
                if rem_ci.len() >= MAX_MERGED_HEADERS {
                    break;
                }
                if let Some(ck) = sanitize_header_name(&k) {
                    rem_ci.insert(ck.to_ascii_lowercase(), ck);
                }
            }
        }
        ResponseHeadersDecision {
            add_headers: add_ci.into_values().collect(),
            remove_headers: rem_ci.into_values().collect(),
        }
    }

    pub fn dispatch_resolve_proxy(&self, event: &ProxyResolveEvent) -> ProxyResolveDecision {
        if !self.has_hook(PluginHookKind::ResolveProxy) {
            return ProxyResolveDecision::default();
        }
        let Ok(payload) = serde_json::to_vec(event) else {
            return ProxyResolveDecision::default();
        };
        let entries = self.ordered_eligible_entries(PluginHookKind::ResolveProxy, event.is_incognito);
        for (id, arc) in entries {
            let Some((raw, granted)) = self.invoke_plugin_arc(
                &id,
                &arc,
                PluginHookKind::ResolveProxy,
                &payload,
                event.is_incognito,
            ) else {
                continue;
            };
            if !granted.contains(&PluginCapability::ProxyOverride) {
                continue;
            }
            if let Ok(dec) = serde_json::from_slice::<ProxyResolveDecision>(&raw) {
                if dec.action != ProxyOverrideAction::Pass {
                    return dec;
                }
            }
        }
        ProxyResolveDecision::default()
    }

    pub fn dispatch_adblock_check(&self, event: &AdBlockCheckEvent) -> AdBlockOverrideDecision {
        if !self.has_hook(PluginHookKind::AdblockCheck) {
            return AdBlockOverrideDecision::default();
        }
        let Ok(payload) = serde_json::to_vec(event) else {
            return AdBlockOverrideDecision::default();
        };
        let entries = self.ordered_eligible_entries(PluginHookKind::AdblockCheck, event.is_incognito);
        for (id, arc) in entries {
            let Some((raw, granted)) = self.invoke_plugin_arc(
                &id,
                &arc,
                PluginHookKind::AdblockCheck,
                &payload,
                event.is_incognito,
            ) else {
                continue;
            };
            if !granted.contains(&PluginCapability::AdblockOverride) {
                continue;
            }
            if let Ok(dec) = serde_json::from_slice::<AdBlockOverrideDecision>(&raw) {
                if dec.action != AdBlockOverrideAction::Pass {
                    return dec;
                }
            }
        }
        AdBlockOverrideDecision::default()
    }

    pub fn dispatch_clean_url(&self, event: &CleanUrlEvent) -> CleanUrlDecision {
        if !self.has_hook(PluginHookKind::CleanUrl) {
            return CleanUrlDecision::default();
        }
        let orig_parsed = url::Url::parse(event.url.trim()).ok();
        let mut current = event.clone();
        let mut removed = Vec::new();
        let mut changed = false;
        let entries = self.ordered_eligible_entries(PluginHookKind::CleanUrl, event.is_incognito);
        for (id, arc) in entries {
            let Ok(payload) = serde_json::to_vec(&current) else {
                break;
            };
            let Some((raw, _)) =
                self.invoke_plugin_arc(&id, &arc, PluginHookKind::CleanUrl, &payload, event.is_incognito)
            else {
                continue;
            };
            if let Ok(dec) = serde_json::from_slice::<CleanUrlDecision>(&raw) {
                if let Some(new_url) = dec.url {
                    if is_same_origin_and_path(&orig_parsed, &new_url) {
                        current.url = new_url;
                        changed = true;
                    }
                }
                removed.extend(dec.removed_params);
            }
        }
        CleanUrlDecision {
            url: changed.then_some(current.url),
            removed_params: removed,
        }
    }

    pub fn dispatch_fingerprint_policy(&self, event: &FingerprintEvent) -> FingerprintPatch {
        if !self.has_hook(PluginHookKind::FingerprintPolicy) {
            return FingerprintPatch::default();
        }
        let Ok(payload) = serde_json::to_vec(event) else {
            return FingerprintPatch::default();
        };
        let entries =
            self.ordered_eligible_entries(PluginHookKind::FingerprintPolicy, event.is_incognito);
        let mut merged = FingerprintPatch::default();
        let mut add_ci: BTreeMap<String, (String, String)> = BTreeMap::new();
        for (id, arc) in entries {
            let Some((raw, granted)) = self.invoke_plugin_arc(
                &id,
                &arc,
                PluginHookKind::FingerprintPolicy,
                &payload,
                event.is_incognito,
            ) else {
                continue;
            };
            if !granted.contains(&PluginCapability::FingerprintOverride) {
                continue;
            }
            if let Ok(patch) = serde_json::from_slice::<FingerprintPatch>(&raw) {
                // Arbitrary extra_js requires BOTH fingerprint.override AND dom.js.
                if granted.contains(&PluginCapability::DomJs) && !patch.extra_js.trim().is_empty() {
                    if !merged.extra_js.is_empty() {
                        merged.extra_js.push('\n');
                    }
                    merged.extra_js.push_str(&patch.extra_js);
                }
                if let Some(dnt) = patch.do_not_track {
                    if matches!(dnt.as_str(), "1" | "0" | "unspecified") {
                        merged.do_not_track = Some(dnt);
                    }
                }
                if let Some(ua) = patch.custom_user_agent.filter(|s| is_safe_fp_string(s)) {
                    merged.custom_user_agent = Some(ua);
                }
                if let Some(lang) = patch.accept_language.filter(|s| is_safe_fp_string(s)) {
                    merged.accept_language = Some(lang);
                }
                for (k, v) in patch.extra_headers {
                    if add_ci.len() >= MAX_MERGED_HEADERS {
                        break;
                    }
                    if let (Some(ck), Some(cv)) = (sanitize_header_name(&k), sanitize_header_value(&v)) {
                        add_ci.insert(ck.to_ascii_lowercase(), (ck, cv));
                    }
                }
            }
        }
        merged.extra_headers = add_ci.into_values().collect();
        merged
    }

}
