use serde::{Deserialize, Serialize};
use serde_json::Value;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HttpFetchRequest {
    pub url: String,
    #[serde(default = "default_method")]
    pub method: String,
    #[serde(default)]
    pub headers: std::collections::BTreeMap<String, String>,
    #[serde(default)]
    pub body: Option<String>,
}

fn default_method() -> String {
    "GET".into()
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HttpFetchResponse {
    pub ok: bool,
    pub status: u16,
    #[serde(default)]
    pub body: String,
    #[serde(default)]
    pub error: Option<String>,
}

/// Host abstraction shared identically by native compile-time Rust plugins and
/// WASM dynamic plugins.
pub trait HostApi {
    fn kv_get(&self, key: &str) -> Option<String>;
    fn kv_set(&self, key: &str, value: &str) -> bool;
    fn kv_delete(&self, key: &str) -> bool;
    fn kv_list(&self, prefix: &str) -> Vec<String>;
    fn setting_value(&self, key: &str) -> Option<Value>;
    fn log(&self, level: &str, message: &str);
    fn now_ms(&self) -> i64;
    fn http_fetch(&self, req: &HttpFetchRequest) -> HttpFetchResponse;
    fn browser_query(&self, query: &str, arg_json: &str) -> Option<Value>;
}

/// Convenience facade passed into every `MBrowserPlugin` hook method.
pub struct PluginContext<'a> {
    api: &'a dyn HostApi,
}

impl<'a> PluginContext<'a> {
    pub fn new(api: &'a dyn HostApi) -> Self {
        Self { api }
    }

    pub fn kv_get(&self, key: &str) -> Option<String> {
        self.api.kv_get(key)
    }

    pub fn kv_set(&self, key: &str, value: &str) -> bool {
        self.api.kv_set(key, value)
    }

    pub fn kv_delete(&self, key: &str) -> bool {
        self.api.kv_delete(key)
    }

    pub fn kv_list(&self, prefix: &str) -> Vec<String> {
        self.api.kv_list(prefix)
    }

    pub fn kv_get_u64(&self, key: &str) -> u64 {
        self.kv_get(key)
            .and_then(|v| v.trim().parse::<u64>().ok())
            .unwrap_or(0)
    }

    pub fn kv_inc_u64(&self, key: &str) -> u64 {
        let current = self.kv_get_u64(key);
        let next = current.saturating_add(1);
        if self.kv_set(key, &next.to_string()) {
            next
        } else {
            current
        }
    }

    pub fn setting_value(&self, key: &str) -> Option<Value> {
        self.api.setting_value(key)
    }

    pub fn setting_str(&self, key: &str, default: &str) -> String {
        match self.setting_value(key) {
            Some(Value::String(s)) => s,
            Some(Value::Number(n)) => n.to_string(),
            Some(Value::Bool(b)) => b.to_string(),
            _ => default.to_string(),
        }
    }

    pub fn setting_bool(&self, key: &str, default: bool) -> bool {
        match self.setting_value(key) {
            Some(Value::Bool(b)) => b,
            Some(Value::String(s)) => match s.trim().to_ascii_lowercase().as_str() {
                "true" | "1" | "yes" => true,
                "false" | "0" | "no" => false,
                _ => default,
            },
            _ => default,
        }
    }

    pub fn setting_f64(&self, key: &str, default: f64) -> f64 {
        match self.setting_value(key) {
            Some(Value::Number(n)) => n.as_f64().unwrap_or(default),
            Some(Value::String(s)) => s.trim().parse::<f64>().unwrap_or(default),
            _ => default,
        }
    }

    pub fn log_info(&self, message: &str) {
        self.api.log("INFO", message);
    }

    pub fn log_warn(&self, message: &str) {
        self.api.log("WARN", message);
    }

    pub fn log_error(&self, message: &str) {
        self.api.log("ERROR", message);
    }

    pub fn now_ms(&self) -> i64 {
        self.api.now_ms()
    }

    pub fn http_fetch(&self, req: &HttpFetchRequest) -> HttpFetchResponse {
        self.api.http_fetch(req)
    }

    pub fn browser_query(&self, query: &str, arg_json: &str) -> Option<Value> {
        self.api.browser_query(query, arg_json)
    }
}

