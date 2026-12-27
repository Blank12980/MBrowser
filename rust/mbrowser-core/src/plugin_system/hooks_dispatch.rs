use super::*;

impl PluginManager {
    pub fn reset_faults(&self, plugin_id: &str) -> bool {
        let mut st = self.state.write().unwrap_or_else(|p| p.into_inner());
        let Some(entry_arc) = st.loaded.get(plugin_id).cloned() else {
            return false;
        };
        let rec = {
            let Ok(mut entry) = entry_arc.lock() else {
                return false;
            };
            entry.record.fault_disabled = false;
            entry.record.last_error = None;
            if let Ok(mut sg) = entry.stats.lock() {
                sg.reset_faults();
            }
            entry.record.clone()
        };
        st.registry.plugins.insert(plugin_id.to_string(), rec);
        self.persist_registry(&st);
        self.recompute_mask(&st);
        self.bump_version();
        true
    }

    pub fn clear_plugin_storage(&self, plugin_id: &str) -> bool {
        let entry_arc = self
            .state
            .read()
            .unwrap_or_else(|p| p.into_inner())
            .loaded
            .get(plugin_id)
            .cloned();
        let Some(entry_arc) = entry_arc else {
            return false;
        };
        let Ok(entry) = entry_arc.lock() else {
            return false;
        };
        let cleared = entry.kv.lock().map(|mut kv| kv.clear()).unwrap_or(false);
        let _ = entry.incognito_kv.lock().map(|mut kv| kv.clear());
        if let Ok(mut sg) = entry.stats.lock() {
            sg.push_log(
                if cleared { "INFO" } else { "ERROR" },
                if cleared {
                    "Plugin KV storage cleared"
                } else {
                    "Failed to clear plugin KV storage"
                },
                crate::utc_time::now_millis(),
            );
        }
        cleared
    }

    pub fn get_plugin_logs(&self, plugin_id: &str) -> Vec<PluginLogEntryDto> {
        let entry_arc = self
            .state
            .read()
            .unwrap_or_else(|p| p.into_inner())
            .loaded
            .get(plugin_id)
            .cloned();
        entry_arc
            .and_then(|arc| {
                arc.lock()
                    .ok()
                    .and_then(|e| e.stats.lock().ok().map(|s| s.logs.iter().cloned().collect()))
            })
            .unwrap_or_default()
    }

    pub(super) fn collect_tools_from_state(
        st: &PluginManagerState,
        is_incognito: bool,
    ) -> Vec<(PluginToolDescriptor, Arc<Mutex<LoadedPlugin>>)> {
        let mut eligible: Vec<(i32, String, Arc<Mutex<LoadedPlugin>>)> = Vec::new();
        for (id, entry_arc) in &st.loaded {
            let Ok(entry) = entry_arc.lock() else {
                continue;
            };
            if !entry.record.enabled || entry.record.fault_disabled {
                continue;
            }
            if is_incognito && !entry.record.allow_incognito {
                continue;
            }
            if !entry.granted_set().contains(&PluginCapability::AiTools) {
                continue;
            }
            eligible.push((entry.record.priority, id.clone(), entry_arc.clone()));
        }
        eligible.sort_by(|a, b| a.0.cmp(&b.0).then_with(|| a.1.cmp(&b.1)));

        let mut seen_names: BTreeSet<String> = BTreeSet::new();
        let mut out = Vec::new();
        for (_, pid, entry_arc) in eligible {
            let Ok(entry) = entry_arc.lock() else {
                continue;
            };
            let safe_pid = sanitize_tool_segment(&entry.record.manifest.id);
            for decl in &entry.record.manifest.ai_tools {
                let safe_name = sanitize_tool_segment(&decl.name);
                let mut qualified_name: String = format!("plugin_{safe_pid}__{safe_name}")
                    .chars()
                    .take(64)
                    .collect();
                if !seen_names.insert(qualified_name.clone()) {
                    let digest = sha256_hex(format!("{pid}::{}", decl.name).as_bytes());
                    let suffix = &digest[..6];
                    let stem: String = qualified_name.chars().take(57).collect();
                    qualified_name = format!("{stem}_{suffix}");
                    seen_names.insert(qualified_name.clone());
                }
                out.push((
                    PluginToolDescriptor {
                        plugin_id: pid.clone(),
                        tool_name: decl.name.clone(),
                        qualified_name,
                        decl: decl.clone(),
                    },
                    entry_arc.clone(),
                ));
            }
        }
        out
    }

    pub fn get_registered_ai_tools(&self, is_incognito: bool) -> Vec<PluginToolDescriptor> {
        if !self.has_hook(PluginHookKind::AiToolCall) {
            return Vec::new();
        }
        let st = self.state.read().unwrap_or_else(|p| p.into_inner());
        Self::collect_tools_from_state(&st, is_incognito)
            .into_iter()
            .map(|(desc, _)| desc)
            .collect()
    }

