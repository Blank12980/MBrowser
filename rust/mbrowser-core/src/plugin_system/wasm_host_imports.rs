use super::wasm_runtime::{
    charge_host_fuel, guard_no_reentrancy, read_guest_utf8, write_guest_bytes,
    PluginNetworkPolicy, WasmHostState, FUEL_COST_HTTP_FETCH, FUEL_COST_KV_READ,
    FUEL_COST_KV_WRITE, HTTP_TIMEOUT_SECS, MAX_HTTP_RESPONSE_BYTES, MAX_RESPONSE_BYTES,
    PLUGIN_HTTP_RT,
};
use mbrowser_plugin_sdk::{HttpFetchRequest, HttpFetchResponse, PluginCapability};
use std::collections::BTreeMap;
use std::time::Duration;
use wasmi::{Caller, Error as WasmiError, Linker};

pub(super) fn register_host_imports(linker: &mut Linker<WasmHostState>) -> Result<(), String> {
    linker
        .func_wrap(
            "mbrowser_host",
            "host_kv_get",
            |mut caller: Caller<'_, WasmHostState>,
             key_ptr: i32,
             key_len: i32|
             -> Result<u64, WasmiError> {
                guard_no_reentrancy(&caller)?;
                if !caller.data().has_cap(PluginCapability::StorageKv) {
                    return Ok(0);
                }
                charge_host_fuel(&mut caller, FUEL_COST_KV_READ)?;
                let Ok(key) = read_guest_utf8(&caller, key_ptr, key_len) else {
                    return Ok(0);
                };
                let val = caller.data().kv.lock().ok().and_then(|kv| kv.get(&key));
                Ok(match val {
                    Some(v) => write_guest_bytes(&mut caller, v.as_bytes()),
                    None => 0,
                })
            },
        )
        .map_err(|e| format!("Link host_kv_get: {e}"))?;

    linker
        .func_wrap(
            "mbrowser_host",
            "host_kv_set",
            |mut caller: Caller<'_, WasmHostState>,
             key_ptr: i32,
             key_len: i32,
             val_ptr: i32,
             val_len: i32|
             -> Result<i32, WasmiError> {
                guard_no_reentrancy(&caller)?;
                if !caller.data().has_cap(PluginCapability::StorageKv) {
                    return Ok(0);
                }
                charge_host_fuel(&mut caller, FUEL_COST_KV_WRITE)?;
                let (Ok(key), Ok(val)) = (
                    read_guest_utf8(&caller, key_ptr, key_len),
                    read_guest_utf8(&caller, val_ptr, val_len),
                ) else {
                    return Ok(0);
                };
                Ok(caller
                    .data()
                    .kv
                    .lock()
                    .map(|mut kv| i32::from(kv.set(&key, &val)))
                    .unwrap_or(0))
            },
        )
        .map_err(|e| format!("Link host_kv_set: {e}"))?;

    linker
        .func_wrap(
            "mbrowser_host",
            "host_kv_delete",
            |mut caller: Caller<'_, WasmHostState>,
             key_ptr: i32,
             key_len: i32|
             -> Result<i32, WasmiError> {
                guard_no_reentrancy(&caller)?;
                if !caller.data().has_cap(PluginCapability::StorageKv) {
                    return Ok(0);
                }
                charge_host_fuel(&mut caller, FUEL_COST_KV_WRITE)?;
                let Ok(key) = read_guest_utf8(&caller, key_ptr, key_len) else {
                    return Ok(0);
                };
                Ok(caller
                    .data()
                    .kv
                    .lock()
                    .map(|mut kv| i32::from(kv.delete(&key)))
                    .unwrap_or(0))
            },
        )
        .map_err(|e| format!("Link host_kv_delete: {e}"))?;

    linker
        .func_wrap(
            "mbrowser_host",
            "host_kv_list",
            |mut caller: Caller<'_, WasmHostState>,
             prefix_ptr: i32,
             prefix_len: i32|
             -> Result<u64, WasmiError> {
                guard_no_reentrancy(&caller)?;
                if !caller.data().has_cap(PluginCapability::StorageKv) {
                    return Ok(0);
                }
                charge_host_fuel(&mut caller, FUEL_COST_KV_READ)?;
                let Ok(prefix) = read_guest_utf8(&caller, prefix_ptr, prefix_len) else {
                    return Ok(0);
                };
                let keys = caller
                    .data()
                    .kv
                    .lock()
                    .map(|kv| kv.list(&prefix))
                    .unwrap_or_default();
                Ok(match serde_json::to_vec(&keys) {
                    Ok(raw) => write_guest_bytes(&mut caller, &raw),
                    Err(_) => 0,
                })
            },
        )
        .map_err(|e| format!("Link host_kv_list: {e}"))?;

    linker
        .func_wrap(
            "mbrowser_host",
            "host_get_setting",
            |mut caller: Caller<'_, WasmHostState>,
             key_ptr: i32,
             key_len: i32|
             -> Result<u64, WasmiError> {
                guard_no_reentrancy(&caller)?;
                let Ok(key) = read_guest_utf8(&caller, key_ptr, key_len) else {
                    return Ok(0);
                };
                let raw = caller
                    .data()
                    .settings
                    .get(&key)
                    .and_then(|v| serde_json::to_vec(v).ok());
                Ok(match raw {
                    Some(bytes) => write_guest_bytes(&mut caller, &bytes),
                    None => 0,
                })
            },
        )
        .map_err(|e| format!("Link host_get_setting: {e}"))?;

    linker
        .func_wrap(
            "mbrowser_host",
            "host_log",
            |caller: Caller<'_, WasmHostState>,
             level_ptr: i32,
             level_len: i32,
             msg_ptr: i32,
             msg_len: i32|
             -> Result<(), WasmiError> {
                guard_no_reentrancy(&caller)?;
                let level =
                    read_guest_utf8(&caller, level_ptr, level_len).unwrap_or_else(|_| "INFO".into());
                let msg = read_guest_utf8(&caller, msg_ptr, msg_len).unwrap_or_default();
                if let Ok(mut stats) = caller.data().stats.lock() {
                    stats.push_log(&level, &msg, crate::utc_time::now_millis());
                }
                Ok(())
            },
        )
        .map_err(|e| format!("Link host_log: {e}"))?;

    linker
        .func_wrap(
            "mbrowser_host",
            "host_now_ms",
            |caller: Caller<'_, WasmHostState>| -> Result<i64, WasmiError> {
                guard_no_reentrancy(&caller)?;
                Ok(crate::utc_time::now_millis())
            },
        )
        .map_err(|e| format!("Link host_now_ms: {e}"))?;

    linker
        .func_wrap(
            "mbrowser_host",
            "host_http_fetch",
            |mut caller: Caller<'_, WasmHostState>,
             req_ptr: i32,
             req_len: i32|
             -> Result<u64, WasmiError> {
                guard_no_reentrancy(&caller)?;
                let allowed = caller.data().has_cap(PluginCapability::HttpFetch)
                    && !caller.data().is_incognito;
                let resp = if !allowed {
                    HttpFetchResponse {
                        ok: false,
                        status: 0,
                        body: String::new(),
                        error: Some(
                            "Capability http.fetch denied or disabled in Incognito".into(),
                        ),
                    }
                } else if caller.data().http_fetches_remaining == 0 {
                    HttpFetchResponse {
                        ok: false,
                        status: 0,
                        body: String::new(),
                        error: Some("Plugin http.fetch per-call quota exceeded".into()),
                    }
                } else {
                    charge_host_fuel(&mut caller, FUEL_COST_HTTP_FETCH)?;
                    caller.data_mut().http_fetches_remaining =
                        caller.data().http_fetches_remaining.saturating_sub(1);
                    let policy = caller
                        .data()
                        .network_policy
                        .read()
                        .map(|p| p.clone())
                        .unwrap_or_default();
                    if let Ok(raw_req) = read_guest_utf8(&caller, req_ptr, req_len) {
                        match serde_json::from_str::<HttpFetchRequest>(&raw_req) {
                            Ok(req) => perform_sandboxed_http_fetch(&req, &policy),
                            Err(e) => HttpFetchResponse {
                                ok: false,
                                status: 0,
                                body: String::new(),
                                error: Some(format!("Invalid HTTP request: {e}")),
                            },
                        }
                    } else {
                        HttpFetchResponse {
                            ok: false,
                            status: 0,
                            body: String::new(),
                            error: Some("Invalid guest request buffer".into()),
                        }
                    }
                };
                let encoded = encode_http_fetch_response(&resp);
                Ok(write_guest_bytes(&mut caller, &encoded))
            },
        )
        .map_err(|e| format!("Link host_http_fetch: {e}"))?;

    linker
        .func_wrap(
            "mbrowser_host",
            "host_browser_query",
            |mut caller: Caller<'_, WasmHostState>,
             q_ptr: i32,
             q_len: i32,
             arg_ptr: i32,
             arg_len: i32|
             -> Result<u64, WasmiError> {
                guard_no_reentrancy(&caller)?;
                let Ok(query) = read_guest_utf8(&caller, q_ptr, q_len) else {
                    return Ok(0);
                };
                let arg_json = read_guest_utf8(&caller, arg_ptr, arg_len).unwrap_or_default();
                let result = if let Some(ref store_arc) = caller.data().snapshot_store {
                    store_arc.read().ok().and_then(|snap| {
                        super::browser_snapshot::query_browser_snapshot(
                            &snap,
                            &caller.data().plugin_id,
                            &caller.data().granted_capabilities,
                            caller.data().is_incognito,
                            &query,
                            &arg_json,
                        )
                    })
                } else {
                    match query.as_str() {
                        "active_tab" if caller.data().has_cap(PluginCapability::TabsRead) => {
                            caller.data().browser_snapshot.clone()
                        }
                        "settings" if caller.data().has_cap(PluginCapability::SettingsRead) => {
                            caller.data().browser_snapshot.clone()
                        }
                        "plugin_info" => Some(serde_json::json!({
                            "id": caller.data().plugin_id,
                            "pluginId": caller.data().plugin_id,
                            "isIncognito": caller.data().is_incognito,
                        })),
                        _ => None,
                    }
                };
                Ok(match result.and_then(|v| serde_json::to_vec(&v).ok()) {
                    Some(bytes) => write_guest_bytes(&mut caller, &bytes),
                    None => 0,
                })
            },
        )
        .map_err(|e| format!("Link host_browser_query: {e}"))?;

    Ok(())
}

