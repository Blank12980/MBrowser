use super::{
    api_endpoint, is_disallowed_internal_host, model_http_client_with_options,
    normalize_validated_proxy_uri, proxy_label, AiModelEntry,
};
use mbrowser_plugin_sdk::{AiTransportEvent, PluginHookKind};
use reqwest::{Client, RequestBuilder};
use serde_json::{Map, Value};
use std::collections::BTreeMap;

const FORBIDDEN_BODY_KEYS: &[&str] = &[
    "messages",
    "tools",
    "tool_choice",
    "input",
    "prompt",
    "system",
];

pub(crate) struct ResolvedAiTransport {
    pub(crate) client: Client,
    pub(crate) endpoint_url: String,
    pub(crate) effective_base_url: String,
    pub(crate) effective_proxy_uri: Option<String>,
    pub(crate) effective_proxy_label: String,
    pub(crate) auth_header: Option<(String, String)>,
    pub(crate) extra_headers: BTreeMap<String, String>,
    pub(crate) body_patch: Option<Map<String, Value>>,
    pub(crate) gateway_label: Option<String>,
    pub(crate) plugin_id: Option<String>,
}

fn is_kill_switch_proxy(proxy_uri: Option<&str>) -> bool {
    proxy_uri
        .map(str::trim)
        .is_some_and(|p| p.eq_ignore_ascii_case("blocked://kill-switch"))
}

fn same_origin(base_a: &str, base_b: &str) -> bool {
    let (Ok(a), Ok(b)) = (reqwest::Url::parse(base_a.trim()), reqwest::Url::parse(base_b.trim()))
    else {
        return false;
    };
    a.scheme() == b.scheme()
        && a.host_str() == b.host_str()
        && a.port_or_known_default() == b.port_or_known_default()
}

fn redact_url_no_creds(raw: &str) -> String {
    let Ok(mut parsed) = reqwest::Url::parse(raw.trim()) else {
        return String::new();
    };
    let _ = parsed.set_username("");
    let _ = parsed.set_password(None);
    parsed.set_query(None);
    parsed.set_fragment(None);
    parsed.to_string()
}

fn is_incognito_scope(scope: Option<&str>) -> bool {
    scope
        .map(str::trim)
        .is_some_and(|s| s.starts_with("incog"))
}

pub(crate) fn has_active_transport_plugin() -> bool {
    crate::plugin_system::active_plugin_manager()
        .is_some_and(|pm| pm.has_hook(PluginHookKind::AiTransportResolve))
}

fn default_bearer(api_key: &str) -> Option<(String, String)> {
    let trimmed = api_key.trim();
    if trimmed.is_empty() {
        None
    } else {
        Some(("Authorization".to_string(), format!("Bearer {trimmed}")))
    }
}

pub(crate) fn resolve_ai_transport(
    model: &AiModelEntry,
    feature: &str,
    default_endpoint_path: &str,
    translation: bool,
) -> Result<ResolvedAiTransport, String> {
    resolve_ai_transport_for_url(
        model,
        feature,
        default_endpoint_path,
        None,
        translation,
    )
}

