fn is_preceded_by_auth_header(input: &str, idx: usize) -> bool {
    let mut end = idx;
    let bytes = input.as_bytes();
    while end > 0 && matches!(bytes[end - 1], b' ' | b'\t') {
        end -= 1;
    }
    let header = b"authorization:";
    end >= header.len() && bytes[end - header.len()..end].eq_ignore_ascii_case(header)
}

fn looks_like_basic_credential(token: &str) -> bool {
    if token.len() < 12 {
        return false;
    }
    let has_digit = token.bytes().any(|b| b.is_ascii_digit());
    let has_b64_punct = token.bytes().any(|b| matches!(b, b'+' | b'/' | b'=' | b'_' | b'-'));
    let has_upper = token.bytes().any(|b| b.is_ascii_uppercase());
    let has_lower = token.bytes().any(|b| b.is_ascii_lowercase());
    let first_lower = token.as_bytes().first().is_some_and(u8::is_ascii_lowercase);
    has_digit || has_b64_punct || (has_upper && has_lower && first_lower)
}

fn scan_url_userinfo_end(bytes: &[u8], start: usize) -> Option<usize> {
    if bytes.get(start..start + 3) != Some(b"://") {
        return None;
    }
    let auth_start = start + 3;
    let mut pos = auth_start;
    let mut last_at = None;
    while pos < bytes.len()
        && !matches!(bytes[pos], b'/' | b'?' | b'#' | b'"' | b'\'' | b')' | b' ' | b'\t' | b'\r' | b'\n')
    {
        if bytes[pos] == b'@' {
            last_at = Some(pos);
        }
        pos += 1;
    }
    last_at.filter(|at| *at > auth_start)
}

#[inline]
fn bytes_match(bytes: &[u8], idx: usize, pat: &[u8]) -> bool {
    bytes.get(idx..idx + pat.len()) == Some(pat)
}

#[inline]
fn bytes_match_ci(bytes: &[u8], idx: usize, pat: &[u8]) -> bool {
    bytes
        .get(idx..idx + pat.len())
        .is_some_and(|sub| sub.eq_ignore_ascii_case(pat))
}

fn match_sensitive_header(bytes: &[u8], idx: usize) -> Option<usize> {
    let at_boundary = idx == 0 || matches!(bytes[idx - 1], b'\n' | b'\r' | b' ' | b'\t' | b';' | b',');
    if !at_boundary {
        return None;
    }
    for hdr in [
        &b"set-cookie:"[..],
        &b"cookie:"[..],
        &b"x-api-key:"[..],
        &b"x-auth-token:"[..],
    ] {
        if bytes_match_ci(bytes, idx, hdr) {
            return Some(hdr.len());
        }
    }
    None
}

fn scan_pem_private_key_end(input: &str, start: usize) -> Option<usize> {
    let rest = &input[start..];
    if !rest.starts_with("-----BEGIN ") {
        return None;
    }
    let header_end = rest.find("-----")?;
    let after_begin = &rest[11..];
    let label_end = after_begin.find("-----")?;
    let label = &after_begin[..label_end];
    if !label.contains("PRIVATE KEY") || label.len() > 48 {
        return None;
    }
    let end_marker = format!("-----END {label}-----");
    let _ = header_end;
    if let Some(pos) = rest.find(&end_marker) {
        Some(start + pos + end_marker.len())
    } else {
        Some(input.len())
    }
}

