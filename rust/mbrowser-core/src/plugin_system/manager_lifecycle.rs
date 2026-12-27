use super::*;

impl PluginManager {
    pub fn new() -> Self {
        let mgr = Self {
            engine: create_wasm_engine(),
            probe_engine: create_probe_wasm_engine(),
            state: RwLock::new(PluginManagerState::default()),
            network_policy: Arc::new(RwLock::new(PluginNetworkPolicy::default())),
            browser_snapshot: Arc::new(RwLock::new(PluginBrowserSnapshot::default())),
            catalog_cache: Mutex::new(None),
            active_hook_mask: AtomicU64::new(0),
            state_version: AtomicU64::new(1),
        };
        if let Ok(mut st) = mgr.state.write() {
            mgr.load_builtins_into(&mut st);
            mgr.recompute_mask(&st);
        }
        mgr
    }

    pub(super) fn bump_version(&self) {
        self.state_version.fetch_add(1, Ordering::Release);
    }

    #[inline]
    pub fn state_version(&self) -> u64 {
        self.state_version.load(Ordering::Acquire)
    }

    pub fn set_network_policy(&self, policy: PluginNetworkPolicy) {
        if let Ok(mut guard) = self.network_policy.write() {
            *guard = policy;
        }
    }

    pub fn clear_incognito_state(&self) {
        let entries: Vec<Arc<Mutex<LoadedPlugin>>> = self
            .state
            .read()
            .unwrap_or_else(|p| p.into_inner())
            .loaded
            .values()
            .cloned()
            .collect();
        for entry_arc in entries {
            if let Ok(mut entry) = entry_arc.lock() {
                if let LoadedBackend::Wasm {
                    ref mut incognito_instance,
                    ..
                } = entry.backend
                {
                    *incognito_instance = None;
                }
                if let Ok(mut kv) = entry.incognito_kv.lock() {
                    kv.clear();
                }
            }
        }
    }

    pub(super) fn load_builtins_into(&self, st: &mut PluginManagerState) {
        for plugin in builtin_native_plugins() {
            let manifest = plugin.manifest();
            let id = manifest.id.clone();
            let kv_path = st
                .plugins_dir
                .as_ref()
                .and_then(|root| safe_plugin_dir(root, &id).ok())
                .map(|dir| dir.join("kv.json"));
            let record = st
                .registry
                .plugins
                .get(&id)
                .cloned()
                .unwrap_or_else(|| PersistedPluginRecord {
                    settings: default_settings_map(&manifest),
                    granted_capabilities: manifest.capabilities.clone(),
                    priority: manifest.default_priority,
                    manifest: manifest.clone(),
                    runtime: PluginRuntimeKind::Native,
                    enabled: false,
                    allow_incognito: false,
                    package_sha256: "builtin".into(),
                    wasm_sha256: "native".into(),
                    source_label: "Built-in".into(),
                    installed_at_ms: 0,
                    updated_at_ms: 0,
                    fault_disabled: false,
                    last_error: None,
                    allow_api_key_forwarding: false,
                });
            let mut merged_record = record;
            merged_record.manifest = manifest;
            merged_record.runtime = PluginRuntimeKind::Native;
            let stats = Arc::new(Mutex::new(PluginRuntimeStats::default()));
            if merged_record.fault_disabled {
                if let Ok(mut sg) = stats.lock() {
                    sg.telemetry.fault_disabled = true;
                    sg.telemetry.last_error = merged_record.last_error.clone();
                }
            }
            st.loaded.insert(
                id,
                Arc::new(Mutex::new(LoadedPlugin {
                    record: merged_record,
                    backend: LoadedBackend::Native(plugin),
                    kv: Arc::new(Mutex::new(IsolatedKvStore::load(kv_path))),
                    incognito_kv: Arc::new(Mutex::new(IsolatedKvStore::default())),
                    stats,
                })),
            );
        }
    }

