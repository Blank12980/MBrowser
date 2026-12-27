use super::super::*;
use crate::cache_and_archive::compress_intermediate_image;
use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use reqwest::{multipart, Client};
#[cfg(test)]
use reqwest::Proxy;
use serde_json::json;
use std::time::Duration;
use super::{MAX_AGENT_REF_B64_BYTES, MAX_NON_SSE_BODY_BYTES};

pub(super) enum HopOutcome {
    Redirect(reqwest::Url),
    Body {
        text: String,
        html: bool,
        final_url: String,
    },
}

pub(super) async fn read_public_page_hop(
    current_url: &reqwest::Url,
    current_domain: &str,
    proxy_client: Option<&Client>,
    deadline: tokio::time::Instant,
) -> Result<HopOutcome, String> {
    let remaining = deadline
        .checked_duration_since(tokio::time::Instant::now())
        .ok_or_else(|| crate::i18n::tr("Page request timed out", "Время ожидания страницы истекло"))?;
    let client = if let Some(reused) = proxy_client {
        reused.clone()
    } else {
        let addresses: Vec<_> = tokio::time::timeout(
            Duration::from_secs(3).min(remaining),
            tokio::net::lookup_host((current_domain, 443)),
        )
        .await
        .map_err(|_| crate::i18n::tr("DNS lookup timed out", "Превышено время ожидания DNS"))?
        .map_err(|_| crate::i18n::tr("Failed to resolve site address", "Не удалось найти адрес сайта"))?
        .collect();
        if addresses.is_empty() || addresses.iter().any(|addr| !public_ip(addr.ip())) {
            return Err(crate::i18n::tr("Site address is not public", "Адрес сайта не является публичным").into());
        }
        Client::builder()
            .no_proxy()
            .resolve_to_addrs(current_domain, &addresses)
            .timeout(Duration::from_secs(10).min(remaining))
            .redirect(reqwest::redirect::Policy::none())
            .build()
            .map_err(|e| e.without_url().to_string())?
    };
    let mut response = tokio::time::timeout(
        remaining,
        client
            .get(current_url.clone())
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
            .header("Accept", "text/html,application/xhtml+xml,text/plain,text/markdown;q=0.9,*/*;q=0.5")
            .send(),
    )
    .await
    .map_err(|_| crate::i18n::tr("Page request timed out", "Время ожидания страницы истекло"))?
    .map_err(|e| e.without_url().to_string())?;
    if response.status().is_redirection() {
        if let Some(loc) = response
            .headers()
            .get(reqwest::header::LOCATION)
            .and_then(|v| v.to_str().ok())
        {
            let next = current_url
                .join(loc)
                .map_err(|_| crate::i18n::tr("Invalid page redirect", "Неверный редирект страницы"))?;
            return Ok(HopOutcome::Redirect(next));
        }
    }
    if !response.status().is_success() {
        return Err(format!(
            "{} {}",
            crate::i18n::tr("Page returned HTTP", "Страница вернула HTTP"),
            response.status().as_u16()
        ));
    }
    let mime = response
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("")
        .trim()
        .to_ascii_lowercase();
    let html = mime.starts_with("text/html") || mime.starts_with("application/xhtml+xml");
    if !html && !mime.starts_with("text/plain") && !mime.starts_with("text/markdown") && !mime.is_empty() {
        return Err(crate::i18n::tr("Page did not return HTML or plain text", "Страница не вернула HTML или текст").into());
    }
    let mut buf = Vec::new();
    while let Some(chunk) = tokio::time::timeout(
        deadline
            .checked_duration_since(tokio::time::Instant::now())
            .unwrap_or_else(|| Duration::from_millis(1)),
        response.chunk(),
    )
    .await
    .map_err(|_| crate::i18n::tr("Page read timed out", "Время чтения страницы истекло"))?
    .map_err(|e| e.without_url().to_string())?
    {
        let available = (128 * 1024usize).saturating_sub(buf.len());
        buf.extend_from_slice(&chunk[..available.min(chunk.len())]);
        if available <= chunk.len() {
            break;
        }
    }
    Ok(HopOutcome::Body {
        text: String::from_utf8_lossy(&buf).into_owned(),
        html,
        final_url: current_url.to_string(),
    })
}

#[cfg(test)]
pub(super) async fn read_public_page(url_str: &str, proxy_uri: Option<&str>) -> Result<(String, bool, String), String> {
    let effective_proxy = normalize_validated_proxy_uri(proxy_uri)?;
    let (mut current_url, mut current_domain) = validate_public_https_url(url_str)?;
    let proxy_client = if let Some(proxy) = effective_proxy {
        Some(
            Client::builder()
                .no_proxy()
                .proxy(Proxy::all(&proxy).map_err(|e| e.without_url().to_string())?)
                .timeout(Duration::from_secs(15))
                .redirect(reqwest::redirect::Policy::none())
                .build()
                .map_err(|e| e.without_url().to_string())?,
        )
    } else {
        None
    };
    let deadline = tokio::time::Instant::now() + Duration::from_secs(20);
    for _ in 0..=4u8 {
        match read_public_page_hop(&current_url, &current_domain, proxy_client.as_ref(), deadline).await? {
            HopOutcome::Redirect(next) => {
                let (validated, domain) = validate_public_https_url(next.as_str())?;
                current_url = validated;
                current_domain = domain;
            }
            HopOutcome::Body { text, html, final_url } => return Ok((text, html, final_url)),
        }
    }
    Err(crate::i18n::tr("Too many redirects", "Слишком много редиректов").into())
}

