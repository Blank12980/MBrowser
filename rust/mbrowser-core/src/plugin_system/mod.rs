pub mod browser_snapshot;
pub mod builtin_plugins;
pub mod jni;
pub mod package;
pub mod pipeline;
pub mod storage;
pub mod wasm_runtime;
mod hooks_ai_ext;
mod hooks_ai_ext_validators;
mod hooks_dispatch;
mod hooks_navigation_ai;
mod hooks_network;
mod hooks_ui;
mod manager_lifecycle;
mod wasm_host_imports;
#[cfg(test)]
mod tests;
#[cfg(test)]
mod tests_ai_ext;
#[cfg(test)]
mod tests_ai_ext_wasm;

pub use browser_snapshot::PluginBrowserSnapshot;

use builtin_plugins::builtin_native_plugins;
use mbrowser_plugin_sdk::{
    AdBlockCheckEvent, AdBlockOverrideAction, AdBlockOverrideDecision, AiPromptHookDecision,
    AiPromptHookEvent, AiResponseHookDecision, AiResponseHookEvent, AiToolCallEvent,
    AiToolCallResult, CleanUrlDecision, CleanUrlEvent, CommandsResult, DocumentHookDecision,
    DocumentHookEvent, DownloadAction, DownloadDecision, DownloadEvent, FingerprintEvent,
    FingerprintPatch, HostApi, HttpFetchRequest, HttpFetchResponse, MBrowserPlugin,
    NavigationAction, NavigationDecision, NavigationEvent, NetworkAction, NetworkRequestDecision,
    NetworkRequestEvent, PageActionBundle, PageLifecycleEvent, PluginAiToolDecl, PluginCapability,
    PluginContext, PluginHookKind, ProxyOverrideAction, ProxyResolveDecision, ProxyResolveEvent,
    ResponseHeadersDecision, ResponseHeadersEvent, SettingsChangedEvent, TabEvent,
    TranslationHookDecision, TranslationHookEvent, UiActionEvent, UiActionResult,
    UiContributionSnapshot, UiRenderRequest,
};
use once_cell::sync::Lazy;
use package::{
    extract_and_validate_package, inspect_package_dto, sha256_hex, PluginPackageInspectionDto,
};
use pipeline::{
    caps_allow_hook, filter_commands, filter_dom_patch, is_safe_declarative_css,
    is_safe_http_redirect, sanitize_download_filename, sanitize_header_name, sanitize_header_value,
};
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, RwLock, Weak};
use storage::{
    atomic_write_bytes, default_settings_map, load_registry, safe_plugin_dir, save_registry,
    InstalledPluginInfoDto, IsolatedKvStore, PersistedPluginRecord, PersistedRegistry,
    PluginLogEntryDto, PluginRuntimeKind, PluginRuntimeStats,
};
use wasm_runtime::{
    build_store_limits, create_probe_wasm_engine, create_wasm_engine, effective_fuel_limit,
    effective_memory_bytes, PluginNetworkPolicy, WasmHostState, WasmPluginInstance,
};
use wasmi::Engine;

pub(super) const MAX_MERGED_HEADERS: usize = 32;
pub(super) const MAX_FP_STRING_LEN: usize = 512;

static ACTIVE_PLUGIN_MANAGER: Lazy<RwLock<Weak<PluginManager>>> =
    Lazy::new(|| RwLock::new(Weak::new()));

pub fn set_active_plugin_manager(manager: &Arc<PluginManager>) {
    if let Ok(mut guard) = ACTIVE_PLUGIN_MANAGER.write() {
        *guard = Arc::downgrade(manager);
    }
}

pub fn active_plugin_manager() -> Option<Arc<PluginManager>> {
    ACTIVE_PLUGIN_MANAGER
        .read()
        .ok()
        .and_then(|weak| weak.upgrade())
}

pub(super) struct NativeHostAdapter {
    pub(super) plugin_id: String,
    pub(super) is_incognito: bool,
    pub(super) granted: BTreeSet<PluginCapability>,
    pub(super) settings: BTreeMap<String, Value>,
    pub(super) kv: Arc<Mutex<IsolatedKvStore>>,
    pub(super) stats: Arc<Mutex<PluginRuntimeStats>>,
    pub(super) snapshot_store: Arc<RwLock<PluginBrowserSnapshot>>,
}

