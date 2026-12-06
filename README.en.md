<div align="center">

<img src="docs/assets/banner.svg" alt="MBrowser — Native Android Browser" width="100%" />

<br />

<h3>Native Android Browser powered by Kotlin, Rust, and GeckoView — with Privacy, On-Device AI, OCR &amp; Reader</h3>

<p>
  <a href="README.md">Русский</a> · <strong>English</strong>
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
  <img src="https://img.shields.io/badge/Engine-GeckoView%20161-FF7139?style=flat-square&logo=firefox&logoColor=white" alt="GeckoView" />
  <img src="https://img.shields.io/badge/Offline%20LLM-llama.cpp%20%2B%20Qwen3.5-155B5D?style=flat-square" alt="llama.cpp" />
  <img src="https://img.shields.io/badge/OCR%20%26%20Translate-ONNX%20%2B%20Tesseract%20%2B%20OpenCV-20231F?style=flat-square" alt="OCR & Translation" />
</p>

<p>
  <a href="https://github.com/Blank12980/MBrowser/releases/latest"><strong>Download the arm64-v8a APK</strong></a>
  &nbsp;·&nbsp;
  <a href="https://github.com/Blank12980/MBrowser/releases/tag/translation-models-v1">Offline Translation Packs</a>
  &nbsp;·&nbsp;
  <a href="DESIGN.md">Design System</a>
  &nbsp;·&nbsp;
  <a href="ARCHITECTURE.md">Architecture (RU)</a>
  &nbsp;·&nbsp;
  <a href="PASSPORT.md">Tech Passport (RU)</a>
  &nbsp;·&nbsp;
  <a href="DEPLOY.md">Deploy &amp; Releases (RU)</a>
  &nbsp;·&nbsp;
  <a href="CHANGELOG.md">Changelog (RU)</a>
</p>

</div>

---

**MBrowser** is a zero-telemetry native Android browser combining **Mozilla GeckoView**, a **Jetpack Compose** editorial interface, and a **Rust** native core via JNI. Built as a self-contained mobile workspace, it integrates dual ad-blocking, per-site proxy routing, an AI assistant with a fully offline `llama.cpp` browser agent, on-device webpage and comic translation, multi-engine OCR, a book/PDF/office document reader with TTS narration, and live storage & RAM diagnostics.

> Note: The in-app UI is currently localized in Russian (see [DESIGN.md](DESIGN.md)).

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
- **Design System ([DESIGN.md](DESIGN.md))**: 5 themes (System, Light, Light High Contrast WCAG AAA, Dark, Dark OLED High Contrast), 6 accent presets plus custom HEX input with automatic contrast verification.
- **Profiles & Tab Management**: isolated profiles, separate standard and Incognito tab collections, pinning, sleeping, freezing, tab groups, undo close, Reader mode, and a smooth collapsible bottom toolbar (with double/triple-tap or Back reveal modes).
- **Update Center (GitHub Releases)**: checks official and optional pre-release builds directly via GitHub Releases with zero telemetry, selects the matching ABI APK, supports resumable proxy-aware downloads, verifies `SHA256SUMS.txt`, renders Markdown release notes, and launches the Android package installer.
- **Backup & Migration**: full export and import via the Android SAF folder picker supporting multi-gigabyte ML models, GeckoView sessions/cookies, automatic package path rewriting between `debug` and release builds, and passphrase-encrypted `SecureVault` secrets (PBKDF2-HMAC-SHA256 + AES-256-GCM).
- **Customizable Start Page**: theme-matched, solid color, or built-in/local background image with dimming and independent text scrim settings.

