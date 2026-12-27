<div align="center">

<img src="docs/assets/banner.svg" alt="MBrowser — Native Android Browser" width="100%" />

<br />

<h3>Native Android Browser powered by Kotlin, Rust, and GeckoView — with Privacy, On-Device AI, OCR &amp; Reader</h3>

<p>
  <strong>English</strong> · <a href="README.ru.md">Русский</a>
</p>

<p>
  <a href="https://github.com/Blank12980/MBrowser/releases/latest"><img src="https://img.shields.io/badge/Download-APK-155B5D?style=for-the-badge&logo=github" alt="Download APK" /></a>
  <a href="https://github.com/Blank12980/MBrowser/actions/workflows/build-apk.yml"><img src="https://img.shields.io/github/actions/workflow/status/Blank12980/MBrowser/build-apk.yml?branch=main&style=for-the-badge&label=Android%20CI" alt="Android CI" /></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-365F3D?style=for-the-badge&logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/16%20KiB-Page%20Size%20Ready-54436E?style=for-the-badge" alt="16 KiB Ready" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache--2.0-825313?style=for-the-badge" alt="Apache-2.0 License" /></a>
</p>

<p>
  <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin Jetpack Compose" />
  <img src="https://img.shields.io/badge/Rust-JNI%20Core-DEA584?style=flat-square&logo=rust&logoColor=black" alt="Rust JNI Core" />
  <img src="https://img.shields.io/badge/Engine-GeckoView%20162-FF7139?style=flat-square&logo=firefox&logoColor=white" alt="GeckoView" />
  <img src="https://img.shields.io/badge/Offline%20LLM-llama.cpp%20%2B%20Qwen3.5-155B5D?style=flat-square" alt="llama.cpp" />
  <img src="https://img.shields.io/badge/OCR%20%26%20Translate-ONNX%20%2B%20Tesseract%20%2B%20Rust%20FMM-20231F?style=flat-square" alt="OCR & Translation" />
</p>

<p>
  <a href="https://github.com/Blank12980/MBrowser/releases/latest"><strong>Download the arm64-v8a APK</strong></a>
  &nbsp;·&nbsp;
  <a href="https://github.com/Blank12980/MBrowser/releases/tag/translation-models-v1">Offline Translation Packs</a>
  &nbsp;·&nbsp;
  <a href="#android-browser-comparison">Comparison &amp; Benchmarks</a>
  &nbsp;·&nbsp;
  <a href="DESIGN.md">Design System</a>
  &nbsp;·&nbsp;
  <a href="ARCHITECTURE.md">Architecture (RU)</a>
  &nbsp;·&nbsp;
  <a href="PASSPORT.md">Tech Passport (RU)</a>
  &nbsp;·&nbsp;
  <a href="DEPLOY.md">Deploy &amp; Releases (RU)</a>
  &nbsp;·&nbsp;
  <a href="SECURITY.md">Security Policy</a>
  &nbsp;·&nbsp;
  <a href="CHANGELOG.md">Changelog (RU)</a>
</p>

</div>

---

**MBrowser** is a zero-telemetry native Android browser combining **Mozilla GeckoView**, a **Jetpack Compose** editorial interface, and a **Rust** native core via JNI. Built as a self-contained mobile workspace, it integrates dual ad-blocking, per-site proxy routing, an AI assistant with a hardened on-device `llama.cpp` multi-model runtime, on-device webpage and comic translation, multi-engine OCR, a book/PDF/office document reader with TTS narration, and live storage & RAM diagnostics.

> The in-app UI supports **English** (default) and **Russian**, with live zero-recreation language switching in Settings (see [DESIGN.md](DESIGN.md)).

---

## Screenshots

<table>
  <tr>
    <td align="center" width="33%">
      <img src="docs/screenshots/01-home-light.png" alt="Home Screen (Light Theme)" width="250" /><br />
      <sub><strong>Home Screen</strong> · Light Theme</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/02-home-dark.png" alt="Home Screen (Dark Theme)" width="250" /><br />
      <sub><strong>Home Screen</strong> · Dark Theme</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/03-web-browsing.png" alt="Web Browsing in GeckoView" width="250" /><br />
      <sub><strong>Web Browsing</strong> · GeckoView + Bottom Dock</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="33%">
      <img src="docs/screenshots/04-browser-menu.png" alt="Browser Menu" width="250" /><br />
      <sub><strong>Browser Menu</strong> · Quick Page Actions</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/05-ai-assistant.png" alt="Built-in AI Assistant" width="250" /><br />
      <sub><strong>AI Assistant</strong> · Attached Page Context</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/06-privacy-proxy.png" alt="Privacy and AdBlock" width="250" /><br />
      <sub><strong>Privacy</strong> · AdGuard, uBlock, Proxy</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="33%">
      <img src="docs/screenshots/07-library.png" alt="Library" width="250" /><br />
      <sub><strong>Library</strong> · Bookmarks, Books, Offline</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/08-models-ai.png" alt="AI Models and Offline Agent" width="250" /><br />
      <sub><strong>AI Models</strong> · Offline Qwen3.5 &amp; Providers</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/09-data-memory.png" alt="Data and Memory" width="250" /><br />
      <sub><strong>Data &amp; Memory</strong> · Storage &amp; RAM PSS</sub>
    </td>
  </tr>
</table>

---

## Key Features

