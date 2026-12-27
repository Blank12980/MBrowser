# MBrowser Rust Plugin System

MBrowser includes a **hybrid Rust plugin engine** built directly into `libmbrowser_core.so`:

- **Dynamic Rust → WebAssembly (`.mbplugin`)** packages run inside a sandboxed **`wasmi` `2.0.6`** interpreter with deterministic CPU fuel limits, linear memory caps, fault isolation, and hot installation without rebuilding the APK. No dynamic native `.so` loading is used, keeping plugins compatible with Android 10–17 W^X / SELinux policies and 16 KiB page-size devices.
- **Compile-time Native Rust plugins** implement the exact same `MBrowserPlugin` trait from `rust/mbrowser-plugin-sdk` directly inside `rust/mbrowser-core/src/plugin_system/builtin_plugins.rs`.

---

## Architecture Overview

```text
rust/mbrowser-plugin-sdk/          Shared trait, manifest, capabilities, hook DTOs, HostApi, WASM ABI
rust/mbrowser-core/src/plugin_system/
  ├── mod.rs                       PluginManager, priority-ordered hook dispatcher, global active_plugin_manager()
  ├── wasm_runtime.rs              wasmi 2.0.6 engine, StoreLimits, fuel metering, SSRF-safe http_fetch
  ├── package.rs                   .mbplugin ZIP validator (traversal, zip-bomb, dry-run WASM check, SHA-256)
  ├── pipeline.rs                  Capability enforcement, header/command/DOM patch sanitization
  ├── storage.rs                   Atomic registry.json & isolated per-plugin kv.json (max 512 keys / 2 MiB)
  ├── builtin_plugins.rs           Compile-time native Rust plugin (Core Diagnostics)
  └── jni.rs                       15 JNI entry points for RustPluginBridge
rust/plugins/                      Standalone workspace with 4 reference WASM plugins:
  ├── privacy-shield/              Network, headers, proxy override, AdBlock, URL cleaner, anti-fingerprint
  ├── page-studio/                 Omnibox !bangs, focus CSS, Start-Page widget, theme accent, menu actions
  └── ai-reader-copilot/           AI prompt/response hooks, text_analyzer AI tool, translation/reader glossary
  └── ai-gateway-router/           API v2 CF Workers/SaaS AI gateway, virtual models, routing, dynamic tool, intercept
tools/plugins/build_plugins.py     Compiles & packages deterministic .mbplugin ZIPs + assets/plugins/catalog.json
```

On Android, `RustPluginBridge` (`:core:rust`) talks to `libmbrowser_core.so`, `PluginPackageRepository` (`:core:data`) handles asset/SAF/HTTPS+SHA-256 loading and per-profile plugin directory isolation (`filesDir/profiles/<profileId>/plugins/`), and `PluginsCoordinator` + `PluginCommandExecutor` (`:app`) connect hooks to GeckoView (`mbrowser_ext`), navigation, tabs, downloads, AI agent, translation, Reader/documents, Start-Page widgets, Browser Menu, and WCAG-checked theme accents.

---

## Authoring a Rust Plugin

1. Create a library crate with `crate-type = ["cdylib", "rlib"]` depending on `mbrowser-plugin-sdk` and `serde_json`.
2. Implement `MBrowserPlugin` (`Default + Send + Sync`) and export it via `export_plugin!(YourPlugin)`:

