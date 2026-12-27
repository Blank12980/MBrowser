use crate::events::*;
use crate::host::PluginContext;
use crate::manifest::PluginHookKind;
use crate::MBrowserPlugin;

/// Packs `(ptr, len)` into a single `u64` across the WASM boundary.
#[inline]
pub fn pack_ptr_len(ptr: i32, len: i32) -> u64 {
    ((ptr as u32 as u64) << 32) | (len as u32 as u64)
}

/// Unpacks `(ptr, len)` previously encoded by [`pack_ptr_len`].
#[inline]
pub fn unpack_ptr_len(packed: u64) -> (i32, i32) {
    ((packed >> 32) as i32, (packed & 0xFFFF_FFFF) as i32)
}

/// Allocates a linear-memory buffer of `size` bytes owned by the caller until `dealloc_bytes`.
/// Returns `0` on non-positive size or allocation failure instead of trapping on OOM.
pub fn alloc_bytes(size: i32) -> i32 {
    if size <= 0 {
        return 0;
    }
    let mut buf = Vec::<u8>::new();
    if buf.try_reserve_exact(size as usize).is_err() {
        return 0;
    }
    let ptr = buf.as_mut_ptr();
    std::mem::forget(buf);
    ptr as i32
}

/// Releases a buffer previously allocated via [`alloc_bytes`] with the same capacity.
///
/// # Safety
/// `ptr` and `size` must come from a matching [`alloc_bytes`] call and must not be freed twice.
pub unsafe fn dealloc_bytes(ptr: i32, size: i32) {
    if ptr == 0 || size <= 0 {
        return;
    }
    let cap = size as usize;
    drop(Vec::from_raw_parts(ptr as *mut u8, 0, cap));
}

/// Leaks a byte slice into guest memory and returns its packed `(ptr, len)` handle for the host.
/// Converts via `into_boxed_slice` so `capacity == len` and `dealloc_bytes` frees with the exact `Layout`.
pub fn leak_vec_packed(bytes: Vec<u8>) -> u64 {
    if bytes.is_empty() {
        return 0;
    }
    let boxed: Box<[u8]> = bytes.into_boxed_slice();
    let Ok(len) = i32::try_from(boxed.len()) else {
        return 0;
    };
    if len <= 0 {
        return 0;
    }
    let raw: *mut [u8] = Box::into_raw(boxed);
    let ptr = raw as *mut u8 as i32;
    pack_ptr_len(ptr, len)
}

/// Reclaims a UTF-8 buffer allocated by the guest via `mb_alloc` and written by the host.
pub fn read_owned_utf8(packed: u64) -> Option<String> {
    if packed == 0 {
        return None;
    }
    let (ptr, len) = unpack_ptr_len(packed);
    if ptr == 0 || len < 0 {
        return None;
    }
    let bytes = unsafe { Vec::from_raw_parts(ptr as *mut u8, len as usize, len as usize) };
    String::from_utf8(bytes).ok()
}

fn run_hook_json<E, R, F>(
    ctx: &PluginContext<'_>,
    hook: PluginHookKind,
    payload: &[u8],
    handler: F,
) -> Vec<u8>
where
    E: serde::de::DeserializeOwned,
    R: serde::Serialize,
    F: FnOnce(&E) -> R,
{
    let event = match serde_json::from_slice::<E>(payload) {
        Ok(ev) => ev,
        Err(err) => {
            ctx.log_error(&format!("Failed to deserialize {hook:?} payload: {err}"));
            return b"{}".to_vec();
        }
    };
    match serde_json::to_vec(&handler(&event)) {
        Ok(bytes) => bytes,
        Err(err) => {
            ctx.log_error(&format!("Failed to serialize {hook:?} response: {err}"));
            b"{}".to_vec()
        }
    }
}

