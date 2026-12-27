use super::{get_kernel, get_str, to_jbytes, to_jstring};
use crate::cache_and_archive::{
    archive_page_to_zip, archive_page_to_zip_file, compress_intermediate_image,
    compress_intermediate_image_with_options, PageArchiveInput,
};
use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jbyteArray, jint, jlong, jstring};
use jni::JNIEnv;
use std::path::PathBuf;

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
                .ok()
                .and_then(|len| i64::try_from(len).ok())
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
        if radius < 0 {
            return std::ptr::null_mut();
        }
        let out = crate::inpaint::inpaint_rgba(
            &rgba_bytes,
            &mask_bytes,
            w,
            h,
            (radius as usize).clamp(2, 64),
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
        let ttl = if max_age_ms > 0 { Some(max_age_ms) } else { None };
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
        let (Ok(max_b), Ok(site_b)) = (u64::try_from(max_bytes), u64::try_from(per_site_bytes)) else {
            return;
        };
        if let Some(kernel) = get_kernel(handle) {
            kernel.switch_cache_dir(path, max_b.max(1), site_b.max(1));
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
        let (Ok(max_b), Ok(site_b)) = (u64::try_from(max_bytes), u64::try_from(per_site_bytes)) else {
            return;
        };
        if let Some(kernel) = get_kernel(handle) {
            kernel.update_cache_budgets(max_b.max(1), site_b.max(1));
        }
    })
}