fn encode_http_fetch_response(resp: &HttpFetchResponse) -> Vec<u8> {
    match serde_json::to_vec(resp) {
        Ok(bytes) if bytes.len() <= MAX_RESPONSE_BYTES => bytes,
        _ => serde_json::to_vec(&HttpFetchResponse {
            ok: false,
            status: resp.status,
            body: String::new(),
            error: Some("HTTP response exceeded plugin buffer limit".into()),
        })
        .unwrap_or_default(),
    }
}

pub(crate) fn is_disallowed_fetch_host(host: &str) -> bool {
    let stripped = host
        .trim()
        .trim_start_matches('[')
        .trim_end_matches(']')
        .trim_end_matches('.')
        .to_ascii_lowercase();
    if stripped.is_empty()
        || stripped == "localhost"
        || stripped.ends_with(".localhost")
        || stripped.ends_with(".local")
        || stripped.ends_with(".internal")
        || stripped.ends_with(".home.arpa")
        || stripped.ends_with(".corp")
        || stripped.ends_with(".intranet")
        || stripped.ends_with(".lan")
    {
        return true;
    }
    const REFLECTION_DOMAINS: &[&str] = &[
        "nip.io",
        "sslip.io",
        "xip.io",
        "localtest.me",
        "lvh.me",
        "vcap.me",
        "localho.st",
    ];
    if REFLECTION_DOMAINS
        .iter()
        .any(|d| stripped == *d || stripped.ends_with(&format!(".{d}")))
    {
        return true;
    }
    if let Ok(ip) = stripped.parse::<std::net::IpAddr>() {
        return !crate::ai_orchestrator::public_ip(ip);
    }
    if !stripped.contains('.') && !stripped.contains(':') {
        return true;
    }
    false
}

