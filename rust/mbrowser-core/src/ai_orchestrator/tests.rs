use super::*;
use serde_json::json;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::TcpListener;
use std::time::Duration;

#[test]
fn model_clients_reuse_connections_within_a_profile() {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let base = format!("http://{}", listener.local_addr().unwrap());
    let mut model: AiModelEntry = serde_json::from_value(json!({
        "id": "pooled", "name": "Local", "modelName": "local", "role": "llm",
        "apiKey": "k", "baseUrl": base, "supportsVision": false, "priority": 1,
        "connectionScope": "pool-test-profile"
    })).unwrap();
    let server = std::thread::spawn(move || {
        for count in [2, 1] {
            let (socket, _) = listener.accept().unwrap();
            socket.set_read_timeout(Some(Duration::from_secs(4))).unwrap();
            let mut reader = BufReader::new(socket);
            for _ in 0..count {
                let mut line = String::new();
                assert!(reader.read_line(&mut line).unwrap() > 0);
                assert!(line.starts_with("GET / HTTP/1.1"));
                loop {
                    line.clear();
                    assert!(reader.read_line(&mut line).unwrap() > 0);
                    if line == "\r\n" { break; }
                }
                reader.get_mut().write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok").unwrap();
            }
        }
    });
    TOKIO_RT.block_on(async {
        for scope in ["pool-test-profile", "pool-test-profile", "another-profile"] {
            model.connection_scope = Some(scope.into());
            let body = model_http_client(&model, false).unwrap()
                .get(&model.base_url).timeout(Duration::from_secs(5)).send().await.unwrap()
                .text().await.unwrap();
            assert_eq!(body, "ok");
        }
    });
    server.join().unwrap();
}

#[test]
fn native_decision_model_detection_covers_decider_models() {
    let mut entry: AiModelEntry = serde_json::from_value(json!({
        "id": "d1",
        "name": "Decider",
        "modelName": "perplexity/pplx-decider-flash-v1.2",
        "role": "decision",
        "apiKey": "k",
        "baseUrl": "https://openrouter.ai/api/v1",
        "supportsVision": false,
        "priority": 1
    }))
    .unwrap();
    assert!(is_native_decision_model(&entry));

    entry.model_name = "cloudflare/clef-v1".into();
    assert!(is_native_decision_model(&entry));

    entry.model_name = "typesafe/jev-router".into();
    assert!(is_native_decision_model(&entry));

    entry.model_name = "openai/gpt-4o-mini".into();
    assert!(!is_native_decision_model(&entry));
}

#[test]
fn parse_ddg_html_results_decodes_uddg_redirects_and_snippets() {
    let html = r##"
        <div class="result results_links">
            <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.org%2Fdocs%3Fa%3D1&amp;rut=abc">Example <b>Docs</b></a>
            <a class="result__snippet" href="#">Official reference &amp; overview</a>
        </div>
    "##;
    let parsed = parse_ddg_html_results(html);
    assert_eq!(parsed.len(), 1);
    assert_eq!(parsed[0].0, "Example Docs");
    assert_eq!(parsed[0].1, "https://example.org/docs?a=1");
    assert_eq!(parsed[0].2, "Official reference & overview");
}

#[test]
fn decision_gate_retries_on_decisions_endpoint_after_http_400() {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let base = format!("http://{}/api/v1", listener.local_addr().unwrap());
    let server = std::thread::spawn(move || {
        for idx in 0..2 {
            let (mut socket, _) = listener.accept().unwrap();
            let mut reader = BufReader::new(&mut socket);
            let mut req_line = String::new();
            reader.read_line(&mut req_line).unwrap();
            let mut len = 0usize;
            loop {
                let mut h = String::new();
                reader.read_line(&mut h).unwrap();
                if h.trim().is_empty() {
                    break;
                }
                if let Some(v) = h.to_ascii_lowercase().strip_prefix("content-length:") {
                    len = v.trim().parse().unwrap_or(0);
                }
            }
            let mut buf = vec![0u8; len];
            reader.read_exact(&mut buf).unwrap();
            if idx == 0 {
                assert!(req_line.starts_with("POST /api/v1/chat/completions "));
                let err = r#"{"error":{"message":"This is a decisions model. Use the /api/alpha/decisions endpoint instead."}}"#;
                write!(
                    socket,
                    "HTTP/1.1 400 Bad Request\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{err}",
                    err.len()
                )
                .unwrap();
            } else {
                assert!(req_line.starts_with("POST /api/alpha/decisions "));
                let ok = r#"{"answers":{"mode":{"choice":"search_sources"},"needs_web_search":{"choice":"yes"}}}"#;
                write!(
                    socket,
                    "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{ok}",
                    ok.len()
                )
                .unwrap();
            }
        }
    });

    let dm: AiModelEntry = serde_json::from_value(json!({
        "id": "d2",
        "name": "Custom Decision",
        "modelName": "custom/routing-gate-v1",
        "role": "decision",
        "apiKey": "test-key",
        "baseUrl": base,
        "supportsVision": false,
        "priority": 1
    }))
    .unwrap();

    let outcome = TOKIO_RT.block_on(run_decision_gate(
        Some(&dm),
        "agent_route:find_sources",
        "Найди официальную документацию",
        true,
        "heuristic",
        0.0,
    ));
    server.join().unwrap();
    assert_eq!(outcome.suggested_mode.as_deref(), Some("search_sources"));
    assert_eq!(outcome.needs_web_search, Some(true));
}

