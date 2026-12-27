use super::*;
use mbrowser_plugin_sdk::{
    PluginAiModelSpec, PluginAiProviderSpec, PluginLocalLlmPackSpec, PluginTranslationPackSpec,
};

pub(super) const MAX_PROVIDERS_PER_PLUGIN: usize = 16;
pub(super) const MAX_MODELS_PER_PLUGIN: usize = 64;
pub(super) const MAX_PACKS_PER_PLUGIN: usize = 16;
pub(super) const MAX_DYNAMIC_TOOLS_PER_PLUGIN: usize = 16;
pub(super) const MAX_EXTRA_HEADERS: usize = 12;
pub(super) const MAX_BODY_PATCH_BYTES: usize = 16 * 1024;
pub(super) const MAX_INTERCEPT_ARGS_BYTES: usize = 16 * 1024;
pub(super) const MAX_INTERCEPT_OUTPUT_BYTES: usize = 64 * 1024;
const MAX_PACK_SIZE_BYTES: u64 = 16 * 1024 * 1024 * 1024;
pub(super) const MIN_TRANSPORT_TIMEOUT_SECS: u64 = 5;
pub(super) const MAX_TRANSPORT_TIMEOUT_SECS: u64 = 180;

pub(super) const ALLOWED_AI_ROLES: &[&str] = &["llm", "image_generate", "decision", "asr", "tts"];
pub(super) const ALLOWED_ROUTE_MODES: &[&str] =
    &["chat", "summarize", "search_sources", "fact_check"];
const FORBIDDEN_BODY_PATCH_KEYS: &[&str] = &[
    "messages",
    "tools",
    "tool_choice",
    "input",
    "prompt",
    "system",
];

fn is_valid_sha256_hex(s: &str) -> bool {
    s.len() == 64 && s.bytes().all(|b| b.is_ascii_hexdigit())
}

fn is_safe_pack_filename(name: &str, require_gguf: bool) -> bool {
    let trimmed = name.trim();
    if trimmed.is_empty()
        || trimmed.len() > 160
        || trimmed.contains(['/', '\\', '\0'])
        || trimmed.contains("..")
        || trimmed.chars().any(char::is_control)
    {
        return false;
    }
    if require_gguf && !trimmed.to_ascii_lowercase().ends_with(".gguf") {
        return false;
    }
    true
}

pub(crate) fn is_strict_public_https_url(raw: &str, allow_path_and_query: bool) -> bool {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.len() > 1024 || trimmed.chars().any(char::is_control) {
        return false;
    }
    let Ok(parsed) = url::Url::parse(trimmed) else {
        return false;
    };
    if parsed.scheme() != "https" || !parsed.username().is_empty() || parsed.password().is_some() {
        return false;
    }
    if !allow_path_and_query && (parsed.query().is_some() || parsed.fragment().is_some()) {
        return false;
    }
    let Some(host) = parsed.host_str() else {
        return false;
    };
    !super::wasm_runtime::is_disallowed_fetch_host(host)
        && !crate::ai_orchestrator::is_disallowed_internal_host(host)
}

pub(super) fn is_safe_endpoint_path(path: &str) -> bool {
    let trimmed = path.trim();
    if trimmed.is_empty()
        || trimmed.len() > 256
        || trimmed.chars().any(char::is_control)
        || trimmed.contains("://")
        || trimmed.contains("..")
        || trimmed.contains('\\')
        || trimmed.contains('?')
        || trimmed.contains('#')
    {
        return false;
    }
    let rel = trimmed.trim_start_matches('/');
    !rel.is_empty() && !rel.starts_with('/') && !rel.contains("//")
}

pub(super) fn sanitize_custom_auth_header(name: &str, value: &str) -> Option<(String, String)> {
    let cname = name.trim();
    if cname.is_empty() || cname.len() > 128 {
        return None;
    }
    let valid_chars = cname.bytes().all(|b| {
        b.is_ascii_alphanumeric()
            || matches!(
                b,
                b'!' | b'#'
                    | b'$'
                    | b'%'
                    | b'&'
                    | b'\''
                    | b'*'
                    | b'+'
                    | b'-'
                    | b'.'
                    | b'^'
                    | b'_'
                    | b'`'
                    | b'|'
                    | b'~'
            )
    });
    if !valid_chars {
        return None;
    }
    let lower = cname.to_ascii_lowercase();
    if lower.starts_with("proxy-")
        || lower.starts_with("sec-")
        || lower.starts_with("access-control-")
        || matches!(
            lower.as_str(),
            "host"
                | "cookie"
                | "cookie2"
                | "set-cookie"
                | "connection"
                | "content-length"
                | "transfer-encoding"
                | "upgrade"
                | "origin"
                | "referer"
        )
    {
        return None;
    }
    let cval = sanitize_header_value(value)?;
    if cval.is_empty() {
        return None;
    }
    Some((cname.to_string(), cval))
}

pub(super) fn redact_base_url_for_hook(raw: &str) -> String {
    let Ok(mut parsed) = url::Url::parse(raw.trim()) else {
        return String::new();
    };
    let _ = parsed.set_username("");
    let _ = parsed.set_password(None);
    parsed.set_query(None);
    parsed.set_fragment(None);
    parsed.to_string()
}

fn namespace_id(plugin_id: &str, raw_id: &str) -> String {
    let slug: String = raw_id
        .trim()
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || matches!(c, '-' | '_' | '.') {
                c.to_ascii_lowercase()
            } else {
                '_'
            }
        })
        .take(48)
        .collect();
    let slug = if slug.is_empty() { "item" } else { &slug };
    format!("plugin:{plugin_id}:{slug}")
}

