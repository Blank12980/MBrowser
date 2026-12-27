use super::{ParsedProxyConfig, ProxyTestResult, ResolvedProxyRoute, SiteProxyRule};
use std::net::{IpAddr, SocketAddr, TcpStream, ToSocketAddrs};
use std::time::{Duration, Instant};
use url::Url;

pub fn parse_proxy_uri(uri: &str) -> Option<ParsedProxyConfig> {
    let trimmed = uri.trim();
    if trimmed.is_empty()
        || trimmed.eq_ignore_ascii_case("direct")
        || trimmed.chars().any(char::is_control)
    {
        return None;
    }
    let parsed = Url::parse(trimmed).ok()?;
    let scheme = parsed.scheme().to_ascii_lowercase();
    let protocol = match scheme.as_str() {
        "socks4" | "socks4a" | "socks5" | "socks5h" => "socks".to_string(),
        "http" | "https" => "http".to_string(),
        _ => return None,
    };
    let host = parsed.host_str()?.to_string();
    let port = parsed
        .port_or_known_default()
        .unwrap_or(if protocol == "socks" { 1080 } else { 8080 });
    if port == 0 {
        return None;
    }
    let username = if parsed.username().is_empty() {
        None
    } else {
        Some(percent_decode_component(parsed.username())?)
    };
    let password = match parsed.password() {
        Some(raw) => Some(percent_decode_component(raw)?),
        None => None,
    };
    if matches!(scheme.as_str(), "socks5" | "socks5h")
        && (username.as_deref().is_some_and(|u| u.len() > 255)
            || password.as_deref().is_some_and(|p| p.len() > 255))
    {
        return None;
    }
    let proxy_dns = scheme == "socks5h";

    Some(ParsedProxyConfig {
        protocol,
        host,
        port,
        username,
        password,
        proxy_dns,
    })
}

fn percent_decode_component(input: &str) -> Option<String> {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' {
            if i + 2 >= bytes.len() {
                return None;
            }
            let h = (bytes[i + 1] as char).to_digit(16)?;
            let l = (bytes[i + 2] as char).to_digit(16)?;
            out.push(((h << 4) | l) as u8);
            i += 3;
            continue;
        }
        out.push(bytes[i]);
        i += 1;
    }
    let decoded = String::from_utf8(out).ok()?;
    if decoded.chars().any(char::is_control) {
        return None;
    }
    Some(decoded)
}

fn domain_pattern_specificity(pattern: &str) -> (u8, usize, usize) {
    let pat = pattern.trim().trim_end_matches('.').to_ascii_lowercase();
    let is_exact = if pat.starts_with("*.") { 0u8 } else { 1u8 };
    let clean = pat.strip_prefix("*.").unwrap_or(&pat);
    let label_count = clean.split('.').filter(|s| !s.is_empty()).count();
    (is_exact, label_count, clean.len())
}

pub fn domain_matches_pattern(host: &str, pattern: &str) -> bool {
    let normalized = host.trim().trim_end_matches('.').to_ascii_lowercase();
    let pat = pattern.trim().trim_end_matches('.').to_ascii_lowercase();
    if pat.is_empty() || normalized.is_empty() {
        return false;
    }
    let clean_pat = pat.strip_prefix("*.").unwrap_or(&pat);
    if clean_pat.is_empty() {
        return false;
    }
    normalized == clean_pat || normalized.ends_with(&format!(".{clean_pat}"))
}

pub fn resolve_site_proxy_route_with_kill_switch(
    host: &str,
    is_incognito: bool,
    incognito_proxy_enabled: bool,
    rules: &[SiteProxyRule],
    global_proxy_uri: Option<&str>,
    incognito_default_uri: &str,
    kill_switch: bool,
) -> ResolvedProxyRoute {
    // 1. Most specific enabled per-site rule takes highest priority.
    let best_rule = rules
        .iter()
        .filter(|r| r.enabled && domain_matches_pattern(host, &r.domain_pattern))
        .max_by_key(|r| domain_pattern_specificity(&r.domain_pattern));

    if let Some(rule) = best_rule {
        let trimmed_uri = rule.proxy_uri.trim();
        if trimmed_uri.eq_ignore_ascii_case("direct") {
            return ResolvedProxyRoute {
                proxy_uri: None,
                reason: "site_rule_direct".into(),
                isolate_all_subresources: false,
                parsed: None,
                blocked: false,
            };
        }
        if let Some(parsed) = parse_proxy_uri(trimmed_uri) {
            return ResolvedProxyRoute {
                proxy_uri: Some(trimmed_uri.to_string()),
                reason: "site_rule".into(),
                isolate_all_subresources: rule.proxy_all_subresources,
                parsed: Some(parsed),
                blocked: false,
            };
        }
        if kill_switch {
            return ResolvedProxyRoute {
                proxy_uri: None,
                reason: "site_rule_invalid_blocked".into(),
                isolate_all_subresources: true,
                parsed: None,
                blocked: true,
            };
        }
    }

    // 2. Incognito tab forces proxying unless explicitly disabled for that tab.
    if is_incognito && incognito_proxy_enabled {
        if let Some(parsed) = parse_proxy_uri(incognito_default_uri) {
            return ResolvedProxyRoute {
                proxy_uri: Some(incognito_default_uri.to_string()),
                reason: "incognito_forced".into(),
                isolate_all_subresources: true,
                parsed: Some(parsed),
                blocked: false,
            };
        }
        if kill_switch && !incognito_default_uri.trim().eq_ignore_ascii_case("direct") {
            return ResolvedProxyRoute {
                proxy_uri: None,
                reason: "incognito_proxy_invalid_blocked".into(),
                isolate_all_subresources: true,
                parsed: None,
                blocked: true,
            };
        }
    }

    // 3. Global default proxy fallback.
    if let Some(global) = global_proxy_uri {
        if let Some(parsed) = parse_proxy_uri(global) {
            return ResolvedProxyRoute {
                proxy_uri: Some(global.to_string()),
                reason: "global".into(),
                isolate_all_subresources: true,
                parsed: Some(parsed),
                blocked: false,
            };
        }
        if kill_switch
            && !global.trim().is_empty()
            && !global.trim().eq_ignore_ascii_case("direct")
        {
            return ResolvedProxyRoute {
                proxy_uri: None,
                reason: "global_proxy_invalid_blocked".into(),
                isolate_all_subresources: true,
                parsed: None,
                blocked: true,
            };
        }
    }

    ResolvedProxyRoute {
        proxy_uri: None,
        reason: "direct".into(),
        isolate_all_subresources: false,
        parsed: None,
        blocked: false,
    }
}