/// Dispatches a hook invocation from raw JSON bytes through any [`MBrowserPlugin`].
pub fn dispatch_plugin_hook(
    plugin: &mut dyn MBrowserPlugin,
    ctx: &PluginContext<'_>,
    hook: PluginHookKind,
    payload: &[u8],
) -> Vec<u8> {
    match hook {
        PluginHookKind::BeforeRequest => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_before_request(ctx, ev))
        }
        PluginHookKind::ResponseHeaders => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_response_headers(ctx, ev))
        }
        PluginHookKind::ResolveProxy => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_resolve_proxy(ctx, ev))
        }
        PluginHookKind::AdblockCheck => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_adblock_check(ctx, ev))
        }
        PluginHookKind::CleanUrl => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_clean_url(ctx, ev))
        }
        PluginHookKind::FingerprintPolicy => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_fingerprint_policy(ctx, ev))
        }
        PluginHookKind::BeforeNavigate => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_before_navigate(ctx, ev))
        }
        PluginHookKind::PageEvent => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_page_event(ctx, ev))
        }
        PluginHookKind::TabEvent => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_tab_event(ctx, ev))
        }
        PluginHookKind::DownloadIntercept => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_download_intercept(ctx, ev))
        }
        PluginHookKind::AiPrompt => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_ai_prompt(ctx, ev))
        }
        PluginHookKind::AiResponse => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_ai_response(ctx, ev))
        }
        PluginHookKind::AiToolCall => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_ai_tool_call(ctx, ev))
        }
        PluginHookKind::AiModelCatalog => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_ai_model_catalog(ctx, ev))
        }
        PluginHookKind::AiRouteSelect => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_ai_route_select(ctx, ev))
        }
        PluginHookKind::AiListTools => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_ai_list_tools(ctx, ev))
        }
        PluginHookKind::AiTransportResolve => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_ai_transport_resolve(ctx, ev))
        }
        PluginHookKind::AiToolIntercept => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_ai_tool_intercept(ctx, ev))
        }
        PluginHookKind::TranslateBlocks => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_translate_blocks(ctx, ev))
        }
        PluginHookKind::DocumentText => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_document_text(ctx, ev))
        }
        PluginHookKind::UiRender => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_ui_render(ctx, ev))
        }
        PluginHookKind::UiAction => {
            run_hook_json(ctx, hook, payload, |ev| plugin.on_ui_action(ctx, ev))
        }
        PluginHookKind::SettingsChanged => {
            match serde_json::from_slice::<SettingsChangedEvent>(payload) {
                Ok(ev) => {
                    plugin.on_settings_changed(ctx, &ev);
                }
                Err(err) => {
                    ctx.log_error(&format!("Failed to deserialize {hook:?} payload: {err}"));
                }
            }
            b"{}".to_vec()
        }
    }
}

/// Generates WASM C-ABI entry points (`mb_abi_version`, `mb_alloc`, `mb_dealloc`,
/// `mb_manifest`, `mb_invoke`) for a plugin implementing [`MBrowserPlugin`] + [`Default`].
#[macro_export]
macro_rules! export_plugin {
    ($plugin_ty:ty) => {
        #[cfg(target_arch = "wasm32")]
        mod __mbrowser_wasm_exports {
            use super::*;
            use std::sync::Mutex;

            static PLUGIN_INSTANCE: Mutex<Option<$plugin_ty>> = Mutex::new(None);

            fn with_plugin<R>(f: impl FnOnce(&mut $plugin_ty) -> R) -> R {
                let mut guard = PLUGIN_INSTANCE
                    .lock()
                    .unwrap_or_else(|poisoned| poisoned.into_inner());
                let plugin = guard.get_or_insert_with(<$plugin_ty>::default);
                f(plugin)
            }

            #[no_mangle]
            pub extern "C" fn mb_abi_version() -> i32 {
                $crate::PLUGIN_API_VERSION as i32
            }

            #[no_mangle]
            pub extern "C" fn mb_alloc(size: i32) -> i32 {
                $crate::wasm_abi::alloc_bytes(size)
            }

            #[no_mangle]
            pub extern "C" fn mb_dealloc(ptr: i32, size: i32) {
                unsafe {
                    $crate::wasm_abi::dealloc_bytes(ptr, size);
                }
            }

            #[no_mangle]
            pub extern "C" fn mb_manifest() -> u64 {
                let bytes = with_plugin(|plugin| {
                    serde_json::to_vec(&plugin.manifest()).unwrap_or_else(|_| b"{}".to_vec())
                });
                $crate::wasm_abi::leak_vec_packed(bytes)
            }

            #[no_mangle]
            pub extern "C" fn mb_invoke(hook_id: i32, payload_ptr: i32, payload_len: i32) -> u64 {
                let Some(hook) = $crate::PluginHookKind::from_i32(hook_id) else {
                    return $crate::wasm_abi::leak_vec_packed(b"{}".to_vec());
                };
                let payload = if payload_ptr == 0 || payload_len <= 0 {
                    &[][..]
                } else {
                    unsafe {
                        std::slice::from_raw_parts(payload_ptr as *const u8, payload_len as usize)
                    }
                };
                let host = $crate::host::WasmHostApi;
                let ctx = $crate::PluginContext::new(&host);
                let out = with_plugin(|plugin| {
                    $crate::wasm_abi::dispatch_plugin_hook(plugin, &ctx, hook, payload)
                });
                $crate::wasm_abi::leak_vec_packed(out)
            }
        }
    };
}
