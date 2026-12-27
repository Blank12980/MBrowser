use serde_json::{json, Value};
use super::{AiModelEntry, is_openrouter};

pub fn extract_json_object(raw: &str) -> Option<Value> {
    let trimmed = raw.trim();
    if let Ok(v) = serde_json::from_str::<Value>(trimmed) {
        if v.is_object() {
            return Some(v);
        }
    }
    if let (Some(start), Some(end)) = (trimmed.find('{'), trimmed.rfind('}')) {
        if end > start {
            if let Ok(v) = serde_json::from_str::<Value>(&trimmed[start..=end]) {
                if v.is_object() {
                    return Some(v);
                }
            }
        }
    }
    None
}

pub fn extract_image_ref_from_chat_json(val: &Value) -> Option<String> {
    let msg = &val["choices"][0]["message"];
    if let Some(images) = msg["images"].as_array() {
        for img in images {
            for candidate in [
                img["image_url"]["url"].as_str(),
                img["imageUrl"]["url"].as_str(),
                img["url"].as_str(),
                img["b64_json"].as_str(),
            ] {
                if let Some(s) = candidate.filter(|s| !s.trim().is_empty()) {
                    return Some(s.to_string());
                }
            }
        }
    }
    if let Some(arr) = msg["content"].as_array() {
        for part in arr {
            for candidate in [
                part["image_url"]["url"].as_str(),
                part["imageUrl"]["url"].as_str(),
                part["url"].as_str(),
                part["b64_json"].as_str(),
            ] {
                if let Some(s) = candidate.filter(|s| !s.trim().is_empty()) {
                    return Some(s.to_string());
                }
            }
            if let Some(b64) = part["inline_data"]["data"].as_str().filter(|s| !s.is_empty()) {
                let mime = part["inline_data"]["mime_type"].as_str().unwrap_or("image/png");
                return Some(format!("data:{mime};base64,{b64}"));
            }
        }
    }
    if let Some(s) = msg["content"].as_str() {
        if let Some(idx) = s.find("data:image/") {
            let tail = &s[idx..];
            let end = tail
                .find(|c: char| c.is_whitespace() || c == ')' || c == '"' || c == '\'')
                .unwrap_or(tail.len());
            return Some(tail[..end].to_string());
        }
    }
    if let Some(b64) = val["data"][0]["b64_json"].as_str().filter(|s| !s.is_empty()) {
        return Some(b64.to_string());
    }
    if let Some(u) = val["data"][0]["url"].as_str().filter(|s| !s.is_empty()) {
        return Some(u.to_string());
    }
    None
}

pub fn model_supports_reasoning(model: &AiModelEntry) -> bool {
    if model.role == "asr" || model.role == "tts" || model.model_name.trim().is_empty() {
        return false;
    }
    let full = model.model_name.trim().to_ascii_lowercase();
    let slug = full.rsplit('/').next().unwrap_or(&full);
    if ["whisper", "tts", "dall-e", "flux", "imagen", "embedding", "moderation"]
        .iter()
        .any(|kw| slug.contains(kw))
    {
        return false;
    }
    slug == "o1"
        || slug.starts_with("o1-")
        || slug == "o3"
        || slug.starts_with("o3-")
        || slug == "o4"
        || slug.starts_with("o4-")
        || slug == "gpt-5"
        || slug.starts_with("gpt-5-")
        || slug.starts_with("gpt-5.")
        || slug.contains("codex")
        || slug.starts_with("gemini-2.5")
        || slug.starts_with("gemini-3")
        || slug.starts_with("gemini-4")
        || slug.contains("thinking")
        || slug.contains("claude-3-7")
        || slug.contains("claude-3.7")
        || slug.contains("claude-4")
        || slug.contains("claude-sonnet-4")
        || slug.contains("claude-opus-4")
        || slug.contains("claude-haiku-4")
        || slug.contains("deepseek-r1")
        || slug.contains("deepseek-r2")
        || slug.contains("deepseek-reasoner")
        || slug.contains("deepseek-v3.1")
        || slug.contains("deepseek-v3.2")
        || slug.contains("qwq")
        || slug.starts_with("qwen3")
        || slug.contains("grok-3-mini")
        || slug.contains("grok-4")
        || slug.contains("kimi-k2-thinking")
        || slug.starts_with("glm-4.5")
        || slug.starts_with("glm-4.6")
        || slug.starts_with("glm-4.7")
        || slug.starts_with("glm-5")
        || slug.starts_with("minimax-m1")
        || slug.starts_with("minimax-m2")
        || slug.contains("reasoner")
        || slug.contains("reasoning")
        || slug.contains("think")
}

fn is_openai_fixed_temperature_reasoning(model_name: &str) -> bool {
    let full = model_name.trim().to_ascii_lowercase();
    let slug = full.rsplit('/').next().unwrap_or(&full);
    slug == "o1"
        || slug.starts_with("o1-")
        || slug == "o3"
        || slug.starts_with("o3-")
        || slug == "o4"
        || slug.starts_with("o4-")
        || slug == "gpt-5"
        || slug.starts_with("gpt-5-")
        || slug.starts_with("gpt-5.")
}

pub fn apply_reasoning_effort(body: &mut Value, model: &AiModelEntry) -> bool {
    if !model_supports_reasoning(model) {
        return false;
    }
    let effort = model
        .reasoning_effort
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("low")
        .to_ascii_lowercase();
    if effort == "auto" {
        return false;
    }
    let normalized = match effort.as_str() {
        "low" | "medium" | "high" | "none" | "minimal" => effort.as_str(),
        _ => "low",
    };
    if is_openrouter(model) {
        if normalized == "none" {
            body["reasoning"] = json!({ "enabled": false });
        } else {
            body["reasoning"] = json!({ "effort": normalized });
        }
    } else {
        body["reasoning_effort"] = json!(normalized);
        if is_openai_fixed_temperature_reasoning(&model.model_name) {
            if let Some(obj) = body.as_object_mut() {
                obj.remove("temperature");
            }
        }
    }
    true
}

pub(super) fn strip_reasoning_params(body: &mut Value) {
    if let Some(obj) = body.as_object_mut() {
        obj.remove("reasoning");
        obj.remove("reasoning_effort");
    }
}

pub(super) fn extract_reasoning_text(msg: &Value) -> String {
    for key in ["reasoning_content", "reasoning"] {
        if let Some(s) = msg[key].as_str().map(str::trim).filter(|s| !s.is_empty()) {
            return s.to_string();
        }
    }
    if let Some(arr) = msg["reasoning_details"].as_array() {
        let joined: Vec<&str> = arr
            .iter()
            .filter_map(|item| {
                item["text"]
                    .as_str()
                    .or_else(|| item["summary"].as_str())
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
            })
            .collect();
        if !joined.is_empty() {
            return joined.join("\n");
        }
    }
    String::new()
}


pub(super) fn multimodal_content(text: &str, images: &[&str]) -> Value {
    if images.is_empty() {
        return json!(text);
    }
    let mut parts = vec![json!({"type":"text", "text":text})];
    parts.extend(images.iter().map(|url| json!({"type":"image_url", "image_url":{"url":url}})));
    json!(parts)
}