/// Host API backed by WASM imports from module `"mbrowser_host"`.
#[cfg(target_arch = "wasm32")]
pub struct WasmHostApi;

#[cfg(target_arch = "wasm32")]
mod wasm_imports {
    #[link(wasm_import_module = "mbrowser_host")]
    extern "C" {
        pub fn host_kv_get(key_ptr: i32, key_len: i32) -> u64;
        pub fn host_kv_set(key_ptr: i32, key_len: i32, val_ptr: i32, val_len: i32) -> i32;
        pub fn host_kv_delete(key_ptr: i32, key_len: i32) -> i32;
        pub fn host_kv_list(prefix_ptr: i32, prefix_len: i32) -> u64;
        pub fn host_get_setting(key_ptr: i32, key_len: i32) -> u64;
        pub fn host_log(level_ptr: i32, level_len: i32, msg_ptr: i32, msg_len: i32);
        pub fn host_now_ms() -> i64;
        pub fn host_http_fetch(req_ptr: i32, req_len: i32) -> u64;
        pub fn host_browser_query(q_ptr: i32, q_len: i32, arg_ptr: i32, arg_len: i32) -> u64;
    }
}

#[cfg(target_arch = "wasm32")]
impl HostApi for WasmHostApi {
    fn kv_get(&self, key: &str) -> Option<String> {
        let packed = unsafe { wasm_imports::host_kv_get(key.as_ptr() as i32, key.len() as i32) };
        crate::wasm_abi::read_owned_utf8(packed)
    }

    fn kv_set(&self, key: &str, value: &str) -> bool {
        unsafe {
            wasm_imports::host_kv_set(
                key.as_ptr() as i32,
                key.len() as i32,
                value.as_ptr() as i32,
                value.len() as i32,
            ) != 0
        }
    }

    fn kv_delete(&self, key: &str) -> bool {
        unsafe { wasm_imports::host_kv_delete(key.as_ptr() as i32, key.len() as i32) != 0 }
    }

    fn kv_list(&self, prefix: &str) -> Vec<String> {
        let packed =
            unsafe { wasm_imports::host_kv_list(prefix.as_ptr() as i32, prefix.len() as i32) };
        crate::wasm_abi::read_owned_utf8(packed)
            .and_then(|raw| serde_json::from_str::<Vec<String>>(&raw).ok())
            .unwrap_or_default()
    }

    fn setting_value(&self, key: &str) -> Option<Value> {
        let packed =
            unsafe { wasm_imports::host_get_setting(key.as_ptr() as i32, key.len() as i32) };
        crate::wasm_abi::read_owned_utf8(packed)
            .and_then(|raw| serde_json::from_str::<Value>(&raw).ok())
            .filter(|v| !v.is_null())
    }

    fn log(&self, level: &str, message: &str) {
        unsafe {
            wasm_imports::host_log(
                level.as_ptr() as i32,
                level.len() as i32,
                message.as_ptr() as i32,
                message.len() as i32,
            );
        }
    }

    fn now_ms(&self) -> i64 {
        unsafe { wasm_imports::host_now_ms() }
    }

    fn http_fetch(&self, req: &HttpFetchRequest) -> HttpFetchResponse {
        let Ok(raw) = serde_json::to_vec(req) else {
            return HttpFetchResponse {
                ok: false,
                status: 0,
                body: String::new(),
                error: Some("Failed to serialize HTTP request".into()),
            };
        };
        let packed = unsafe { wasm_imports::host_http_fetch(raw.as_ptr() as i32, raw.len() as i32) };
        crate::wasm_abi::read_owned_utf8(packed)
            .and_then(|json| serde_json::from_str::<HttpFetchResponse>(&json).ok())
            .unwrap_or_else(|| HttpFetchResponse {
                ok: false,
                status: 0,
                body: String::new(),
                error: Some("Host HTTP fetch returned no response".into()),
            })
    }

    fn browser_query(&self, query: &str, arg_json: &str) -> Option<Value> {
        let packed = unsafe {
            wasm_imports::host_browser_query(
                query.as_ptr() as i32,
                query.len() as i32,
                arg_json.as_ptr() as i32,
                arg_json.len() as i32,
            )
        };
        crate::wasm_abi::read_owned_utf8(packed)
            .and_then(|raw| serde_json::from_str::<Value>(&raw).ok())
            .filter(|v| !v.is_null())
    }
}
