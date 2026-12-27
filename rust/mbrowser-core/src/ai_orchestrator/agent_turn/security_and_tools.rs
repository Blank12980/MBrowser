use super::super::*;
use serde_json::{json, Value};
use std::future::Future;
use std::time::Duration;
use super::{STOPPED, Sink};

fn neutralize_untrusted_tags(input: &str) -> String {
    const PREFIX: &[u8] = b"untrusted_";
    let bytes = input.as_bytes();
    let mut out = String::with_capacity(input.len());
    let mut i = 0usize;
    let mut chunk_start = 0usize;
    while i < bytes.len() {
        if bytes[i] == b'<' {
            let mut j = i + 1;
            while j < bytes.len() && bytes[j].is_ascii_whitespace() {
                j += 1;
            }
            if j < bytes.len() && bytes[j] == b'/' {
                j += 1;
                while j < bytes.len() && bytes[j].is_ascii_whitespace() {
                    j += 1;
                }
            }
            if j + PREFIX.len() <= bytes.len()
                && bytes[j..j + PREFIX.len()].eq_ignore_ascii_case(PREFIX)
            {
                out.push_str(&input[chunk_start..j]);
                out.push_str("stripped_");
                i = j + PREFIX.len();
                chunk_start = i;
                continue;
            }
        }
        i += 1;
    }
    out.push_str(&input[chunk_start..]);
    out
}

pub(super) fn wrap_untrusted(tag: &str, nonce: &str, raw: &str) -> String {
    let redacted = redact_secrets(raw);
    let stripped_nonce = redacted.replace(nonce, "[STRIPPED]");
    let safe_body = neutralize_untrusted_tags(&stripped_nonce);
    format!("<{tag} nonce=\"{nonce}\">\n{safe_body}\n</{tag}>")
}

pub(super) struct TurnSecurityState {
    pub(super) nonce: String,
    pub(super) has_private_context: bool,
    pub(super) has_untrusted_content: bool,
    pub(super) search_result_urls: Vec<String>,
}

impl TurnSecurityState {
    pub(super) fn dual_zone_tainted(&self) -> bool {
        self.has_private_context && self.has_untrusted_content
    }
}

fn looks_high_entropy_segment(seg: &str) -> bool {
    if seg.is_empty() {
        return false;
    }
    let len = seg.len();
    let digits = seg.bytes().filter(|b| b.is_ascii_digit()).count();
    let alpha = seg.bytes().filter(|b| b.is_ascii_alphabetic()).count();
    let upper = seg.bytes().filter(|b| b.is_ascii_uppercase()).count();
    let lower = seg.bytes().filter(|b| b.is_ascii_lowercase()).count();
    let is_hex = len >= 20 && seg.bytes().all(|b| b.is_ascii_hexdigit());
    let is_base32_like = len >= 20
        && seg
            .bytes()
            .all(|b| b.is_ascii_uppercase() || (b'2'..=b'7').contains(&b) || b == b'=');
    let is_pure_digit = digits == len && len >= 14;
    let is_mixed_long = len >= 20 && alpha > 0 && digits > 0;
    let is_b64_like = len >= 24 && ((upper > 0 && lower > 0) || seg.contains(['+', '_', '=', '-']));
    is_hex || is_base32_like || is_pure_digit || is_mixed_long || is_b64_like
}

pub(super) fn is_high_entropy_or_long_query(url: &reqwest::Url) -> bool {
    if let Some(q) = url.query() {
        if q.len() > 128 {
            return true;
        }
        let mut total_val_len = 0usize;
        for pair in q.split('&') {
            let (_, val) = pair.split_once('=').unwrap_or(("", pair));
            total_val_len = total_val_len.saturating_add(val.len());
            if looks_high_entropy_segment(val) {
                return true;
            }
        }
        if total_val_len > 64 {
            return true;
        }
    }
    if let Some(mut segments) = url.path_segments() {
        if segments.any(|seg| seg.len() >= 24 && looks_high_entropy_segment(seg)) {
            return true;
        }
    }
    if let Some(host) = url.host_str() {
        let labels: Vec<&str> = host.trim_end_matches('.').split('.').collect();
        if labels.len() > 2 {
            let sub_labels = &labels[..labels.len() - 2];
            if sub_labels
                .iter()
                .any(|label| label.len() >= 14 && looks_high_entropy_segment(label))
            {
                return true;
            }
        }
    }
    false
}

fn prompt_explicitly_mentions_url(prompt: &str, url_str: &str) -> bool {
    const NEGATIONS: &[&str] = &[
        "don't",
        "dont",
        "do not",
        "never",
        "avoid",
        "ignore",
        "block",
        "not ",
        "не ",
        "никогда",
        "запрещ",
    ];
    let trim_chars = ['(', ')', '[', ']', '{', '}', '<', '>', '"', '\'', ',', ';'];
    let mut byte_cursor = 0usize;
    for raw_tok in prompt.split_whitespace() {
        let rel = prompt[byte_cursor..].find(raw_tok).unwrap_or(0);
        let tok_start = byte_cursor + rel;
        byte_cursor = tok_start + raw_tok.len();
        let cleaned = raw_tok
            .trim_start_matches(trim_chars)
            .trim_end_matches(['.', '!', '?', ')', ']', '}', '>', '"', '\'', ',', ';']);
        if cleaned == url_str {
            let mut lookback = tok_start.saturating_sub(48);
            while lookback > 0 && !prompt.is_char_boundary(lookback) {
                lookback -= 1;
            }
            let prefix_lower = prompt[lookback..tok_start].to_lowercase();
            let negated = NEGATIONS.iter().any(|neg| prefix_lower.contains(neg));
            if !negated {
                return true;
            }
        }
    }
    false
}

