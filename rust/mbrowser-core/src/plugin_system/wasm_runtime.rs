use super::wasm_host_imports::register_host_imports;
pub(crate) use super::wasm_host_imports::is_disallowed_fetch_host;
#[cfg(test)]
pub(crate) use super::wasm_host_imports::check_http_fetch_policy;
use super::storage::{IsolatedKvStore, PluginRuntimeStats};
use mbrowser_plugin_sdk::{
    PluginCapability, PluginHookKind, PluginManifest, PLUGIN_API_VERSION,
};
use once_cell::sync::Lazy;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet};
use std::sync::{Arc, Mutex, RwLock};
use std::time::Instant;
use wasmi::{
    Caller, CompilationMode, Config, EnforcedLimits, Engine, Error as WasmiError, Linker, Memory,
    Store, StoreLimits, StoreLimitsBuilder, TypedFunc,
};

pub const DEFAULT_MEMORY_LIMIT_MB: u32 = 16;
pub const MAX_MEMORY_LIMIT_MB: u32 = 64;
pub const DEFAULT_FUEL_LIMIT: u64 = 5_000_000;
pub const MAX_FUEL_LIMIT: u64 = 50_000_000;
pub const PROBE_MEMORY_BYTES: usize = 8 * 1024 * 1024;
pub const PROBE_FUEL_LIMIT: u64 = 500_000;
pub const MAX_RESPONSE_BYTES: usize = 2 * 1024 * 1024;
pub const MAX_HTTP_RESPONSE_BYTES: usize = 512 * 1024;
const MAX_RECURSION_DEPTH: usize = 256;
pub(super) const HTTP_TIMEOUT_SECS: u64 = 8;
pub(super) const FUEL_COST_KV_READ: u64 = 2_000;
pub(super) const FUEL_COST_KV_WRITE: u64 = 25_000;
pub(super) const FUEL_COST_HTTP_FETCH: u64 = 250_000;
pub(super) const MAX_HTTP_FETCHES_PER_CALL: u8 = 4;

pub(super) static PLUGIN_HTTP_RT: Lazy<Result<tokio::runtime::Runtime, String>> = Lazy::new(|| {
    tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .thread_name("mb-plugin-http")
        .enable_all()
        .build()
        .map_err(|e| format!("HTTP runtime init error: {e}"))
});

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginNetworkPolicy {
    #[serde(default)]
    pub kill_switch: bool,
    #[serde(default)]
    pub has_proxy_routes: bool,
    #[serde(default)]
    pub global_proxy_uri: Option<String>,
    #[serde(default)]
    pub site_rules: Vec<crate::proxy_and_adblock::SiteProxyRule>,
}

pub struct WasmHostState {
    pub plugin_id: String,
    pub granted_capabilities: BTreeSet<PluginCapability>,
    pub settings: BTreeMap<String, Value>,
    pub kv: Arc<Mutex<IsolatedKvStore>>,
    pub stats: Arc<Mutex<PluginRuntimeStats>>,
    pub limits: StoreLimits,
    pub is_incognito: bool,
    pub browser_snapshot: Option<Value>,
    pub snapshot_store: Option<Arc<RwLock<super::browser_snapshot::PluginBrowserSnapshot>>>,
    pub network_policy: Arc<RwLock<PluginNetworkPolicy>>,
    pub in_guest_alloc: bool,
    pub http_fetches_remaining: u8,
}

impl WasmHostState {
    pub fn has_cap(&self, cap: PluginCapability) -> bool {
        self.granted_capabilities.contains(&cap)
    }
}

pub fn create_wasm_engine() -> Engine {
    let mut config = Config::default();
    config.consume_fuel(true);
    config.compilation_mode(CompilationMode::Eager);
    config.set_max_recursion_depth(MAX_RECURSION_DEPTH);
    config.wasm_multi_memory(false);
    config.enforced_limits(EnforcedLimits::strict());
    Engine::new(&config)
}

