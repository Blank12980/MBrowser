use crate::ai_orchestrator::{
    chunk_text_for_translation, fetch_model_benchmarks_online, lookup_model_benchmarks,
    run_agent_turn, synthesize_speech_tts, transcribe_audio_asr,
    translate_images_overlay_parallel_with_options, translate_images_redraw_parallel_with_options,
    translate_text_blocks_parallel, AgentRequestPayload, AiModelEntry, ImageInputItem,
    TextBlockInput,
};
use crate::bookmarks_and_privacy::{
    build_anti_fingerprint_script, export_netscape_bookmarks, import_netscape_bookmarks,
    FingerprintPolicy, NativeBookmark,
};
use crate::cache_and_archive::{
    archive_page_to_zip, archive_page_to_zip_file, compress_intermediate_image,
    compress_intermediate_image_with_options, PageArchiveInput,
};
use crate::proxy_and_adblock::{
    clean_tracking_url, resolve_site_proxy_route, test_proxy_connectivity, SiteProxyRule,
};
use crate::translation_core;
use crate::MBrowserKernel;
use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use jni::objects::{JByteArray, JClass, JLongArray, JObject, JString, JValue};
use jni::sys::{jbyteArray, jint, jintArray, jlong, jstring};
use jni::JNIEnv;
use lru::LruCache;
use once_cell::sync::Lazy;
use sentencepiece_rs::SentencePieceProcessor;
use serde::Deserialize;
use std::collections::HashMap;
use std::num::NonZeroUsize;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::sync::atomic::{AtomicI64, Ordering};
use tokio::sync::watch;

static KERNELS: Lazy<Mutex<HashMap<jlong, Arc<MBrowserKernel>>>> =
    Lazy::new(|| Mutex::new(HashMap::new()));
static NEXT_HANDLE: Lazy<Mutex<jlong>> = Lazy::new(|| Mutex::new(1));
static NEXT_TRANSLATION: AtomicI64 = AtomicI64::new(1);
static TRANSLATIONS: Lazy<Mutex<HashMap<jlong, watch::Sender<bool>>>> =
    Lazy::new(|| Mutex::new(HashMap::new()));
static SPM_CACHE: Lazy<Mutex<LruCache<String, Arc<SentencePieceProcessor>>>> =
    Lazy::new(|| Mutex::new(LruCache::new(NonZeroUsize::new(8).expect("nonzero cache cap"))));

fn load_spm_cached(path: &str) -> Option<Arc<SentencePieceProcessor>> {
    if let Some(hit) = lock_or_recover(&SPM_CACHE).get(path).cloned() {
        return Some(hit);
    }
    let loaded = Arc::new(SentencePieceProcessor::open(path).ok()?);
    let mut guard = lock_or_recover(&SPM_CACHE);
    if let Some(existing) = guard.get(path).cloned() {
        return Some(existing);
    }
    guard.put(path.to_owned(), loaded.clone());
    Some(loaded)
}

/// Паника внутри `extern "system"` функции аварийно завершает весь процесс приложения. Защита
/// превращает её в значение по умолчанию: пустой результат Kotlin-сторона уже обрабатывает.
macro_rules! jni_guard {
    ($default:expr, $body:block) => {
        match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| $body)) {
            Ok(value) => value,
            Err(_) => $default,
        }
    };
}