pub(crate) fn redact_secrets(input: &str) -> String {
    if input.is_empty() {
        return String::new();
    }
    let bytes = input.as_bytes();
    let len = bytes.len();
    let mut out = String::with_capacity(len);
    let mut i = 0usize;
    while i < len {
        // 0) PEM private keys
        if bytes[i] == b'-' && bytes_match(bytes, i, b"-----BEGIN ") {
            if let Some(end) = scan_pem_private_key_end(input, i) {
                out.push_str("[REDACTED_PRIVATE_KEY]");
                i = end;
                continue;
            }
        }
        // 1) URL userinfo credentials (scheme://user:pass@host)
        if bytes[i] == b':' {
            if let Some(at_idx) = scan_url_userinfo_end(bytes, i) {
                out.push_str("://[REDACTED]@");
                i = at_idx + 1;
                continue;
            }
        }
        // 2) Sensitive headers (Cookie, Set-Cookie, X-API-Key, X-Auth-Token)
        if let Some(hdr_len) = match_sensitive_header(bytes, i) {
            let mut val_end = i + hdr_len;
            while val_end < len && !matches!(bytes[val_end], b'\r' | b'\n') {
                val_end += 1;
            }
            out.push_str(&input[i..i + hdr_len]);
            out.push_str(" [REDACTED]");
            i = val_end;
            continue;
        }
        // 3) Bearer / Basic headers (including newline-separated Bearer tokens)
        let at_word_start = i == 0 || !bytes[i - 1].is_ascii_alphanumeric();
        if at_word_start && (bytes_match_ci(bytes, i, b"bearer") || bytes_match_ci(bytes, i, b"basic")) {
            let is_bearer = bytes_match_ci(bytes, i, b"bearer");
            let kw_len = if is_bearer { 6 } else { 5 };
            let mut ws_end = i + kw_len;
            while ws_end < len && matches!(bytes[ws_end], b' ' | b'\t' | b'\r' | b'\n') {
                ws_end += 1;
            }
            if ws_end > i + kw_len && ws_end < len {
                let mut tok_end = ws_end;
                while tok_end < len
                    && !bytes[tok_end].is_ascii_whitespace()
                    && !matches!(bytes[tok_end], b',' | b';' | b'"' | b'\'' | b')')
                {
                    tok_end += 1;
                }
                let tok = &input[ws_end..tok_end];
                let should_redact = is_bearer
                    || is_preceded_by_auth_header(input, i)
                    || looks_like_basic_credential(tok);
                if should_redact && tok_end > ws_end {
                    out.push_str(&input[i..ws_end]);
                    out.push_str("[REDACTED]");
                    i = tok_end;
                    continue;
                }
            }
        }
        // 4) JWT (3-part) and JWE (5-part) tokens
        if bytes[i] == b'e' && bytes_match(bytes, i, b"eyJ") {
            let end = scan_token_chars(bytes, i);
            let candidate = &input[i..end];
            let parts = candidate.split('.').count();
            if matches!(parts, 3 | 5) && candidate.len() >= 24 {
                out.push_str("[REDACTED_JWT]");
                i = end;
                continue;
            }
        }
        // 5) Prefixed API keys
        if is_api_key_prefix(bytes, i) {
            let mut end = i;
            while end < len && (bytes[end].is_ascii_alphanumeric() || matches!(bytes[end], b'_' | b'-' | b'.')) {
                end += 1;
            }
            if end - i >= 16 {
                out.push_str("[REDACTED_KEY]");
                i = end;
                continue;
            }
        }
        // 6) Sensitive query/fragment parameters
        if matches!(bytes[i], b'?' | b'&' | b'#') {
            if let Some(eq_rel) = find_sensitive_query_param(input, i + 1) {
                let val_start = i + 1 + eq_rel + 1;
                out.push_str(&input[i..val_start]);
                out.push_str("[REDACTED]");
                let mut val_end = val_start;
                while val_end < len
                    && !matches!(bytes[val_end], b'&' | b'#' | b'"' | b'\'' | b')' | b' ' | b'\t' | b'\r' | b'\n')
                {
                    val_end += 1;
                }
                i = val_end;
                continue;
            }
        }
        let ch = input[i..].chars().next().expect("valid utf8 boundary");
        out.push(ch);
        i += ch.len_utf8();
    }
    out
}

fn scan_token_chars(bytes: &[u8], start: usize) -> usize {
    let mut end = start;
    while end < bytes.len()
        && (bytes[end].is_ascii_alphanumeric() || matches!(bytes[end], b'_' | b'-' | b'.'))
    {
        end += 1;
    }
    end
}

fn is_api_key_prefix(bytes: &[u8], idx: usize) -> bool {
    let is_start = idx == 0 || !bytes[idx - 1].is_ascii_alphanumeric();
    if !is_start {
        return false;
    }
    const PREFIXES: &[&[u8]] = &[
        b"github_pat_",
        b"sk_live_",
        b"rk_live_",
        b"pplx-",
        b"xoxb-",
        b"xoxp-",
        b"xoxa-",
        b"xoxr-",
        b"xoxs-",
        b"ya29.",
        b"AIza",
        b"ghp_",
        b"gho_",
        b"ghs_",
        b"ghu_",
        b"ghr_",
        b"AKIA",
        b"ASIA",
        b"gsk_",
        b"sk-",
        b"hf_",
    ];
    PREFIXES.iter().any(|p| bytes_match(bytes, idx, p))
}

