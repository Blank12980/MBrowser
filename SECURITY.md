# Security Policy & Architecture

## Supported Versions

| Version | Supported |
| --- | --- |
| `1.6.x` | Yes |
| `< 1.6.0` | No (upgrade to latest release) |

## Security Architecture Highlights

- **Zero Telemetry & Offline-First Design:** MBrowser includes no analytics SDKs or background telemetry. All browsing, bookmarks, downloads, OCR, translation, and local LLM features run strictly on-device unless the user explicitly configures a cloud AI provider or self-hosted E2EE sync gateway.
- **Secret Storage (`SecureVault`):** API keys, site passwords, proxy credentials, OPDS passwords, and sync secrets are encrypted with Android Keystore (`AES-256-GCM`, 12-byte random IV) inside `noBackupFilesDir` using atomic file writes (`AtomicFile` + `fd.sync()`).
- **Backup & E2EE Sync (`MBE2` / `MBVK`):** Optional encrypted SAF folder backups and Cloudflare Workers sync blobs use `PBKDF2-HMAC-SHA256` (210,000 iterations) + `AES-256-GCM` with authenticated header metadata (AAD) and a 12-character minimum passphrase for new encrypted exports.
- **Network & Proxy Isolation:** Per-site SOCKS5/HTTP routing with `proxyDNS` and fail-closed Kill Switch enforced across GeckoView (`mbrowser_ext`), downloads, OPDS, OCR, plugin `http.fetch`, and AI requests. Global cleartext traffic is disabled by default (`usesCleartextTraffic="false"` with `HTTPS_ONLY_PRIVATE` / `enterpriseRootsEnabled(false)`). Loopback services (`OfflinePageHttpServer`, `LocalDubbingStreamServer`) bind strictly to `127.0.0.1` with per-instance random tokens and strict header limits. Unmapped incognito routes fail closed when Kill Switch or incognito proxy protection is enabled.
- **Screen Lock & Extension Install Controls:**
  - When biometric/screen-lock protection is enabled and device lock enrollment is removed or temporarily unavailable, access stays **fail-closed** until screen lock is re-enabled in Android Settings.
  - Custom/AMO `.xpi` extension installs serialize overlapping requests, enforce an install timeout, cancel stale prompts cleanly, fail closed when no permission prompt handler is attached, and bind permission prompts to the canonicalized HTTPS `WebExtension.location` source URL.
- **Hybrid Rust Plugin Sandbox ([docs/plugins.md](docs/plugins.md)):**
  - Dynamic `.mbplugin` packages execute inside `wasmi 2.0.6` (no runtime `.so` `dlopen`, W^X safe) with deterministic CPU fuel limits, `EnforcedLimits::strict()`, linear memory caps, `allow_start_fn(false)` during inspection, reentrant `mb_alloc` guard, and persisted fault isolation (auto-disabled after 5 consecutive traps/panics).
  - 29 granular capabilities (`Standard` / `Elevated` / `High`, including `ai.models`, `ai.routing`, and High-risk `ai.transport`) require confirmation at install and highlight escalations on update; Incognito execution is OFF by default per plugin (enforced across network, adblock, clean-URL, navigation, offline, and cloud AI hooks via `isIncognito` with isolated ephemeral incognito instances/KV).
  - **AI Transport Zero-Leak Guard (Plugin API v2):** WASM plugins never receive provider API keys or proxy credentials. Cross-origin `base_url_override` strips `Authorization` automatically unless the user explicitly enables per-plugin `allow_api_key_forwarding` (default `false`, reset on revocation/escalation), plugin-modified transport disables redirects (`Policy::none()` / `instanceFollowRedirects = false`), Kill Switch is non-bypassable, forbidden body/header keys are stripped, `AiRouteSelect` cannot bypass `offlineOnly`, `AiToolIntercept` requires both `ai.tools` + `ai.hooks` with untrusted nonce wrapping, and `OfflineAgent` GBNF strictly validates `^plugin_[a-z0-9_]{1,56}$`.
  - Isolated per-profile `kv.json` storage (≤ 512 keys, ≤ 2 MiB JSON-escaped) has zero access to `SecureVault`, passwords, or API keys. RFC 9110 header filtering and CRLF/CSS validation are enforced; `http.fetch` enforces HTTPS-only, proxy/Kill Switch routing (`socks5h://`), no redirects, DNS/IP private-range blocking (including IPv4-mapped IPv6 and special ranges), and 512 KiB streaming caps.
  - `.mbplugin` archives reject path traversal, duplicate entries, symlinks, and exceeded limits (16 MiB / 32 MiB / 128 entries), and undergo dry-run `wasmi` validation plus SHA-256 verification (required for remote/catalog integrity checks where pinned).
- **AI Agent Security Model:**
  - Untrusted web pages, DOM summaries, fetched pages, and attachments are wrapped in per-turn nonce-tagged delimiters (`<untrusted_* nonce="...">`), stripped of visually hidden DOM nodes, and redacted for Bearer tokens, JWTs, API keys, and sensitive URL query parameters.
  - Arbitrary page-origin `eval(domPatchJs)` is disabled; page modifications use declarative `dom_ops` and allowlist-validated CSS bound to `(tabId, documentId, url)`.
  - Dual-zone taint tracking restricts unconfirmed outbound web fetches when private context and untrusted content coexist, and blocks multi-step read-to-exfiltrate chains in the Offline Agent.
  - **Direct vs Proxied `read_public_page` SSRF Boundary:** Direct fetches resolve and pin public IP addresses. Proxied fetches preserve remote DNS resolution (`socks5h://` with `.no_proxy()`), enforce fail-closed Kill Switch rejection, validate URL/host/redirects (rejecting IP-reflection domains), and always require explicit user confirmation (`confirmFetch`) because the exit proxy resolves the destination host.
  - Native C++ (`offline_llm.cpp`) uses an explicit session handle registry, bounded inputs, and lock-free atomic cancellation.
- **Supply Chain & SBOM:** Automated dependency auditing and CycloneDX 1.5 SBOM generation cover Gradle/Android, Cargo/Rust (`cargo-audit` / `cargo-deny`), WebExtension/Worker npm packages, C++ `llama.cpp` archive hashes, and SHA-256-pinned ML models.

## Reporting a Vulnerability

Please report security vulnerabilities responsibly by opening a private security advisory on GitHub (`Blank12980/MBrowser` → **Security → Advisories → Report a vulnerability**) or contacting the maintainer directly before public disclosure. Include steps to reproduce, affected version/ABI, and impact assessment.