impl HostApi for NativeHostAdapter {
    fn kv_get(&self, key: &str) -> Option<String> {
        if !self.granted.contains(&PluginCapability::StorageKv) {
            return None;
        }
        self.kv.lock().ok().and_then(|kv| kv.get(key))
    }

    fn kv_set(&self, key: &str, value: &str) -> bool {
        if !self.granted.contains(&PluginCapability::StorageKv) {
            return false;
        }
        self.kv
            .lock()
            .map(|mut kv| kv.set(key, value))
            .unwrap_or(false)
    }

    fn kv_delete(&self, key: &str) -> bool {
        if !self.granted.contains(&PluginCapability::StorageKv) {
            return false;
        }
        self.kv
            .lock()
            .map(|mut kv| kv.delete(key))
            .unwrap_or(false)
    }

    fn kv_list(&self, prefix: &str) -> Vec<String> {
        if !self.granted.contains(&PluginCapability::StorageKv) {
            return Vec::new();
        }
        self.kv
            .lock()
            .map(|kv| kv.list(prefix))
            .unwrap_or_default()
    }

    fn setting_value(&self, key: &str) -> Option<Value> {
        self.settings.get(key).cloned()
    }

    fn log(&self, level: &str, message: &str) {
        if let Ok(mut stats) = self.stats.lock() {
            stats.push_log(level, message, crate::utc_time::now_millis());
        }
    }

    fn now_ms(&self) -> i64 {
        crate::utc_time::now_millis()
    }

    fn http_fetch(&self, _req: &HttpFetchRequest) -> HttpFetchResponse {
        HttpFetchResponse {
            ok: false,
            status: 0,
            body: String::new(),
            error: Some("Native built-in plugins do not perform direct HTTP calls".into()),
        }
    }

    fn browser_query(&self, query: &str, arg_json: &str) -> Option<Value> {
        self.snapshot_store.read().ok().and_then(|snap| {
            browser_snapshot::query_browser_snapshot(
                &snap,
                &self.plugin_id,
                &self.granted,
                self.is_incognito,
                query,
                arg_json,
            )
        })
    }
}

pub(super) enum LoadedBackend {
    Native(Box<dyn MBrowserPlugin>),
    Wasm {
        wasm_bytes: Vec<u8>,
        instance: Option<Box<WasmPluginInstance>>,
        incognito_instance: Option<Box<WasmPluginInstance>>,
    },
}

pub(super) struct LoadedPlugin {
    pub(super) record: PersistedPluginRecord,
    pub(super) backend: LoadedBackend,
    pub(super) kv: Arc<Mutex<IsolatedKvStore>>,
    pub(super) incognito_kv: Arc<Mutex<IsolatedKvStore>>,
    pub(super) stats: Arc<Mutex<PluginRuntimeStats>>,
}

impl LoadedPlugin {
    pub(super) fn granted_set(&self) -> BTreeSet<PluginCapability> {
        self.record.granted_capabilities.iter().copied().collect()
    }

    pub(super) fn to_info_dto(&self) -> InstalledPluginInfoDto {
        let mut telemetry = self
            .stats
            .lock()
            .map(|s| s.telemetry.clone())
            .unwrap_or_default();
        if self.record.fault_disabled {
            telemetry.fault_disabled = true;
            if telemetry.last_error.is_none() {
                telemetry.last_error = self.record.last_error.clone();
            }
        }
        InstalledPluginInfoDto {
            id: self.record.manifest.id.clone(),
            name: self.record.manifest.name.clone(),
            version: self.record.manifest.version.clone(),
            api_version: self.record.manifest.api_version,
            author: self.record.manifest.author.clone(),
            description: self.record.manifest.description.clone(),
            description_ru: self.record.manifest.description_ru.clone(),
            homepage: self.record.manifest.homepage.clone(),
            runtime: self.record.runtime.clone(),
            enabled: self.record.enabled,
            allow_incognito: self.record.allow_incognito,
            priority: self.record.priority,
            declared_capabilities: self.record.manifest.capabilities.clone(),
            granted_capabilities: self.record.granted_capabilities.clone(),
            hooks: self.record.manifest.hooks.clone(),
            settings_schema: self.record.manifest.settings_schema.clone(),
            settings: self.record.settings.clone(),
            ai_tools: self.record.manifest.ai_tools.clone(),
            package_sha256: self.record.package_sha256.clone(),
            wasm_sha256: self.record.wasm_sha256.clone(),
            source_label: self.record.source_label.clone(),
            installed_at_ms: self.record.installed_at_ms,
            updated_at_ms: self.record.updated_at_ms,
            allow_api_key_forwarding: self.record.allow_api_key_forwarding,
            telemetry,
        }
    }
}