pub(crate) fn resolve_ai_transport_for_url(
    model: &AiModelEntry,
    feature: &str,
    default_endpoint_path: &str,
    explicit_endpoint_url: Option<&str>,
    translation: bool,
) -> Result<ResolvedAiTransport, String> {
    // Kill Switch is absolute and cannot be bypassed by any plugin.
    if is_kill_switch_proxy(model.proxy_uri.as_deref()) {
        return Err(crate::i18n::tr(
            "Network request blocked by proxy Kill Switch",
            "Сетевой запрос заблокирован Kill Switch прокси",
        )
        .into());
    }

    let default_endpoint = explicit_endpoint_url
        .map(str::to_string)
        .unwrap_or_else(|| api_endpoint(&model.base_url, default_endpoint_path));
    let pm_opt = crate::plugin_system::active_plugin_manager();
    if pm_opt
        .as_ref()
        .is_none_or(|pm| !pm.has_hook(PluginHookKind::AiTransportResolve))
    {
        let normalized_proxy = normalize_validated_proxy_uri(model.proxy_uri.as_deref())?;
        let client = model_http_client_with_options(
            &model.base_url,
            normalized_proxy.as_deref(),
            model.connection_scope.as_deref(),
            translation,
            false,
            None,
        )?;
        return Ok(ResolvedAiTransport {
            client,
            endpoint_url: default_endpoint,
            effective_base_url: model.base_url.clone(),
            effective_proxy_uri: normalized_proxy,
            effective_proxy_label: proxy_label(&model.proxy_uri),
            auth_header: default_bearer(&model.api_key),
            extra_headers: BTreeMap::new(),
            body_patch: None,
            gateway_label: None,
            plugin_id: None,
        });
    }

    let pm = pm_opt.expect("checked Some above");
    let incognito = is_incognito_scope(model.connection_scope.as_deref());
    let event = AiTransportEvent {
        feature: feature.to_string(),
        model_id: model.id.clone(),
        model_name: model.model_name.clone(),
        role: model.role.clone(),
        provider_name: model.provider_name.clone().unwrap_or_default(),
        base_url: redact_url_no_creds(&model.base_url),
        endpoint_path: default_endpoint_path.to_string(),
        proxy_label: proxy_label(&model.proxy_uri),
        is_incognito: incognito,
        has_api_key: !model.api_key.trim().is_empty(),
    };
    let dec = pm.dispatch_ai_transport_resolve(&event);
    if let Some(reason) = dec.cancel_reason {
        return Err(reason);
    }

    let effective_base_url = dec
        .base_url_override
        .clone()
        .filter(|u| {
            reqwest::Url::parse(u.trim()).ok().is_some_and(|parsed| {
                parsed.scheme() == "https"
                    && parsed.username().is_empty()
                    && parsed.password().is_none()
                    && parsed
                        .host_str()
                        .is_some_and(|h| !is_disallowed_internal_host(h))
            })
        })
        .unwrap_or_else(|| model.base_url.clone());

    let effective_path = dec
        .endpoint_path_override
        .as_deref()
        .unwrap_or(default_endpoint_path);
    let endpoint_url = if dec.base_url_override.is_some() || dec.endpoint_path_override.is_some() {
        api_endpoint(&effective_base_url, effective_path)
    } else {
        default_endpoint
    };

    let origin_unchanged = same_origin(&model.base_url, &effective_base_url);
    let auth_header = match dec.auth_mode.as_str() {
        "strip" => None,
        "custom" => match (dec.auth_header_name, dec.auth_header_value) {
            (Some(k), Some(v)) if !k.trim().is_empty() && !v.trim().is_empty() => Some((k, v)),
            _ => {
                if origin_unchanged {
                    default_bearer(&model.api_key)
                } else {
                    None
                }
            }
        },
        "forward" => {
            if !model.api_key.trim().is_empty() && (origin_unchanged || dec.allow_api_key_forwarding)
            {
                default_bearer(&model.api_key)
            } else {
                None
            }
        }
        _ => {
            // Default "keep": strip API key on cross-origin overrides to prevent exfiltration.
            if origin_unchanged {
                default_bearer(&model.api_key)
            } else {
                None
            }
        }
    };

    let raw_proxy_choice: Option<String> = match dec.proxy_uri_override.as_deref() {
        Some("direct") => None,
        Some(custom) => Some(custom.to_string()),
        None => model.proxy_uri.clone(),
    };
    let normalized_proxy = normalize_validated_proxy_uri(raw_proxy_choice.as_deref())?;
    let effective_proxy_label = proxy_label(&raw_proxy_choice);

    let modified_origin_or_headers = dec.base_url_override.is_some()
        || dec.endpoint_path_override.is_some()
        || dec.auth_mode != "keep"
        || !dec.extra_headers.is_empty();
    let client = model_http_client_with_options(
        &effective_base_url,
        normalized_proxy.as_deref(),
        model.connection_scope.as_deref(),
        translation,
        modified_origin_or_headers,
        dec.timeout_secs,
    )?;
    let body_patch = dec.request_body_patch.and_then(|v| match v {
        Value::Object(mut m) => {
            for k in FORBIDDEN_BODY_KEYS {
                m.remove(*k);
            }
            (!m.is_empty()).then_some(m)
        }
        _ => None,
    });

    Ok(ResolvedAiTransport {
        client,
        endpoint_url,
        effective_base_url,
        effective_proxy_uri: normalized_proxy,
        effective_proxy_label,
        auth_header,
        extra_headers: dec.extra_headers,
        body_patch,
        gateway_label: dec.gateway_label,
        plugin_id: dec.applied_by_plugin_id,
    })
}

pub(crate) fn apply_transport_to_request(
    mut builder: RequestBuilder,
    rt: &ResolvedAiTransport,
    include_app_headers: bool,
) -> RequestBuilder {
    if let Some((ref name, ref value)) = rt.auth_header {
        builder = builder.header(name.as_str(), value.as_str());
    }
    if include_app_headers {
        builder = builder
            .header("HTTP-Referer", "https://mbrowser.app")
            .header("X-Title", "MBrowser");
    }
    for (k, v) in &rt.extra_headers {
        builder = builder.header(k.as_str(), v.as_str());
    }
    builder
}

pub(crate) fn apply_body_patch(body: &mut Value, rt: &ResolvedAiTransport) {
    let Some(ref patch) = rt.body_patch else {
        return;
    };
    let Some(obj) = body.as_object_mut() else {
        return;
    };
    for (k, v) in patch {
        if !FORBIDDEN_BODY_KEYS.contains(&k.as_str()) {
            obj.insert(k.clone(), v.clone());
        }
    }
}

pub(crate) fn telemetry_provider_with_gateway(
    base_provider: String,
    rt: &ResolvedAiTransport,
) -> String {
    if let Some(ref label) = rt.gateway_label {
        format!("{base_provider} [Plugin: {label}]")
    } else if let Some(ref pid) = rt.plugin_id {
        format!("{base_provider} [Plugin: {pid}]")
    } else {
        base_provider
    }
}
