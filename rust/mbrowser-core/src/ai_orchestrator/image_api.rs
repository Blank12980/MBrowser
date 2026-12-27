use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use reqwest::{multipart, Client, Proxy};
use serde_json::{json, Value};
use std::time::Duration;
use super::{AiModelEntry, MAX_BASE64_INPUT_BYTES, MAX_ERROR_BODY_BYTES, MAX_JSON_BODY_BYTES, apply_body_patch, apply_reasoning_effort, apply_transport_to_request, extract_image_ref_from_chat_json, multimodal_content, normalize_validated_proxy_uri, public_ip, read_response_json_capped, read_response_text_capped, resolve_ai_transport, strip_reasoning_params, validate_public_https_url};

pub(super) fn should_use_chat_image_api(active: &AiModelEntry) -> bool {
    active.base_url.to_ascii_lowercase().contains("generativelanguage.googleapis.com")
        || active.model_name.contains('/')
}

pub(super) async fn request_openrouter_image(
    client: &Client,
    model: &AiModelEntry,
    prompt: &str,
    sources: &[&str],
) -> Result<(Vec<u8>, u32, u32), (u16, String)> {
    let mut payload = json!({
        "model": model.model_name,
        "prompt": prompt,
        "response_format": "url"
    });
    if !sources.is_empty() {
        payload["input_references"] = json!(sources.iter().map(|url|
            json!({"type":"image_url", "image_url":{"url":url}})
        ).collect::<Vec<_>>());
    }
    if let Some(provider) = model.preferred_sub_provider.as_deref().filter(|value| !value.trim().is_empty()) {
        payload["provider"] = json!({ "order": [provider], "allow_fallbacks": true });
    }
    let transport = resolve_ai_transport(model, "image_generate", "images", false)
        .map_err(|e| (0, e))?;
    let response = apply_transport_to_request(
        transport.client.post(&transport.endpoint_url),
        &transport,
        true,
    )
    .json(&payload)
    .send()
    .await
    .map_err(|error| (0, error.without_url().to_string()))?;
    let status = response.status();
    let data = read_response_text_capped(response, MAX_JSON_BODY_BYTES)
        .await
        .map_err(|error| (status.as_u16(), error))?;
    if !status.is_success() {
        return Err((status.as_u16(), format!("HTTP {status}: {}", data.chars().take(400).collect::<String>())));
    }
    let value: Value = serde_json::from_str(&data).map_err(|error| (status.as_u16(), error.to_string()))?;
    let reference = extract_image_ref_from_chat_json(&value)
        .ok_or_else(|| (status.as_u16(), crate::i18n::tr("OpenRouter did not return an image", "OpenRouter не вернул изображение").to_string()))?;
    let bytes = resolve_extracted_image_bytes(client, &reference, transport.effective_proxy_uri.as_deref())
        .await
        .map_err(|error| (status.as_u16(), error))?;
    let input = value["usage"]["input_tokens"]
        .as_u64()
        .map(|n| u32::try_from(n).unwrap_or(u32::MAX))
        .unwrap_or(0);
    let output = value["usage"]["output_tokens"]
        .as_u64()
        .map(|n| u32::try_from(n).unwrap_or(u32::MAX))
        .unwrap_or(0);
    Ok((bytes, input, output))
}