    pub(super) fn recompute_mask(&self, st: &PluginManagerState) {
        let mut mask = 0u64;
        for entry_arc in st.loaded.values() {
            let Ok(entry) = entry_arc.lock() else {
                continue;
            };
            if !entry.record.enabled || entry.record.fault_disabled {
                continue;
            }
            let granted = entry.granted_set();
            for hook in &entry.record.manifest.hooks {
                if caps_allow_hook(&granted, *hook) {
                    mask |= hook.bit();
                }
            }
        }
        self.active_hook_mask.store(mask, Ordering::Release);
    }

    pub(super) fn persist_registry(&self, st: &PluginManagerState) {
        if let Some(ref root) = st.plugins_dir {
            let _ = save_registry(root, &st.registry);
        }
    }

    pub(super) fn sync_fault_state_to_registry(&self, plugin_id: &str, last_error: Option<String>) {
        let mut st = self.state.write().unwrap_or_else(|p| p.into_inner());
        let Some(entry_arc) = st.loaded.get(plugin_id).cloned() else {
            return;
        };
        let rec_opt = entry_arc.lock().ok().map(|mut entry| {
            entry.record.fault_disabled = true;
            entry.record.last_error = last_error.clone();
            entry.record.clone()
        });
        if let Some(rec) = rec_opt {
            st.registry.plugins.insert(plugin_id.to_string(), rec);
            self.persist_registry(&st);
            self.recompute_mask(&st);
            self.bump_version();
        }
    }

    #[inline]
    pub fn active_hook_mask(&self) -> u64 {
        self.active_hook_mask.load(Ordering::Acquire)
    }

    #[inline]
    pub fn has_hook(&self, hook: PluginHookKind) -> bool {
        (self.active_hook_mask() & hook.bit()) != 0
    }

    pub fn switch_plugins_dir(&self, dir: Option<PathBuf>, profile_id: &str) {
        let mut st = self.state.write().unwrap_or_else(|p| p.into_inner());
        st.plugins_dir = dir.clone();
        st.profile_id = profile_id.to_string();
        st.loaded.clear();
        st.registry = dir.as_deref().map(load_registry).unwrap_or_default();

        self.load_builtins_into(&mut st);

        let mut registry_dirty = false;
        if let Some(ref root) = dir {
            let records: Vec<PersistedPluginRecord> = st
                .registry
                .plugins
                .values()
                .filter(|r| r.runtime == PluginRuntimeKind::Wasm)
                .cloned()
                .collect();
            for mut record in records {
                let id = record.manifest.id.clone();
                if id == builtin_plugins::BUILTIN_DIAGNOSTICS_ID {
                    continue;
                }
                let Ok(plugin_dir) = safe_plugin_dir(root, &id) else {
                    continue;
                };
                let wasm_path = plugin_dir.join("plugin.wasm");
                let Ok(wasm_bytes) = fs::read(&wasm_path) else {
                    continue;
                };
                let stats = Arc::new(Mutex::new(PluginRuntimeStats::default()));
                let integrity_ok = !record.wasm_sha256.is_empty()
                    && sha256_hex(&wasm_bytes) == record.wasm_sha256.to_ascii_lowercase();
                let stored_bytes = if integrity_ok {
                    wasm_bytes
                } else {
                    record.fault_disabled = true;
                    record.last_error = Some("WASM SHA-256 integrity mismatch".into());
                    st.registry.plugins.insert(id.clone(), record.clone());
                    registry_dirty = true;
                    Vec::new()
                };
                if record.fault_disabled {
                    if let Ok(mut sg) = stats.lock() {
                        sg.telemetry.fault_disabled = true;
                        sg.telemetry.last_error = record.last_error.clone();
                    }
                }
                let kv_path = Some(plugin_dir.join("kv.json"));
                st.loaded.insert(
                    id,
                    Arc::new(Mutex::new(LoadedPlugin {
                        record,
                        backend: LoadedBackend::Wasm {
                            wasm_bytes: stored_bytes,
                            instance: None,
                            incognito_instance: None,
                        },
                        kv: Arc::new(Mutex::new(IsolatedKvStore::load(kv_path))),
                        incognito_kv: Arc::new(Mutex::new(IsolatedKvStore::default())),
                        stats,
                    })),
                );
            }
        }
        if registry_dirty {
            self.persist_registry(&st);
        }
        self.recompute_mask(&st);
        self.bump_version();
    }