/// Замок, отравленный паникой в другом вызове, не должен ломать все последующие вызовы.
fn lock_or_recover<T>(mutex: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativePartitionTranslationWindow(
    env: JNIEnv,
    _class: JClass,
    costs: JLongArray,
    budget: jlong,
    max_items: jint,
) -> jintArray {
    jni_guard!(std::ptr::null_mut(), {
        let result = (|| {
            let length = env.get_array_length(&costs).ok()?;
            let mut weights = vec![0; length as usize];
            env.get_long_array_region(&costs, 0, &mut weights).ok()?;
            let ends = translation_core::partition_window(&weights, budget, usize::try_from(max_items).ok()?)?;
            let array = env.new_int_array(ends.len() as jint).ok()?;
            env.set_int_array_region(&array, 0, &ends).ok()?;
            Some(array.into_raw())
        })();
        result.unwrap_or(std::ptr::null_mut())
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativePlanTranslationDocument(
    mut env: JNIEnv,
    _class: JClass,
    payload: JString,
    budget: jlong,
    max_items: jint,
) -> jintArray {
    jni_guard!(std::ptr::null_mut(), {
        let payload = get_str(&mut env, payload);
        let result = (|| {
            let ends = crate::translation_document::plan(&payload, budget, usize::try_from(max_items).ok()?)?;
            let array = env.new_int_array(ends.len() as jint).ok()?;
            env.set_int_array_region(&array, 0, &ends).ok()?;
            Some(array.into_raw())
        })();
        result.unwrap_or(std::ptr::null_mut())
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeComicPages(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
    cbr: jni::sys::jboolean,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let path = PathBuf::from(get_str(&mut env, path));
        let result = match crate::comic_archive::list(&path, cbr != 0) {
            Ok(pages) => serde_json::json!({ "pages": pages }),
            Err(_) => serde_json::json!({
                "error": crate::i18n::tr("Failed to open comic archive", "Не удалось открыть архив комикса")
            }),
        };
        to_jstring(&mut env, &result.to_string())
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeComicImage(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
    cbr: jni::sys::jboolean,
    index: jint,
) -> jbyteArray {
    jni_guard!(std::ptr::null_mut(), {
        let path = PathBuf::from(get_str(&mut env, path));
        let bytes = usize::try_from(index).ok()
            .and_then(|index| crate::comic_archive::read(&path, cbr != 0, index).ok())
            .unwrap_or_default();
        to_jbytes(&mut env, &bytes)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeSentencePiece(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
    input: JString,
    decode: jni::sys::jboolean,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let path = get_str(&mut env, path);
        let input = get_str(&mut env, input);
        let result = load_spm_cached(&path).and_then(|processor| {
            if decode == 0 {
                serde_json::to_string(&processor.encode(&input).ok()?).ok()
            } else {
                let pieces: Vec<String> = serde_json::from_str(&input).ok()?;
                serde_json::to_string(&processor.decode(&pieces).ok()?).ok()
            }
        });
        to_jstring(&mut env, result.as_deref().unwrap_or("null"))
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeSetUiLanguage(
    mut env: JNIEnv,
    _class: JClass,
    lang: JString,
) {
    jni_guard!((), {
        let tag = get_str(&mut env, lang);
        crate::i18n::set_ui_language(&tag);
    });
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeStartTranslation(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    jni_guard!(0, {
        let id = NEXT_TRANSLATION.fetch_add(1, Ordering::Relaxed);
        let (stop, _) = watch::channel(false);
        lock_or_recover(&TRANSLATIONS).insert(id, stop);
        id
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeStopTranslation(
    _env: JNIEnv,
    _class: JClass,
    id: jlong,
) {
    jni_guard!((), {
        if let Some(stop) = lock_or_recover(&TRANSLATIONS).remove(&id) {
            stop.send_replace(true);
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeTranslateBatch(
    mut env: JNIEnv,
    _class: JClass,
    id: jlong,
    payload_json: JString,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let stop = lock_or_recover(&TRANSLATIONS).get(&id).map(watch::Sender::subscribe);
        let payload = get_str(&mut env, payload_json);
        let outcome = match (stop, serde_json::from_str(&payload)) {
            (Some(stop), Ok(batch)) => translation_core::translate(batch, stop),
            (None, _) => translation_core::Outcome::failed(crate::i18n::tr("Translation cancelled", "Перевод отменён")),
            _ => translation_core::Outcome::failed(crate::i18n::tr("Invalid translation request", "Некорректный запрос перевода")),
        };
        let translated = serde_json::to_string(&outcome).unwrap_or_default();
        to_jstring(&mut env, &translated)
    })
}

fn get_str(env: &mut JNIEnv, s: JString) -> String {
    env.get_string(&s)
        .map(|js| String::from(js))
        .unwrap_or_default()
}

fn to_jstring(env: &mut JNIEnv, s: &str) -> jstring {
    env.new_string(s)
        .map(|js| js.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

fn to_jbytes(env: &mut JNIEnv, bytes: &[u8]) -> jbyteArray {
    env.byte_array_from_slice(bytes)
        .map(|arr| arr.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

fn get_kernel(handle: jlong) -> Option<Arc<MBrowserKernel>> {
    lock_or_recover(&KERNELS).get(&handle).cloned()
}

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
        }
        let raw = get_str(&mut env, payload_json);
        let json = match serde_json::from_str::<Payload>(&raw) {
            Ok(p) => {
                let route = resolve_site_proxy_route(
                    &p.host,
                    p.is_incognito,
                    p.incognito_proxy_enabled,
                    &p.rules,
                    p.global_proxy_uri.as_deref(),
                    &p.incognito_default_uri,
                );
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
        let res = clean_tracking_url(&u);
        let json = serde_json::to_string(&res).unwrap_or_else(|_| "{}".into());
        to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeCompressImage(
    mut env: JNIEnv,
    _class: JClass,
    raw_bytes: JByteArray,
    max_dim: jint,
    quality: jint,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let bytes = env.convert_byte_array(&raw_bytes).unwrap_or_default();
        let res = compress_intermediate_image(&bytes, max_dim.max(256) as u32, quality.clamp(30, 95) as u8);
        let out = serde_json::json!({
            "dataBase64": B64.encode(&res.bytes),
            "mimeType": res.mime_type,
            "width": res.width,
            "height": res.height,
            "originalBytes": res.original_bytes,
            "compressedBytes": res.compressed_bytes,
        });
        to_jstring(&mut env, &out.to_string())
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeCompressImageWithOptions(
    mut env: JNIEnv,
    _class: JClass,
    raw_bytes: JByteArray,
    max_dim: jint,
    quality: jint,
    compression_enabled: jni::sys::jboolean,
    format_pref: JString,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let bytes = env.convert_byte_array(&raw_bytes).unwrap_or_default();
        let fmt = get_str(&mut env, format_pref);
        let res = compress_intermediate_image_with_options(
            &bytes,
            max_dim.max(256) as u32,
            quality.clamp(30, 95) as u8,
            compression_enabled != 0,
            &fmt,
        );
        let out = serde_json::json!({
            "dataBase64": B64.encode(&res.bytes),
            "mimeType": res.mime_type,
            "width": res.width,
            "height": res.height,
            "originalBytes": res.original_bytes,
            "compressedBytes": res.compressed_bytes,
        });
        to_jstring(&mut env, &out.to_string())
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeArchivePageZip(
    mut env: JNIEnv,
    _class: JClass,
    archive_json: JString,
) -> jbyteArray {
    jni_guard!(std::ptr::null_mut(), {
        let raw = get_str(&mut env, archive_json);
        let zip_bytes = match serde_json::from_str::<PageArchiveInput>(&raw) {
            Ok(input) => archive_page_to_zip(input),
            Err(_) => Vec::new(),
        };
        to_jbytes(&mut env, &zip_bytes)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeArchivePageZipFile(
    mut env: JNIEnv,
    _class: JClass,
    archive_json: JString,
    out_path: JString,
) -> jlong {
    jni_guard!(-1, {
        let raw = get_str(&mut env, archive_json);
        let path_str = get_str(&mut env, out_path);
        match serde_json::from_str::<PageArchiveInput>(&raw) {
            Ok(input) => archive_page_to_zip_file(input, std::path::Path::new(&path_str))
                .map(|len| len as jlong)
                .unwrap_or(-1),
            Err(_) => -1,
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeInpaintRgba(
    mut env: JNIEnv,
    _class: JClass,
    rgba: JByteArray,
    mask: JByteArray,
    width: jint,
    height: jint,
    radius: jint,
    navier_stokes: jni::sys::jboolean,
) -> jbyteArray {
    jni_guard!(std::ptr::null_mut(), {
        let Ok(rgba_bytes) = env.convert_byte_array(&rgba) else {
            return std::ptr::null_mut();
        };
        let Ok(mask_bytes) = env.convert_byte_array(&mask) else {
            return std::ptr::null_mut();
        };
        let Ok(w) = usize::try_from(width) else {
            return std::ptr::null_mut();
        };
        let Ok(h) = usize::try_from(height) else {
            return std::ptr::null_mut();
        };
        let out = crate::inpaint::inpaint_rgba(
            &rgba_bytes,
            &mask_bytes,
            w,
            h,
            radius.max(2) as usize,
            navier_stokes != 0,
        );
        to_jbytes(&mut env, &out)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeCachePut(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    host: JString,
    key: JString,
    kind: JString,
    payload: JByteArray,
) {
    jni_guard!((), {
        let h = get_str(&mut env, host);
        let k = get_str(&mut env, key);
        let kd = get_str(&mut env, kind);
        let bytes = env.convert_byte_array(&payload).unwrap_or_default();
        if let Some(kernel) = get_kernel(handle) {
            kernel.put_site_cache(&h, &k, &kd, bytes);
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeCacheGet(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    host: JString,
    key: JString,
) -> jbyteArray {
    jni_guard!(std::ptr::null_mut(), {
        let h = get_str(&mut env, host);
        let k = get_str(&mut env, key);
        let bytes = get_kernel(handle)
            .and_then(|kernel| kernel.get_site_cache(&h, &k, None))
            .unwrap_or_default();
        to_jbytes(&mut env, &bytes)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeCacheGetWithTtl(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    host: JString,
    key: JString,
    max_age_ms: jlong,
) -> jbyteArray {
    jni_guard!(std::ptr::null_mut(), {
        let h = get_str(&mut env, host);
        let k = get_str(&mut env, key);
        let ttl = if max_age_ms > 0 { Some(max_age_ms as i64) } else { None };
        let bytes = get_kernel(handle)
            .and_then(|kernel| kernel.get_site_cache(&h, &k, ttl))
            .unwrap_or_default();
        to_jbytes(&mut env, &bytes)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeSwitchCacheDir(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    cache_dir: JString,
    max_bytes: jlong,
    per_site_bytes: jlong,
) {
    jni_guard!((), {
        let dir = get_str(&mut env, cache_dir);
        let path = if dir.trim().is_empty() {
            None
        } else {
            Some(PathBuf::from(dir))
        };
        if let Some(kernel) = get_kernel(handle) {
            kernel.switch_cache_dir(path, max_bytes.max(1) as u64, per_site_bytes.max(1) as u64);
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeCacheStats(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let json = if let Some(kernel) = get_kernel(handle) {
            kernel.cache_stats_json()
        } else {
            "{}".into()
        };
        to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeCacheClearSite(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    host: JString,
) {
    jni_guard!((), {
        let h = get_str(&mut env, host);
        if let Some(kernel) = get_kernel(handle) {
            kernel.clear_site_cache(&h);
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeCacheClearAll(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    jni_guard!((), {
        if let Some(kernel) = get_kernel(handle) {
            kernel.clear_all_cache();
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeUpdateCacheBudgets(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    max_bytes: jlong,
    per_site_bytes: jlong,
) {
    jni_guard!((), {
        if let Some(kernel) = get_kernel(handle) {
            kernel.update_cache_budgets(max_bytes.max(1) as u64, per_site_bytes.max(1) as u64);
        }
    })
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
            Ok(policy) => build_anti_fingerprint_script(&policy, is_incognito != 0),
            Err(_) => String::new(),
        };
        to_jstring(&mut env, &js)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeLookupBenchmarks(
    mut env: JNIEnv,
    _class: JClass,
    model_name: JString,
    role: JString,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let m = get_str(&mut env, model_name);
        let r = get_str(&mut env, role);
        let bench = lookup_model_benchmarks(&m, &r);
        let json = serde_json::to_string(&bench).unwrap_or_else(|_| "{}".into());
        to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeFetchBenchmarksOnline(
    mut env: JNIEnv,
    _class: JClass,
    model_name: JString,
    role: JString,
    base_url: JString,
    proxy_uri: JString,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let m = get_str(&mut env, model_name);
        let r = get_str(&mut env, role);
        let b = get_str(&mut env, base_url);
        let p = get_str(&mut env, proxy_uri);
        let p_opt = if p.trim().is_empty() { None } else { Some(p.as_str()) };
        let bench = fetch_model_benchmarks_online(&m, &r, &b, p_opt);
        let json = serde_json::to_string(&bench).unwrap_or_else(|_| "{}".into());
        to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeChunkText(
    mut env: JNIEnv,
    _class: JClass,
    blocks_json: JString,
    min_chars: jint,
    max_chars: jint,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let raw = get_str(&mut env, blocks_json);
        let blocks: Vec<TextBlockInput> = serde_json::from_str(&raw).unwrap_or_default();
        let chunks = chunk_text_for_translation(&blocks, min_chars as u32, max_chars as u32);
        let json = serde_json::to_string(&chunks).unwrap_or_else(|_| "[]".into());
        to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeTranslateChunks(
    mut env: JNIEnv,
    _class: JClass,
    payload_json: JString,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        #[derive(Deserialize)]
        #[serde(rename_all = "camelCase")]
        struct Payload {
            blocks: Vec<TextBlockInput>,
            target_language: String,
            primary_model: AiModelEntry,
            fallback_model: Option<AiModelEntry>,
            decision_model: Option<AiModelEntry>,
            use_decision_gate: bool,
            min_chars: u32,
            max_chars: u32,
            max_parallel: u32,
            max_retries: u32,
        }
        let raw = get_str(&mut env, payload_json);
        let json = match serde_json::from_str::<Payload>(&raw) {
            Ok(p) => {
                let resp = translate_text_blocks_parallel(
                    p.blocks,
                    p.target_language,
                    p.primary_model,
                    p.fallback_model,
                    p.decision_model,
                    p.use_decision_gate,
                    p.min_chars,
                    p.max_chars,
                    p.max_parallel,
                    p.max_retries,
                );
                serde_json::to_string(&resp).unwrap_or_else(|_| "{}".into())
            }
            Err(e) => serde_json::json!({"error": e.to_string()}).to_string(),
        };
        to_jstring(&mut env, &json)
    })
}

fn default_true_flag() -> bool {
    true
}

fn default_auto_format() -> String {
    "auto".into()
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeTranslateImageBlocks(
    mut env: JNIEnv,
    _class: JClass,
    payload_json: JString,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        #[derive(Deserialize)]
        #[serde(rename_all = "camelCase")]
        struct Payload {
            images: Vec<ImageInputItem>,
            target_language: String,
            vision_model: AiModelEntry,
            fallback_model: Option<AiModelEntry>,
            decision_model: Option<AiModelEntry>,
            use_decision_gate: bool,
            max_image_dim: u32,
            webp_quality: u8,
            max_parallel: u32,
            max_retries: u32,
            #[serde(default = "default_true_flag")]
            image_compression_enabled: bool,
            #[serde(default = "default_auto_format")]
            image_compression_format: String,
        }
        let raw = get_str(&mut env, payload_json);
        let json = match serde_json::from_str::<Payload>(&raw) {
            Ok(p) => {
                let resp = translate_images_overlay_parallel_with_options(
                    p.images,
                    p.target_language,
                    p.vision_model,
                    p.fallback_model,
                    p.decision_model,
                    p.use_decision_gate,
                    p.max_image_dim,
                    p.webp_quality,
                    p.max_parallel,
                    p.max_retries,
                    p.image_compression_enabled,
                    p.image_compression_format,
                );
                serde_json::to_string(&resp).unwrap_or_else(|_| "{}".into())
            }
            Err(e) => serde_json::json!({"error": e.to_string()}).to_string(),
        };
        to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeTranslateImageRedraw(
    mut env: JNIEnv,
    _class: JClass,
    _handle: jlong,
    payload_json: JString,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        #[derive(Deserialize)]
        #[serde(rename_all = "camelCase")]
        struct Payload {
            images: Vec<ImageInputItem>,
            target_language: String,
            image_model: AiModelEntry,
            fallback_model: Option<AiModelEntry>,
            max_image_dim: u32,
            webp_quality: u8,
            max_parallel: u32,
            max_retries: u32,
            #[serde(default = "default_true_flag")]
            image_compression_enabled: bool,
            #[serde(default = "default_auto_format")]
            image_compression_format: String,
        }
        let raw = get_str(&mut env, payload_json);
        let json = match serde_json::from_str::<Payload>(&raw) {
            Ok(p) => {
                let resp = translate_images_redraw_parallel_with_options(
                    p.images,
                    p.target_language,
                    p.image_model,
                    p.fallback_model,
                    p.max_image_dim,
                    p.webp_quality,
                    p.max_parallel,
                    p.max_retries,
                    p.image_compression_enabled,
                    p.image_compression_format,
                );
                serde_json::to_string(&resp).unwrap_or_else(|_| "{}".into())
            }
            _ => "{}".into(),
        };
        to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeTranscribeAudio(
    mut env: JNIEnv,
    _class: JClass,
    audio_bytes: JByteArray,
    filename: JString,
    model_json: JString,
    fallback_json: JString,
    max_retries: jint,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let bytes = env.convert_byte_array(&audio_bytes).unwrap_or_default();
        let fname = get_str(&mut env, filename);
        let m_raw = get_str(&mut env, model_json);
        let fb_raw = get_str(&mut env, fallback_json);
        let json = match serde_json::from_str::<AiModelEntry>(&m_raw) {
            Ok(model) => {
                let fb = serde_json::from_str::<AiModelEntry>(&fb_raw).ok();
                let resp = transcribe_audio_asr(bytes, fname, model, fb, max_retries.max(0) as u32);
                serde_json::to_string(&resp).unwrap_or_else(|_| "{}".into())
            }
            Err(e) => serde_json::json!({"error": e.to_string()}).to_string(),
        };
        to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeSynthesizeSpeech(
    mut env: JNIEnv,
    _class: JClass,
    text: JString,
    model_json: JString,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let t = get_str(&mut env, text);
        let m_raw = get_str(&mut env, model_json);
        let json = match serde_json::from_str::<AiModelEntry>(&m_raw) {
            Ok(model) => {
                let resp = synthesize_speech_tts(t, model);
                serde_json::to_string(&resp).unwrap_or_else(|_| "{}".into())
            }
            Err(e) => serde_json::json!({"error": e.to_string()}).to_string(),
        };
        to_jstring(&mut env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_mbrowser_rust_RustBridge_nativeRunAgent(
    mut env: JNIEnv,
    _class: JClass,
    payload_json: JString,
    callback: JObject,
) -> jstring {
    jni_guard!(std::ptr::null_mut(), {
        let raw = get_str(&mut env, payload_json);
        let json = match serde_json::from_str::<AgentRequestPayload>(&raw) {
            Ok(req) => {
                let resp = run_agent_turn(req, |event| {
                    let result = env.with_local_frame(8, |env| -> jni::errors::Result<Option<serde_json::Value>> {
                        let input = JObject::from(env.new_string(event.to_string())?);
                        let output = env.call_method(&callback, "invokeEvent", "(Ljava/lang/String;)Ljava/lang/String;",
                            &[JValue::Object(&input)])?.l()?;
                        if output.is_null() {
                            return Ok(None);
                        }
                        let response = JString::from(output);
                        let text: String = env.get_string(&response)?.into();
                        Ok(serde_json::from_str(&text).ok())
                    });
                    if result.is_err() && env.exception_check().unwrap_or(false) {
                        let _ = env.exception_clear();
                    }
                    result.ok().flatten()
                });
                serde_json::to_string(&resp).unwrap_or_else(|_| "{}".into())
            }
            Err(e) => serde_json::json!({"error":e.to_string()}).to_string(),
        };
        to_jstring(&mut env, &json)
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

#[cfg(test)]
mod tests {
    use super::{lock_or_recover, Mutex};

    #[test]
    fn jni_guard_turns_a_panic_into_the_default_value() {
        let value: i64 = jni_guard!(-1, {
            if std::hint::black_box(true) {
                panic!("ожидаемая паника теста");
            }
            5
        });
        assert_eq!(value, -1);
        let fine: i64 = jni_guard!(-1, { 5 });
        assert_eq!(fine, 5);
    }

    #[test]
    fn lock_or_recover_survives_a_poisoned_mutex() {
        let mutex = std::sync::Arc::new(Mutex::new(1));
        let poisoner = mutex.clone();
        let _ = std::thread::spawn(move || {
            let _guard = poisoner.lock().unwrap();
            panic!("отравляем замок");
        })
        .join();
        assert!(mutex.is_poisoned());
        *lock_or_recover(&mutex) += 1;
        assert_eq!(*lock_or_recover(&mutex), 2);
    }

    #[test]
    fn error_json_serialization_escapes_quotes_and_backslashes() {
        let raw_msg = r#"bad "input"\path"#;
        let json_str = serde_json::json!({ "error": raw_msg }).to_string();
        let parsed: serde_json::Value = serde_json::from_str(&json_str).expect("valid JSON");
        assert_eq!(parsed["error"].as_str(), Some(raw_msg));
    }
}
