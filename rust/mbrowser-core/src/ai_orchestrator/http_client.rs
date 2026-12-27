use once_cell::sync::Lazy;
use reqwest::{Client, Proxy};
use sha2::{Digest, Sha256};
use std::collections::VecDeque;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use super::{AiModelEntry, ModelBenchmarkInfo, is_disallowed_internal_host};

pub(super) fn build_http_client(proxy_uri: Option<&str>) -> Result<Client, String> {
    new_http_client(proxy_uri, false)
}

fn is_explicit_loopback_host(host: &str) -> bool {
    let clean = host.trim_matches(|c| c == '[' || c == ']').trim_end_matches('.');
    clean.eq_ignore_ascii_case("localhost")
        || clean
            .parse::<std::net::IpAddr>()
            .is_ok_and(|ip| ip.is_loopback())
}

pub(super) fn new_http_client(proxy_uri: Option<&str>, translation: bool) -> Result<Client, String> {
    new_http_client_with_options(proxy_uri, translation, false, None)
}

pub(super) fn new_http_client_with_options(
    proxy_uri: Option<&str>,
    translation: bool,
    no_redirects: bool,
    timeout_secs: Option<u64>,
) -> Result<Client, String> {
    let mut builder = Client::builder()
        .timeout(Duration::from_secs(timeout_secs.unwrap_or(120).clamp(5, 180)))
        .pool_idle_timeout(Duration::from_secs(60))
        .pool_max_idle_per_host(4)
        .no_proxy();
    if translation || no_redirects {
        builder = builder.redirect(reqwest::redirect::Policy::none());
        if translation {
            builder = builder.retry(reqwest::retry::never());
        }
    } else {
        builder = builder.redirect(reqwest::redirect::Policy::custom(|attempt| {
            if attempt.previous().len() >= 5 {
                return attempt.error("too many redirects");
            }
            let target = attempt.url();
            let prev_is_loopback = attempt
                .previous()
                .last()
                .and_then(|u| u.host_str())
                .is_some_and(is_explicit_loopback_host);
            let target_host = target.host_str().unwrap_or("");
            if target.scheme() == "http" && is_explicit_loopback_host(target_host) && prev_is_loopback
            {
                return attempt.follow();
            }
            if target.scheme() != "https" {
                return attempt.error("redirect downgraded from HTTPS");
            }
            if !target.username().is_empty() || target.password().is_some() {
                return attempt.error("redirect with credentials rejected");
            }
            if is_disallowed_internal_host(target_host) {
                return attempt.error("redirect to internal host rejected");
            }
            attempt.follow()
        }));
    }
    if let Some(uri) = normalize_validated_proxy_uri(proxy_uri)? {
        let proxy = Proxy::all(&uri).map_err(|e| e.without_url().to_string())?;
        builder = builder.proxy(proxy);
    }
    builder.build().map_err(|e| e.without_url().to_string())
}

#[derive(PartialEq, Eq)]
struct HttpPoolKey {
    scope: String,
    incognito: bool,
    origin: String,
    proxy: Option<String>,
    translation: bool,
    no_redirects: bool,
    timeout_secs: u64,
}

static MODEL_HTTP_CLIENTS: Lazy<Mutex<VecDeque<(HttpPoolKey, Client, Instant)>>> =
    Lazy::new(|| Mutex::new(VecDeque::new()));

pub(crate) fn model_http_client(
    model: &AiModelEntry,
    translation: bool,
) -> Result<Client, String> {
    model_http_client_with_options(
        &model.base_url,
        model.proxy_uri.as_deref(),
        model.connection_scope.as_deref(),
        translation,
        false,
        None,
    )
}