pub fn create_probe_wasm_engine() -> Engine {
    let mut config = Config::default();
    config.consume_fuel(true);
    config.compilation_mode(CompilationMode::Eager);
    config.set_max_recursion_depth(MAX_RECURSION_DEPTH);
    config.wasm_multi_memory(false);
    config.allow_start_fn(false);
    config.enforced_limits(EnforcedLimits::strict());
    Engine::new(&config)
}

pub fn effective_memory_bytes(manifest: &PluginManifest) -> usize {
    let mb = manifest
        .memory_limit_mb
        .unwrap_or(DEFAULT_MEMORY_LIMIT_MB)
        .clamp(1, MAX_MEMORY_LIMIT_MB);
    (mb as usize) * 1024 * 1024
}

pub fn effective_fuel_limit(manifest: &PluginManifest) -> u64 {
    manifest
        .fuel_limit
        .unwrap_or(DEFAULT_FUEL_LIMIT)
        .clamp(10_000, MAX_FUEL_LIMIT)
}

pub struct WasmPluginCallResult {
    pub response_json: Vec<u8>,
    pub duration_us: u64,
    pub fuel_consumed: u64,
}

pub struct WasmPluginInstance {
    store: Store<WasmHostState>,
    memory: Memory,
    fn_alloc: TypedFunc<i32, i32>,
    fn_dealloc: TypedFunc<(i32, i32), ()>,
    fn_invoke: TypedFunc<(i32, i32, i32), u64>,
    fuel_budget: u64,
}

impl WasmPluginInstance {
    pub fn instantiate(
        engine: &Engine,
        wasm_bytes: &[u8],
        host_state: WasmHostState,
        fuel_budget: u64,
    ) -> Result<(Self, i32, PluginManifest), String> {
        let module = wasmi::Module::new(engine, wasm_bytes)
            .map_err(|e| format!("Invalid WASM module: {e}"))?;
        let mut store = Store::new(engine, host_state);
        store.limiter(|data| &mut data.limits);
        store
            .set_fuel(fuel_budget)
            .map_err(|e| format!("Failed to set fuel: {e}"))?;

        let mut linker = <Linker<WasmHostState>>::new(engine);
        register_host_imports(&mut linker)?;

        let instance = linker
            .instantiate_and_start(&mut store, &module)
            .map_err(|e| format!("WASM instantiate failed: {e}"))?;

        let memory = instance
            .get_memory(&store, "memory")
            .ok_or_else(|| "WASM module must export linear 'memory'".to_string())?;
        let fn_abi = instance
            .get_typed_func::<(), i32>(&store, "mb_abi_version")
            .map_err(|e| format!("Missing export mb_abi_version: {e}"))?;
        let fn_alloc = instance
            .get_typed_func::<i32, i32>(&store, "mb_alloc")
            .map_err(|e| format!("Missing export mb_alloc: {e}"))?;
        let fn_dealloc = instance
            .get_typed_func::<(i32, i32), ()>(&store, "mb_dealloc")
            .map_err(|e| format!("Missing export mb_dealloc: {e}"))?;
        let fn_manifest = instance
            .get_typed_func::<(), u64>(&store, "mb_manifest")
            .map_err(|e| format!("Missing export mb_manifest: {e}"))?;
        let fn_invoke = instance
            .get_typed_func::<(i32, i32, i32), u64>(&store, "mb_invoke")
            .map_err(|e| format!("Missing export mb_invoke: {e}"))?;

        let abi_version = fn_abi
            .call(&mut store, ())
            .map_err(|e| format!("mb_abi_version trapped: {e}"))?;
        if !(1..=PLUGIN_API_VERSION as i32).contains(&abi_version) {
            return Err(format!(
                "Unsupported plugin ABI version {abi_version} (expected 1..={PLUGIN_API_VERSION})"
            ));
        }

        let manifest_packed = fn_manifest
            .call(&mut store, ())
            .map_err(|e| format!("mb_manifest trapped: {e}"))?;
        let manifest_bytes =
            read_and_free_guest_bytes(&mut store, &memory, &fn_dealloc, manifest_packed)?;
        let manifest: PluginManifest = serde_json::from_slice(&manifest_bytes)
            .map_err(|e| format!("Invalid WASM manifest JSON: {e}"))?;

        Ok((
            Self {
                store,
                memory,
                fn_alloc,
                fn_dealloc,
                fn_invoke,
                fuel_budget,
            },
            abi_version,
            manifest,
        ))
    }