### Privacy, AdBlock & Per-Site Proxy
- **Dual Rust Ad-Blocker** (`adblock` crate): **AdGuard** and **uBlock Origin** rule engines (including EasyList RU), custom filter rules, DOM collapsing of blocked ad containers, and URL tracking parameter stripping.
- **Per-Site SOCKS5 / HTTP Routing**: domain-level proxy rules, mandatory forced proxy in **Incognito** mode, and live route verification from the Site Info sheet.
- **Anti-Fingerprinting & Camera Metadata Privacy**: Rust-generated anti-fingerprint JS, JPEG EXIF and MP4 ISO-BMFF (`©xyz`) device/GPS metadata stripping or city-preset spoofing, plus a built-in half-screen camera sheet.
- **Encrypted local vault** for passwords and API keys, backed by an AES-256 key in Android Keystore.

### Built-In AI Assistant & On-Device Offline Agent
- **On-Device Offline Agent (`llama.cpp` + `Qwen3.5-0.8B` GGUF)**: runs locally without internet access and controls tabs, history, offline copies, page search, scrolling, links, and themes through typed browser tool calls.
- **Cloud OpenAI-Compatible Providers**: built-in presets for **OpenRouter**, **OpenAI**, **Google Gemini**, **Anthropic (OpenAI-compat)**, **DeepSeek**, **Fish Audio**, and custom endpoints.
- **Per-Feature Model Routing**: independent primary and fallback routing for text translation, image translation, image generation, assistant, Decision Gate, ASR, and TTS.
- **Full AI Telemetry**: token usage (including cached tokens), TTFT, throughput, stage timings, cost estimates, and a request inspector showing prompts, attachments, tool calls, and reasoning.