```rust
use mbrowser_plugin_sdk::{
    export_plugin, CleanUrlDecision, CleanUrlEvent, MBrowserPlugin, PluginCapability,
    PluginContext, PluginHookKind, PluginManifest, PLUGIN_API_VERSION,
};

#[derive(Default)]
pub struct MyPlugin;

impl MBrowserPlugin for MyPlugin {
    fn manifest(&self) -> PluginManifest {
        PluginManifest {
            id: "org.example.my-plugin".into(),
            name: "My Plugin".into(),
            version: "1.0.0".into(),
            api_version: PLUGIN_API_VERSION,
            author: "You".into(),
            description: "Strips custom tracking parameter".into(),
            description_ru: "Удаляет пользовательский параметр".into(),
            homepage: String::new(),
            min_mbrowser_version: "1.4.4".into(),
            default_priority: 100,
            capabilities: vec![PluginCapability::NetworkIntercept, PluginCapability::StorageKv],
            hooks: vec![PluginHookKind::CleanUrl],
            settings_schema: Vec::new(),
            ai_tools: Vec::new(),
            memory_limit_mb: Some(8),
            fuel_limit: Some(2_000_000),
        }
    }

    fn on_clean_url(&mut self, ctx: &PluginContext<'_>, event: &CleanUrlEvent) -> CleanUrlDecision {
        ctx.kv_inc_u64("seen");
        if event.url.contains("?trk=1") {
            CleanUrlDecision {
                url: Some(event.url.replace("?trk=1", "")),
                removed_params: vec!["trk".into()],
            }
        } else {
            CleanUrlDecision::default()
        }
    }
}

export_plugin!(MyPlugin);
```

3. Compile for `wasm32-unknown-unknown` and package into `.mbplugin` (ZIP containing `manifest.json` and `plugin.wasm`):

```bash
rustup target add wasm32-unknown-unknown
cargo build --release --target wasm32-unknown-unknown
python tools/plugins/build_plugins.py
```

---

## Hooks & Capabilities Reference

Every hook is gated by an O(1) atomic bitmask (`active_hook_mask()`), plugin `enabled && !fault_disabled` status, Incognito opt-in (`allow_incognito`), and granted capabilities.

| Bit | Hook (`PluginHookKind`) | Wire name | Subsystem | Required capability (any) |
| --- | --- | --- | --- | --- |
| 0 | `BeforeRequest` | `before_request` | `mbrowser_ext` `webRequest.onBeforeRequest` | `network.intercept`, `network.headers` |
| 1 | `ResponseHeaders` | `response_headers` | `mbrowser_ext` `webRequest.onHeadersReceived` | `network.headers` |
| 2 | `ResolveProxy` | `resolve_proxy` | Rust `resolve_proxy` | `proxy.override` |
| 3 | `AdblockCheck` | `adblock_check` | Rust `MBrowserKernel::check_adblock` | `adblock.override` |
| 4 | `CleanUrl` | `clean_url` | Rust `clean_url` | `network.intercept` |
| 5 | `FingerprintPolicy` | `fingerprint_policy` | Rust `build_anti_fingerprint_js` | `fingerprint.override` |
| 6 | `BeforeNavigate` | `before_navigate` | `NavigationTabsCoordinator::navigateToInput` | `navigation.intercept` |
| 7 | `PageEvent` | `page_event` | `GeckoEngineBinder::handlePageLoaded` | `dom.read`, `dom.write`, `dom.js` |
| 8 | `TabEvent` | `tab_event` | `NavigationTabsCoordinator` (create/select/close) | `tabs.read`, `tabs.write` |
| 9 | `DownloadIntercept` | `download_intercept` | `ArchiveDownloadsCoordinator::startDownload` | `downloads.intercept` |
| 10 | `AiPrompt` | `ai_prompt` | Cloud `ai_orchestrator/agent_turn/` & `OfflineAgentCoordinator` | `ai.hooks` |
| 11 | `AiResponse` | `ai_response` | Cloud `ai_orchestrator/agent_turn/` & `OfflineAgentCoordinator` | `ai.hooks` |
| 12 | `AiToolCall` | `ai_tool_call` | Cloud `ai_orchestrator/agent_turn/` (`plugin_*` tools) | `ai.tools` |
| 13 | `TranslateBlocks` | `translate_blocks` | `WebPageTranslationCoordinator` | `translation.hooks` |
| 14 | `DocumentText` | `document_text` | Reader mode & local book/document excerpt | `documents.hooks` |
| 15 | `UiRender` | `ui_render` | Menu items, Start-Page widgets, theme accent, cosmetic CSS, proxy rules | `ui.menu`, `ui.settings`, `ui.theme`, `ui.widgets` |
| 16 | `UiAction` | `ui_action` | User taps menu item, widget action, or settings button | same as `UiRender` |
| 17 | `SettingsChanged` | `settings_changed` | Saved plugin settings update | *(none)* |
| 18 | `AiModelCatalog` | `ai_model_catalog` | Plugin AI providers, virtual models & SHA-256 local/translation packs (`state_version` cached) | `ai.models` |
| 19 | `AiRouteSelect` | `ai_route_select` | Primary/fallback model selection, offline preference, clamped limits (respects `offlineOnly`) | `ai.routing` |
| 20 | `AiListTools` | `ai_list_tools` | Runtime dynamic `plugin_*` tool declarations (cloud & offline GBNF grammar) | `ai.tools` |
| 21 | `AiTransportResolve` | `ai_transport_resolve` | AI HTTPS gateway (`base_url_override`), path, proxy, headers, auth mode, body patch (Kill Switch & zero-leak key guard) | `ai.transport` |
| 22 | `AiToolIntercept` | `ai_tool_intercept` | `before`/`after` interception of built-in agent tools (re-validated SSRF/taint, untrusted wrapped) | `ai.tools` **+** `ai.hooks` |