    pub fn list_plugins(&self) -> Vec<InstalledPluginInfoDto> {
        let entries: Vec<Arc<Mutex<LoadedPlugin>>> = self
            .state
            .read()
            .unwrap_or_else(|p| p.into_inner())
            .loaded
            .values()
            .cloned()
            .collect();
        let mut list: Vec<InstalledPluginInfoDto> = entries
            .into_iter()
            .filter_map(|e| e.lock().ok().map(|g| g.to_info_dto()))
            .collect();
        list.sort_by(|a, b| {
            a.priority
                .cmp(&b.priority)
                .then_with(|| a.id.cmp(&b.id))
        });
        list
    }

    pub fn inspect_package(&self, package_bytes: &[u8]) -> PluginPackageInspectionDto {
        let snapshot_registry = self
            .state
            .read()
            .unwrap_or_else(|p| p.into_inner())
            .registry
            .clone();
        inspect_package_dto(&self.probe_engine, package_bytes, &snapshot_registry)
    }

    pub fn install_package(
        &self,
        package_bytes: &[u8],
        granted_capabilities: Vec<PluginCapability>,
        allow_incognito: bool,
        source_label: &str,
    ) -> Result<InstalledPluginInfoDto, String> {
        let snapshot_registry = self
            .state
            .read()
            .unwrap_or_else(|p| p.into_inner())
            .registry
            .clone();
        let pkg = extract_and_validate_package(&self.probe_engine, package_bytes, &snapshot_registry)?;
        let id = pkg.manifest.id.clone();
        if id == builtin_plugins::BUILTIN_DIAGNOSTICS_ID {
            return Err("Cannot overwrite built-in native plugin".into());
        }

        let mut st = self.state.write().unwrap_or_else(|p| p.into_inner());
        if let Some(existing_arc) = st.loaded.get(&id) {
            if let Ok(existing) = existing_arc.lock() {
                if existing.record.runtime == PluginRuntimeKind::Native {
                    return Err("Cannot overwrite built-in native plugin".into());
                }
            }
        }

        let declared: BTreeSet<_> = pkg.manifest.capabilities.iter().copied().collect();
        let granted: Vec<PluginCapability> = granted_capabilities
            .into_iter()
            .filter(|c| declared.contains(c))
            .collect::<BTreeSet<_>>()
            .into_iter()
            .collect();

        let now = crate::utc_time::now_millis();
        let prev = st.registry.plugins.get(&id).cloned();
        let mut settings = default_settings_map(&pkg.manifest);
        if let Some(ref p) = prev {
            for (k, v) in &p.settings {
                settings.insert(k.clone(), v.clone());
            }
        }

        let kv_path = if let Some(ref root) = st.plugins_dir {
            let pdir = safe_plugin_dir(root, &id)?;
            atomic_write_bytes(&pdir.join("plugin.wasm"), &pkg.wasm_bytes)?;
            let manifest_raw = serde_json::to_vec_pretty(&pkg.manifest)
                .map_err(|e| format!("Serialize manifest failed: {e}"))?;
            atomic_write_bytes(&pdir.join("manifest.json"), &manifest_raw)?;
            Some(pdir.join("kv.json"))
        } else {
            None
        };

        let keep_key_forwarding = prev.as_ref().is_some_and(|p| {
            p.allow_api_key_forwarding
                && p.granted_capabilities
                    .contains(&PluginCapability::AiTransport)
                && pkg
                    .manifest
                    .capabilities
                    .contains(&PluginCapability::AiTransport)
        });
        let record = PersistedPluginRecord {
            priority: prev
                .as_ref()
                .map(|p| p.priority)
                .unwrap_or(pkg.manifest.default_priority),
            installed_at_ms: prev.as_ref().map(|p| p.installed_at_ms).unwrap_or(now),
            updated_at_ms: now,
            manifest: pkg.manifest,
            runtime: PluginRuntimeKind::Wasm,
            // Preserve user's disabled state on updates; enable on fresh installs.
            enabled: prev.as_ref().map(|p| p.enabled).unwrap_or(true),
            allow_incognito,
            granted_capabilities: granted,
            settings,
            package_sha256: pkg.package_sha256,
            wasm_sha256: pkg.wasm_sha256,
            source_label: source_label.chars().take(128).collect(),
            fault_disabled: false,
            last_error: None,
            allow_api_key_forwarding: keep_key_forwarding,
        };

        let kv = Arc::new(Mutex::new(IsolatedKvStore::load(kv_path)));
        let stats = Arc::new(Mutex::new(PluginRuntimeStats::default()));
        if let Ok(mut sg) = stats.lock() {
            sg.push_log(
                "INFO",
                if pkg.is_update {
                    "Plugin updated"
                } else {
                    "Plugin installed"
                },
                now,
            );
        }

        st.registry.plugins.insert(id.clone(), record.clone());
        let loaded = LoadedPlugin {
            record,
            backend: LoadedBackend::Wasm {
                wasm_bytes: pkg.wasm_bytes,
                instance: None,
                incognito_instance: None,
            },
            kv,
            incognito_kv: Arc::new(Mutex::new(IsolatedKvStore::default())),
            stats,
        };
        let dto = loaded.to_info_dto();
        st.loaded.insert(id, Arc::new(Mutex::new(loaded)));
        self.persist_registry(&st);
        self.recompute_mask(&st);
        self.bump_version();
        Ok(dto)
    }