### Web Engine & Editorial UI
- **Zero-telemetry Mozilla GeckoView** paired with the built-in `mbrowser_ext` WebExtension for network routing, header/cookie filtering, DOM manipulation, and resilient long-strip image loading while reading manga.
- **Bilingual EN / RU Interface & Design System ([DESIGN.md](DESIGN.md))**: English (default) and Russian resources (`values/` & `values-ru/`) with live zero-recreation switching via `AppLocaleManager`, 5 themes (System, Light, Light High Contrast WCAG AAA, Dark, Dark OLED High Contrast), and 6 accent presets plus custom HEX contrast verification.
- **Profiles, Navigation & Android Integrations**: isolated profiles with dynamic launcher shortcuts, separate standard and Incognito tab collections, pinning, sleeping, freezing, tab groups, undo close, find-in-page, per-site zoom, optional pull-to-refresh (off by default), Reader mode, Picture-in-Picture, system print, Android Autofill, live search suggestions, `MediaSession` lock-screen controls, `SEND`/`PROCESS_TEXT` share intents, and a smooth collapsible bottom toolbar.
- **Update Center (GitHub Releases)**: checks official and optional pre-release builds directly via GitHub Releases with zero telemetry, selects the matching ABI APK, supports resumable foreground-service downloads through proxies, verifies `SHA256SUMS.txt` and APK signing certificates, renders release notes, and launches the Android package installer.
- **Backup & Zero-Knowledge Cloud E2EE Sync**: full SAF folder backup/restore (`MBE2` / `MBVK`, `PBKDF2-HMAC-SHA256` + `AES-256-GCM`) across debug and release builds, plus optional cross-device E2EE sync for bookmarks, reading list, OPDS catalogs, book progress, proxy/AdBlock rules, and (optionally) passwords via a self-hostable Cloudflare Workers template ([workers/sync-gateway](workers/sync-gateway/)).
- **Mozilla Add-ons (AMO) Extensions**: search and install Android-compatible Firefox WebExtensions directly from AMO or via HTTPS `.xpi` URLs, toggle enabled state, allow/deny Incognito access, open extension options pages, and uninstall add-ons.
- **Hybrid Rust Plugin System v2 ([docs/plugins.md](docs/plugins.md))**: install sandboxed Rust → WASM `.mbplugin` packages (`wasmi 2.0.6`, zero W^X issues) or enable compile-time native Rust plugins sharing the same `MBrowserPlugin` SDK trait, with 23 subsystem hooks (network, headers, proxy, AdBlock, URL cleaning, fingerprint, navigation, DOM, tabs, downloads, AI model packs, AI routing, Cloudflare Workers/SaaS AI gateways, dynamic cloud/offline tools & tool interception, translation, documents, menu/widgets/theme UI), 29 granular capabilities, zero-leak API-key transport protection, Incognito opt-in isolation, UI warning banners, and 4 bundled reference plugins (`Privacy Shield`, `Page Studio`, `AI & Reader Copilot`, `AI Gateway & Router`).
- **Customizable Start Page**: theme-matched, solid color, or built-in/local background image with dimming and independent text scrim settings.

### Privacy, AdBlock & Per-Site Proxy
- **Dual Rust Ad-Blocker 2.0** (`adblock` crate): **AdGuard** and **uBlock Origin** subscription engines (AdGuard Base/Tracking/Annoyances, uBlock Filters/Privacy, EasyList RU with ETag auto-updates), custom filter rules, DOM collapsing of blocked ad containers, and URL tracking parameter stripping.
- **Per-site proxy & Tor (Orbot) Profile.** Long-press an HTTP/HTTPS link to assign a per-site SOCKS5/HTTP proxy. Under Privacy → Proxy, a built-in `Tor (Orbot SOCKS5)` (`127.0.0.1:9050`) preset performs loopback SOCKS5 checks with zero DNS leaks, launches Orbot, and activates Kill Switch + hardened WebRTC/Client Hints protection in one tap. Android 17 `ACCESS_LOCAL_NETWORK` permission handling is pre-integrated.
- **Kill Switch, Anti-Fingerprinting, Biometrics & Camera Privacy**: Kill Switch blocks route leaks; optional `BiometricPrompt` lock secures app launch; Rust-generated anti-fingerprint JS and JPEG EXIF / MP4 `©xyz` metadata stripping/spoofing protect captures; secrets live in `SecureVault` (Android Keystore AES-256).

### Built-In AI Assistant & Multiple On-Device Local LLMs
- **Multiple Local GGUF LLMs (`llama.cpp` 0.1.155)**: run a curated 7-model HTTPS + SHA-256 GGUF catalog (including `Qwen3.5-0.8B/2B`, `Qwen3-1.7B/4B`, `Llama-3.2-1B`, `Gemma-3-1B`, and `Phi-4-mini`), import custom `.gguf` files via Android SAF, or download from validated public HTTPS links with SHA-256 checks, GGUF v2/v3 header inspection (`GgufHeaderInspector`), and per-model tuning (`ctxSize`, threads, `maxTokens`, temperature, `topP`, `repeatPenalty`).
- **Hardened AI Agent Security**: declarative allowlisted CSS and typed `dom_ops` page patches without arbitrary `eval`, strict `documentId` binding, proxy-credential and token redaction, nonced prompt isolation boundaries with untrusted-fetch taint confirmation, SSRF host checks, and handle-registered C++ JNI sessions with atomic cancellation (see [SECURITY.md](SECURITY.md)).
- **Cloud OpenAI-Compatible Providers**: built-in presets for **OpenRouter**, **OpenAI**, **Google Gemini**, **Anthropic (OpenAI-compat)**, **DeepSeek**, **Fish Audio**, and custom endpoints.
- **Per-Feature Model Routing**: independent primary and fallback routing for text translation, image translation, image generation, assistant, Decision Gate, ASR, and TTS.
- **Full AI Telemetry**: token usage (including cached tokens), TTFT, throughput, stage timings, cost estimates, and a request inspector showing prompts, attachments, tool calls, and reasoning.