    pub fn update_context(
        &mut self,
        granted_caps: BTreeSet<PluginCapability>,
        settings: BTreeMap<String, Value>,
        is_incognito: bool,
        browser_snapshot: Option<Value>,
    ) {
        let data = self.store.data_mut();
        data.granted_capabilities = granted_caps;
        data.settings = settings;
        data.is_incognito = is_incognito;
        data.browser_snapshot = browser_snapshot;
    }

    pub fn invoke(
        &mut self,
        hook: PluginHookKind,
        payload: &[u8],
    ) -> Result<WasmPluginCallResult, String> {
        let start = Instant::now();
        self.store
            .set_fuel(self.fuel_budget)
            .map_err(|e| format!("Fuel reset failed: {e}"))?;
        {
            let data = self.store.data_mut();
            data.in_guest_alloc = false;
            data.http_fetches_remaining = MAX_HTTP_FETCHES_PER_CALL;
        }

        let (ptr, len) = if payload.is_empty() {
            (0i32, 0i32)
        } else {
            let len = i32::try_from(payload.len()).map_err(|_| "Payload too large".to_string())?;
            self.store.data_mut().in_guest_alloc = true;
            let alloc_res = self.fn_alloc.call(&mut self.store, len);
            self.store.data_mut().in_guest_alloc = false;
            let ptr = alloc_res.map_err(|e| format!("mb_alloc trapped: {e}"))?;
            if ptr <= 0 {
                return Err("Guest allocation failed (out of memory)".into());
            }
            if let Err(e) = self.memory.write(&mut self.store, ptr as usize, payload) {
                let _ = self.fn_dealloc.call(&mut self.store, (ptr, len));
                return Err(format!("Failed writing guest payload: {e}"));
            }
            (ptr, len)
        };

        let invoke_res = self.fn_invoke.call(&mut self.store, (hook.id(), ptr, len));
        if ptr > 0 && len > 0 {
            let _ = self.fn_dealloc.call(&mut self.store, (ptr, len));
        }

        let packed = invoke_res.map_err(|e| format!("Plugin trap in hook {hook:?}: {e}"))?;
        let response_json =
            read_and_free_guest_bytes(&mut self.store, &self.memory, &self.fn_dealloc, packed)?;
        let remaining_fuel = self.store.get_fuel().unwrap_or(self.fuel_budget);
        let fuel_consumed = self.fuel_budget.saturating_sub(remaining_fuel);
        Ok(WasmPluginCallResult {
            response_json,
            duration_us: start.elapsed().as_micros() as u64,
            fuel_consumed,
        })
    }
}

pub fn build_store_limits(memory_limit_bytes: usize) -> StoreLimits {
    StoreLimitsBuilder::new()
        .memory_size(memory_limit_bytes)
        .table_elements(10_000)
        .instances(2)
        .tables(2)
        .memories(1)
        .trap_on_grow_failure(true)
        .build()
}

pub(super) fn pack_ptr_len(ptr: i32, len: i32) -> u64 {
    ((ptr as u32 as u64) << 32) | (len as u32 as u64)
}

pub(super) fn unpack_ptr_len(packed: u64) -> (i32, i32) {
    ((packed >> 32) as i32, (packed & 0xFFFF_FFFF) as i32)
}