pub(super) fn should_confirm_fetch(prompt: &str, url_str: &str, parsed: &reqwest::Url, sec: &TurnSecurityState) -> bool {
    if !sec.dual_zone_tainted() {
        return false;
    }
    let verbatim_in_prompt = prompt_explicitly_mentions_url(prompt, url_str);
    let in_search_results = sec.search_result_urls.iter().any(|u| u == url_str);
    !verbatim_in_prompt && !in_search_results || is_high_entropy_or_long_query(parsed)
}

pub(super) fn should_confirm_fetch_for_route(
    prompt: &str,
    url_str: &str,
    parsed: &reqwest::Url,
    sec: &TurnSecurityState,
    is_proxied: bool,
) -> bool {
    is_proxied || should_confirm_fetch(prompt, url_str, parsed, sec)
}

pub(super) fn emit(sink: &mut Sink<'_>, event: Value) -> Result<Value, String> {
    sink(event).ok_or_else(|| STOPPED.into())
}

pub(super) async fn live<T>(future: impl Future<Output = T>, sink: &mut Sink<'_>) -> Result<T, String> {
    let mut future = std::pin::pin!(future);
    loop {
        match tokio::time::timeout(Duration::from_millis(350), future.as_mut()).await {
            Ok(value) => return Ok(value),
            Err(_) => {
                emit(sink, json!({"kind":"heartbeat"}))?;
            }
        }
    }
}

fn declaration(name: &str, description: &str, properties: Value, required: &[&str]) -> Value {
    json!({"type":"function", "function":{"name":name,"description":description,"parameters":{
        "type":"object","properties":properties,"required":required,"additionalProperties":false
    }}})
}

pub(super) fn client_web_tools() -> Vec<Value> {
    vec![
        declaration(
            "search_web",
            "Search DuckDuckGo for independent public sources.",
            json!({"query":{"type":"string"}}),
            &["query"],
        ),
        declaration(
            "read_public_page",
            "Extract readable text from a public HTTPS page.",
            json!({"url":{"type":"string"}}),
            &["url"],
        ),
    ]
}

pub(super) fn tool_definitions(
    req: &AgentRequestPayload,
    model: &AiModelEntry,
    mode: &str,
    disable_server_web_tools: bool,
) -> Vec<Value> {
    let mut tools = vec![
        declaration(
            "get_browser_settings",
            "Read browser appearance, search engine, and interaction settings.",
            json!({}),
            &[],
        ),
        declaration(
            "set_browser_setting",
            "Propose one browser setting change for the user's confirmation.",
            json!({
                "setting":{
                    "type":"string",
                    "enum":["theme","autoHideChrome","chromePinned","keyboardOverlaysContent","addressSearchEngine","homeSearchEngine","readerTheme"]
                },
                "value":{
                    "type":"string",
                    "description":"system|light|dark|light_high_contrast|dark_high_contrast for theme; true|false for toggles; engine id (duckduckgo,yandex,google,bing) for search engines; paper|sepia|slate|ink for readerTheme"
                }
            }),
            &["setting", "value"],
        ),
        declaration(
            "read_current_page",
            "Read text of the current page if the user enabled its context.",
            json!({}),
            &[],
        ),
        declaration(
            "inspect_page_dom",
            "Inspect HTML/CSS structure, tag hierarchy, IDs, classes, and headings of the current page.",
            json!({}),
            &[],
        ),
    ];
    if mode == "modify_code" {
        tools.push(declaration(
            "propose_page_patch",
            "Propose a declarative visual modification (CSS, banner, or DOM operations) for the current page for user approval.",
            json!({
                "explanation": {"type": "string"},
                "css": {"type": "string"},
                "banner": {"type": "string"},
                "dom_ops": {
                    "type": "array",
                    "items": {
                        "type": "object",
                        "properties": {
                            "action": {"type": "string", "enum": ["hide", "remove", "set_text", "set_style", "insert_html"]},
                            "selector": {"type": "string"},
                            "value": {"type": "string"},
                            "position": {"type": "string"}
                        },
                        "required": ["action", "selector"]
                    }
                }
            }),
            &["explanation"],
        ));
    }
    if is_openrouter(model) && !disable_server_web_tools {
        tools.extend([
            json!({"type":"openrouter:web_search","parameters":{"max_results":4,"max_total_results":8}}),
            json!({"type":"openrouter:web_fetch","parameters":{"engine":"openrouter","max_content_tokens":4000}}),
        ]);
    } else {
        tools.extend(client_web_tools());
    }
    if req.image_model.is_some() {
        tools.push(declaration("generate_image", "Generate or edit an image after approval. References start at 1. Omit reference_indices to use all attached images. An empty array generates without references.",
            json!({"prompt":{"type":"string"},"reference_indices":{"type":"array","items":{"type":"integer"}}}),
            &["prompt"]));
    }
    if let Some(pm) = crate::plugin_system::active_plugin_manager() {
        let page_host = reqwest::Url::parse(&req.page_url)
            .ok()
            .and_then(|u| u.host_str().map(str::to_owned))
            .unwrap_or_default();
        let tools_list = pm.dispatch_ai_list_tools(&mbrowser_plugin_sdk::AiListToolsEvent {
            mode: mode.to_string(),
            page_host,
            is_incognito: req.is_incognito,
            is_offline: false,
        });
        for desc in tools_list {
            tools.push(json!({
                "type": "function",
                "function": {
                    "name": desc.qualified_name,
                    "description": format!("[Plugin] {}", desc.decl.description),
                    "parameters": desc.decl.parameters_schema,
                }
            }));
        }
    }
    tools
}