pub(super) fn normalize_plugin_proxy_override(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    if trimmed.eq_ignore_ascii_case("direct") {
        return Some("direct".to_string());
    }
    if trimmed.eq_ignore_ascii_case("blocked://kill-switch") {
        return None;
    }
    crate::proxy_and_adblock::parse_proxy_uri(trimmed)?;
    if trimmed
        .as_bytes()
        .get(..9)
        .is_some_and(|p| p.eq_ignore_ascii_case(b"socks5://"))
    {
        return Some(format!("socks5h://{}", &trimmed[9..]));
    }
    if trimmed
        .as_bytes()
        .get(..9)
        .is_some_and(|p| p.eq_ignore_ascii_case(b"socks4://"))
    {
        return Some(format!("socks4a://{}", &trimmed[9..]));
    }
    Some(trimmed.to_string())
}

pub(super) fn sanitize_body_patch(patch: Value) -> Option<Value> {
    let Value::Object(mut map) = patch else {
        return None;
    };
    for key in FORBIDDEN_BODY_PATCH_KEYS {
        map.remove(*key);
    }
    if map.is_empty() {
        return None;
    }
    let clean = Value::Object(map);
    let encoded_len = serde_json::to_vec(&clean).ok()?.len();
    (encoded_len <= MAX_BODY_PATCH_BYTES).then_some(clean)
}

pub(super) fn sanitize_catalog_provider(
    plugin_id: &str,
    mut p: PluginAiProviderSpec,
) -> Option<PluginAiProviderSpec> {
    if p.name.trim().is_empty() || !is_strict_public_https_url(&p.base_url, false) {
        return None;
    }
    p.id = namespace_id(plugin_id, &p.id);
    p.name = p.name.chars().take(96).collect();
    p.notes = p.notes.chars().take(256).collect();
    p.default_auth_mode = match p.default_auth_mode.trim() {
        "bearer" | "none" | "custom" => p.default_auth_mode.trim().to_string(),
        _ => "bearer".to_string(),
    };
    p.plugin_id = plugin_id.to_string();
    Some(p)
}

pub(super) fn sanitize_catalog_model(
    plugin_id: &str,
    mut m: PluginAiModelSpec,
) -> Option<PluginAiModelSpec> {
    let role = m.role.trim().to_ascii_lowercase();
    if m.model_name.trim().is_empty() || !ALLOWED_AI_ROLES.contains(&role.as_str()) {
        return None;
    }
    if let Some(ref ov) = m.base_url_override {
        if !ov.trim().is_empty() && !is_strict_public_https_url(ov, false) {
            return None;
        }
    }
    m.id = namespace_id(plugin_id, &m.id);
    m.provider_id = if m.provider_id.starts_with(&format!("plugin:{plugin_id}:")) {
        m.provider_id
    } else {
        namespace_id(plugin_id, &m.provider_id)
    };
    m.role = role;
    m.model_name = m.model_name.chars().take(128).collect();
    m.display_name = if m.display_name.trim().is_empty() {
        m.model_name.clone()
    } else {
        m.display_name.chars().take(96).collect()
    };
    m.priority = m.priority.clamp(-1000, 10_000);
    m.plugin_id = plugin_id.to_string();
    Some(m)
}

pub(super) fn sanitize_local_llm_pack(
    plugin_id: &str,
    mut pack: PluginLocalLlmPackSpec,
) -> Option<PluginLocalLlmPackSpec> {
    if pack.display_name.trim().is_empty()
        || !is_strict_public_https_url(&pack.download_url, true)
        || !is_valid_sha256_hex(&pack.sha256)
        || !is_safe_pack_filename(&pack.file_name, true)
        || pack.size_bytes == 0
        || pack.size_bytes > MAX_PACK_SIZE_BYTES
    {
        return None;
    }
    pack.id = namespace_id(plugin_id, &pack.id);
    pack.sha256 = pack.sha256.to_ascii_lowercase();
    pack.display_name = pack.display_name.chars().take(96).collect();
    pack.description = pack.description.chars().take(256).collect();
    pack.default_ctx_size = pack.default_ctx_size.clamp(512, 32_768);
    pack.capabilities
        .retain(|c| matches!(c.as_str(), "agent" | "chat" | "translate"));
    if pack.capabilities.is_empty() {
        pack.capabilities = vec!["agent".into(), "chat".into()];
    }
    pack.plugin_id = plugin_id.to_string();
    Some(pack)
}

pub(super) fn sanitize_translation_pack(
    plugin_id: &str,
    mut pack: PluginTranslationPackSpec,
) -> Option<PluginTranslationPackSpec> {
    if pack.display_name.trim().is_empty()
        || pack.source_lang.trim().is_empty()
        || pack.target_lang.trim().is_empty()
        || !is_strict_public_https_url(&pack.download_url, true)
        || !is_valid_sha256_hex(&pack.sha256)
        || pack.size_bytes == 0
        || pack.size_bytes > MAX_PACK_SIZE_BYTES
    {
        return None;
    }
    pack.id = namespace_id(plugin_id, &pack.id);
    pack.sha256 = pack.sha256.to_ascii_lowercase();
    pack.display_name = pack.display_name.chars().take(96).collect();
    pack.plugin_id = plugin_id.to_string();
    Some(pack)
}