fn normalize_proxy_for_remote_dns(uri: &str) -> String {
    if let Some(rest) = uri.strip_prefix("socks5://") {
        format!("socks5h://{rest}")
    } else if let Some(rest) = uri.strip_prefix("SOCKS5://") {
        format!("socks5h://{rest}")
    } else {
        uri.to_string()
    }
}

pub(crate) fn check_http_fetch_policy(
    host: &str,
    policy: &PluginNetworkPolicy,
) -> Result<Option<String>, String> {
    let route = crate::proxy_and_adblock::resolve_site_proxy_route(
        host,
        false,
        false,
        &policy.site_rules,
        policy.global_proxy_uri.as_deref(),
        "",
    );
    if policy.kill_switch && policy.has_proxy_routes && route.proxy_uri.is_none() {
        return Err("Blocked by proxy kill switch".into());
    }
    Ok(route.proxy_uri.map(|u| normalize_proxy_for_remote_dns(&u)))
}

fn perform_sandboxed_http_fetch(
    req: &HttpFetchRequest,
    policy: &PluginNetworkPolicy,
) -> HttpFetchResponse {
    let err_resp = |msg: String| HttpFetchResponse {
        ok: false,
        status: 0,
        body: String::new(),
        error: Some(msg),
    };
    let Ok(parsed) = url::Url::parse(req.url.trim()) else {
        return err_resp("Invalid URL".into());
    };
    if parsed.scheme() != "https" {
        return err_resp("Only HTTPS URLs are permitted for plugin http.fetch".into());
    }
    if !parsed.username().is_empty() || parsed.password().is_some() {
        return err_resp("URL credentials are not permitted for plugin http.fetch".into());
    }
    let Some(host) = parsed.host_str().map(str::to_string) else {
        return err_resp("Missing host".into());
    };
    if is_disallowed_fetch_host(&host) {
        return err_resp("Private or local hosts are blocked for plugin http.fetch".into());
    }
    let method = match req.method.trim().to_ascii_uppercase().as_str() {
        "" | "GET" => reqwest::Method::GET,
        "POST" => reqwest::Method::POST,
        other => return err_resp(format!("Unsupported HTTP method for plugin http.fetch: {other}")),
    };
    if req
        .body
        .as_ref()
        .is_some_and(|b| b.len() > MAX_HTTP_RESPONSE_BYTES)
    {
        return err_resp("HTTP request body exceeds 512 KiB limit".into());
    }
    let proxy_uri = match check_http_fetch_policy(&host, policy) {
        Ok(uri) => uri,
        Err(msg) => return err_resp(msg),
    };
    let port = parsed.port_or_known_default().unwrap_or(443);
    let headers = req.headers.clone();
    let body = req.body.clone();
    let rt = match &*PLUGIN_HTTP_RT {
        Ok(rt) => rt,
        Err(msg) => return err_resp(msg.clone()),
    };
    let (tx, rx) = tokio::sync::oneshot::channel();
    rt.spawn(async move {
        let out = execute_plugin_http_async(method, parsed, host, port, proxy_uri, headers, body).await;
        let _ = tx.send(out);
    });
    rx.blocking_recv()
        .unwrap_or_else(|_| err_resp("HTTP fetch task canceled".into()))
}