pub(crate) fn model_http_client_with_options(
    base_url: &str,
    proxy_uri: Option<&str>,
    connection_scope: Option<&str>,
    translation: bool,
    no_redirects: bool,
    timeout_secs: Option<u64>,
) -> Result<Client, String> {
    let proxy = proxy_uri.map(str::trim);
    let raw_scope = connection_scope
        .map(str::trim)
        .filter(|scope| !scope.is_empty())
        .unwrap_or("default");
    let incognito = raw_scope.starts_with("incog");
    if incognito {
        // Never share pooled connections or TLS session tickets across incognito sessions.
        return new_http_client_with_options(proxy, translation, no_redirects, timeout_secs);
    }
    let effective_scope = raw_scope.to_string();
    let Ok(url) = reqwest::Url::parse(base_url.trim()) else {
        return new_http_client_with_options(proxy, translation, no_redirects, timeout_secs);
    };
    let effective_timeout = timeout_secs.unwrap_or(120).clamp(5, 180);
    let key = HttpPoolKey {
        scope: effective_scope,
        incognito,
        origin: url.origin().ascii_serialization(),
        proxy: proxy.map(str::to_owned),
        translation,
        no_redirects,
        timeout_secs: effective_timeout,
    };
    let Ok(mut clients) = MODEL_HTTP_CLIENTS.lock() else {
        return new_http_client_with_options(proxy, translation, no_redirects, Some(effective_timeout));
    };
    let now = Instant::now();
    clients.retain(|(_, _, last_use)| now.duration_since(*last_use) < Duration::from_secs(120));
    if let Some(index) = clients.iter().position(|(cached, _, _)| cached == &key) {
        let (key, client, _) = clients.remove(index).expect("cached client index");
        clients.push_back((key, client.clone(), now));
        return Ok(client);
    }
    let client = new_http_client_with_options(proxy, translation, no_redirects, Some(effective_timeout))?;
    if clients.len() >= 16 {
        clients.pop_front();
    }
    clients.push_back((key, client.clone(), now));
    Ok(client)
}

pub(crate) fn compute_cost_usd(
    bench: &ModelBenchmarkInfo,
    input_tokens: u32,
    cached_tokens: u32,
    output_tokens: u32,
) -> f64 {
    let uncached = input_tokens.saturating_sub(cached_tokens) as f64;
    (uncached / 1_000_000.0) * bench.input_cost_per_1m
        + (cached_tokens as f64 / 1_000_000.0) * bench.cached_cost_per_1m
        + (output_tokens as f64 / 1_000_000.0) * bench.output_cost_per_1m
}

pub(super) fn now_id(prefix: &str) -> String {
    format!("{prefix}-{}", crate::utc_time::now_micros())
}

pub(crate) fn proxy_label(proxy_uri: &Option<String>) -> String {
    let Some(raw) = proxy_uri.as_deref().map(str::trim).filter(|s| !s.is_empty()) else {
        return "direct".to_string();
    };
    if raw.eq_ignore_ascii_case("direct") {
        return "direct".to_string();
    }
    if let Ok(mut parsed) = reqwest::Url::parse(raw) {
        let _ = parsed.set_username("");
        let _ = parsed.set_password(None);
        return parsed.to_string();
    }
    if let Some((_, tail)) = raw.rsplit_once('@') {
        if let Some((scheme, _)) = raw.split_once("://") {
            return format!("{scheme}://{tail}");
        }
        return tail.to_string();
    }
    raw.to_string()
}

pub(crate) fn generate_turn_nonce() -> String {
    static COUNTER: AtomicU64 = AtomicU64::new(1);
    let seq = COUNTER.fetch_add(1, Ordering::Relaxed);
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let pid = std::process::id();
    let stack_hint = &seq as *const u64 as usize;
    let mut hasher = Sha256::new();
    hasher.update(nanos.to_le_bytes());
    hasher.update(seq.to_le_bytes());
    hasher.update(pid.to_le_bytes());
    hasher.update(stack_hint.to_le_bytes());
    let digest = hasher.finalize();
    digest[..16].iter().map(|b| format!("{b:02x}")).collect()
}