### Webpage, Image & Comic Translation + Multi-Engine OCR
- **Offline Text Translation & Local SLM**: **MarianMT ONNX INT8** packs (`en`, `ja`, `ko`, `zh` → `ru` from [`translation-models-v1`](https://github.com/Blank12980/MBrowser/releases/tag/translation-models-v1)), TFLite (`LiteRT`), ML Kit, a local SLM translator, and cloud LLMs with Rust chunking and output validation.
- **Image, Manga & Comic Pipelines**: **FastVision** and **Hybrid Atlas VLM** pipelines with CJK/Cyrillic per-series glossaries (`SeriesGlossaryCache`), native **Rust Telea FMM** text retouching (`inpaint.rs`), and gutter-aware slicing for tall manga strips.
- **Multi-Engine OCR**: **PaddleOCR (ONNX Runtime)**, **Tesseract 5**, **Google ML Kit** (Latin / CJK), and **Xiaomi-OCR-0 / Vision AI** fallback.

### Speech-to-Speech Translation for Audio and Video

Open **Menu → Speech translation**. Use the active player or long-press the specific audio or video on a page and choose **Translate speech**. To process a recording on your device, choose **Select file**. Review the mode, language and voice before starting.

- **Cloud** sends speech clips to an audio-capable LLM and translated text to TTS. **Hybrid** uses SenseVoice on the device and sends only text to both models. Configure providers under AI Models. Both services may incur charges.
- **Offline** translates English, Japanese, Korean or Chinese into Russian. Install SenseVoice, the MarianMT language pair and a Piper voice (Dmitri or Irina) from the model catalog. Silero VAD is optional. Loading a video from a website still requires connectivity.
- **On a page & transcription**, a binary loopback server streams dubbed audio to Web Audio, supports live MSE/HLS subtitle capture, and includes `TRANSCRIBE_ONLY` mode with auto language detection and `SRT`/`Markdown` export. Large static files require HTTP byte ranges; DRM-protected streams are unsupported.
- **For a file**, save the MP4 and SRT subtitles before closing the result sheet. Compatible video tracks are copied without re-encoding. You can include the original audio as a second track.

### Library, Documents, Books, Comics & TTS Narration
- **Bookmarks & Offline Archives**: Netscape HTML bookmark import/export (folders, tags, notes), offline reading snapshots, full-page ZIP archiving, and a local HTTP server for offline playback.
- **Built-in File Viewers**:
  - **PDF** (`pdfbox-android`) with text extraction, OCR, persistent bookmarks (`PdfStateStore`), and standard `PDAnnotationTextMarkup` highlights;
  - **E-Books**: streaming `EPUB` 2/3 parser (`EpubZipReader` bypassing the 32 MiB cap), `FB2`, `FB2.ZIP` / `FBZ`, `MOBI`, `PRC`, `AZW`, `AZW3`, a proxy-aware **OPDS 1.2/2.0** catalog client, and an offline tap-word dictionary;
  - **Comics**: Comic Reader 2.0 (`CBZ` & `CBR` via Rust `rar-reader`) with LTR / Manga RTL / Webtoon modes, pinch-zoom, translated-page disk cache, and translated `CBZ` export;
  - **Office & Text**: `DOCX`, `XLSX`, `PPTX`, `ODT`, `ODS`, `ODP`, `RTF`, `Markdown`, `JSON`, sandboxed `HTML`/`XHTML`/`MHTML` viewer (Preview, Reader, Source, 5 themes, Inspector), `CSV/TSV`, and syntax-highlighted code (including HTML/XML/SVG).
- **Book TTS Narration**: background playback service, multi-minute lookahead buffering, offline Piper narration using Rust Russian G2P (`russian_g2p/`), sleep timer, and optional LLM emotional markup.

### Storage, Memory Control & 16 KiB Page Size
- **Data & Memory Screen**: storage breakdown by category, per-process **RAM PSS** (main process vs. GeckoView engine processes), Java/native heap meters, and one-tap background tab unloading (preserving active, pinned, frozen, and Incognito tabs).
- **Rust Cache & Compression**: intermediate WebP/JPEG image compression and per-site LRU cache quotas.
- **16 KiB Page Size Ready (Android 15/16)**: `-Wl,-z,max-page-size=16384` ELF alignment across Rust, C++ (`llama.cpp`), and bundled native libraries, verified alongside 16 KiB `zipalign`.
- **Developer Tools**: filterable app log viewer with `TXT`/`JSON` export, local stress tests, and self-diagnostics.

---

## Roadmap

- Interactive speaker voice preservation / cloning for speech translation.
- Expanded native plugin APIs built on top of WebExtensions.
- Native routing over **GNUnet**, **ZeroNet**, **Freenet**, and **I2P** overlay networks.

---

## Android Browser Comparison

Competitor baseline as of December 8, 2026; **MBrowser 1.3.0** metrics updated on December 13, 2026 ([commit `6e9ac13`](https://github.com/Blank12980/MBrowser/commit/6e9ac13)). MBrowser 1.3.0 is compared against Chrome, Firefox, Brave, and Yandex Browser under identical Android emulator scenarios. The feature table is based on MBrowser's source code and official vendor documentation.

| Browser | Engine | Distinguishing Features | Considerations When Choosing |
| --- | --- | --- | --- |
| [**MBrowser**](https://github.com/Blank12980/MBrowser) | GeckoView | Per-site SOCKS5/HTTP proxy & Tor (Orbot), AMO WebExtensions, self-hosted E2EE cloud sync, offline agent with browser tools, OCR & book/comic/office reader | Offline models and the optional Cloudflare Workers sync gateway must be configured by the user. Data portability works via SAF folder backups and zero-knowledge E2EE sync. [Architecture](ARCHITECTURE.md) · [Sync Gateway](workers/sync-gateway/) |
| [**Google Chrome**](https://www.google.com/chrome/) | Chromium / Blink | Saving pages for offline reading, Google Translate, Lens, and Google account integration | Page translation sends text to Google Translate. Gemini availability in Chrome on Android depends on region, app version, account, and device. [Saving pages](https://support.google.com/chrome/answer/7343019?co=GENIE.Platform%3DAndroid) · [Translation](https://support.google.com/chrome/answer/173424?co=GENIE.Platform%3DAndroid) · [Gemini eligibility](https://support.google.com/gemini/answer/17140089?co=GENIE.Platform%3DAndroid) |
| [**Firefox**](https://www.mozilla.org/firefox/mobile/) | GeckoView | Extensions, Enhanced Tracking Protection, Mozilla Sync, and local web page translation | Offline translation is available for downloaded languages. Experimental summaries of English-language pages are generated in the cloud. [Extensions](https://support.mozilla.org/en-US/kb/find-and-install-add-ons-firefox-android) · [Translation](https://support.mozilla.org/en-US/kb/android-translation) · [Sync](https://support.mozilla.org/en-US/kb/sync) · [Page summaries](https://support.mozilla.org/en-US/kb/summarize-pages-android) |
| [**Brave**](https://brave.com/) | Chromium / Blink | Out-of-the-box Shields ad and tracker blocking, Brave Sync, and the Leo assistant | Built-in translation and Leo responses use server-side processing. [Shields](https://brave.com/shields/) · [Privacy and data handling](https://brave.com/privacy/browser/) · [Sync](https://support.brave.app/hc/en-us/articles/360021218111-How-do-I-set-up-Sync) |
| [**Yandex Browser**](https://browser.yandex.com/) | Chromium / Blink | Alice AI, page, image, and video translation, built-in ad filtering, extensions, and Yandex ID sync | Includes an EPUB, FB2, and MOBI reader with narration. Pages can be saved as PDF. [Translation](https://yandex.ru/support/browser-mobile-android-phone/ru/navigation/translation) · [Reader](https://yandex.ru/support/browser-mobile-android-phone/ru/navigation/reader) · [Ad filtering](https://yandex.ru/support/browser-mobile-android-phone/ru/security/adv-protection) · [Extensions](https://yandex.ru/support/browser-mobile-android-phone/ru/personal-settings/extensions) · [Sync](https://yandex.ru/support/browser-mobile-android-phone/ru/devices/sync) |

MBrowser's strength lies in combining a per-site proxy (with a one-tap Tor/Orbot profile), AMO WebExtensions, self-hosted E2EE cloud sync, offline web archives, a comic/e-book/office reader, and a local agent capable of managing tabs and searching books or saved pages. Firefox also translates pages locally, Yandex Browser translates images and video and narrates books, and Brave provides ready-to-use blocking defaults. After replacing OpenCV with native Rust inpainting and trimming native assets in `1.3.0`, MBrowser's x86_64 APK shrank from 351.7 MiB to 135.7 MiB (127.9 MiB on ARM64)—matching Firefox and staying substantially smaller than Chrome, Yandex Browser, and Brave. Optional offline model weights still live outside the APK, and cross-device E2EE sync requires deploying the included Cloudflare Worker template rather than relying on vendor-hosted account sync.

### Testbed and Methodology

| Profile | Android | Virtual Resources | Memory Page Size |
| --- | --- | --- | --- |
| Constrained | Android 14, API 34, Google Play r14 | 2 vCPU, 2 GiB RAM | 4 KiB |
| Extended | Android 17, API 37.0, Google Play r4 | 4 vCPU, 4 GiB RAM | 16 KiB |

Host testbed: Windows 11 26H1, Intel Core i5-14400F, 32 GiB RAM, Android Emulator 36.5.11, WHPX, and SwiftShader software graphics. Both profiles are x86_64, 1080 × 2400, 60 Hz. Scenarios ran sequentially with a single active emulator at a time. Browsers completed initial setup without signing into accounts and without extra installed extensions. Differences between profiles simultaneously include the Android version, RAM size, vCPU count, and memory page size.

| Browser | Version on Both Profiles | x86_64 Install Files, MiB | Build Source |
| --- | --- | ---: | --- |
| **MBrowser** | 1.3.0 | 135.7 | Release with R8 and local signing, source [`6e9ac13`](https://github.com/Blank12980/MBrowser/commit/6e9ac13) ([v1.3.0 release](https://github.com/Blank12980/MBrowser/releases/tag/v1.3.0)) |
| Chrome | 145.0.7632.218 | 267.9 | APK and Trichrome from the Android 17 image, installed on both profiles ([Google Chrome](https://www.google.com/chrome/) · [Google Play](https://play.google.com/store/apps/details?id=com.android.chrome)) |
| Firefox | 161.0.1 | 136.2 | [Mozilla Archive](https://archive.mozilla.org/pub/fenix/releases/161.0.1/android/fenix-161.0.1-android-x86_64/) |
| Brave | 1.100.62 | 388.0 | [Brave Android Release](https://github.com/brave/brave-browser/releases/tag/v1.100.62), `BraveMonox64.apk` |
| Yandex Browser | 26.11.2.62 | 273.4 | [Google Play](https://play.google.com/store/apps/details?id=com.yandex.browser) via Aurora Store, base APK and two installed split APKs with Yandex signature |

The ARM64 release of MBrowser 1.3.0 is 127.9 MiB (down from 293.4 MiB in 1.1.5). Competitor builds retain their December 8, 2026 baseline. Sizes in the table refer to the files used on the testbed, including Trichrome for Chrome. Installed app size, cache, and downloaded models depend on the device and scenario. Chrome 145 matches the image version, while the stable Chrome for Android branch had already reached 158 as of the December 8 baseline date. [Chrome Releases](https://chromereleases.googleblog.com/2026/12/chrome-for-android-update.html)

- **Cold launch.** `adb shell am start -W -S` opens the same local page via an Android Intent. `TotalTime` reports time until the first Activity display. Separately, the interval from issuing the command on the host until the request sent by the page's JavaScript is measured; this includes ADB overhead. [Android Launch Time Metrics](https://developer.android.com/topic/performance/issues/launch-time)
- **DOM and Canvas.** 30 measured layout mutations across 2,400 elements after 5 warmup passes. Each pass updates padding, rewrites part of the text, and reads geometry. Canvas 2D draws 1,800 rectangles per frame in a 720 × 480 buffer. After 20 warmup frames, the p95 interval between `requestAnimationFrame` callbacks and the share of intervals strictly over 25 ms are recorded.
- **Memory.** PSS is the sum Android reports for the package's processes in `dumpsys meminfo --package` after the workload completes. This is a point-in-time snapshot. Memory under tab load is measured separately.
- **Data and network.** Cache Storage writes, reads, and verifies 20 files of 1 MiB each. A local HTTP server first aborts the response at 32 KiB out of 256 KiB declared, then delivers the full file in 32 KiB chunks with a 40 ms pause. The retry is sent by the test page. All workload pages are served from the host over `adb reverse`.
- **Tabs and restart.** The page opens the next tab by clicking a `target="_blank"` link. Each test tab creates 200 elements and fills an 8 MiB buffer. A counter confirms how many pages executed JavaScript. After writing a key to `localStorage`, the test waits five seconds, force-stops the process, and verifies reading the key on a fresh launch. Three returns from background via Home are then checked.
- **Speedometer 3.1.** Local BrowserBench copy from revision `1386415`, full set of subtests, three iterations in a single run. In landscape orientation at 180 dpi, all browsers are given `width=device-width, initial-scale=1`. The inner workload viewport is 800 × 600 CSS px. The table includes measurements with a visible page and an outer viewport of at least 850 × 650 CSS px. [Speedometer 3.1](https://www.browserbench.org/Speedometer3.1/)
- **JetStream 3.0.** Local BrowserBench copy from revision `06785cf`. All browsers ran four tasks: `8bitbench-wasm`, `web-ssr`, `typescript-lib`, and `regexp-octane`. The score is calculated over this subset. [JetStream 3.0](https://www.browserbench.org/JetStream3.0/)

### Launch, DOM, Rendering, and Memory

All five browsers completed five repetitions on each profile (MBrowser 1.3.0 measured on December 13, 2026; Chrome, Firefox, Brave, and Yandex Browser from the December 8, 2026 baseline). Values in cells show median and range `[min–max]`. For DOM and Canvas, p95 is first computed within each run. Lower is better.

| Android | Browser | Runs | To First Screen, ms | To JS Signal, ms | DOM p95, ms | Canvas p95, ms | Canvas Intervals >25 ms of 180 | PSS, MiB |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 14 | **MBrowser** | 5/5 | 1077 [944–1898] | 3922 [3625–8250] | 38.0 [34.0–176.0] | 66.7 [66.7–166.7] | 180 [179–180] | 435 [325–455] |
| 14 | Chrome | 5/5 | 1566 [1337–1823] | 3046 [3031–3641] | 31.5 [26.8–50.4] | 33.3 [16.8–33.3] | 10 [4–11] | 391 [382–503] |
| 14 | Firefox | 5/5 | 2673 [2563–3213] | 4079 [3907–4703] | 35.0 [32.0–58.0] | 66.7 [66.7–66.7] | 180 [179–180] | 461 [446–467] |
| 14 | Brave | 5/5 | 1695 [1626–1860] | 3625 [3360–3875] | 52.8 [34.1–76.7] | 16.8 [16.8–33.2] | 9 [3–11] | 444 [439–454] |
| 14 | Yandex Browser | 5/5 | 1897 [1610–2002] | 4157 [3797–4250] | 53.8 [49.7–102.3] | 33.4 [33.3–33.4] | 29 [22–36] | 437 [424–440] |
| 17 | **MBrowser** | 5/5 | 800 [642–1063] | 2000 [1875–4719] | 29.0 [26.0–73.0] | 66.7 [66.7–216.7] | 180 [177–180] | 408 [407–439] |
| 17 | Chrome | 5/5 | 1168 [1064–1265] | 2219 [2078–2906] | 32.0 [25.0–55.0] | 66.7 [66.6–66.8] | 180 [180–180] | 470 [371–480] |
| 17 | Firefox | 5/5 | 1821 [1684–2088] | 1985 [1734–2296] | 28.0 [27.0–33.0] | 66.7 [66.7–66.7] | 180 [180–180] | 415 [408–486] |
| 17 | Brave | 5/5 | 1125 [1103–1255] | 2453 [2265–2484] | 38.9 [34.0–45.9] | 66.7 [66.6–66.7] | 180 [180–180] | 228 [223–233] |
| 17 | Yandex Browser | 5/5 | 1020 [992–1430] | 1907 [1781–2984] | 42.7 [36.3–122.6] | 66.7 [66.7–83.3] | 179 [178–179] | 492 [468–510] |

MBrowser 1.3.0 posted the lowest median time to first screen on **both** profiles: **1077 ms** on Android 14 (489 ms faster than Chrome) and **800 ms** on Android 17 (220 ms faster than Yandex Browser and 309 ms faster than MBrowser 1.1.5). Time to JS signal on Android 17 also dropped from 2578 ms to **2000 ms**, ahead of Chrome (2219 ms) and Brave (2453 ms) and within 15–93 ms of Firefox and Yandex Browser. After the main workload, MBrowser used **435 MiB** PSS on Android 14 (lower than Firefox, Brave, and Yandex Browser) and **408 MiB** on Android 17 (lower than Firefox, Chrome, and Yandex Browser; second only to Brave at 228 MiB). Launch ranges across several browsers overlap.

### BrowserBench Benchmarks

Higher scores are better. The `±` sign denotes the half-width of the 95% confidence interval computed by Speedometer itself over three iterations. The intervals of these runs overlap within each profile. For the JetStream subset, one run was executed per browser and profile.

| Browser | Speedometer 3.1 · Android 14 | Speedometer 3.1 · Android 17 | JetStream 3.0 Subset · Android 14 | JetStream 3.0 Subset · Android 17 |
| --- | ---: | ---: | ---: | ---: |
| **MBrowser** | 7.55 ± 1.0 | 10.80 ± 3.7 | 35.22 | 48.91 |
| Chrome | 8.73 ± 0.33 | 10.70 ± 2.5 | 38.34 | 46.36 |
| Firefox | 8.98 ± 3.4 | 12.10 ± 3.5 | 40.07 | 49.17 |
| Brave | 8.93 ± 2.2 | 12.00 ± 1.5 | 34.65 | 61.58 |
| Yandex Browser | 6.48 ± 2.3 | 9.04 ± 1.8 | 25.65 | 51.28 |

In the JavaScript and WebAssembly subset, MBrowser 1.3.0 more than doubled its Android 14 JetStream score from 17.33 to **35.22** (ahead of Brave at 34.65 and Yandex Browser at 25.65). On Android 17, MBrowser reached **48.91**, ahead of Chrome (46.36) and close to Firefox (49.17), with overlapping Speedometer 3.1 confidence intervals across the leading browsers.

### Stress Tests and Recovery

Cache verification ran in every main-series run. The tab-chain and HTTP-abort scenarios were each executed once per browser and profile. The tab count shows completion of the chain; Android and the browser could unload background pages during the test.

| Android | Browser | 20 MiB Cache Integrity | HTTP Abort, First Response | Retry Data | Tabs | PSS After Tabs, MiB | Key Survived Stop | Background Returns |
| --- | --- | ---: | --- | ---: | ---: | ---: | --- | --- |
| 14 | **MBrowser** | 5/5 | 32 KiB without error | 256 KiB | 20/20 | 576 | Yes | 3/3 |
| 14 | Chrome | 5/5 | `fetch` error | 256 KiB | 20/20 | 684 | Yes | 3/3 |
| 14 | Firefox | 5/5 | 32 KiB without error | 256 KiB | 20/20 | 667 | Yes | 3/3 |
| 14 | Brave | 5/5 | `fetch` error | 256 KiB | 20/20 | 744 | Yes | 3/3 |
| 14 | Yandex Browser | 5/5 | `fetch` error | 256 KiB | 20/20 | 944 | Yes | 3/3 |
| 17 | **MBrowser** | 5/5 | 32 KiB without error | 256 KiB | 20/20 | 499 | Yes | 3/3 |
| 17 | Chrome | 5/5 | `fetch` error | 256 KiB | 20/20 | 791 | Yes | 3/3 |
| 17 | Firefox | 5/5 | 32 KiB without error | 256 KiB | 20/20 | 578 | Yes | 3/3 |
| 17 | Brave | 5/5 | `fetch` error | 256 KiB | 20/20 | 232 | Yes | 3/3 |
| 17 | Yandex Browser | 5/5 | `fetch` error | 256 KiB | 20/20 | 999 | Yes | 3/3 |

In this HTTP/1.0 scenario, MBrowser and Firefox returned the truncated response body without throwing an exception when reading via `fetch`, whereas Chrome, Brave, and Yandex Browser reported an error. After the retry request, all five browsers received and byte-verified 256 KiB. MBrowser 1.3.0 further reduced tab-chain memory usage to **576 MiB** on Android 14 (**lowest** among all five browsers) and **499 MiB** on Android 17 (second-lowest behind Brave, beating Firefox, Chrome, and Yandex Browser).

In the light control scene with a single moving rectangle, MBrowser 1.3.0 recorded p95 of 33.3 ms on Android 14 and 16.7 ms on Android 17 (versus 16.7–16.8 ms for the December 8 baseline). In the heavy Canvas scene on Android 14, both GeckoView-based browsers had noticeably more intervals exceeding 25 ms than the three Chromium-based browsers. On Android 17, heavy-scene p95 values converged across all browsers around 66.7 ms.

### Built-in MBrowser Checks

The local mixed Rust/JNI stress test checks ad-block rules, strips URL tracking parameters, looks up an entry in the model benchmark catalog, and reads cache statistics. The high-load run executes 240 rounds of 200 operations. Latencies in the table apply to an entire round. One run was executed on each profile in a release build.

| Android | Operations | Errors | Total Time, ms | Mean, ms | p95, ms | Max, ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 14 | 48,000 | 0 | 1544 | 6.28 | 17.98 | 43.47 |
| 17 | 48,000 | 0 | 723 | 2.96 | 6.71 | 17.33 |

The test APK passed **7** `@SmallTest` smoke tests and **13** `@LargeTest` Compose/device E2E tests on each profile, covering startup, storage migration, resumable download, local runtime launch, translation catalog, navigation and tabs, offline saving, local document reading, settings, speech processing, and AI screens. On the host, **60** Rust unit tests passed with `cargo test --locked --jobs 2`. [Test commands and suite composition (RU)](PASSPORT.md#3-команды-разработки-проверки-и-сборки)

Physical ARM64 devices, battery drain, DRM, translation quality, and model outputs are outside the scope of this measurement. Network figures apply to the local HTTP scenario. Account features, cloud providers, and extensions are described based on the sources in the feature comparison table. During setup, the ARM64 package of Yandex Browser 26.12.0.205 from RuStore crashed on Android 17 inside `libndk_translation`, so the native x86_64 build 26.11.2.62 was used on both profiles for comparison.

### Sources

- **MBrowser**: [GitHub](https://github.com/Blank12980/MBrowser) · [Release v1.3.0](https://github.com/Blank12980/MBrowser/releases/tag/v1.3.0) · [Commit `6e9ac13`](https://github.com/Blank12980/MBrowser/commit/6e9ac13)
- **Google Chrome**: [Official website](https://www.google.com/chrome/) · [Google Play](https://play.google.com/store/apps/details?id=com.android.chrome) · [Chrome Releases](https://chromereleases.googleblog.com/2026/12/chrome-for-android-update.html)
- **Mozilla Firefox**: [Official website](https://www.mozilla.org/firefox/mobile/) · [Google Play](https://play.google.com/store/apps/details?id=org.mozilla.firefox) · [Mozilla Archive (161.0.1 x86_64)](https://archive.mozilla.org/pub/fenix/releases/161.0.1/android/fenix-161.0.1-android-x86_64/)
- **Brave**: [Official website](https://brave.com/) · [Google Play](https://play.google.com/store/apps/details?id=com.brave.browser) · [GitHub Release v1.100.62](https://github.com/brave/brave-browser/releases/tag/v1.100.62)
- **Yandex Browser**: [Official website](https://browser.yandex.com/) · [Google Play](https://play.google.com/store/apps/details?id=com.yandex.browser)
- **Benchmarks & Methodology**: [Speedometer 3.1](https://www.browserbench.org/Speedometer3.1/) · [JetStream 3.0](https://www.browserbench.org/JetStream3.0/) · [Android Launch Time Metrics](https://developer.android.com/topic/performance/issues/launch-time)

---

## Architecture

See [ARCHITECTURE.md](ARCHITECTURE.md) (in Russian) for module boundaries, contracts, data flows, and storage schemas.

```mermaid
flowchart TB
    UI["Jetpack Compose UI · Material 3 · DESIGN.md"]
    VM["MBrowserViewModel & UiProjections"]
    Engine["Mozilla GeckoView + mbrowser_ext WebExtension"]
    Rust["Rust Core · libmbrowser_core.so (JNI + Tokio)"]
    LLM["Native C++ · libmbrowser_offline_llm.so (llama.cpp + Qwen3.5)"]
    Docs["Local Docs & Media · PDFBox · Fb2Parser · Rust FMM · TTS"]
    ML["On-Device ML · ONNX Runtime · LiteRT · Tesseract 5 · ML Kit"]

    UI --> VM
    VM --> Engine
    VM --> Rust
    VM --> LLM
    VM --> Docs
    Docs --> ML
    Rust -->|"AdGuard + uBlock · SOCKS5/HTTP · ZIP/Cache · AI Orchestrator"| Engine
```

---

## Tech Stack

| Layer | Technologies |
| --- | --- |
| **Android UI & State** | Kotlin, Jetpack Compose (`BOM 2026.11.01`), Material 3, StateFlow, WorkManager |
| **Web Engine** | Mozilla GeckoView (`162.0`), built-in WebExtension (`mbrowser_ext`) |
| **Native Rust Core** | Rust 2021, `jni`, `tokio`, `reqwest` (`rustls` + `socks`), `adblock`, `image`, `zip`, `rar-reader`, `sentencepiece-rs`, Telea FMM (`inpaint.rs`), Russian G2P (`russian_g2p/`) |
| **On-Device LLM** | C++17 JNI bridge + `llama.cpp` (`llama-cpp-sys-2 0.1.155`) + `Qwen3.5-0.8B` GGUF (`Q4_K_M`) |
| **OCR, Vision & Translation** | ONNX Runtime (`1.21.1`), LiteRT (`2.4.0`), Tesseract 5 (`4.9.0`), Google ML Kit |
| **Documents** | `pdfbox-android` (`2.0.27.0`), native streaming EPUB/FB2/MOBI/OPDS/OOXML/ODF/RTF/Markdown parsers |
| **Cloud E2EE Sync (Optional)** | Cloudflare Workers + Workers KV ([workers/sync-gateway](workers/sync-gateway/)), `AES-256-GCM` zero-knowledge sync |

---

## Installation

1. Open the [latest MBrowser release](https://github.com/Blank12980/MBrowser/releases/latest).
2. Download the signed `MBrowser-*-arm64-v8a.apk` for Android 8.0+ on `arm64-v8a`. The APK supports 4 KiB and 16 KiB memory pages.
3. *(Recommended)* Verify the checksum against `SHA256SUMS.txt`:
   ```bash
   sha256sum -c SHA256SUMS.txt
   ```
4. Install the APK on your device.
5. Once installed, you can check for, download, verify (`SHA256SUMS.txt`), and install subsequent updates right inside **Settings → Update Center**.
6. *(Optional)* Offline translation packs (`MarianMT ONNX INT8`) and offline assistant weights (`Qwen3.5-0.8B GGUF`) can be downloaded on demand from **Settings → AI Models** and **Settings → Page Translation**, or from the [`translation-models-v1`](https://github.com/Blank12980/MBrowser/releases/tag/translation-models-v1) release.

---

## Building from Source

See [PASSPORT.md](PASSPORT.md) for the full developer command reference, [DEPLOY.md](DEPLOY.md) for release signing, 16 KiB verification, and rollback procedures, and [CHANGELOG.md](CHANGELOG.md) for release history (documents in Russian).

### Prerequisites
- **JDK 21** and the repository's **Gradle Wrapper 9.8.1**
- **Android SDK** (`compileSdk 37.2`, `targetSdk 36`, `minSdk 26`, `build-tools 37.0.0`, `CMake 3.22.1`, **NDK `27.2.12479018`**)
- **Rust** (`rustup` with `aarch64-linux-android`, and optionally `x86_64-linux-android` / `armv7-linux-androideabi`)
- On Linux/macOS: [`cargo-ndk`](https://github.com/bbqsrc/cargo-ndk)

### Windows (PowerShell)
```powershell
# Debug APK (defaults to arm64-v8a)
powershell -ExecutionPolicy Bypass -File .\build-apk.ps1

# Release APK (with R8 minification & unit tests)
powershell -ExecutionPolicy Bypass -File .\build-apk.ps1 -Abis arm64-v8a -Release
```

### Linux / macOS
```bash
bash build-apk.sh
```

Run Rust unit tests directly:
```bash
cd rust/mbrowser-core && cargo test --locked
```

### CI & Supply-Chain Security

GitHub Actions runs repository hygiene checks (`repo-hygiene`), WebExtension lint, unit tests, and V8 coverage (`webextension-check` on Node 22 with ESLint 10 and `node:test`), Python model and SBOM tool tests (`python-tools-check`, `pytest`), an isolated `detekt` job (`verifyCodeModularity`, `verifyUiModularity`, `verifyLocalizationParity`, and zero-baseline Detekt across all 7 Gradle modules), and the main `build` job running Rust unit tests, multi-module Android Lint, JVM & Robolectric Compose UI tests, Kover coverage gates (`minBound(58)` merged plus per-module bounds across all 7 subprojects), and API 36 emulator `@SmallTest` + `@LargeTest` E2E suites. Separately, [`supply-chain.yml`](.github/workflows/supply-chain.yml) runs `cargo-audit`, `cargo-deny`, `npm audit`, unified **CycloneDX 1.5 SBOM** generation (`cyclonedxBom` + `tools/sbom/merge_sbom.py`), and `osv-scanner` (see [SECURITY.md](SECURITY.md)).

From `android`, run `./gradlew verifyCodeModularity verifyUiModularity verifyLocalizationParity detekt lintDebug test testDebugUnitTest :koverVerify` (use `.\gradlew.bat` on Windows), and from `webextension/`, run `npm ci && npm run lint && npm run test:coverage`. See [PASSPORT.md](PASSPORT.md) for the full command reference.

`security-crypto:1.1.0` reads vaults written by older versions. On upgrade, MBrowser migrates the vault to Android Keystore and removes the old copy after saving the new one. Preparing for `targetSdk 37` includes `ACCESS_LOCAL_NETWORK` permission handling for LAN URLs, proxies, and local services on Android 17.

---

## Project Structure

```text
MBrowser/
├── .github/workflows/
│   ├── build-apk.yml                 # Build, isolated Detekt, localization parity, Kover, emulator & 16 KiB
│   └── supply-chain.yml              # cargo-audit, cargo-deny, npm audit, CycloneDX 1.5 SBOM & osv-scanner
├── android/
│   ├── core/                         # :core:rust, :core:model, :core:data, :core:designsystem
│   ├── engine/                       # :engine:documents and :engine:ml
│   └── app/src/                      # :app (MainActivity, Compose UI, ViewModel coordinators, GeckoView, C++, tests)
├── webextension/                     # ESLint 10 and node:test + jsdom harness for mbrowser_ext
├── workers/sync-gateway/             # Optional self-hosted Cloudflare Worker + KV template for E2EE cloud sync
├── rust/mbrowser-core/               # Native Rust core (libmbrowser_core.so)
│   └── src/                          # AdGuard/uBlock, proxy, cache/ZIP, FMM inpaint, G2P, OCR/translate, AI, JNI
├── tools/
│   ├── sbom/                         # Unified CycloneDX 1.5 SBOM merger & tests
│   └── translation/                  # MarianMT ONNX export, verification, and catalog scripts
├── docs/                             # Brand SVG assets and live app screenshots
├── README.md                         # English documentation (default)
├── README.ru.md                      # Russian documentation
├── SECURITY.md                       # Security model, agent hardening & SBOM reporting policy
├── ARCHITECTURE.md                   # 7-module architecture, boundaries, and storage schemas (RU)
├── CHANGELOG.md                      # Release history and notable changes (RU)
├── DEPLOY.md                         # Release build, signing, 16 KiB verification, and rollback (RU)
├── DESIGN.md                         # MBrowser v1.3 design system specification
├── PASSPORT.md                       # Technical passport and developer commands (RU)
├── build-apk.ps1 / build-apk.sh      # Cross-compilation and APK build scripts
└── LICENSE                           # Apache-2.0 License
```

---

## Design System & Attribution

- Visual tokens, contrast rules, spacing, navigation, and component contracts are documented in [DESIGN.md](DESIGN.md).
- Licensed under the [Apache License 2.0](LICENSE).
- Built on open-source projects and models including **Mozilla GeckoView**, **llama.cpp**, **adblock-rust**, **ONNX Runtime**, **Tesseract**, **PaddleOCR**, **PDFBox-Android**, and **Helsinki-NLP / MarianMT**.