pub fn resolve_site_proxy_route(
    host: &str,
    is_incognito: bool,
    incognito_proxy_enabled: bool,
    rules: &[SiteProxyRule],
    global_proxy_uri: Option<&str>,
    incognito_default_uri: &str,
) -> ResolvedProxyRoute {
    resolve_site_proxy_route_with_kill_switch(
        host,
        is_incognito,
        incognito_proxy_enabled,
        rules,
        global_proxy_uri,
        incognito_default_uri,
        false,
    )
}

fn is_allowed_proxy_target_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => {
            if v4.is_loopback() {
                return true;
            }
            let oct = v4.octets();
            !v4.is_unspecified()
                && !v4.is_link_local()
                && !v4.is_multicast()
                && !v4.is_broadcast()
                && oct[0] != 0
                && oct[0] < 240
        }
        IpAddr::V6(v6) => {
            if let Some(mapped) = v6.to_ipv4_mapped() {
                return is_allowed_proxy_target_ip(IpAddr::V4(mapped));
            }
            if v6.is_loopback() {
                return true;
            }
            let seg0 = v6.segments()[0];
            let is_link_local = (seg0 & 0xffc0) == 0xfe80;
            !v6.is_unspecified() && !v6.is_multicast() && !is_link_local
        }
    }
}

pub fn test_proxy_connectivity(proxy_uri: &str) -> ProxyTestResult {
    let trimmed = proxy_uri.trim();
    if trimmed.is_empty() || trimmed.eq_ignore_ascii_case("direct") {
        return ProxyTestResult {
            reachable: true,
            latency_ms: 1,
            error: None,
        };
    }
    let Some(parsed) = parse_proxy_uri(trimmed) else {
        return ProxyTestResult {
            reachable: false,
            latency_ms: 0,
            error: Some("Invalid proxy URI".into()),
        };
    };

    let host_owned = parsed.host.trim_matches(|c| c == '[' || c == ']').to_string();
    let port = parsed.port;
    let started = Instant::now();
    let (tx, rx) = std::sync::mpsc::channel();
    std::thread::spawn(move || {
        let res = (host_owned.as_str(), port)
            .to_socket_addrs()
            .map(|it| it.collect::<Vec<SocketAddr>>())
            .map_err(|e| e.to_string());
        let _ = tx.send(res);
    });
    let mut addrs: Vec<SocketAddr> = match rx.recv_timeout(Duration::from_secs(3)) {
        Ok(Ok(list)) => list,
        Ok(Err(e)) => {
            return ProxyTestResult {
                reachable: false,
                latency_ms: started.elapsed().as_millis() as u64,
                error: Some(format!("DNS resolve failed: {e}")),
            }
        }
        Err(_) => {
            return ProxyTestResult {
                reachable: false,
                latency_ms: started.elapsed().as_millis() as u64,
                error: Some("DNS resolve timed out".into()),
            }
        }
    };

    addrs.retain(|a| is_allowed_proxy_target_ip(a.ip()));
    // Prefer IPv4 addresses first so unreachable IPv6 dual-stack records don't fail immediately
    addrs.sort_by_key(|a| if a.is_ipv4() { 0u8 } else { 1u8 });

    if addrs.is_empty() {
        return ProxyTestResult {
            reachable: false,
            latency_ms: started.elapsed().as_millis() as u64,
            error: Some("No permitted socket addresses resolved".into()),
        };
    }

    let mut last_err = None;
    for addr in addrs.iter().take(4) {
        match TcpStream::connect_timeout(addr, Duration::from_secs(3)) {
            Ok(_) => {
                return ProxyTestResult {
                    reachable: true,
                    latency_ms: started.elapsed().as_millis().max(1) as u64,
                    error: None,
                };
            }
            Err(e) => last_err = Some(e.to_string()),
        }
    }

    ProxyTestResult {
        reachable: false,
        latency_ms: started.elapsed().as_millis() as u64,
        error: last_err,
    }
}
