use crate::jni_bridge::{get_kernel_arc, jni_get_str, jni_to_jstring};
use super::package::MAX_PACKAGE_BYTES;
use super::wasm_runtime::PluginNetworkPolicy;
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use mbrowser_plugin_sdk::PluginCapability;
use serde::Deserialize;
use serde_json::Value;
use std::collections::BTreeMap;
use std::path::PathBuf;

macro_rules! plugin_jni_guard {
    ($default:expr, $body:block) => {
        match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| $body)) {
            Ok(value) => value,
            Err(_) => $default,
        }
    };
}

fn read_bounded_package_bytes(env: &JNIEnv, arr: &JByteArray) -> Result<Vec<u8>, String> {
    let len = env
        .get_array_length(arr)
        .map_err(|_| "Failed to read package byte length".to_string())?;
    if len <= 0 {
        return Err("Plugin package is empty".into());
    }
    if (len as usize) > MAX_PACKAGE_BYTES {
        return Err(format!(
            "Plugin package exceeds {} MiB limit",
            MAX_PACKAGE_BYTES / (1024 * 1024)
        ));
    }
    env.convert_byte_array(arr)
        .map_err(|_| "Failed to copy plugin package bytes".to_string())
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustPluginBridge_nativePluginInitDir(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    plugins_dir: JString,
    profile_id: JString,
) {
    plugin_jni_guard!((), {
        let dir = jni_get_str(&mut env, plugins_dir);
        let prof = jni_get_str(&mut env, profile_id);
        if dir.trim().is_empty() {
            return;
        }
        if let Some(kernel) = get_kernel_arc(handle) {
            kernel
                .plugins
                .switch_plugins_dir(Some(PathBuf::from(dir)), &prof);
            super::set_active_plugin_manager(&kernel.plugins);
        }
    });
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustPluginBridge_nativePluginActiveMask(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jlong {
    plugin_jni_guard!(0, {
        get_kernel_arc(handle)
            .map(|k| k.plugins.active_hook_mask() as jlong)
            .unwrap_or(0)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustPluginBridge_nativePluginStateVersion(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jlong {
    plugin_jni_guard!(0, {
        get_kernel_arc(handle)
            .map(|k| k.plugins.state_version() as jlong)
            .unwrap_or(0)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustPluginBridge_nativePluginSetNetworkPolicy(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    policy_json: JString,
) {
    plugin_jni_guard!((), {
        let raw = jni_get_str(&mut env, policy_json);
        if let (Some(k), Ok(policy)) = (
            get_kernel_arc(handle),
            serde_json::from_str::<PluginNetworkPolicy>(&raw),
        ) {
            k.plugins.set_network_policy(policy);
        }
    });
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustPluginBridge_nativePluginList(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jstring {
    plugin_jni_guard!(std::ptr::null_mut(), {
        let json = get_kernel_arc(handle)
            .and_then(|k| serde_json::to_string(&k.plugins.list_plugins()).ok())
            .unwrap_or_else(|| "[]".into());
        jni_to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustPluginBridge_nativePluginInspectPackage(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    package_bytes: JByteArray,
) -> jstring {
    plugin_jni_guard!(std::ptr::null_mut(), {
        let json = match (get_kernel_arc(handle), read_bounded_package_bytes(&env, &package_bytes)) {
            (Some(k), Ok(bytes)) => serde_json::to_string(&k.plugins.inspect_package(&bytes))
                .unwrap_or_else(|_| r#"{"valid":false,"error":"Serialization failed"}"#.into()),
            (None, _) => r#"{"valid":false,"error":"Kernel unavailable"}"#.into(),
            (_, Err(err)) => serde_json::json!({ "valid": false, "error": err }).to_string(),
        };
        jni_to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustPluginBridge_nativePluginInstallPackage(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    package_bytes: JByteArray,
    granted_caps_json: JString,
    allow_incognito: jboolean,
    source_label: JString,
) -> jstring {
    plugin_jni_guard!(std::ptr::null_mut(), {
        let caps_raw = jni_get_str(&mut env, granted_caps_json);
        let source = jni_get_str(&mut env, source_label);
        let json = match (
            get_kernel_arc(handle),
            read_bounded_package_bytes(&env, &package_bytes),
            serde_json::from_str::<Vec<PluginCapability>>(&caps_raw),
        ) {
            (Some(k), Ok(bytes), Ok(caps)) => match k
                .plugins
                .install_package(&bytes, caps, allow_incognito != 0, &source)
            {
                Ok(info) => serde_json::json!({ "ok": true, "plugin": info }).to_string(),
                Err(err) => serde_json::json!({ "ok": false, "error": err }).to_string(),
            },
            (None, _, _) => serde_json::json!({ "ok": false, "error": "Kernel unavailable" }).to_string(),
            (_, Err(err), _) => serde_json::json!({ "ok": false, "error": err }).to_string(),
            (_, _, Err(e)) => serde_json::json!({ "ok": false, "error": format!("Invalid granted capabilities JSON: {e}") }).to_string(),
        };
        jni_to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustPluginBridge_nativePluginUninstall(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    plugin_id: JString,
) -> jboolean {
    plugin_jni_guard!(JNI_FALSE, {
        let pid = jni_get_str(&mut env, plugin_id);
        let ok = get_kernel_arc(handle)
            .and_then(|k| k.plugins.uninstall_plugin(&pid).ok())
            .unwrap_or(false);
        if ok { JNI_TRUE } else { JNI_FALSE }
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustPluginBridge_nativePluginSetState(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    plugin_id: JString,
    payload_json: JString,
) -> jstring {
    plugin_jni_guard!(std::ptr::null_mut(), {
        #[derive(Deserialize)]
        #[serde(rename_all = "camelCase")]
        struct StatePatch {
            enabled: Option<bool>,
            allow_incognito: Option<bool>,
            priority: Option<i32>,
            granted_capabilities: Option<Vec<PluginCapability>>,
            allow_api_key_forwarding: Option<bool>,
        }
        let pid = jni_get_str(&mut env, plugin_id);
        let raw = jni_get_str(&mut env, payload_json);
        let json = match (get_kernel_arc(handle), serde_json::from_str::<StatePatch>(&raw)) {
            (Some(k), Ok(patch)) => {
                let mut res = k.plugins.set_plugin_state(
                    &pid,
                    patch.enabled,
                    patch.allow_incognito,
                    patch.priority,
                    patch.granted_capabilities,
                );
                if res.is_ok() {
                    if let Some(allow_fwd) = patch.allow_api_key_forwarding {
                        res = k.plugins.set_allow_api_key_forwarding(&pid, allow_fwd);
                    }
                }
                match res {
                    Ok(info) => serde_json::json!({ "ok": true, "plugin": info }).to_string(),
                    Err(err) => serde_json::json!({ "ok": false, "error": err }).to_string(),
                }
            }
            (None, _) => serde_json::json!({ "ok": false, "error": "Kernel unavailable" }).to_string(),
            (_, Err(e)) => serde_json::json!({ "ok": false, "error": format!("Invalid patch: {e}") }).to_string(),
        };
        jni_to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustPluginBridge_nativePluginUpdateSettings(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    plugin_id: JString,
    settings_json: JString,
) -> jstring {
    plugin_jni_guard!(std::ptr::null_mut(), {
        let pid = jni_get_str(&mut env, plugin_id);
        let raw = jni_get_str(&mut env, settings_json);
        let parsed: Result<BTreeMap<String, Value>, _> = serde_json::from_str(&raw);
        let json = match (get_kernel_arc(handle), parsed) {
            (Some(k), Ok(map)) => match k.plugins.update_plugin_settings(&pid, map) {
                Ok(info) => serde_json::json!({ "ok": true, "plugin": info }).to_string(),
                Err(err) => serde_json::json!({ "ok": false, "error": err }).to_string(),
            },
            (None, _) => serde_json::json!({ "ok": false, "error": "Kernel unavailable" }).to_string(),
            (_, Err(e)) => serde_json::json!({ "ok": false, "error": format!("Invalid settings JSON: {e}") }).to_string(),
        };
        jni_to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustPluginBridge_nativePluginResetFaults(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    plugin_id: JString,
) -> jboolean {
    plugin_jni_guard!(JNI_FALSE, {
        let pid = jni_get_str(&mut env, plugin_id);
        let ok = get_kernel_arc(handle)
            .map(|k| k.plugins.reset_faults(&pid))
            .unwrap_or(false);
        if ok { JNI_TRUE } else { JNI_FALSE }
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustPluginBridge_nativePluginClearStorage(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    plugin_id: JString,
) -> jboolean {
    plugin_jni_guard!(JNI_FALSE, {
        let pid = jni_get_str(&mut env, plugin_id);
        let ok = get_kernel_arc(handle)
            .map(|k| k.plugins.clear_plugin_storage(&pid))
            .unwrap_or(false);
        if ok { JNI_TRUE } else { JNI_FALSE }
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustPluginBridge_nativePluginDispatchHook(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    hook_name: JString,
    payload_json: JString,
) -> jstring {
    plugin_jni_guard!(std::ptr::null_mut(), {
        let hook = jni_get_str(&mut env, hook_name);
        let payload = jni_get_str(&mut env, payload_json);
        let out = get_kernel_arc(handle)
            .map(|k| k.plugins.dispatch_hook_json(&hook, &payload))
            .unwrap_or_else(|| "{}".into());
        jni_to_jstring(&mut env, &out)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustPluginBridge_nativePluginLogs(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    plugin_id: JString,
) -> jstring {
    plugin_jni_guard!(std::ptr::null_mut(), {
        let pid = jni_get_str(&mut env, plugin_id);
        let out = get_kernel_arc(handle)
            .and_then(|k| serde_json::to_string(&k.plugins.get_plugin_logs(&pid)).ok())
            .unwrap_or_else(|| "[]".into());
        jni_to_jstring(&mut env, &out)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustPluginBridge_nativePluginUpdateBrowserSnapshot(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    snapshot_json: JString,
) {
    plugin_jni_guard!((), {
        let raw = jni_get_str(&mut env, snapshot_json);
        if raw.len() > 2 * 1024 * 1024 {
            return;
        }
        if let (Some(k), Ok(snap)) = (
            get_kernel_arc(handle),
            serde_json::from_str::<super::PluginBrowserSnapshot>(&raw),
        ) {
            k.plugins.update_browser_snapshot(snap);
        }
    });
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustPluginBridge_nativePluginListAiTools(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    mode: JString,
    page_host: JString,
    is_incognito: jboolean,
    is_offline: jboolean,
) -> jstring {
    plugin_jni_guard!(std::ptr::null_mut(), {
        let mode_str = jni_get_str(&mut env, mode);
        let host_str = jni_get_str(&mut env, page_host);
        let out = get_kernel_arc(handle)
            .and_then(|k| {
                let list: Vec<_> = k
                    .plugins
                    .dispatch_ai_list_tools(&mbrowser_plugin_sdk::AiListToolsEvent {
                        mode: mode_str,
                        page_host: host_str,
                        is_incognito: is_incognito != 0,
                        is_offline: is_offline != 0,
                    })
                    .into_iter()
                    .map(|d| {
                        serde_json::json!({
                            "pluginId": d.plugin_id,
                            "toolName": d.tool_name,
                            "qualifiedName": d.qualified_name,
                            "description": d.decl.description,
                            "parametersSchema": d.decl.parameters_schema,
                        })
                    })
                    .collect();
                serde_json::to_string(&list).ok()
            })
            .unwrap_or_else(|| "[]".into());
        jni_to_jstring(&mut env, &out)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustPluginBridge_nativePluginGetAiCatalog(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    is_incognito: jboolean,
) -> jstring {
    plugin_jni_guard!(std::ptr::null_mut(), {
        let out = get_kernel_arc(handle)
            .and_then(|k| {
                serde_json::to_string(&k.plugins.dispatch_ai_model_catalog(is_incognito != 0)).ok()
            })
            .unwrap_or_else(|| "{}".into());
        jni_to_jstring(&mut env, &out)
    })
}