async fn execute_plugin_http_async(
    method: reqwest::Method,
    parsed: url::Url,
    host: String,
    port: u16,
    proxy_uri: Option<String>,
    headers: BTreeMap<String, String>,
    body: Option<String>,
) -> HttpFetchResponse {
    let err_resp = |msg: String| HttpFetchResponse {
        ok: false,
        status: 0,
        body: String::new(),
        error: Some(msg),
    };
    let mut client_builder = reqwest::Client::builder()
        .timeout(Duration::from_secs(HTTP_TIMEOUT_SECS))
        .redirect(reqwest::redirect::Policy::none());

    if let Some(ref p_uri) = proxy_uri {
        let proxy = match reqwest::Proxy::all(p_uri) {
            Ok(p) => p,
            Err(e) => return err_resp(format!("Invalid proxy configuration: {e}")),
        };
        client_builder = client_builder.proxy(proxy);
    } else {
        let lookup_res = tokio::time::timeout(
            Duration::from_secs(HTTP_TIMEOUT_SECS),
            tokio::net::lookup_host((host.as_str(), port)),
        )
        .await;
        let resolved: Vec<std::net::SocketAddr> = match lookup_res {
            Ok(Ok(addrs)) => addrs.collect(),
            Ok(Err(e)) => return err_resp(format!("DNS resolution failed: {e}")),
            Err(_) => return err_resp("DNS resolution timed out".into()),
        };
        if resolved.is_empty()
            || resolved
                .iter()
                .any(|addr| !crate::ai_orchestrator::public_ip(addr.ip()))
        {
            return err_resp("Resolved host address is private or blocked".into());
        }
        client_builder = client_builder.resolve_to_addrs(&host, &resolved);
    }

    let client = match client_builder.build() {
        Ok(c) => c,
        Err(e) => return err_resp(format!("HTTP client error: {e}")),
    };
    let mut builder = client.request(method, parsed);
    for (k, v) in &headers {
        if let (Some(ck), Some(cv)) = (
            super::pipeline::sanitize_header_name(k),
            super::pipeline::sanitize_header_value(v),
        ) {
            builder = builder.header(ck, cv);
        }
    }
    if let Some(payload) = body {
        builder = builder.body(payload);
    }
    match builder.send().await {
        Ok(mut resp) => {
            let status = resp.status().as_u16();
            let mut out = Vec::new();
            while let Ok(Some(chunk)) = resp.chunk().await {
                let remaining = MAX_HTTP_RESPONSE_BYTES.saturating_sub(out.len());
                if remaining == 0 {
                    break;
                }
                let take = remaining.min(chunk.len());
                out.extend_from_slice(&chunk[..take]);
                if out.len() >= MAX_HTTP_RESPONSE_BYTES {
                    break;
                }
            }
            HttpFetchResponse {
                ok: (200..300).contains(&status),
                status,
                body: String::from_utf8_lossy(&out).into_owned(),
                error: None,
            }
        }
        Err(e) => err_resp(format!("HTTP fetch failed: {e}")),
    }
}