    pub fn uninstall_plugin(&self, plugin_id: &str) -> Result<bool, String> {
        let mut st = self.state.write().unwrap_or_else(|p| p.into_inner());
        let loaded_runtime = st
            .loaded
            .get(plugin_id)
            .and_then(|arc| arc.lock().ok().map(|e| e.record.runtime.clone()));
        if loaded_runtime == Some(PluginRuntimeKind::Native) {
            return Err("Built-in native plugins cannot be uninstalled; disable them instead".into());
        }
        let reg_existed = st.registry.plugins.remove(plugin_id).is_some();
        let loaded_existed = st.loaded.remove(plugin_id).is_some();
        if !reg_existed && !loaded_existed {
            return Ok(false);
        }
        if let Some(ref root) = st.plugins_dir {
            if let Ok(pdir) = safe_plugin_dir(root, plugin_id) {
                let _ = fs::remove_dir_all(pdir);
            }
        }
        self.persist_registry(&st);
        self.recompute_mask(&st);
        self.bump_version();
        Ok(true)
    }

    pub fn set_plugin_state(
        &self,
        plugin_id: &str,
        enabled: Option<bool>,
        allow_incognito: Option<bool>,
        priority: Option<i32>,
        granted_capabilities: Option<Vec<PluginCapability>>,
    ) -> Result<InstalledPluginInfoDto, String> {
        let mut st = self.state.write().unwrap_or_else(|p| p.into_inner());
        let Some(entry_arc) = st.loaded.get(plugin_id).cloned() else {
            return Err(format!("Plugin not found: {plugin_id}"));
        };
        let (dto, rec_clone) = {
            let mut entry = entry_arc
                .lock()
                .map_err(|_| "Plugin lock poisoned".to_string())?;
            if let Some(v) = enabled {
                entry.record.enabled = v;
            }
            if let Some(v) = allow_incognito {
                entry.record.allow_incognito = v;
                if !v {
                    if let LoadedBackend::Wasm {
                        ref mut incognito_instance,
                        ..
                    } = entry.backend
                    {
                        *incognito_instance = None;
                    }
                    if let Ok(mut kv) = entry.incognito_kv.lock() {
                        kv.clear();
                    }
                }
            }
            if let Some(v) = priority {
                entry.record.priority = v.clamp(-1000, 10_000);
            }
            if let Some(caps) = granted_capabilities {
                let declared: BTreeSet<_> =
                    entry.record.manifest.capabilities.iter().copied().collect();
                entry.record.granted_capabilities = caps
                    .into_iter()
                    .filter(|c| declared.contains(c))
                    .collect::<BTreeSet<_>>()
                    .into_iter()
                    .collect();
                if !entry
                    .record
                    .granted_capabilities
                    .contains(&PluginCapability::AiTransport)
                {
                    entry.record.allow_api_key_forwarding = false;
                }
            }
            entry.record.updated_at_ms = crate::utc_time::now_millis();
            (entry.to_info_dto(), entry.record.clone())
        };
        st.registry.plugins.insert(plugin_id.to_string(), rec_clone);
        self.persist_registry(&st);
        self.recompute_mask(&st);
        self.bump_version();
        Ok(dto)
    }