    pub(super) fn invoke_entry(
        &self,
        entry: &mut LoadedPlugin,
        hook: PluginHookKind,
        payload: &[u8],
        is_incognito: bool,
    ) -> Option<InvokeOutcome> {
        let granted = entry.granted_set();
        if !caps_allow_hook(&granted, hook) {
            return None;
        }
        let active_kv = if is_incognito {
            entry.incognito_kv.clone()
        } else {
            entry.kv.clone()
        };
        let res: Result<(Vec<u8>, u64, u64), String> = match &mut entry.backend {
            LoadedBackend::Native(plugin) => {
                let start = std::time::Instant::now();
                let adapter = NativeHostAdapter {
                    plugin_id: entry.record.manifest.id.clone(),
                    is_incognito,
                    granted: granted.clone(),
                    settings: entry.record.settings.clone(),
                    kv: active_kv,
                    stats: entry.stats.clone(),
                    snapshot_store: self.browser_snapshot.clone(),
                };
                let ctx = PluginContext::new(&adapter);
                let out = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                    mbrowser_plugin_sdk::wasm_abi::dispatch_plugin_hook(
                        plugin.as_mut(),
                        &ctx,
                        hook,
                        payload,
                    )
                }));
                match out {
                    Ok(bytes) => Ok((bytes, start.elapsed().as_micros() as u64, 0)),
                    Err(_) => Err(format!("Native plugin panicked in hook {hook:?}")),
                }
            }
            LoadedBackend::Wasm {
                wasm_bytes,
                instance,
                incognito_instance,
            } => {
                let slot = if is_incognito {
                    incognito_instance
                } else {
                    instance
                };
                if slot.is_none() {
                    if wasm_bytes.is_empty() {
                        Err("WASM binary unavailable or integrity check failed".into())
                    } else {
                        let host_state = WasmHostState {
                            plugin_id: entry.record.manifest.id.clone(),
                            granted_capabilities: granted.clone(),
                            settings: entry.record.settings.clone(),
                            kv: active_kv,
                            stats: entry.stats.clone(),
                            limits: build_store_limits(effective_memory_bytes(
                                &entry.record.manifest,
                            )),
                            is_incognito,
                            browser_snapshot: None,
                            snapshot_store: Some(self.browser_snapshot.clone()),
                            network_policy: self.network_policy.clone(),
                            in_guest_alloc: false,
                            http_fetches_remaining: 0,
                        };
                        let fuel = effective_fuel_limit(&entry.record.manifest);
                        match WasmPluginInstance::instantiate(
                            &self.engine,
                            wasm_bytes,
                            host_state,
                            fuel,
                        ) {
                            Ok((inst, _, _)) => {
                                *slot = Some(Box::new(inst));
                                Ok(())
                            }
                            Err(err) => Err(err),
                        }
                    }
                } else {
                    Ok(())
                }
                .and_then(|()| {
                    let Some(inst) = slot.as_mut() else {
                        return Err("WASM instance missing".into());
                    };
                    inst.update_context(
                        granted.clone(),
                        entry.record.settings.clone(),
                        is_incognito,
                        None,
                    );
                    inst.invoke(hook, payload)
                        .map(|r| (r.response_json, r.duration_us, r.fuel_consumed))
                })
            }
        };

        match res {
            Ok((bytes, duration_us, fuel)) => {
                if let Ok(mut sg) = entry.stats.lock() {
                    sg.record_success(duration_us, fuel);
                }
                Some(InvokeOutcome {
                    raw: bytes,
                    granted,
                    became_fault_disabled: None,
                })
            }
            Err(err) => {
                let now = crate::utc_time::now_millis();
                let mut disabled_err = None;
                if let Ok(mut sg) = entry.stats.lock() {
                    if sg.record_fault(&err, now) {
                        entry.record.fault_disabled = true;
                        entry.record.last_error = sg.telemetry.last_error.clone();
                        disabled_err = Some(entry.record.last_error.clone());
                    }
                }
                Some(InvokeOutcome {
                    raw: Vec::new(),
                    granted,
                    became_fault_disabled: disabled_err,
                })
            }
        }
    }

    pub(super) fn ordered_eligible_entries(
        &self,
        hook: PluginHookKind,
        is_incognito: bool,
    ) -> Vec<(String, Arc<Mutex<LoadedPlugin>>)> {
        let st = self.state.read().unwrap_or_else(|p| p.into_inner());
        let mut items: Vec<(i32, String, Arc<Mutex<LoadedPlugin>>)> = Vec::new();
        for (id, entry_arc) in &st.loaded {
            let Ok(entry) = entry_arc.lock() else {
                continue;
            };
            if entry.record.enabled
                && !entry.record.fault_disabled
                && (!is_incognito || entry.record.allow_incognito)
                && entry.record.manifest.hooks.contains(&hook)
            {
                items.push((entry.record.priority, id.clone(), entry_arc.clone()));
            }
        }
        items.sort_by(|a, b| a.0.cmp(&b.0).then_with(|| a.1.cmp(&b.1)));
        items.into_iter().map(|(_, id, arc)| (id, arc)).collect()
    }

    pub(super) fn invoke_plugin_arc(
        &self,
        id: &str,
        entry_arc: &Arc<Mutex<LoadedPlugin>>,
        hook: PluginHookKind,
        payload: &[u8],
        is_incognito: bool,
    ) -> Option<(Vec<u8>, BTreeSet<PluginCapability>)> {
        let outcome = {
            let mut entry = entry_arc.lock().ok()?;
            if !entry.record.enabled
                || entry.record.fault_disabled
                || (is_incognito && !entry.record.allow_incognito)
                || !entry.record.manifest.hooks.contains(&hook)
            {
                return None;
            }
            self.invoke_entry(&mut entry, hook, payload, is_incognito)?
        };
        if let Some(err) = outcome.became_fault_disabled {
            self.sync_fault_state_to_registry(id, err);
            return None;
        }
        if outcome.raw.is_empty() {
            return None;
        }
        Some((outcome.raw, outcome.granted))
    }

}