#[test]
fn lenient_overlay_block_parses_partial_fields_and_remaps_tile_coordinates() {
    let raw = r#"[{"xPct":"10.5","yPct":50,"wPct":"40%","hPct":20,"translatedText":"Привет"}]"#;
    let blocks: Vec<ImageOverlayBlock> = serde_json::from_str(raw).unwrap();
    assert_eq!(blocks.len(), 1);
    assert_eq!(blocks[0].x_pct, 10.5);
    assert_eq!(blocks[0].bg_color, "rgba(26,26,25,0.88)");
    let mapped = remap_overlay_block_for_tile(blocks[0].clone(), 1200, 1200, 4800, 1);
    assert!((mapped.y_pct - 37.5).abs() < 0.01);
    assert!((mapped.h_pct - 5.0).abs() < 0.01);
}

#[test]
fn chunk_text_for_translation_never_exceeds_safe_max() {
    let blocks = vec![
        TextBlockInput { id: "a".into(), text: "x".repeat(60) },
        TextBlockInput { id: "b".into(), text: "y".repeat(60) },
    ];
    let chunks = chunk_text_for_translation(&blocks, 100, 100);
    assert_eq!(chunks.len(), 2);
    assert!(chunks.iter().all(|c| c.char_count <= 100));
}

#[test]
fn asr_tries_primary_before_fallback_even_with_zero_retries() {
    use std::io::Write;
    use std::net::TcpListener;
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::Arc;

    let primary_srv = TcpListener::bind("127.0.0.1:0").unwrap();
    let fallback_srv = TcpListener::bind("127.0.0.1:0").unwrap();
    let p_url = format!("http://{}/v1", primary_srv.local_addr().unwrap());
    let f_url = format!("http://{}/v1", fallback_srv.local_addr().unwrap());
    let primary_hit = Arc::new(AtomicBool::new(false));
    let primary_hit_clone = primary_hit.clone();

    fn read_http_req(sock: &mut std::net::TcpStream) {
        use std::io::BufRead;
        let _ = sock.set_read_timeout(Some(std::time::Duration::from_secs(3)));
        let mut reader = std::io::BufReader::new(sock.try_clone().unwrap());
        let mut content_len = 0usize;
        loop {
            let mut line = String::new();
            if reader.read_line(&mut line).unwrap_or(0) == 0 || line.trim().is_empty() {
                break;
            }
            if let Some(v) = line.to_ascii_lowercase().strip_prefix("content-length:") {
                content_len = v.trim().parse().unwrap_or(0);
            }
        }
        if content_len > 0 {
            let mut body = vec![0u8; content_len];
            let _ = std::io::Read::read_exact(&mut reader, &mut body);
        }
    }

    let t1 = std::thread::spawn(move || {
        let (mut sock, _) = primary_srv.accept().unwrap();
        primary_hit_clone.store(true, Ordering::SeqCst);
        read_http_req(&mut sock);
        let _ = sock.write_all(b"HTTP/1.1 500 Internal Server Error\r\nContent-Length: 5\r\nConnection: close\r\n\r\nerror");
        let _ = sock.flush();
    });
    let t2 = std::thread::spawn(move || {
        let (mut sock, _) = fallback_srv.accept().unwrap();
        read_http_req(&mut sock);
        let body = r#"{"text":"ok-fallback"}"#;
        let resp = format!("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}", body.len());
        let _ = sock.write_all(resp.as_bytes());
        let _ = sock.flush();
    });

    let primary: AiModelEntry = serde_json::from_value(serde_json::json!({
        "id": "p",
        "name": "primary",
        "modelName": "whisper-1",
        "role": "asr",
        "apiKey": "k1",
        "baseUrl": p_url,
        "supportsVision": false,
        "priority": 1
    }))
    .unwrap();
    let fallback: AiModelEntry = serde_json::from_value(serde_json::json!({
        "id": "f",
        "name": "fallback",
        "modelName": "whisper-1",
        "role": "asr",
        "apiKey": "k1",
        "baseUrl": f_url,
        "supportsVision": false,
        "priority": 2
    }))
    .unwrap();

    let res = transcribe_audio_asr(
        b"RIFF\x00\x00\x00\x00WAVEfmt ".to_vec(),
        "clip.wav".into(),
        primary,
        Some(fallback),
        0,
    );
    t1.join().unwrap();
    t2.join().unwrap();
    assert!(primary_hit.load(Ordering::SeqCst));
    assert_eq!(res.transcript, "ok-fallback");
    assert!(res.logs.iter().any(|l| l.status == "retried"));
}