    pub fn set_allow_api_key_forwarding(
        &self,
        plugin_id: &str,
        allow: bool,
    ) -> Result<InstalledPluginInfoDto, String> {
        let mut st = self.state.write().unwrap_or_else(|p| p.into_inner());
        let Some(entry_arc) = st.loaded.get(plugin_id).cloned() else {
            return Err(format!("Plugin not found: {plugin_id}"));
        };
        let (dto, rec_clone) = {
            let mut entry = entry_arc
                .lock()
                .map_err(|_| "Plugin lock poisoned".to_string())?;
            if allow
                && !entry
                    .record
                    .granted_capabilities
                    .contains(&PluginCapability::AiTransport)
            {
                return Err("Capability ai.transport must be granted first".into());
            }
            entry.record.allow_api_key_forwarding = allow;
            entry.record.updated_at_ms = crate::utc_time::now_millis();
            (entry.to_info_dto(), entry.record.clone())
        };
        st.registry.plugins.insert(plugin_id.to_string(), rec_clone);
        self.persist_registry(&st);
        self.bump_version();
        Ok(dto)
    }

    pub fn update_plugin_settings(
        &self,
        plugin_id: &str,
        settings: BTreeMap<String, Value>,
    ) -> Result<InstalledPluginInfoDto, String> {
        let (entry_arc, notify) = {
            let mut st = self.state.write().unwrap_or_else(|p| p.into_inner());
            let Some(entry_arc) = st.loaded.get(plugin_id).cloned() else {
                return Err(format!("Plugin not found: {plugin_id}"));
            };
            let (rec_clone, notify) = {
                let mut entry = entry_arc
                    .lock()
                    .map_err(|_| "Plugin lock poisoned".to_string())?;
                entry.record.settings = settings.clone();
                entry.record.updated_at_ms = crate::utc_time::now_millis();
                let notify = entry.record.enabled
                    && !entry.record.fault_disabled
                    && entry
                        .record
                        .manifest
                        .hooks
                        .contains(&PluginHookKind::SettingsChanged);
                (entry.record.clone(), notify)
            };
            st.registry.plugins.insert(plugin_id.to_string(), rec_clone);
            self.persist_registry(&st);
            self.bump_version();
            (entry_arc, notify)
        };

        let mut fault_err = None;
        let dto = {
            let mut entry = entry_arc
                .lock()
                .map_err(|_| "Plugin lock poisoned".to_string())?;
            if notify {
                let payload = serde_json::to_vec(&SettingsChangedEvent {
                    settings: Value::Object(settings.into_iter().collect()),
                })
                .unwrap_or_else(|_| b"{}".to_vec());
                if let Some(outcome) =
                    self.invoke_entry(&mut entry, PluginHookKind::SettingsChanged, &payload, false)
                {
                    fault_err = outcome.became_fault_disabled;
                }
            }
            entry.to_info_dto()
        };
        if let Some(err) = fault_err {
            self.sync_fault_state_to_registry(plugin_id, err);
        }
        Ok(dto)
    }

}
