use mbrowser_plugin_sdk::{PluginCapability, PluginHookKind, PluginManifest, PLUGIN_API_VERSION};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, VecDeque};
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

pub const MAX_KV_KEYS: usize = 512;
pub const MAX_KV_KEY_LEN: usize = 128;
pub const MAX_KV_VALUE_BYTES: usize = 64 * 1024;
pub const MAX_KV_TOTAL_BYTES: usize = 2 * 1024 * 1024;
pub const MAX_PLUGIN_LOGS: usize = 100;
pub const MAX_CONSECUTIVE_FAULTS: u32 = 5;

static ATOMIC_WRITE_SEQ: AtomicU64 = AtomicU64::new(0);

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum PluginRuntimeKind {
    Wasm,
    Native,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginLogEntryDto {
    pub timestamp_ms: i64,
    pub level: String,
    pub message: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginTelemetryDto {
    pub invocations: u64,
    pub total_duration_us: u64,
    pub total_fuel: u64,
    pub fault_count: u64,
    pub consecutive_faults: u32,
    pub fault_disabled: bool,
    pub last_error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PersistedPluginRecord {
    pub manifest: PluginManifest,
    pub runtime: PluginRuntimeKind,
    pub enabled: bool,
    pub allow_incognito: bool,
    pub priority: i32,
    pub granted_capabilities: Vec<PluginCapability>,
    #[serde(default)]
    pub settings: BTreeMap<String, Value>,
    #[serde(default)]
    pub package_sha256: String,
    #[serde(default)]
    pub wasm_sha256: String,
    #[serde(default)]
    pub source_label: String,
    #[serde(default)]
    pub installed_at_ms: i64,
    #[serde(default)]
    pub updated_at_ms: i64,
    #[serde(default)]
    pub fault_disabled: bool,
    #[serde(default)]
    pub last_error: Option<String>,
    #[serde(default)]
    pub allow_api_key_forwarding: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PersistedRegistry {
    #[serde(default = "default_reg_version")]
    pub version: u32,
    #[serde(default)]
    pub plugins: BTreeMap<String, PersistedPluginRecord>,
}

fn default_reg_version() -> u32 {
    PLUGIN_API_VERSION
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct InstalledPluginInfoDto {
    pub id: String,
    pub name: String,
    pub version: String,
    pub api_version: u32,
    pub author: String,
    pub description: String,
    pub description_ru: String,
    pub homepage: String,
    pub runtime: PluginRuntimeKind,
    pub enabled: bool,
    pub allow_incognito: bool,
    pub priority: i32,
    pub declared_capabilities: Vec<PluginCapability>,
    pub granted_capabilities: Vec<PluginCapability>,
    pub hooks: Vec<PluginHookKind>,
    pub settings_schema: Vec<mbrowser_plugin_sdk::PluginSettingField>,
    pub settings: BTreeMap<String, Value>,
    pub ai_tools: Vec<mbrowser_plugin_sdk::PluginAiToolDecl>,
    pub package_sha256: String,
    pub wasm_sha256: String,
    pub source_label: String,
    pub installed_at_ms: i64,
    pub updated_at_ms: i64,
    #[serde(default)]
    pub allow_api_key_forwarding: bool,
    pub telemetry: PluginTelemetryDto,
}

pub struct PluginRuntimeStats {
    pub telemetry: PluginTelemetryDto,
    pub logs: VecDeque<PluginLogEntryDto>,
}

impl Default for PluginRuntimeStats {
    fn default() -> Self {
        Self {
            telemetry: PluginTelemetryDto::default(),
            logs: VecDeque::with_capacity(MAX_PLUGIN_LOGS),
        }
    }
}

impl PluginRuntimeStats {
    pub fn push_log(&mut self, level: &str, message: &str, timestamp_ms: i64) {
        if self.logs.len() >= MAX_PLUGIN_LOGS {
            self.logs.pop_front();
        }
        let clean_msg: String = message.chars().take(1024).collect();
        self.logs.push_back(PluginLogEntryDto {
            timestamp_ms,
            level: level.to_ascii_uppercase(),
            message: clean_msg,
        });
    }

    pub fn record_success(&mut self, duration_us: u64, fuel: u64) {
        self.telemetry.invocations = self.telemetry.invocations.saturating_add(1);
        self.telemetry.total_duration_us =
            self.telemetry.total_duration_us.saturating_add(duration_us);
        self.telemetry.total_fuel = self.telemetry.total_fuel.saturating_add(fuel);
        self.telemetry.consecutive_faults = 0;
    }

    pub fn record_fault(&mut self, err: &str, timestamp_ms: i64) -> bool {
        self.telemetry.invocations = self.telemetry.invocations.saturating_add(1);
        self.telemetry.fault_count = self.telemetry.fault_count.saturating_add(1);
        self.telemetry.consecutive_faults = self.telemetry.consecutive_faults.saturating_add(1);
        let msg: String = err.chars().take(512).collect();
        self.telemetry.last_error = Some(msg.clone());
        self.push_log("ERROR", &msg, timestamp_ms);
        if self.telemetry.consecutive_faults >= MAX_CONSECUTIVE_FAULTS {
            self.telemetry.fault_disabled = true;
            true
        } else {
            false
        }
    }

    pub fn reset_faults(&mut self) {
        self.telemetry.consecutive_faults = 0;
        self.telemetry.fault_disabled = false;
        self.telemetry.last_error = None;
    }
}

fn is_windows_reserved_name(segment: &str) -> bool {
    matches!(
        segment,
        "con"
            | "prn"
            | "aux"
            | "nul"
            | "com1"
            | "com2"
            | "com3"
            | "com4"
            | "com5"
            | "com6"
            | "com7"
            | "com8"
            | "com9"
            | "lpt1"
            | "lpt2"
            | "lpt3"
            | "lpt4"
            | "lpt5"
            | "lpt6"
            | "lpt7"
            | "lpt8"
            | "lpt9"
    )
}

pub fn is_valid_plugin_id(id: &str) -> bool {
    let bytes = id.as_bytes();
    if bytes.len() < 2 || bytes.len() > 64 {
        return false;
    }
    if !(bytes[0].is_ascii_lowercase() || bytes[0].is_ascii_digit()) {
        return false;
    }
    if id.ends_with('.') || id.ends_with('-') || id.contains("..") {
        return false;
    }
    if !bytes.iter().all(|b| {
        b.is_ascii_lowercase() || b.is_ascii_digit() || matches!(*b, b'.' | b'_' | b'-')
    }) {
        return false;
    }
    !id.split('.').any(is_windows_reserved_name)
}

pub fn safe_plugin_dir(root: &Path, plugin_id: &str) -> Result<PathBuf, String> {
    if !is_valid_plugin_id(plugin_id) {
        return Err(format!("Invalid plugin ID: {plugin_id}"));
    }
    let dir = root.join(plugin_id);
    if dir.exists() && dir.symlink_metadata().is_ok_and(|m| m.file_type().is_symlink()) {
        return Err(format!("Plugin directory symlink rejected: {plugin_id}"));
    }
    Ok(dir)
}

pub fn atomic_write_bytes(path: &Path, bytes: &[u8]) -> Result<(), String> {
    let parent = path
        .parent()
        .ok_or_else(|| "Missing parent directory".to_string())?;
    fs::create_dir_all(parent).map_err(|e| format!("Failed to create dir: {e}"))?;
    let seq = ATOMIC_WRITE_SEQ.fetch_add(1, Ordering::Relaxed);
    let pid = std::process::id();
    let base_name = path.file_name().and_then(|n| n.to_str()).unwrap_or("file");
    let tmp_name = format!(
        "{base_name}.tmp.{pid}.{seq}.{}",
        crate::utc_time::now_nanos()
    );
    let tmp_path = parent.join(tmp_name);
    let write_res = (|| -> Result<(), String> {
        let mut f = OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&tmp_path)
            .map_err(|e| format!("Create temp failed: {e}"))?;
        f.write_all(bytes)
            .map_err(|e| format!("Write temp failed: {e}"))?;
        f.sync_all().map_err(|e| format!("Sync temp failed: {e}"))?;
        Ok(())
    })();
    if let Err(err) = write_res {
        let _ = fs::remove_file(&tmp_path);
        return Err(err);
    }
    if let Err(e) = fs::rename(&tmp_path, path) {
        if path.exists() {
            // Preserve the existing file via backup rename so a failed replace never loses data.
            let backup_path = parent.join(format!("{base_name}.bak.{pid}.{seq}"));
            let _ = fs::remove_file(&backup_path);
            if let Err(bak_err) = fs::rename(path, &backup_path) {
                let _ = fs::remove_file(&tmp_path);
                return Err(format!("Atomic backup failed: {bak_err}"));
            }
            if let Err(e2) = fs::rename(&tmp_path, path) {
                let _ = fs::rename(&backup_path, path);
                let _ = fs::remove_file(&tmp_path);
                return Err(format!("Atomic replace failed: {e2}"));
            }
            let _ = fs::remove_file(&backup_path);
        } else {
            let _ = fs::remove_file(&tmp_path);
            return Err(format!("Atomic rename failed: {e}"));
        }
    }
    #[cfg(unix)]
    {
        let _ = fs::File::open(parent).and_then(|d| d.sync_all());
    }
    Ok(())
}

fn quarantine_corrupt_file(path: &Path) {
    let base_name = path.file_name().and_then(|n| n.to_str()).unwrap_or("data");
    if let Some(parent) = path.parent() {
        let corrupt = parent.join(format!("{base_name}.corrupt.{}", crate::utc_time::now_millis()));
        let _ = fs::rename(path, corrupt);
    }
}

pub fn load_registry(root: &Path) -> PersistedRegistry {
    let path = root.join("registry.json");
    let Ok(raw) = fs::read(&path) else {
        return PersistedRegistry::default();
    };
    match serde_json::from_slice::<PersistedRegistry>(&raw) {
        Ok(reg) => reg,
        Err(_) => {
            quarantine_corrupt_file(&path);
            PersistedRegistry::default()
        }
    }
}

pub fn save_registry(root: &Path, registry: &PersistedRegistry) -> Result<(), String> {
    let path = root.join("registry.json");
    let raw = serde_json::to_vec_pretty(registry)
        .map_err(|e| format!("Serialize registry failed: {e}"))?;
    atomic_write_bytes(&path, &raw)
}

pub fn default_settings_map(manifest: &PluginManifest) -> BTreeMap<String, Value> {
    let mut map = BTreeMap::new();
    for field in &manifest.settings_schema {
        if !field.key.is_empty() && !field.default_value.is_null() {
            map.insert(field.key.clone(), field.default_value.clone());
        }
    }
    map
}

#[derive(Default)]
pub struct IsolatedKvStore {
    pub data: BTreeMap<String, String>,
    pub disk_path: Option<PathBuf>,
}

impl IsolatedKvStore {
    pub fn load(disk_path: Option<PathBuf>) -> Self {
        let mut data = BTreeMap::new();
        if let Some(ref p) = disk_path {
            if let Ok(raw) = fs::read(p) {
                if raw.len() <= MAX_KV_TOTAL_BYTES {
                    match serde_json::from_slice::<BTreeMap<String, String>>(&raw) {
                        Ok(parsed) => {
                            let mut kept = BTreeMap::new();
                            for (k, v) in parsed {
                                if kept.len() >= MAX_KV_KEYS {
                                    break;
                                }
                                if !k.is_empty()
                                    && k.len() <= MAX_KV_KEY_LEN
                                    && v.len() <= MAX_KV_VALUE_BYTES
                                {
                                    kept.insert(k, v);
                                }
                            }
                            if serde_json::to_vec(&kept)
                                .is_ok_and(|buf| buf.len() <= MAX_KV_TOTAL_BYTES)
                            {
                                data = kept;
                            }
                        }
                        Err(_) => quarantine_corrupt_file(p),
                    }
                } else {
                    quarantine_corrupt_file(p);
                }
            }
        }
        Self { data, disk_path }
    }

    pub fn get(&self, key: &str) -> Option<String> {
        self.data.get(key).cloned()
    }

    pub fn set(&mut self, key: &str, value: &str) -> bool {
        if key.is_empty() || key.len() > MAX_KV_KEY_LEN || value.len() > MAX_KV_VALUE_BYTES {
            return false;
        }
        let prev = self.data.get(key).cloned();
        if prev.is_none() && self.data.len() >= MAX_KV_KEYS {
            return false;
        }
        self.data.insert(key.to_string(), value.to_string());
        let Ok(raw) = serde_json::to_vec(&self.data) else {
            self.rollback(key, prev);
            return false;
        };
        if raw.len() > MAX_KV_TOTAL_BYTES {
            self.rollback(key, prev);
            return false;
        }
        if let Some(ref path) = self.disk_path {
            if atomic_write_bytes(path, &raw).is_err() {
                self.rollback(key, prev);
                return false;
            }
        }
        true
    }

    fn rollback(&mut self, key: &str, prev: Option<String>) {
        match prev {
            Some(old) => {
                self.data.insert(key.to_string(), old);
            }
            None => {
                self.data.remove(key);
            }
        }
    }

    pub fn delete(&mut self, key: &str) -> bool {
        let Some(prev) = self.data.remove(key) else {
            return false;
        };
        if let Some(ref path) = self.disk_path {
            let Ok(raw) = serde_json::to_vec(&self.data) else {
                self.data.insert(key.to_string(), prev);
                return false;
            };
            if atomic_write_bytes(path, &raw).is_err() {
                self.data.insert(key.to_string(), prev);
                return false;
            }
        }
        true
    }

    pub fn list(&self, prefix: &str) -> Vec<String> {
        self.data
            .keys()
            .filter(|k| k.starts_with(prefix))
            .take(MAX_KV_KEYS)
            .cloned()
            .collect()
    }

    pub fn clear(&mut self) -> bool {
        if let Some(ref path) = self.disk_path {
            if path.exists() && fs::remove_file(path).is_err() {
                return false;
            }
        }
        self.data.clear();
        true
    }
}
