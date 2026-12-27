use mbrowser_plugin_sdk::{HostCommand, PageActionBundle, PluginCapability, PluginHookKind};
use std::collections::BTreeSet;

const MAX_DECLARATIVE_CSS_BYTES: usize = 64 * 1024;
const MAX_TOAST_CHARS: usize = 240;

/// Returns true if the granted capability set permits executing `hook`.
pub fn caps_allow_hook(granted: &BTreeSet<PluginCapability>, hook: PluginHookKind) -> bool {
    let required = hook.required_capabilities();
    if required.is_empty() {
        return true;
    }
    if hook.requires_all_capabilities() {
        required.iter().all(|c| granted.contains(c))
    } else {
        required.iter().any(|c| granted.contains(c))
    }
}

fn contains_func_call_ci(lower: &str, name: &str) -> bool {
    let mut rest = lower;
    while let Some(pos) = rest.find(name) {
        let before_ok = pos == 0
            || !rest.as_bytes()[pos - 1].is_ascii_alphanumeric()
                && rest.as_bytes()[pos - 1] != b'-'
                && rest.as_bytes()[pos - 1] != b'_';
        let after = &rest[pos + name.len()..];
        if before_ok && after.trim_start().starts_with('(') {
            return true;
        }
        rest = after;
    }
    false
}

/// Validates declarative CSS against external loads, escapes, and style tag breakouts.
pub fn is_safe_declarative_css(css: &str) -> bool {
    if css.len() > MAX_DECLARATIVE_CSS_BYTES {
        return false;
    }
    if css.contains(['\0', '\\']) {
        return false;
    }
    let lower = css.to_ascii_lowercase();
    if lower.contains("@import")
        || lower.contains("javascript:")
        || lower.contains("vbscript:")
        || lower.contains("behavior:")
        || lower.contains("-moz-binding")
        || lower.contains("</style")
        || lower.contains("<style")
    {
        return false;
    }
    !contains_func_call_ci(&lower, "url")
        && !contains_func_call_ci(&lower, "image-set")
        && !contains_func_call_ci(&lower, "expression")
}

/// Sanitizes a DOM patch bundle against the plugin's granted capabilities.
pub fn filter_dom_patch(granted: &BTreeSet<PluginCapability>, patch: &mut PageActionBundle) {
    let can_write = granted.contains(&PluginCapability::DomWrite);
    let can_js = granted.contains(&PluginCapability::DomJs);
    if !can_write {
        patch.css.clear();
        patch.banner.clear();
        patch.dom_ops_json.clear();
    } else if !patch.css.is_empty() && !is_safe_declarative_css(&patch.css) {
        patch.css.clear();
    }
    if !can_js {
        patch.js.clear();
        patch.js_owner_plugin_id = None;
    }
    patch.commands = filter_commands(granted, std::mem::take(&mut patch.commands));
}

pub fn sanitize_download_filename(raw: &str) -> Option<String> {
    let leaf = raw.rsplit(['/', '\\']).next().unwrap_or("").trim();
    let cleaned: String = leaf
        .chars()
        .filter(|c| !c.is_control() && !matches!(*c, ':' | '*' | '?' | '"' | '<' | '>' | '|'))
        .take(128)
        .collect();
    let trimmed = cleaned.trim().trim_matches('.');
    if trimmed.is_empty() || trimmed == "." || trimmed == ".." {
        None
    } else {
        Some(trimmed.to_string())
    }
}