#[derive(Default)]
pub(super) struct PluginManagerState {
    pub(super) plugins_dir: Option<PathBuf>,
    pub(super) profile_id: String,
    pub(super) registry: PersistedRegistry,
    pub(super) loaded: BTreeMap<String, Arc<Mutex<LoadedPlugin>>>,
}

#[derive(Clone)]
pub struct PluginToolDescriptor {
    pub plugin_id: String,
    pub tool_name: String,
    pub qualified_name: String,
    pub decl: PluginAiToolDecl,
}

pub(super) struct InvokeOutcome {
    pub(super) raw: Vec<u8>,
    pub(super) granted: BTreeSet<PluginCapability>,
    pub(super) became_fault_disabled: Option<Option<String>>,
}

pub struct PluginManager {
    pub(super) engine: Engine,
    pub(super) probe_engine: Engine,
    pub(super) state: RwLock<PluginManagerState>,
    pub(super) network_policy: Arc<RwLock<PluginNetworkPolicy>>,
    pub(super) browser_snapshot: Arc<RwLock<PluginBrowserSnapshot>>,
    pub(super) catalog_cache:
        Mutex<Option<(u64, bool, mbrowser_plugin_sdk::AiModelCatalogContribution)>>,
    pub(super) active_hook_mask: AtomicU64,
    pub(super) state_version: AtomicU64,
}

impl Default for PluginManager {
    fn default() -> Self {
        Self::new()
    }
}


pub(super) fn is_same_origin_and_path(orig: &Option<url::Url>, candidate: &str) -> bool {
    let Some(base) = orig else {
        return false;
    };
    let trimmed = candidate.trim();
    if trimmed.is_empty() || trimmed.chars().any(char::is_control) {
        return false;
    }
    let Ok(next) = url::Url::parse(trimmed) else {
        return false;
    };
    matches!(next.scheme(), "http" | "https")
        && next.scheme() == base.scheme()
        && next.host_str() == base.host_str()
        && next.port_or_known_default() == base.port_or_known_default()
        && next.path() == base.path()
        && next.username().is_empty()
        && next.password().is_none()
}

pub(super) fn is_safe_fp_string(s: &str) -> bool {
    let trimmed = s.trim();
    !trimmed.is_empty() && trimmed.len() <= MAX_FP_STRING_LEN && !trimmed.bytes().any(|b| b < 0x20 || b == 0x7F)
}

pub(super) fn merge_dom_ops_json(existing: &str, incoming: &str) -> String {
    let existing_trim = existing.trim();
    let incoming_trim = incoming.trim();
    if existing_trim.is_empty() || existing_trim == "[]" {
        return incoming_trim.to_string();
    }
    if incoming_trim.is_empty() || incoming_trim == "[]" {
        return existing_trim.to_string();
    }
    match (
        serde_json::from_str::<Value>(existing_trim),
        serde_json::from_str::<Value>(incoming_trim),
    ) {
        (Ok(Value::Array(mut lhs)), Ok(Value::Array(rhs))) => {
            lhs.extend(rhs);
            serde_json::to_string(&Value::Array(lhs)).unwrap_or_else(|_| existing_trim.to_string())
        }
        (_, Ok(Value::Array(_))) => incoming_trim.to_string(),
        _ => existing_trim.to_string(),
    }
}

pub(super) fn is_valid_hex_color(hex: &str) -> bool {
    hex.len() == 7 && hex.starts_with('#') && hex.as_bytes()[1..].iter().all(u8::is_ascii_hexdigit)
}

pub(super) fn sanitize_tool_segment(input: &str) -> String {
    input
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() {
                c.to_ascii_lowercase()
            } else {
                '_'
            }
        })
        .collect()
}
