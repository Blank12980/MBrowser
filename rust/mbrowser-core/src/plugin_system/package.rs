use super::storage::{is_valid_plugin_id, IsolatedKvStore, PersistedRegistry, PluginRuntimeStats};
use super::wasm_runtime::{
    build_store_limits, PluginNetworkPolicy, WasmHostState, WasmPluginInstance, MAX_FUEL_LIMIT,
    MAX_MEMORY_LIMIT_MB, PROBE_FUEL_LIMIT, PROBE_MEMORY_BYTES,
};
use mbrowser_plugin_sdk::{PluginCapability, PluginHookKind, PluginManifest, PLUGIN_API_VERSION};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet};
use std::io::{Cursor, Read};
use std::sync::{Arc, Mutex, RwLock};
use wasmi::Engine;
use zip::ZipArchive;

pub const MAX_PACKAGE_BYTES: usize = 16 * 1024 * 1024;
pub const MAX_UNCOMPRESSED_BYTES: u64 = 32 * 1024 * 1024;
pub const MAX_ARCHIVE_ENTRIES: usize = 128;
const MAX_TOOL_SCHEMA_BYTES: usize = 16 * 1024;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginPackageInspectionDto {
    pub valid: bool,
    pub error: Option<String>,
    pub manifest: Option<PluginManifest>,
    pub package_sha256: String,
    pub wasm_sha256: String,
    pub wasm_bytes_len: usize,
    pub is_update: bool,
    pub escalated_capabilities: Vec<PluginCapability>,
}

pub struct ValidatedPackage {
    pub manifest: PluginManifest,
    pub wasm_bytes: Vec<u8>,
    pub package_sha256: String,
    pub wasm_sha256: String,
    pub is_update: bool,
    pub escalated_capabilities: Vec<PluginCapability>,
}

pub fn sha256_hex(bytes: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(bytes);
    let digest = hasher.finalize();
    let mut out = String::with_capacity(64);
    for b in digest {
        use std::fmt::Write;
        let _ = write!(&mut out, "{b:02x}");
    }
    out
}

fn is_safe_entry_name(name: &str) -> bool {
    if name.is_empty() || name.starts_with('/') || name.starts_with('\\') {
        return false;
    }
    if name.chars().any(|c| c == '\0' || c.is_control()) {
        return false;
    }
    if name.contains('\\') {
        return false;
    }
    if name.split('/').any(|seg| seg == "..") {
        return false;
    }
    let bytes = name.as_bytes();
    if bytes.len() >= 2 && bytes[1] == b':' {
        return false;
    }
    true
}

fn validate_manifest(manifest: &PluginManifest) -> Result<(), String> {
    if !is_valid_plugin_id(&manifest.id) {
        return Err(format!("Invalid plugin id '{}'", manifest.id));
    }
    if manifest.name.trim().is_empty() {
        return Err("Plugin manifest name must not be empty".into());
    }
    if manifest.version.trim().is_empty() {
        return Err("Plugin manifest version must not be empty".into());
    }
    if !(1..=PLUGIN_API_VERSION).contains(&manifest.api_version) {
        return Err(format!(
            "Unsupported plugin API version {} (expected 1..={PLUGIN_API_VERSION})",
            manifest.api_version
        ));
    }
    if manifest
        .memory_limit_mb
        .is_some_and(|mb| mb == 0 || mb > MAX_MEMORY_LIMIT_MB)
    {
        return Err(format!(
            "memory_limit_mb must be between 1 and {MAX_MEMORY_LIMIT_MB}"
        ));
    }
    if manifest
        .fuel_limit
        .is_some_and(|f| !(10_000..=MAX_FUEL_LIMIT).contains(&f))
    {
        return Err(format!(
            "fuel_limit must be between 10000 and {MAX_FUEL_LIMIT}"
        ));
    }
    for tool in &manifest.ai_tools {
        validate_ai_tool_decl(tool)?;
    }
    Ok(())
}

pub(super) fn validate_ai_tool_decl(tool: &mbrowser_plugin_sdk::PluginAiToolDecl) -> Result<(), String> {
    if tool.name.trim().is_empty()
        || tool.name.len() > 48
        || !tool
            .name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'_')
    {
        return Err(format!("Invalid AI tool name '{}'", tool.name));
    }
    if !tool.parameters_schema.is_object() {
        return Err(format!(
            "AI tool '{}' parameters_schema must be a JSON object",
            tool.name
        ));
    }
    let schema_len = serde_json::to_vec(&tool.parameters_schema)
        .map(|b| b.len())
        .unwrap_or(usize::MAX);
    if schema_len > MAX_TOOL_SCHEMA_BYTES {
        return Err(format!(
            "AI tool '{}' parameters_schema exceeds 16 KiB limit",
            tool.name
        ));
    }
    Ok(())
}