pub(super) fn guard_no_reentrancy(caller: &Caller<'_, WasmHostState>) -> Result<(), WasmiError> {
    if caller.data().in_guest_alloc {
        return Err(WasmiError::new(
            "Reentrant host call inside mb_alloc is forbidden",
        ));
    }
    Ok(())
}

pub(super) fn charge_host_fuel(caller: &mut Caller<'_, WasmHostState>, cost: u64) -> Result<(), WasmiError> {
    let remaining = caller
        .get_fuel()
        .map_err(|_| WasmiError::new("Fuel metering unavailable"))?;
    if remaining < cost {
        let _ = caller.set_fuel(0);
        return Err(WasmiError::new("all fuel consumed by host operation"));
    }
    caller
        .set_fuel(remaining - cost)
        .map_err(|_| WasmiError::new("Failed updating fuel"))?;
    Ok(())
}

pub(super) fn check_guest_range(mem_size: usize, ptr: i32, len: i32) -> Result<(usize, usize), ()> {
    if ptr <= 0 || len < 0 || (len as usize) > MAX_RESPONSE_BYTES {
        return Err(());
    }
    let start = ptr as usize;
    let count = len as usize;
    let end = start.checked_add(count).ok_or(())?;
    if end > mem_size {
        return Err(());
    }
    Ok((start, count))
}

pub(super) fn read_guest_utf8(caller: &Caller<'_, WasmHostState>, ptr: i32, len: i32) -> Result<String, ()> {
    if len == 0 {
        return Ok(String::new());
    }
    let Some(wasmi::Extern::Memory(mem)) = caller.get_export("memory") else {
        return Err(());
    };
    let (start, count) = check_guest_range(mem.data_size(caller), ptr, len)?;
    let mut buf = vec![0u8; count];
    mem.read(caller, start, &mut buf).map_err(|_| ())?;
    String::from_utf8(buf).map_err(|_| ())
}

pub(super) fn write_guest_bytes(caller: &mut Caller<'_, WasmHostState>, bytes: &[u8]) -> u64 {
    if bytes.is_empty() || bytes.len() > MAX_RESPONSE_BYTES || caller.data().in_guest_alloc {
        return 0;
    }
    let Some(wasmi::Extern::Func(alloc_fn)) = caller.get_export("mb_alloc") else {
        return 0;
    };
    let Ok(typed_alloc) = alloc_fn.typed::<i32, i32>(&mut *caller) else {
        return 0;
    };
    let len = bytes.len() as i32;
    caller.data_mut().in_guest_alloc = true;
    let alloc_res = typed_alloc.call(&mut *caller, len);
    caller.data_mut().in_guest_alloc = false;
    let Ok(ptr) = alloc_res else {
        return 0;
    };
    if ptr <= 0 {
        return 0;
    }
    let Some(wasmi::Extern::Memory(mem)) = caller.get_export("memory") else {
        return 0;
    };
    if check_guest_range(mem.data_size(&*caller), ptr, len).is_err() {
        return 0;
    }
    if mem.write(&mut *caller, ptr as usize, bytes).is_err() {
        return 0;
    }
    pack_ptr_len(ptr, len)
}

pub(super) fn read_and_free_guest_bytes(
    store: &mut Store<WasmHostState>,
    memory: &Memory,
    fn_dealloc: &TypedFunc<(i32, i32), ()>,
    packed: u64,
) -> Result<Vec<u8>, String> {
    if packed == 0 {
        return Ok(b"{}".to_vec());
    }
    let (ptr, len) = unpack_ptr_len(packed);
    let (start, count) = check_guest_range(memory.data_size(&*store), ptr, len)
        .map_err(|_| "Guest returned invalid buffer bounds".to_string())?;
    let mut buf = vec![0u8; count];
    let read_res = memory.read(&*store, start, &mut buf);
    let _ = fn_dealloc.call(store, (ptr, len));
    read_res.map_err(|e| format!("Failed reading guest response: {e}"))?;
    Ok(buf)
}