pub(super) async fn agent_image(model: &AiModelEntry, prompt: &str, refs: &[&str]) -> Result<String, String> {
    let client = model_http_client(model, false)?;
    let bytes = if is_openrouter(model) {
        match request_openrouter_image(&client, model, prompt, refs).await {
            Ok((b, _, _)) => b,
            Err((400 | 404 | 405, original)) => request_image_via_chat(&client, model, prompt, refs)
                .await
                .map_err(|(_, chat)| format!("{original} · Chat: {chat}"))?
                .0,
            Err((_, e)) => return Err(e),
        }
    } else if should_use_chat_image_api(model) {
        request_image_via_chat(&client, model, prompt, refs)
            .await
            .map_err(|(_, e)| e)?
            .0
    } else {
        let response = if refs.is_empty() {
            let transport = resolve_ai_transport(model, "agent_image", "images/generations", false)?;
            apply_transport_to_request(
                transport.client.post(&transport.endpoint_url),
                &transport,
                true,
            )
            .json(&json!({"model":model.model_name,"prompt":prompt}))
            .send()
            .await
        } else {
            let transport = resolve_ai_transport(model, "agent_image", "images/edits", false)?;
            let mut form = multipart::Form::new()
                .text("model", model.model_name.clone())
                .text("prompt", prompt.to_string());
            for (index, url) in refs.iter().enumerate() {
                let (mime, data) = url
                    .strip_prefix("data:")
                    .and_then(|v| v.split_once(";base64,"))
                    .ok_or_else(|| crate::i18n::tr("Unsupported reference format", "Формат референса не поддерживается"))?;
                let mime_clean = mime.trim().to_ascii_lowercase();
                if !matches!(mime_clean.as_str(), "image/png" | "image/jpeg" | "image/webp" | "image/gif") {
                    return Err(crate::i18n::tr("Unsupported reference MIME type", "Неподдерживаемый MIME-тип референса").into());
                }
                if data.len() > MAX_AGENT_REF_B64_BYTES {
                    return Err(crate::i18n::tr("Reference image exceeds size limit", "Размер референса превышает лимит").into());
                }
                let bytes = B64
                    .decode(data)
                    .map_err(|_| crate::i18n::tr("Failed to read reference image", "Не удалось прочитать референс"))?;
                let extension = match mime_clean.as_str() {
                    "image/jpeg" => "jpg",
                    "image/webp" => "webp",
                    "image/gif" => "gif",
                    _ => "png",
                };
                let part = multipart::Part::bytes(bytes)
                    .file_name(format!("reference-{index}.{extension}"))
                    .mime_str(&mime_clean)
                    .map_err(|_| crate::i18n::tr("Unsupported reference format", "Формат референса не поддерживается"))?;
                form = form.part(if refs.len() == 1 { "image" } else { "image[]" }, part);
            }
            apply_transport_to_request(
                transport.client.post(&transport.endpoint_url),
                &transport,
                true,
            )
            .multipart(form)
            .send()
            .await
        }
        .map_err(|e| e.without_url().to_string())?;
        let status = response.status();
        let raw_bytes = read_response_bytes_capped(response, MAX_NON_SSE_BODY_BYTES).await?;
        let raw = String::from_utf8_lossy(&raw_bytes).into_owned();
        let body: Value = serde_json::from_str(&raw).unwrap_or(Value::Null);
        if !status.is_success() {
            return Err(format!(
                "HTTP {status}: {}",
                body["error"]["message"]
                    .as_str()
                    .map(String::from)
                    .unwrap_or_else(|| raw.chars().take(240).collect())
            ));
        }
        let image = extract_image_ref_from_chat_json(&body)
            .ok_or_else(|| crate::i18n::tr("Provider did not return an image", "Провайдер не вернул изображение"))?;
        resolve_extracted_image_bytes(&client, &image, model.proxy_uri.as_deref()).await?
    };
    let compressed = tokio::task::spawn_blocking(move || compress_intermediate_image(&bytes, 2048, 92))
        .await
        .map_err(|_| crate::i18n::tr("Failed to process image", "Не удалось обработать изображение").to_string())?;
    if compressed.width == 0 || compressed.height == 0 {
        return Err(crate::i18n::tr("Failed to decode image", "Не удалось декодировать изображение").into());
    }
    Ok(format!(
        "data:{};base64,{}",
        compressed.mime_type,
        B64.encode(compressed.bytes)
    ))
}