fn manifests_match(file_m: &PluginManifest, wasm_m: &PluginManifest) -> Result<(), String> {
    if wasm_m.id != file_m.id || wasm_m.version != file_m.version {
        return Err(format!(
            "WASM manifest ({}@{}) does not match manifest.json ({}@{})",
            wasm_m.id, wasm_m.version, file_m.id, file_m.version
        ));
    }
    if wasm_m.api_version != file_m.api_version {
        return Err("WASM manifest api_version does not match manifest.json".into());
    }
    let file_caps: BTreeSet<PluginCapability> = file_m.capabilities.iter().copied().collect();
    let wasm_caps: BTreeSet<PluginCapability> = wasm_m.capabilities.iter().copied().collect();
    if file_caps != wasm_caps {
        return Err("WASM manifest capabilities do not match manifest.json".into());
    }
    let file_hooks: BTreeSet<PluginHookKind> = file_m.hooks.iter().copied().collect();
    let wasm_hooks: BTreeSet<PluginHookKind> = wasm_m.hooks.iter().copied().collect();
    if file_hooks != wasm_hooks {
        return Err("WASM manifest hooks do not match manifest.json".into());
    }
    if wasm_m.memory_limit_mb != file_m.memory_limit_mb || wasm_m.fuel_limit != file_m.fuel_limit {
        return Err("WASM manifest resource limits do not match manifest.json".into());
    }
    Ok(())
}

fn check_no_duplicate_cd_entries(package_bytes: &[u8]) -> Result<(), String> {
    let len = package_bytes.len();
    if len < 22 {
        return Ok(());
    }
    let search_start = len.saturating_sub(22 + 65_535);
    let mut eocd = None;
    for i in (search_start..=len - 22).rev() {
        if &package_bytes[i..i + 4] == b"PK\x05\x06" {
            let comment_len = u16::from_le_bytes([package_bytes[i + 20], package_bytes[i + 21]]) as usize;
            if i + 22 + comment_len == len {
                eocd = Some(i);
                break;
            }
        }
    }
    let Some(eocd_off) = eocd else {
        return Ok(());
    };
    let cd_size = u32::from_le_bytes([
        package_bytes[eocd_off + 12],
        package_bytes[eocd_off + 13],
        package_bytes[eocd_off + 14],
        package_bytes[eocd_off + 15],
    ]) as usize;
    let cd_off = u32::from_le_bytes([
        package_bytes[eocd_off + 16],
        package_bytes[eocd_off + 17],
        package_bytes[eocd_off + 18],
        package_bytes[eocd_off + 19],
    ]) as usize;
    let Some(cd_end) = cd_off.checked_add(cd_size) else {
        return Err("Corrupt ZIP central directory bounds".into());
    };
    if cd_end > eocd_off {
        return Err("Corrupt ZIP central directory bounds".into());
    }
    let mut cd_names: BTreeSet<&[u8]> = BTreeSet::new();
    let mut pos = cd_off;
    while pos + 46 <= cd_end {
        if &package_bytes[pos..pos + 4] != b"PK\x01\x02" {
            return Err("Corrupt ZIP central directory entry".into());
        }
        let name_len = u16::from_le_bytes([package_bytes[pos + 28], package_bytes[pos + 29]]) as usize;
        let extra_len = u16::from_le_bytes([package_bytes[pos + 30], package_bytes[pos + 31]]) as usize;
        let comment_len = u16::from_le_bytes([package_bytes[pos + 32], package_bytes[pos + 33]]) as usize;
        let name_start = pos + 46;
        let Some(name_end) = name_start.checked_add(name_len) else {
            return Err("Corrupt ZIP entry name length".into());
        };
        let Some(next_pos) = name_end.checked_add(extra_len).and_then(|v| v.checked_add(comment_len)) else {
            return Err("Corrupt ZIP entry bounds".into());
        };
        if next_pos > cd_end {
            return Err("Corrupt ZIP entry bounds".into());
        }
        if !cd_names.insert(&package_bytes[name_start..name_end]) {
            return Err("Duplicate archive entry rejected".into());
        }
        pos = next_pos;
    }
    Ok(())
}