### Webpage, Image & Comic Translation + Multi-Engine OCR
- **Offline Text Translation & Local SLM**: **MarianMT ONNX INT8** packs (`en`, `ja`, `ko`, `zh` → `ru` from [`translation-models-v1`](https://github.com/Blank12980/MBrowser/releases/tag/translation-models-v1)), TFLite (`LiteRT`), ML Kit, a local SLM translator, and cloud LLMs with Rust chunking and output validation.
- **Image, Manga & Comic Pipelines**: **FastVision** and **Hybrid Atlas VLM** pipelines with per-series glossaries (`SeriesGlossaryCache`), **OpenCV**-powered retouching and text replacement, and gutter-aware slicing for tall manga strips.
- **Multi-Engine OCR**: **PaddleOCR (ONNX Runtime)**, **Tesseract 5**, **Google ML Kit** (Latin / CJK), and **Xiaomi-OCR-0 / Vision AI** fallback.

### Library, Documents, Books, Comics & TTS Narration
- **Bookmarks & Offline Archives**: Netscape HTML bookmark import/export (folders, tags, notes), offline reading snapshots, full-page ZIP archiving, and a local HTTP server for offline playback.
- **Built-in File Viewers**:
  - **PDF** (`pdfbox-android`) with text extraction, annotations, and OCR;
  - **E-Books**: `EPUB`, `FB2`, `FB2.ZIP` / `FBZ`, `MOBI`, `PRC`, `AZW`, `AZW3`;
  - **Comics**: `CBZ` & `CBR` (Rust `rar-reader`) with color filters and on-page translation;
  - **Office & Text**: `DOCX`, `XLSX`, `PPTX`, `ODT`, `ODS`, `ODP`, `RTF`, `Markdown`, `JSON`, `HTML`, `CSV/TSV`, and syntax-highlighted code.
- **Book TTS Narration**: background playback service, multi-minute lookahead buffering, chapter pre-generation, sleep timer, and optional LLM emotional markup.

### Storage, Memory Control & 16 KiB Page Size
- **Data & Memory Screen**: storage breakdown by category, per-process **RAM PSS** (main process vs. GeckoView engine processes), Java/native heap meters, and one-tap background tab unloading (preserving active, pinned, frozen, and Incognito tabs).
- **Rust Cache & Compression**: intermediate WebP/JPEG image compression and per-site LRU cache quotas.
- **16 KiB Page Size Ready (Android 15/16)**: `-Wl,-z,max-page-size=16384` ELF alignment across Rust, C++ (`llama.cpp`), and bundled native libraries, verified alongside 16 KiB `zipalign`.
- **Developer Tools**: filterable app log viewer with `TXT`/`JSON` export, local stress tests, and self-diagnostics.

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
    Docs["Local Docs & Media · PDFBox · Fb2Parser · OpenCV · TTS"]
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
| **Web Engine** | Mozilla GeckoView (`161.0`), built-in WebExtension (`mbrowser_ext`) |
| **Native Rust Core** | Rust 2021, `jni`, `tokio`, `reqwest` (`rustls` + `socks`), `adblock`, `image`, `zip`, `rar-reader`, `sentencepiece-rs` |
| **On-Device LLM** | C++17 JNI bridge + `llama.cpp` (`llama-cpp-sys-2 0.1.155`) + `Qwen3.5-0.8B` GGUF (`Q4_K_M`) |
| **OCR, Vision & Translation** | ONNX Runtime (`1.21.1`), LiteRT (`2.4.0`), Tesseract 5 (`4.9.0`), OpenCV (`4.12.0`), Google ML Kit |
| **Documents** | `pdfbox-android` (`2.0.27.0`), native EPUB/FB2/OOXML/ODF/RTF/Markdown parsers |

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

### CI checks

GitHub Actions runs Rust tests, Detekt, Android Lint, and Android unit tests for PRs into `main` and commits on `main`. Smoke tests on an API 36 emulator cover app startup, vault migration, loopback HTTP, and JNI without downloading model weights. The workflow publishes the debug APK and reports and checks the release APK for 16 KiB alignment.

From `android`, run `./gradlew :app:detekt :app:lintDebug :app:testDebugUnitTest`. Use `.\gradlew.bat` on Windows. Detekt tracks existing findings in a baseline and fails CI when new findings appear.

`security-crypto:1.1.0` reads vaults written by older versions. On upgrade, MBrowser migrates the vault to Android Keystore and removes the old copy after saving the new one. Targeting API 37 requires handling `ACCESS_LOCAL_NETWORK` and verifying LAN URLs, proxies, and local services on Android 17.

---

## Project Structure

```text
MBrowser/
├── .github/workflows/build-apk.yml   # Build, static analysis, emulator tests, and 16 KiB checks
├── android/
│   ├── app/src/main/
│   │   ├── assets/                   # Translation/OCR model catalogs, licenses, and mbrowser_ext WebExtension
│   │   ├── cpp/                      # CMake + C++ JNI bridge for llama.cpp (libmbrowser_offline_llm.so)
│   │   ├── java/app/mbrowser/
│   │   │   ├── data/                 # Data models, repository, translation cache, and memory stats
│   │   │   ├── engine/               # GeckoView, offline agent, OCR, translation, books/TTS, proxy, EXIF
│   │   │   ├── rust/                 # RustBridge JNI wrapper
│   │   │   ├── ui/                   # Jetpack Compose screens and MBrowserTheme design system
│   │   │   └── viewmodel/            # MBrowserViewModel and UI state projections
│   │   └── res/                      # App resources, adaptive icons, and brand colors
│   └── app/src/test/                 # JVM unit tests
├── rust/mbrowser-core/               # Native Rust core (libmbrowser_core.so)
│   └── src/                          # AdGuard/uBlock, proxy, cache/ZIP, OCR/translation, AI orchestrator, JNI
├── tools/translation/                # MarianMT ONNX export, verification, and catalog scripts
├── docs/                             # Brand SVG assets and live app screenshots
├── ARCHITECTURE.md                   # System architecture, boundaries, and storage schemas (RU)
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
- Built on open-source projects and models including **Mozilla GeckoView**, **llama.cpp**, **adblock-rust**, **ONNX Runtime**, **Tesseract**, **PaddleOCR**, **OpenCV**, **PDFBox-Android**, and **Helsinki-NLP / MarianMT**.
