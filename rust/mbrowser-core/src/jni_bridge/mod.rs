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

mod ai_and_translation;
mod cache_archive_comic;
mod kernel_and_privacy;

#[cfg(test)]
mod tests;

use crate::MBrowserKernel;
use jni::objects::{JString};
use jni::sys::{jbyteArray, jlong, jstring};
use jni::JNIEnv;
use lru::LruCache;
use once_cell::sync::Lazy;
use sentencepiece_rs::SentencePieceProcessor;
use std::collections::HashMap;
use std::num::NonZeroUsize;
use std::sync::atomic::AtomicI64;
use std::sync::{Arc, Mutex};
use tokio::sync::watch;

pub(super) static KERNELS: Lazy<Mutex<HashMap<jlong, Arc<MBrowserKernel>>>> =
    Lazy::new(|| Mutex::new(HashMap::new()));
pub(super) static NEXT_HANDLE: Lazy<Mutex<jlong>> = Lazy::new(|| Mutex::new(1));
pub(super) static NEXT_TRANSLATION: AtomicI64 = AtomicI64::new(1);
pub(super) static TRANSLATIONS: Lazy<Mutex<HashMap<jlong, watch::Sender<bool>>>> =
    Lazy::new(|| Mutex::new(HashMap::new()));
#[derive(Clone, Eq, PartialEq, Hash)]
struct SpmCacheKey {
    path: String,
    len: u64,
    modified_ns: u128,
}

static SPM_CACHE: Lazy<Mutex<LruCache<SpmCacheKey, Arc<SentencePieceProcessor>>>> =
    Lazy::new(|| Mutex::new(LruCache::new(NonZeroUsize::new(8).expect("nonzero cache cap"))));

pub(super) fn load_spm_cached(path: &str) -> Option<Arc<SentencePieceProcessor>> {
    let meta = std::fs::metadata(path).ok()?;
    let modified_ns = meta
        .modified()
        .ok()
        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let key = SpmCacheKey {
        path: path.to_owned(),
        len: meta.len(),
        modified_ns,
    };
    if let Some(hit) = lock_or_recover(&SPM_CACHE).get(&key).cloned() {
        return Some(hit);
    }
    let loaded = Arc::new(SentencePieceProcessor::open(path).ok()?);
    let mut guard = lock_or_recover(&SPM_CACHE);
    if let Some(existing) = guard.get(&key).cloned() {
        return Some(existing);
    }
    guard.put(key, loaded.clone());
    Some(loaded)
}

/// Замок, отравленный паникой в другом вызове, не должен ломать все последующие вызовы.
pub(super) fn lock_or_recover<T>(mutex: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

pub(crate) fn jni_get_str(env: &mut JNIEnv, s: JString) -> String {
    get_str(env, s)
}

pub(crate) fn jni_to_jstring(env: &mut JNIEnv, s: &str) -> jstring {
    to_jstring(env, s)
}

pub(crate) fn get_kernel_arc(handle: jlong) -> Option<Arc<MBrowserKernel>> {
    get_kernel(handle)
}

pub(super) fn get_str(env: &mut JNIEnv, s: JString) -> String {
    env.get_string(&s)
        .map(String::from)
        .unwrap_or_default()
}

pub(super) fn to_jstring(env: &mut JNIEnv, s: &str) -> jstring {
    env.new_string(s)
        .map(|js| js.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

pub(super) fn to_jbytes(env: &mut JNIEnv, bytes: &[u8]) -> jbyteArray {
    env.byte_array_from_slice(bytes)
        .map(|arr| arr.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

pub(super) fn get_kernel(handle: jlong) -> Option<Arc<MBrowserKernel>> {
    lock_or_recover(&KERNELS).get(&handle).cloned()
}