fn find_sensitive_query_param(input: &str, start: usize) -> Option<usize> {
    let bytes = input.as_bytes();
    let mut eq = start;
    while eq < bytes.len() && eq - start <= 32 && bytes[eq] != b'=' {
        if !bytes[eq].is_ascii_alphanumeric() && bytes[eq] != b'_' && bytes[eq] != b'-' {
            return None;
        }
        eq += 1;
    }
    if eq >= bytes.len() || bytes[eq] != b'=' {
        return None;
    }
    let name = input[start..eq].to_ascii_lowercase();
    if matches!(
        name.as_str(),
        "token"
            | "key"
            | "secret"
            | "auth"
            | "password"
            | "passwd"
            | "pwd"
            | "pass"
            | "session"
            | "session_id"
            | "sid"
            | "sig"
            | "access_token"
            | "id_token"
            | "refresh_token"
            | "auth_token"
            | "api_key"
            | "apikey"
            | "client_secret"
            | "code"
            | "x-amz-signature"
            | "x-amz-security-token"
            | "jwt"
            | "csrf"
    ) {
        Some(eq - start)
    } else {
        None
    }
}

pub(crate) fn public_ip(ip: std::net::IpAddr) -> bool {
    match ip {
        std::net::IpAddr::V4(ip) => {
            let [a, b, c, _] = ip.octets();
            !(a == 0
                || a == 10
                || a == 127
                || a >= 224
                || a == 100 && (64..128).contains(&b)
                || a == 169 && b == 254
                || a == 172 && (16..32).contains(&b)
                || a == 192 && (b == 168 || b == 0 || b == 88 && c == 99)
                || a == 198 && (b == 18 || b == 19 || b == 51 && c == 100)
                || a == 203 && b == 0 && c == 113)
        }
        std::net::IpAddr::V6(ip) => {
            if let Some(mapped_v4) = ip.to_ipv4_mapped() {
                return public_ip(std::net::IpAddr::V4(mapped_v4));
            }
            if ip.is_loopback() || ip.is_unspecified() || ip.is_multicast() {
                return false;
            }
            let s = ip.segments();
            (0x2000..0x4000).contains(&s[0])
                && s[0] != 0x2002
                && !(s[0] == 0x2001 && (s[1] <= 0x01ff || s[1] == 0xdb8))
                && s[0] != 0x3fff
        }
    }
}

fn has_domain_or_subdomain(lower: &str, suffix: &str) -> bool {
    lower == suffix || lower.ends_with(&format!(".{suffix}"))
}

pub(super) fn is_disallowed_internal_host(host: &str) -> bool {
    let lower = host.trim_end_matches('.').to_ascii_lowercase();
    lower.is_empty()
        || !lower.contains('.')
        || lower == "localhost"
        || lower.ends_with(".localhost")
        || lower.ends_with(".local")
        || lower.ends_with(".internal")
        || lower.ends_with(".home.arpa")
        || lower.ends_with(".corp")
        || lower.ends_with(".intranet")
        || lower.ends_with(".lan")
        || lower.ends_with(".onion")
        || lower.ends_with(".i2p")
        || has_domain_or_subdomain(&lower, "nip.io")
        || has_domain_or_subdomain(&lower, "sslip.io")
        || has_domain_or_subdomain(&lower, "xip.io")
        || has_domain_or_subdomain(&lower, "localtest.me")
        || has_domain_or_subdomain(&lower, "lvh.me")
        || has_domain_or_subdomain(&lower, "vcap.me")
        || has_domain_or_subdomain(&lower, "localho.st")
        || has_domain_or_subdomain(&lower, "traefik.me")
        || has_domain_or_subdomain(&lower, "local.gd")
        || has_domain_or_subdomain(&lower, "rbndr.us")
        || lower.parse::<std::net::IpAddr>().is_ok()
        || is_hex_or_decimal_ip_literal(&lower)
}

fn is_hex_or_decimal_ip_literal(lower: &str) -> bool {
    if lower.chars().all(|ch| ch.is_ascii_digit() || ch == '.') {
        return true;
    }
    let labels: Vec<&str> = lower.split('.').collect();
    !labels.is_empty()
        && labels.iter().any(|seg| seg.starts_with("0x"))
        && labels.iter().all(|seg| {
            if let Some(hex) = seg.strip_prefix("0x") {
                !hex.is_empty() && hex.bytes().all(|b| b.is_ascii_hexdigit())
            } else {
                !seg.is_empty() && seg.bytes().all(|b| b.is_ascii_digit())
            }
        })
}