/// Strips any `HostCommand` that is not authorized by `granted`.
pub fn filter_commands(
    granted: &BTreeSet<PluginCapability>,
    commands: Vec<HostCommand>,
) -> Vec<HostCommand> {
    let has_ui = granted.contains(&PluginCapability::UiMenu)
        || granted.contains(&PluginCapability::UiWidgets)
        || granted.contains(&PluginCapability::UiSettings);
    commands
        .into_iter()
        .filter_map(|cmd| match cmd {
            HostCommand::ShowToast { message, tone } => {
                if !has_ui {
                    return None;
                }
                let clean_msg: String = message
                    .chars()
                    .filter(|c| !c.is_control())
                    .take(MAX_TOAST_CHARS)
                    .collect();
                let trimmed = clean_msg.trim().to_string();
                (!trimmed.is_empty()).then_some(HostCommand::ShowToast {
                    message: trimmed,
                    tone,
                })
            }
            HostCommand::OpenTab { url, incognito } => {
                (granted.contains(&PluginCapability::TabsWrite) && is_safe_http_redirect(&url))
                    .then_some(HostCommand::OpenTab { url, incognito })
            }
            HostCommand::NavigateTab {
                tab_id,
                url,
                replace_history,
            } => (granted.contains(&PluginCapability::TabsWrite) && is_safe_http_redirect(&url))
                .then_some(HostCommand::NavigateTab {
                    tab_id,
                    url,
                    replace_history,
                }),
            HostCommand::CloseTab { .. } | HostCommand::ReloadTab { .. } => {
                granted.contains(&PluginCapability::TabsWrite).then_some(cmd)
            }
            HostCommand::AddBookmark {
                title,
                url,
                folder,
            } => (granted.contains(&PluginCapability::BookmarksWrite)
                && is_safe_http_redirect(&url))
            .then_some(HostCommand::AddBookmark {
                title,
                url,
                folder,
            }),
            HostCommand::RemoveBookmark { .. } => granted
                .contains(&PluginCapability::BookmarksWrite)
                .then_some(cmd),
            HostCommand::InjectDomPatch {
                tab_id,
                css,
                banner,
                dom_ops_json,
                js,
            } => {
                let can_write = granted.contains(&PluginCapability::DomWrite);
                let can_js = granted.contains(&PluginCapability::DomJs);
                let clean_css = if can_write && is_safe_declarative_css(&css) {
                    css
                } else {
                    String::new()
                };
                let clean_banner = if can_write { banner } else { String::new() };
                let clean_ops = if can_write {
                    dom_ops_json
                } else {
                    String::new()
                };
                let clean_js = if can_js { js } else { String::new() };
                if clean_css.is_empty()
                    && clean_banner.is_empty()
                    && clean_ops.is_empty()
                    && clean_js.is_empty()
                {
                    None
                } else {
                    Some(HostCommand::InjectDomPatch {
                        tab_id,
                        css: clean_css,
                        banner: clean_banner,
                        dom_ops_json: clean_ops,
                        js: clean_js,
                    })
                }
            }
            HostCommand::UpdateSetting { .. } | HostCommand::SetSiteZoom { .. } => granted
                .contains(&PluginCapability::SettingsWrite)
                .then_some(cmd),
            HostCommand::AddAdblockRules { .. } => granted
                .contains(&PluginCapability::AdblockOverride)
                .then_some(cmd),
            HostCommand::TriggerTranslatePage { .. } => granted
                .contains(&PluginCapability::TranslationHooks)
                .then_some(cmd),
            HostCommand::ToggleReaderMode => granted
                .contains(&PluginCapability::DocumentsHooks)
                .then_some(cmd),
            HostCommand::StartDownload { url, filename_hint } => {
                if !granted.contains(&PluginCapability::DownloadsIntercept)
                    || !is_safe_http_redirect(&url)
                {
                    return None;
                }
                let clean_hint = sanitize_download_filename(&filename_hint).unwrap_or_default();
                Some(HostCommand::StartDownload {
                    url,
                    filename_hint: clean_hint,
                })
            }
        })
        .collect()
}

fn is_rfc9110_tchar(b: u8) -> bool {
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
}

pub fn sanitize_header_name(name: &str) -> Option<String> {
    let trimmed = name.trim();
    if trimmed.is_empty() || trimmed.len() > 128 {
        return None;
    }
    if !trimmed.bytes().all(is_rfc9110_tchar) {
        return None;
    }
    let lower = trimmed.to_ascii_lowercase();
    if lower.starts_with("access-control-") || lower.starts_with("sec-") {
        return None;
    }
    if matches!(
        lower.as_str(),
        "host"
            | "content-length"
            | "connection"
            | "keep-alive"
            | "transfer-encoding"
            | "te"
            | "trailer"
            | "upgrade"
            | "proxy-authorization"
            | "proxy-connection"
            | "proxy-authenticate"
            | "www-authenticate"
            | "authorization"
            | "cookie"
            | "cookie2"
            | "set-cookie"
            | "set-cookie2"
            | "origin"
            | "referer"
            | "dnt"
            | "content-security-policy"
            | "content-security-policy-report-only"
            | "strict-transport-security"
            | "x-frame-options"
            | "x-content-type-options"
            | "location"
            | "refresh"
            | "content-type"
            | "content-encoding"
            | "x-mb-archive-token"
            | "x-mb-archive-referer"
    ) {
        return None;
    }
    Some(trimmed.to_string())
}

pub fn sanitize_header_value(val: &str) -> Option<String> {
    let trimmed = val.trim();
    if trimmed.len() > 2048 {
        return None;
    }
    if trimmed
        .bytes()
        .any(|b| (b < 0x20 && b != b'\t') || b >= 0x7F)
    {
        return None;
    }
    Some(trimmed.to_string())
}

pub fn is_safe_http_redirect(url_str: &str) -> bool {
    let trimmed = url_str.trim();
    if trimmed.is_empty() || trimmed.chars().any(char::is_control) {
        return false;
    }
    let Ok(parsed) = url::Url::parse(trimmed) else {
        return false;
    };
    if !matches!(parsed.scheme(), "http" | "https") {
        return false;
    }
    if !parsed.username().is_empty() || parsed.password().is_some() {
        return false;
    }
    let Some(host) = parsed.host_str() else {
        return false;
    };
    !super::wasm_runtime::is_disallowed_fetch_host(host)
}