pub(super) async fn resolve_extracted_image_bytes(
    _client: &Client,
    ref_str: &str,
    proxy_uri: Option<&str>,
) -> Result<Vec<u8>, String> {
    const MAX_EXTRACTED_IMAGE_BYTES: usize = 16 * 1024 * 1024;
    let trimmed = ref_str.trim();
    if trimmed.starts_with("data:") {
        if let Some((_, b64_part)) = trimmed.split_once("base64,") {
            let b64_trimmed = b64_part.trim();
            if b64_trimmed.len() > MAX_BASE64_INPUT_BYTES {
                return Err("Base64 image data exceeds limit".to_string());
            }
            return B64
                .decode(b64_trimmed)
                .map_err(|e| format!("Invalid base64 image data: {e}"));
        }
    }
    if trimmed.starts_with("http://") || trimmed.starts_with("https://") {
        let (parsed_url, domain) = validate_public_https_url(trimmed)?;
        let effective_proxy = normalize_validated_proxy_uri(proxy_uri)?;
        let bounded_client = if let Some(proxy) = effective_proxy {
            Client::builder()
                .no_proxy()
                .proxy(Proxy::all(&proxy).map_err(|e| e.without_url().to_string())?)
                .redirect(reqwest::redirect::Policy::none())
                .timeout(Duration::from_secs(20))
                .build()
                .map_err(|e| e.without_url().to_string())?
        } else {
            let addrs: Vec<_> = tokio::net::lookup_host((domain.as_str(), 443))
                .await
                .map_err(|_| crate::i18n::tr("Failed to resolve image address", "Не удалось разрешить адрес изображения").to_string())?
                .collect();
            if addrs.is_empty() || addrs.iter().any(|addr| !public_ip(addr.ip())) {
                return Err(crate::i18n::tr("Image address is not public", "Адрес изображения не является публичным").to_string());
            }
            Client::builder()
                .no_proxy()
                .resolve_to_addrs(&domain, &addrs)
                .redirect(reqwest::redirect::Policy::none())
                .timeout(Duration::from_secs(20))
                .build()
                .map_err(|e| e.without_url().to_string())?
        };
        let mut resp = bounded_client
            .get(parsed_url)
            .send()
            .await
            .map_err(|e| format!("Failed downloading generated image URL: {}", e.without_url()))?;
        if !resp.status().is_success() {
            return Err(format!("Generated image URL HTTP {}", resp.status()));
        }
        if resp.content_length().is_some_and(|len| len > MAX_EXTRACTED_IMAGE_BYTES as u64) {
            return Err("Generated image exceeds 16 MiB limit".to_string());
        }
        let mut out = Vec::new();
        while let Some(chunk) = resp
            .chunk()
            .await
            .map_err(|e| format!("Failed reading generated image bytes: {}", e.without_url()))?
        {
            if out.len().saturating_add(chunk.len()) > MAX_EXTRACTED_IMAGE_BYTES {
                return Err("Generated image exceeds 16 MiB limit".to_string());
            }
            out.extend_from_slice(&chunk);
        }
        return Ok(out);
    }
    if trimmed.len() > MAX_BASE64_INPUT_BYTES {
        return Err("Base64 image data exceeds limit".to_string());
    }
    B64.decode(trimmed)
        .map_err(|_| "Response did not contain decodable image bytes".to_string())
}

