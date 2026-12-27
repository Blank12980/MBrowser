use super::{get_kernel, get_str, lock_or_recover, to_jstring, KERNELS, NEXT_HANDLE};
use crate::bookmarks_and_privacy::{
    build_anti_fingerprint_script_with_dnt, export_netscape_bookmarks, import_netscape_bookmarks,
    FingerprintPolicy, NativeBookmark,
};
use crate::proxy_and_adblock::{
    clean_tracking_url, resolve_site_proxy_route_with_kill_switch, test_proxy_connectivity,
    SiteProxyRule,
};
use crate::MBrowserKernel;
use jni::objects::{JClass, JString};
use jni::sys::{jlong, jstring};
use jni::JNIEnv;
use serde::Deserialize;
use std::path::PathBuf;
use std::sync::Arc;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct InitKernelPayload {
    adguard_rules: Vec<String>,
    ublock_rules: Vec<String>,
    adguard_enabled: bool,
    ublock_enabled: bool,
    max_cache_bytes: u64,
    per_site_quota_bytes: u64,
    cache_dir: Option<String>,
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeInitKernel(
    mut env: JNIEnv,
    _class: JClass,
    config_json: JString,
) -> jlong {
    jni_guard!(0, {
        let raw = get_str(&mut env, config_json);
        let parsed: InitKernelPayload = serde_json::from_str(&raw).unwrap_or(InitKernelPayload {
            adguard_rules: Vec::new(),
            ublock_rules: Vec::new(),
            adguard_enabled: true,
            ublock_enabled: true,
            max_cache_bytes: 512 * 1024 * 1024,
            per_site_quota_bytes: 64 * 1024 * 1024,
            cache_dir: None,
        });

        let kernel = Arc::new(MBrowserKernel::new(
            parsed.adguard_rules,
            parsed.ublock_rules,
            parsed.adguard_enabled,
            parsed.ublock_enabled,
            parsed.max_cache_bytes,
            parsed.per_site_quota_bytes,
            parsed.cache_dir.map(PathBuf::from),
        ));
        crate::plugin_system::set_active_plugin_manager(&kernel.plugins);

        let mut id_guard = lock_or_recover(&NEXT_HANDLE);
        let handle = *id_guard;
        *id_guard += 1;
        lock_or_recover(&KERNELS).insert(handle, kernel);
        handle
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeReloadAdblockRules(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    payload_json: JString,
) {
    jni_guard!((), {
        #[derive(Deserialize)]
        #[serde(rename_all = "camelCase")]
        struct Payload {
            adguard_rules: Vec<String>,
            ublock_rules: Vec<String>,
            adguard_enabled: bool,
            ublock_enabled: bool,
        }
        let raw = get_str(&mut env, payload_json);
        if let (Some(k), Ok(p)) = (get_kernel(handle), serde_json::from_str::<Payload>(&raw)) {
            k.reload_adblock(p.adguard_rules, p.ublock_rules, p.adguard_enabled, p.ublock_enabled);
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeCheckAdblock(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    url: JString,
    source_url: JString,
    request_type: JString,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let u = get_str(&mut env, url);
        let s = get_str(&mut env, source_url);
        let t = get_str(&mut env, request_type);
        let decision = get_kernel(handle)
            .map(|k| k.check_adblock(&u, &s, &t))
            .unwrap_or_else(|| crate::proxy_and_adblock::AdBlockDecision {
                blocked: false,
                engine: "none".into(),
                matched_rule: None,
            });
        let json = serde_json::to_string(&decision).unwrap_or_else(|_| "{}".into());
        to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeReloadAdblockFromFiles(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    payload_json: JString,
) {
    jni_guard!((), {
        #[derive(Deserialize)]
        #[serde(rename_all = "camelCase")]
        struct Payload {
            adguard_rules: Vec<String>,
            ublock_rules: Vec<String>,
            #[serde(default)]
            adguard_files: Vec<String>,
            #[serde(default)]
            ublock_files: Vec<String>,
            #[serde(default)]
            custom_rules: Vec<String>,
            adguard_enabled: bool,
            ublock_enabled: bool,
            cache_dir: Option<String>,
            fingerprint: Option<String>,
        }
        let raw = get_str(&mut env, payload_json);
        if let (Some(k), Ok(p)) = (get_kernel(handle), serde_json::from_str::<Payload>(&raw)) {
            let cache_path = p.cache_dir.map(PathBuf::from);
            k.reload_adblock_from_files(
                &p.adguard_rules,
                &p.ublock_rules,
                &p.adguard_files,
                &p.ublock_files,
                &p.custom_rules,
                p.adguard_enabled,
                p.ublock_enabled,
                cache_path.as_deref(),
                p.fingerprint.as_deref(),
            );
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeCosmeticCssForUrl(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    url: JString,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let u = get_str(&mut env, url);
        let css = get_kernel(handle)
            .map(|k| k.cosmetic_css_for_url(&u))
            .unwrap_or_default();
        to_jstring(&mut env, &css)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeCheckAdblockWithContext(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    url: JString,
    source_url: JString,
    request_type: JString,
    is_incognito: jni::sys::jboolean,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let u = get_str(&mut env, url);
        let s = get_str(&mut env, source_url);
        let t = get_str(&mut env, request_type);
        let decision = get_kernel(handle)
            .map(|k| k.check_adblock_for_context(&u, &s, &t, is_incognito != 0))
            .unwrap_or(crate::proxy_and_adblock::AdBlockDecision {
                blocked: false,
                engine: "none".into(),
                matched_rule: None,
            });
        let json = serde_json::to_string(&decision).unwrap_or_else(|_| "{}".into());
        to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeCosmeticResourcesForUrl(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    url: JString,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let u = get_str(&mut env, url);
        let resources = get_kernel(handle)
            .map(|k| k.cosmetic_resources_for_url(&u))
            .unwrap_or_default();
        let json = serde_json::to_string(&resources).unwrap_or_else(|_| "{}".into());
        to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeCosmeticResourcesForUrlWithContext(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    url: JString,
    is_incognito: jni::sys::jboolean,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let u = get_str(&mut env, url);
        let resources = get_kernel(handle)
            .map(|k| k.cosmetic_resources_for_url_for_context(&u, is_incognito != 0))
            .unwrap_or_default();
        let json = serde_json::to_string(&resources).unwrap_or_else(|_| "{}".into());
        to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeResolveProxy(
    mut env: JNIEnv,
    _class: JClass,
    payload_json: JString,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        #[derive(Deserialize)]
        #[serde(rename_all = "camelCase")]
        struct Payload {
            host: String,
            is_incognito: bool,
            incognito_proxy_enabled: bool,
            rules: Vec<SiteProxyRule>,
            global_proxy_uri: Option<String>,
            incognito_default_uri: String,
            #[serde(default)]
            kill_switch: bool,
        }
        let raw = get_str(&mut env, payload_json);
        let json = match serde_json::from_str::<Payload>(&raw) {
            Ok(p) => {
                let mut route = resolve_site_proxy_route_with_kill_switch(
                    &p.host,
                    p.is_incognito,
                    p.incognito_proxy_enabled,
                    &p.rules,
                    p.global_proxy_uri.as_deref(),
                    &p.incognito_default_uri,
                    p.kill_switch,
                );
                if let Some(pm) = crate::plugin_system::active_plugin_manager() {
                    if pm.has_hook(mbrowser_plugin_sdk::PluginHookKind::ResolveProxy) {
                        let mandatory = p.kill_switch || route.reason == "incognito_forced";
                        let dec = pm.dispatch_resolve_proxy(&mbrowser_plugin_sdk::ProxyResolveEvent {
                            host: p.host.clone(),
                            is_incognito: p.is_incognito,
                            current_proxy_uri: route.proxy_uri.clone(),
                            current_reason: route.reason.clone(),
                        });
                        match dec.action {
                            mbrowser_plugin_sdk::ProxyOverrideAction::OverrideProxy => {
                                if let Some(uri) = dec.proxy_uri {
                                    if let Some(parsed_proxy) = crate::proxy_and_adblock::parse_proxy_uri(&uri) {
                                        route.blocked = false;
                                        route.proxy_uri = Some(uri);
                                        route.parsed = Some(parsed_proxy);
                                        route.isolate_all_subresources = dec.isolate_all_subresources;
                                        route.reason = dec.reason.unwrap_or_else(|| "plugin_override".into());
                                    }
                                }
                            }
                            mbrowser_plugin_sdk::ProxyOverrideAction::ForceDirect => {
                                if !mandatory {
                                    route.blocked = false;
                                    route.proxy_uri = None;
                                    route.parsed = None;
                                    route.isolate_all_subresources = false;
                                    route.reason = dec.reason.unwrap_or_else(|| "plugin_direct".into());
                                }
                            }
                            mbrowser_plugin_sdk::ProxyOverrideAction::ForceBlock => {
                                route.blocked = true;
                                route.proxy_uri = None;
                                route.parsed = None;
                                route.isolate_all_subresources = false;
                                route.reason = dec.reason.unwrap_or_else(|| "plugin_blocked".into());
                            }
                            mbrowser_plugin_sdk::ProxyOverrideAction::Pass => {}
                        }
                    }
                }
                serde_json::to_string(&route).unwrap_or_else(|_| "{}".into())
            }
            Err(_) => "{}".into(),
        };
        to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeTestProxy(
    mut env: JNIEnv,
    _class: JClass,
    proxy_uri: JString,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let uri = get_str(&mut env, proxy_uri);
        let res = test_proxy_connectivity(&uri);
        let json = serde_json::to_string(&res).unwrap_or_else(|_| "{}".into());
        to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeCleanUrl(
    mut env: JNIEnv,
    _class: JClass,
    raw_url: JString,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let u = get_str(&mut env, raw_url);
        let json = clean_url_with_plugins_json(&u, false);
        to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeCleanUrlWithContext(
    mut env: JNIEnv,
    _class: JClass,
    raw_url: JString,
    is_incognito: jni::sys::jboolean,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let u = get_str(&mut env, raw_url);
        let json = clean_url_with_plugins_json(&u, is_incognito != 0);
        to_jstring(&mut env, &json)
    })
}

fn clean_url_with_plugins_json(raw_url: &str, is_incognito: bool) -> String {
    let mut res = clean_tracking_url(raw_url);
    if let Some(pm) = crate::plugin_system::active_plugin_manager() {
        if pm.has_hook(mbrowser_plugin_sdk::PluginHookKind::CleanUrl) {
            let dec = pm.dispatch_clean_url(&mbrowser_plugin_sdk::CleanUrlEvent {
                url: res.clean_url.clone(),
                is_incognito,
            });
            if let Some(new_url) = dec.url {
                res.clean_url = new_url;
            }
            res.removed_params.extend(dec.removed_params);
        }
    }
    serde_json::to_string(&res).unwrap_or_else(|_| "{}".into())
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeExportBookmarks(
    mut env: JNIEnv,
    _class: JClass,
    bookmarks_json: JString,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let raw = get_str(&mut env, bookmarks_json);
        let list: Vec<NativeBookmark> = serde_json::from_str(&raw).unwrap_or_default();
        let html = export_netscape_bookmarks(&list);
        to_jstring(&mut env, &html)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeImportBookmarks(
    mut env: JNIEnv,
    _class: JClass,
    html: JString,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let raw = get_str(&mut env, html);
        let list = import_netscape_bookmarks(&raw);
        let json = serde_json::to_string(&list).unwrap_or_else(|_| "[]".into());
        to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeBuildAntiFingerprintJs(
    mut env: JNIEnv,
    _class: JClass,
    policy_json: JString,
    is_incognito: jni::sys::jboolean,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let raw = get_str(&mut env, policy_json);
        let js = match serde_json::from_str::<FingerprintPolicy>(&raw) {
            Ok(policy) => {
                let patch = crate::plugin_system::active_plugin_manager()
                    .filter(|pm| pm.has_hook(mbrowser_plugin_sdk::PluginHookKind::FingerprintPolicy))
                    .map(|pm| {
                        pm.dispatch_fingerprint_policy(&mbrowser_plugin_sdk::FingerprintEvent {
                            is_incognito: is_incognito != 0,
                            desktop_mode: policy.desktop_mode,
                            user_agent: policy.custom_user_agent.clone(),
                            accept_language: policy.accept_language.clone(),
                        })
                    });
                let dnt_override = patch.as_ref().and_then(|p| p.do_not_track.as_deref());
                let mut script =
                    build_anti_fingerprint_script_with_dnt(&policy, is_incognito != 0, dnt_override);
                if let Some(extra_js) = patch.map(|p| p.extra_js).filter(|s| !s.trim().is_empty()) {
                    script.push('\n');
                    script.push_str(&extra_js);
                }
                script
            }
            Err(_) => String::new(),
        };
        to_jstring(&mut env, &js)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustSpeechBridge_nativeRussianToIpa(
    mut env: JNIEnv,
    _class: JClass,
    text: JString,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let input = get_str(&mut env, text);
        let ipa = crate::russian_g2p::russian_to_ipa(&input);
        to_jstring(&mut env, &ipa)
    })
}