pub(crate) fn normalize_validated_proxy_uri(proxy_uri: Option<&str>) -> Result<Option<String>, String> {
    let Some(trimmed) = proxy_uri
        .map(str::trim)
        .filter(|u| !u.is_empty() && !u.eq_ignore_ascii_case("direct"))
    else {
        return Ok(None);
    };
    if trimmed.eq_ignore_ascii_case("blocked://kill-switch") {
        return Err(crate::i18n::tr(
            "Network request blocked by proxy Kill Switch",
            "Сетевой запрос заблокирован Kill Switch прокси",
        )
        .into());
    }
    if crate::proxy_and_adblock::parse_proxy_uri(trimmed).is_none() {
        return Err(crate::i18n::tr(
            "Invalid proxy configuration",
            "Неверная конфигурация прокси",
        )
        .into());
    }
    if trimmed
        .as_bytes()
        .get(..9)
        .is_some_and(|p| p.eq_ignore_ascii_case(b"socks5://"))
    {
        return Ok(Some(format!("socks5h://{}", &trimmed[9..])));
    }
    if trimmed
        .as_bytes()
        .get(..9)
        .is_some_and(|p| p.eq_ignore_ascii_case(b"socks4://"))
    {
        return Ok(Some(format!("socks4a://{}", &trimmed[9..])));
    }
    Ok(Some(trimmed.to_string()))
}

pub(crate) fn validate_public_https_url(raw: &str) -> Result<(reqwest::Url, String), String> {
    let url = reqwest::Url::parse(raw)
        .map_err(|_| crate::i18n::tr("Invalid page URL", "Неверный адрес страницы"))?;
    let domain = url
        .domain()
        .filter(|host| !host.ends_with('.'))
        .map(str::to_owned)
        .ok_or_else(|| crate::i18n::tr("A public domain is required", "Нужен публичный домен"))?;
    if is_disallowed_internal_host(&domain) {
        return Err(crate::i18n::tr("Site address is not public", "Адрес сайта не является публичным").into());
    }
    if url.scheme() != "https"
        || !url.username().is_empty()
        || url.password().is_some()
        || url.port().is_some()
    {
        return Err(crate::i18n::tr("Only public HTTPS pages are allowed", "Доступны публичные страницы HTTPS").into());
    }
    Ok((url, domain))
}

pub(crate) fn is_public_source_url(raw: &str) -> bool {
    let Ok(url) = reqwest::Url::parse(raw) else {
        return false;
    };
    if !matches!(url.scheme(), "https" | "http") || !url.username().is_empty() || url.password().is_some() {
        return false;
    }
    url.domain().is_some_and(|host| !is_disallowed_internal_host(host))
}

pub(crate) fn effective_provider_label(model: &AiModelEntry, bench: &ModelBenchmarkInfo) -> String {
    let base = model
        .provider_name
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(String::from)
        .unwrap_or_else(|| {
            let url = model.base_url.to_ascii_lowercase();
            if url.contains("openrouter.ai") {
                "OpenRouter".to_string()
            } else if url.contains("api.openai.com") {
                "OpenAI".to_string()
            } else if url.contains("generativelanguage.googleapis.com") {
                "Google Gemini".to_string()
            } else if url.contains("api.deepseek.com") {
                "DeepSeek".to_string()
            } else if url.contains("api.anthropic.com") {
                "Anthropic".to_string()
            } else {
                bench.provider.clone()
            }
        });
    match model
        .preferred_sub_provider
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        Some(sub) => format!("{base} -> {sub}"),
        None => base,
    }
}


pub(super) fn is_openrouter(active: &AiModelEntry) -> bool {
    reqwest::Url::parse(active.base_url.trim())
        .ok()
        .and_then(|url| url.host_str().map(str::to_owned))
        .is_some_and(|host| host == "openrouter.ai")
}

pub(crate) fn api_endpoint(base_url: &str, path: &str) -> String {
    let base = base_url.trim().trim_end_matches('/');
    let base = ["/chat/completions", "/images/edits", "/images/generations", "/images"]
        .iter()
        .find_map(|suffix| base.strip_suffix(suffix))
        .unwrap_or(base);
    let base = match base {
        "https://openrouter.ai" => "https://openrouter.ai/api/v1",
        "https://api.openai.com" => "https://api.openai.com/v1",
        _ => base,
    };
    format!("{base}/{path}")
}
