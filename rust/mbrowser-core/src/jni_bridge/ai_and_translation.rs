use super::{
    get_str, load_spm_cached, lock_or_recover, to_jstring, NEXT_TRANSLATION, TRANSLATIONS,
};
use crate::ai_orchestrator::{
    chunk_text_for_translation, fetch_model_benchmarks_online, lookup_model_benchmarks,
    run_agent_turn, synthesize_speech_tts, transcribe_audio_asr,
    translate_images_overlay_parallel_with_options, translate_images_redraw_parallel_with_options,
    translate_text_blocks_parallel, AgentRequestPayload, AiModelEntry, ImageInputItem,
    TextBlockInput,
};
use crate::translation_core;
use jni::objects::{JByteArray, JClass, JLongArray, JObject, JString, JValue};
use jni::sys::{jint, jintArray, jlong, jstring};
use jni::JNIEnv;
use serde::Deserialize;
use std::sync::atomic::Ordering;
use tokio::sync::watch;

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
            let length = usize::try_from(env.get_array_length(&costs).ok()?).ok()?;
            let mut weights = vec![0; length];
            env.get_long_array_region(&costs, 0, &mut weights).ok()?;
            let ends = translation_core::partition_window(&weights, budget, usize::try_from(max_items).ok()?)?;
            let ends_len = i32::try_from(ends.len()).ok()?;
            let array = env.new_int_array(ends_len).ok()?;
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
            let ends_len = i32::try_from(ends.len()).ok()?;
            let array = env.new_int_array(ends_len).ok()?;
            env.set_int_array_region(&array, 0, &ends).ok()?;
            Some(array.into_raw())
        })();
        result.unwrap_or(std::ptr::null_mut())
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
        let (Ok(min_c), Ok(max_c)) = (u32::try_from(min_chars), u32::try_from(max_chars)) else {
            return to_jstring(&mut env, "[]");
        };
        let chunks = chunk_text_for_translation(&blocks, min_c, max_c);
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
            Err(e) => serde_json::json!({"error": e.to_string()}).to_string(),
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
                let resp = transcribe_audio_asr(bytes, fname, model, fb, max_retries.clamp(0, 5) as u32);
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