#[test]
fn ssrf_host_and_proxy_uri_validation_reject_reflection_domains_and_enforce_socks5h() {
    for bad in [
        "https://127.0.0.1.nip.io/secret",
        "https://10-0-0-1.sslip.io/admin",
        "https://foo.xip.io/",
        "https://sub.localtest.me/",
        "https://a.lvh.me/",
        "https://a.vcap.me/",
        "https://a.localho.st/",
        "https://hidden.onion/",
        "https://127.0.0.1/",
        "http://example.com/",
    ] {
        assert!(validate_public_https_url(bad).is_err(), "expected rejection for {bad}");
    }
    assert!(validate_public_https_url("https://example.com/docs").is_ok());
    assert_eq!(normalize_validated_proxy_uri(None).unwrap(), None);
    assert_eq!(normalize_validated_proxy_uri(Some("direct")).unwrap(), None);
    assert!(normalize_validated_proxy_uri(Some("blocked://kill-switch")).is_err());
    assert!(normalize_validated_proxy_uri(Some("ftp://1.2.3.4:21")).is_err());
    assert_eq!(
        normalize_validated_proxy_uri(Some("socks5://127.0.0.1:9050")).unwrap(),
        Some("socks5h://127.0.0.1:9050".to_string())
    );
    assert_eq!(
        normalize_validated_proxy_uri(Some("socks4://127.0.0.1:1080")).unwrap(),
        Some("socks4a://127.0.0.1:1080".to_string())
    );
    assert!(normalize_validated_proxy_uri(Some("socks5xyz://127.0.0.1:1080")).is_err());
    // Multi-byte UTF-8 near byte index 9 must not panic.
    assert!(normalize_validated_proxy_uri(Some("https://иван:pass@proxy.example:443")).is_ok());
    assert!(normalize_validated_proxy_uri(Some("https://прокси.рф:443")).is_ok());
    assert!(normalize_validated_proxy_uri(Some("http://aя.example:8080")).is_ok());
    // new_http_client must fail closed on kill switch and invalid proxies.
    assert!(new_http_client(Some("blocked://kill-switch"), false).is_err());
    assert!(new_http_client(Some("ftp://1.2.3.4:21"), false).is_err());
    assert!(new_http_client(Some("socks5://127.0.0.1:9050"), false).is_ok());
}

#[test]
fn redact_secrets_preserves_plain_english_and_catches_bypasses() {
    assert_eq!(
        redact_secrets("Explain basic Rust ownership"),
        "Explain basic Rust ownership"
    );
    assert_eq!(redact_secrets("Basic settings"), "Basic settings");
    let bearer = redact_secrets("Authorization: Bearer  tok_secret123");
    assert!(!bearer.contains("tok_secret123"), "bearer leaked: {bearer}");
    let basic = redact_secrets("Authorization: Basic dXNlcjpwYXNz");
    assert!(!basic.contains("dXNlcjpwYXNz"), "basic leaked: {basic}");
    let frag = redact_secrets("https://app.test/cb#access_token=secret123&x=1");
    assert!(!frag.contains("secret123"), "fragment leaked: {frag}");
    let userinfo = redact_secrets("https://alice@corp:pass@proxy.test/api");
    assert!(!userinfo.contains("pass"), "userinfo leaked: {userinfo}");
    assert!(userinfo.contains("proxy.test/api"), "host dropped: {userinfo}");

    // B90: expanded redaction patterns
    assert!(!redact_secrets("Bearer\nmy_secret_token_999").contains("my_secret_token_999"));
    assert!(!redact_secrets("eyJhbGciOiJ.eyJlbmMiOiJ.abcdef.ghijkl.mnopqr").contains("ghijkl"));
    assert!(!redact_secrets("github_pat_1234567890abcdef").contains("1234567890abcdef"));
    assert!(!redact_secrets("hf_1234567890abcdef12").contains("1234567890abcdef12"));
    assert!(!redact_secrets("Cookie: sid=supersecret\n").contains("supersecret"));
    assert!(!redact_secrets("-----BEGIN RSA PRIVATE KEY-----\nMIIB\n-----END RSA PRIVATE KEY-----").contains("MIIB"));
    assert!(!redact_secrets("https://a.test?refresh_token=xyz123").contains("xyz123"));

    // B100: lenient f64 rejects NaN/Infinity
    let blk: ImageOverlayBlock = serde_json::from_str(r#"{"xPct":"NaN","yPct":"Infinity"}"#).unwrap();
    assert_eq!(blk.x_pct, 0.0);
    assert_eq!(blk.y_pct, 0.0);

    // B109: hex IP literals vs legit 0x.org / 0x0.st + rebinding domains + case-insensitive DDG href
    assert!(!is_disallowed_internal_host("0x.org"));
    assert!(!is_disallowed_internal_host("0x0.st"));
    assert!(is_disallowed_internal_host("127.0.0.1.traefik.me"));
    assert!(is_disallowed_internal_host("0x7f000001"));
    let ddg = parse_ddg_html_results(r#"<a class="result__a" HREF="https://example.org/ok">Example</a>"#);
    assert_eq!(ddg.len(), 1);
    assert_eq!(ddg[0].1, "https://example.org/ok");
}