pub fn extract_and_validate_package(
    probe_engine: &Engine,
    package_bytes: &[u8],
    existing: &PersistedRegistry,
) -> Result<ValidatedPackage, String> {
    if package_bytes.is_empty() {
        return Err("Plugin package is empty".into());
    }
    if package_bytes.len() > MAX_PACKAGE_BYTES {
        return Err(format!(
            "Plugin package exceeds {} MiB limit",
            MAX_PACKAGE_BYTES / (1024 * 1024)
        ));
    }

    let mut archive = ZipArchive::new(Cursor::new(package_bytes))
        .map_err(|e| format!("Invalid .mbplugin ZIP archive: {e}"))?;
    if archive.len() > MAX_ARCHIVE_ENTRIES {
        return Err(format!(
            "Archive contains too many entries (max {MAX_ARCHIVE_ENTRIES})"
        ));
    }

    check_no_duplicate_cd_entries(package_bytes)?;

    let mut seen_names: BTreeSet<String> = BTreeSet::new();
    let mut raw_count = 0usize;
    for raw_name in archive.file_names() {
        raw_count += 1;
        let name = raw_name
            .map_err(|e| format!("Invalid archive entry name: {e}"))?
            .to_string();
        if !seen_names.insert(name.clone()) {
            return Err(format!("Duplicate archive entry rejected: '{name}'"));
        }
    }
    if raw_count != archive.len() {
        return Err("Duplicate archive entries detected".into());
    }
    let mut total_read = 0u64;
    let mut manifest_bytes: Option<Vec<u8>> = None;
    let mut wasm_bytes: Option<Vec<u8>> = None;

    for i in 0..archive.len() {
        let mut entry = archive
            .by_index(i)
            .map_err(|e| format!("Corrupt archive entry #{i}: {e}"))?;
        let name = entry
            .name()
            .map_err(|e| format!("Invalid entry name #{i}: {e}"))?
            .to_string();
        if !is_safe_entry_name(&name) {
            return Err(format!("Unsafe archive path rejected: '{name}'"));
        }
        if entry.is_symlink() {
            return Err(format!("Symlink archive entry rejected: '{name}'"));
        }
        if entry.is_dir() {
            continue;
        }
        // Only decompress the two required payload entries to avoid wasting memory on extras.
        if name != "manifest.json" && name != "plugin.wasm" {
            continue;
        }
        let remaining = MAX_UNCOMPRESSED_BYTES.saturating_sub(total_read).saturating_add(1);
        let mut buf = Vec::new();
        entry
            .by_ref()
            .take(remaining)
            .read_to_end(&mut buf)
            .map_err(|e| format!("Failed reading archive entry '{name}': {e}"))?;
        total_read = total_read.saturating_add(buf.len() as u64);
        if total_read > MAX_UNCOMPRESSED_BYTES {
            return Err("Archive uncompressed size exceeds 32 MiB limit".into());
        }
        if name == "manifest.json" {
            manifest_bytes = Some(buf);
        } else {
            wasm_bytes = Some(buf);
        }
    }

    let manifest_raw =
        manifest_bytes.ok_or_else(|| "Missing manifest.json in package".to_string())?;
    let wasm_raw = wasm_bytes.ok_or_else(|| "Missing plugin.wasm in package".to_string())?;

    let manifest: PluginManifest = serde_json::from_slice(&manifest_raw)
        .map_err(|e| format!("Invalid manifest.json: {e}"))?;
    validate_manifest(&manifest)?;

    // Dry-run compile & instantiate with zero capabilities, disabled start fn, and strict probe caps.
    let probe_state = WasmHostState {
        plugin_id: manifest.id.clone(),
        granted_capabilities: BTreeSet::new(),
        settings: BTreeMap::new(),
        kv: Arc::new(Mutex::new(IsolatedKvStore::default())),
        stats: Arc::new(Mutex::new(PluginRuntimeStats::default())),
        limits: build_store_limits(PROBE_MEMORY_BYTES),
        is_incognito: false,
        browser_snapshot: None,
        snapshot_store: None,
        network_policy: Arc::new(RwLock::new(PluginNetworkPolicy::default())),
        in_guest_alloc: false,
        http_fetches_remaining: 0,
    };
    let (_instance, _abi, wasm_manifest) = WasmPluginInstance::instantiate(
        probe_engine,
        &wasm_raw,
        probe_state,
        PROBE_FUEL_LIMIT,
    )?;
    validate_manifest(&wasm_manifest)?;
    manifests_match(&manifest, &wasm_manifest)?;

    let package_sha256 = sha256_hex(package_bytes);
    let wasm_sha256 = sha256_hex(&wasm_raw);
    let (is_update, escalated_capabilities) = match existing.plugins.get(&manifest.id) {
        Some(prev) => {
            let prev_caps: BTreeSet<_> = prev.granted_capabilities.iter().copied().collect();
            let escalated = manifest
                .capabilities
                .iter()
                .copied()
                .filter(|c| !prev_caps.contains(c))
                .collect();
            (true, escalated)
        }
        None => (false, Vec::new()),
    };

    Ok(ValidatedPackage {
        manifest,
        wasm_bytes: wasm_raw,
        package_sha256,
        wasm_sha256,
        is_update,
        escalated_capabilities,
    })
}

pub fn inspect_package_dto(
    probe_engine: &Engine,
    package_bytes: &[u8],
    existing: &PersistedRegistry,
) -> PluginPackageInspectionDto {
    let package_sha256 = if package_bytes.is_empty() {
        String::new()
    } else {
        sha256_hex(package_bytes)
    };
    match extract_and_validate_package(probe_engine, package_bytes, existing) {
        Ok(pkg) => PluginPackageInspectionDto {
            valid: true,
            error: None,
            manifest: Some(pkg.manifest),
            package_sha256: pkg.package_sha256,
            wasm_sha256: pkg.wasm_sha256,
            wasm_bytes_len: pkg.wasm_bytes.len(),
            is_update: pkg.is_update,
            escalated_capabilities: pkg.escalated_capabilities,
        },
        Err(err) => PluginPackageInspectionDto {
            valid: false,
            error: Some(err),
            manifest: None,
            package_sha256,
            wasm_sha256: String::new(),
            wasm_bytes_len: 0,
            is_update: false,
            escalated_capabilities: Vec::new(),
        },
    }
}