### Risk Tiers

- **Standard:** `tabs.read`, `bookmarks.read`, `settings.read`, `ui.menu`, `ui.settings`, `ui.theme`, `ui.widgets`, `storage.kv`
- **Elevated:** `adblock.override`, `dom.read`, `dom.write`, `navigation.intercept`, `tabs.write`, `bookmarks.write`, `downloads.intercept`, `settings.write`, `ai.hooks`, `ai.tools`, `ai.models`, `ai.routing`, `translation.hooks`, `documents.hooks`
- **High:** `network.intercept`, `network.headers`, `proxy.override`, `fingerprint.override`, `dom.js`, `http.fetch`, `ai.transport`

---

## Security & Sandbox Guarantees

- **Zero `SecureVault` / Password Access:** Plugins only get an isolated per-profile `kv.json` (max 512 keys, 64 KiB/value, 2 MiB JSON-escaped total) with rollback on write errors and corrupt-file quarantine.
- **Reentrancy & WASM Engine Limits:** All host imports trap if invoked reentrantly from guest `mb_alloc`; `wasmi` runs with `EnforcedLimits::strict()`, multi-memory disabled (`memories(1)`), host fuel deductions, and `allow_start_fn(false)` plus strict probe limits during package inspection.
- **Incognito Isolation:** Off by default per plugin. Cloud AI (`isIncognito`), WebExtension (`checkAdblock`/request hooks), `clean_url`, and navigation hooks pass real incognito state; plugins permitted in Incognito get a separate ephemeral WASM instance and in-memory-only KV store (`disk_path: None`).
- **Fail-Closed Kill Switch & Forbidden Headers:** Proxy Kill Switch and incognito `Set-Cookie` stripping always take precedence. Header names require strict RFC 9110 `tchar`, values reject C0/DEL control chars, and transport/security headers (`Host`, `Authorization`, `Cookie`, `Set-Cookie`, `Referer`, `Origin`, `DNT`, `CSP`, `HSTS`, `X-Frame-Options`, `Access-Control-*`, `Sec-*`, etc.) are unconditionally rejected; redirects block loopback, private, link-local, metadata, and reflection hosts.
- **Sandboxed `http.fetch`:** Requires `http.fetch`, disabled in Incognito, HTTPS only, `GET`/`POST` only, no redirects, shared Tokio runtime with DNS timeout and per-call quota, honors MBrowser proxy routing (upgrading `socks5://` to `socks5h://` for remote DNS) and fail-closed Kill Switch, and pins resolved IPs against `public_ip`.
- **Declarative DOM & Fingerprint Safety:** `InjectDomPatch` and `extra_cosmetic_css` reuse declarative CSS safety checks (`url()`, `@import`, `</style>`, escapes blocked); arbitrary JS (`msg.js`) executes in `content.js` only when `allowJs === true`, NOT on `/mb-offline/` pages, and for the exact live `dom.js`-holding `jsOwnerPluginId`. `FingerprintPatch.do_not_track` configures `navigator.doNotTrack` declaratively; `FingerprintPatch.extra_js` requires **both** `fingerprint.override` and `dom.js`.
- **Package Validation:** `.mbplugin` archives are capped at 16 MiB compressed / 32 MiB uncompressed / 128 entries, checked against path traversal, symlinks, and duplicate entries, selectively decompressed (`manifest.json` + `plugin.wasm`), dry-run compiled/instantiated with zero capabilities and disabled `(start)`, verified for full manifest equality, protected against overwriting built-in native plugin IDs, and SHA-256 checked on load (as well as mandatory on bundled catalog installs).
- **Fault Isolation:** Panics, WASM traps, and fuel exhaustion are caught per call. After 5 consecutive faults, a plugin is automatically disabled and persisted to `registry.json` until the user inspects its console logs and clicks **Reset faults**.
- **Permission Escalation Detection:** Reinstalling/updating a plugin highlights newly requested capabilities in the confirmation sheet, preserves previously granted permissions and disabled status, and leaves newly escalated `HIGH`-risk capabilities unchecked by default.