pub(super) async fn request_image_via_chat(
    client: &Client,
    active: &AiModelEntry,
    prompt: &str,
    sources: &[&str],
) -> Result<(Vec<u8>, u32, u32), (u16, String)> {
    let transport = resolve_ai_transport(active, "image_generate", "chat/completions", false)
        .map_err(|e| (0u16, e))?;
    let content = multimodal_content(prompt, sources);
    let mut body = json!({
        "model": active.model_name,
        "modalities": ["image", "text"],
        "messages": [{"role": "user", "content": content}]
    });
    if let Some(sub) = active
        .preferred_sub_provider
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        body["provider"] = json!({ "order": [sub], "allow_fallbacks": true });
    }
    let applied_reasoning = apply_reasoning_effort(&mut body, active);
    apply_body_patch(&mut body, &transport);

    let mut resp = apply_transport_to_request(
        transport.client.post(&transport.endpoint_url),
        &transport,
        true,
    )
    .json(&body)
    .send()
    .await
    .map_err(|e| (0u16, e.without_url().to_string()))?;
    if applied_reasoning && matches!(resp.status().as_u16(), 400 | 422) {
        strip_reasoning_params(&mut body);
        resp = apply_transport_to_request(
            transport.client.post(&transport.endpoint_url),
            &transport,
            true,
        )
        .json(&body)
        .send()
        .await
        .map_err(|e| (0u16, e.without_url().to_string()))?;
    }

    let status_u16 = resp.status().as_u16();
    if !resp.status().is_success() {
        let err_body = read_response_text_capped(resp, MAX_ERROR_BODY_BYTES)
            .await
            .unwrap_or_default();
        return Err((
            status_u16,
            format!("HTTP {}: {}", status_u16, err_body.chars().take(200).collect::<String>()),
        ));
    }

    let val: Value = read_response_json_capped(resp, MAX_JSON_BODY_BYTES)
        .await
        .map_err(|e| (0u16, e))?;
    let in_tok = val["usage"]["prompt_tokens"]
        .as_u64()
        .map(|n| u32::try_from(n).unwrap_or(u32::MAX))
        .unwrap_or(0);
    let out_tok = val["usage"]["completion_tokens"]
        .as_u64()
        .map(|n| u32::try_from(n).unwrap_or(u32::MAX))
        .unwrap_or(0);
    let img_ref = extract_image_ref_from_chat_json(&val).ok_or_else(|| {
        (
            200u16,
            crate::i18n::tr(
                "Model did not return a generated image",
                "Модель не вернула сгенерированное изображение в ответе",
            ).to_string(),
        )
    })?;
    let bytes = resolve_extracted_image_bytes(client, &img_ref, transport.effective_proxy_uri.as_deref())
        .await
        .map_err(|e| (200u16, e))?;
    Ok((bytes, in_tok, out_tok))
}

pub(super) async fn request_image_via_edits(
    client: &Client,
    active: &AiModelEntry,
    prompt: &str,
    pre_comp_bytes: &[u8],
    pre_mime: &str,
) -> Result<(Vec<u8>, u32, u32), (u16, String)> {
    let transport = resolve_ai_transport(active, "image_generate", "images/edits", false)
        .map_err(|e| (0u16, e))?;
    let filename = match pre_mime {
        "image/jpeg" => "input.jpg",
        "image/png" => "input.png",
        "image/webp" => "input.webp",
        _ => "input",
    };
    let part = multipart::Part::bytes(pre_comp_bytes.to_vec())
        .file_name(filename)
        .mime_str(pre_mime)
        .unwrap_or_else(|_| multipart::Part::bytes(pre_comp_bytes.to_vec()));
    let form = multipart::Form::new()
        .text("model", active.model_name.clone())
        .text("prompt", prompt.to_string())
        .text("response_format", "b64_json")
        .part("image", part);
    let resp = apply_transport_to_request(
        transport.client.post(&transport.endpoint_url),
        &transport,
        true,
    )
    .multipart(form)
    .send()
    .await
    .map_err(|e| (0u16, e.without_url().to_string()))?;

    let status_u16 = resp.status().as_u16();
    if !resp.status().is_success() {
        let err_body = read_response_text_capped(resp, MAX_ERROR_BODY_BYTES)
            .await
            .unwrap_or_default();
        return Err((
            status_u16,
            format!("HTTP {}: {}", status_u16, err_body.chars().take(200).collect::<String>()),
        ));
    }

    let val: Value = read_response_json_capped(resp, MAX_JSON_BODY_BYTES)
        .await
        .map_err(|e| (0u16, e))?;
    let img_ref = extract_image_ref_from_chat_json(&val)
        .ok_or_else(|| (200u16, crate::i18n::tr("API did not return data[0].b64_json or url", "API не вернул data[0].b64_json или url").to_string()))?;
    let bytes = resolve_extracted_image_bytes(client, &img_ref, transport.effective_proxy_uri.as_deref())
        .await
        .map_err(|e| (200u16, e))?;
    Ok((bytes, 0, 0))
}