---

## Managing Plugins in MBrowser

Open **Settings → Rust Plugins** (or the quick button inside **Settings → AMO Extensions**):

- **Installed tab:** Import a `.mbplugin` file via Android SAF, download from an HTTPS URL (with optional SHA-256 pinning), toggle plugins on/off, configure dynamic settings, revoke permissions live, adjust execution priority, inspect console logs/fuel/fault telemetry, clear isolated KV storage, or uninstall WASM plugins.
- **Catalog tab:** Inspect and install the 4 bundled reference plugins (`Privacy Shield`, `Page Studio`, `AI & Reader Copilot`, `AI Gateway & Router`).

## Plugin API v2: AI Models, Routing, Network Transport & Agent Security

- **Zero-Leak API-Key Policy:** WASM plugins **never** receive user provider `api_key` values or proxy credentials in `AiTransportEvent`, `AiRouteSelectEvent`, or `host_browser_query`. When `ai.transport` overrides `base_url_override` to a different origin, the Rust/Kotlin host automatically strips `Authorization` unless the user explicitly enables the per-plugin **Forward my API keys to plugin gateways** opt-in (`allow_api_key_forwarding`, default `false`, auto-reset whenever `ai.transport` is revoked or escalated). Plugin-modified HTTP transport disables redirects (`Policy::none()` / `instanceFollowRedirects = false`) to block 302 auth leaks.
- **Cloudflare Workers & Custom SaaS Gateways:** Reference plugin `ai-gateway-router` (`apiVersion = 2`) demonstrates contributing virtual zero-key HTTPS models (`plugin:<id>:<slug>`), routing tasks between gateway and local offline models, setting custom auth headers (`X-GW-Key` / `Authorization`), overriding AI proxies, exposing redacted dynamic tools (`gateway_status`), and enriching `search_web` queries.
- **Strict Boundaries & Offline-Only Guarantee:** `AiModelCatalog` accepts only public HTTPS URLs and requires 64-hex `sha256` plus safe `.gguf` filenames for downloadable packs. `AiRouteSelect` cannot bypass `offlineOnly == true` or switch mode to `modify_code`. `AiTransportResolve` cannot bypass the proxy Kill Switch, strips forbidden headers/body keys (`messages`, `tools`, `prompt`, `system`), and upgrades `socks5://` to `socks5h://`. `OfflineAgent` validates dynamic `plugin_*` tool names against `^plugin_[a-z0-9_]{1,56}$` before generating GBNF rules.
- **UI Transparency Banners:** Warning banners (`SemanticTone.WARNING` / `ERROR`) are displayed in `PluginPermissionSheet`, `PluginDetailScreen`, `PluginsScreen`, `ModelsScreen`, and `AgentScreen` (filtered by `allowIncognito` in Incognito) whenever AI-controlling or transport-overriding plugins are installed or active.
