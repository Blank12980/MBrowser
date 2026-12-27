# MBrowser · Технический паспорт проекта

Технический справочник для быстрого онбординга разработчиков и автоматизации проверок. Пользовательское описание находится в [README.md](README.md) ([Русский](README.ru.md)), архитектура — в [ARCHITECTURE.md](ARCHITECTURE.md), дизайн-система — в [DESIGN.md](DESIGN.md), сборка релизов и эксплуатация — в [DEPLOY.md](DEPLOY.md).

---

## 1. Стек технологий и версии

| Компонент | Версия / конфигурация | Источник |
| --- | --- | --- |
| **Android Gradle Plugin (AGP)** | `9.5.3` (7 Gradle-модулей) | [android/gradle/libs.versions.toml](android/gradle/libs.versions.toml), [settings.gradle.kts](android/settings.gradle.kts) |
| **Kotlin + Compose / Serialization** | `2.4.21` | [android/gradle/libs.versions.toml](android/gradle/libs.versions.toml), [android/build.gradle.kts](android/build.gradle.kts) |
| **Gradle Wrapper** | `9.8.1` | [android/gradle/wrapper/gradle-wrapper.properties](android/gradle/wrapper/gradle-wrapper.properties) |
| **JDK / Bytecode target** | JDK `21` (CI, Temurin) / `JVM_17` (`sourceCompatibility` и `targetCompatibility`) | [.github/workflows/build-apk.yml](.github/workflows/build-apk.yml), [android/app/build.gradle.kts](android/app/build.gradle.kts) |
| **Android SDK / NDK / CMake** | `compileSdk 37` (`minorApiLevel = 2`, `platforms;android-37.2`), `targetSdk 36`, `minSdk 26`, `build-tools 37.0.0`, NDK `27.2.12479018`, CMake `3.22.1` | [android/app/build.gradle.kts](android/app/build.gradle.kts), [.github/workflows/build-apk.yml](.github/workflows/build-apk.yml) |
| **Jetpack Compose BOM** | `2026.11.01` (Material 3, Activity Compose `1.9.3`, Lifecycle `2.8.6`) | [android/gradle/libs.versions.toml](android/gradle/libs.versions.toml), [android/app/build.gradle.kts](android/app/build.gradle.kts) |
| **Mozilla GeckoView** | `162.0.20261214154921` + встроенный WebExtension `mbrowser-core@mbrowser.app` (`1.5.0`) | [android/gradle/libs.versions.toml](android/gradle/libs.versions.toml), [manifest.json](android/app/src/main/assets/extensions/mbrowser_ext/manifest.json) |
| **Речевой перевод и TTS** | Android MediaCodec/MediaMuxer, Web Audio, ONNX Runtime, Apache Commons Compress `1.27.1` и нативный русский G2P в Rust (`russian_g2p/` / `RustSpeechBridge`) | [engine/sts](android/engine/ml/src/main/java/app/mbrowser/engine/sts/), [russian_g2p](rust/mbrowser-core/src/russian_g2p/mod.rs), [каталог](android/app/src/main/assets/translation-models.json) |
| **Облачный E2EE Sync Gateway** | Опциональный шаблон Cloudflare Workers + KV (`TypeScript`, Node `24` `node:test`, `compatibility_date: 2026-12-13`, шифротекст `MBVK`) | [workers/sync-gateway](workers/sync-gateway/src/index.ts), [wrangler.jsonc](workers/sync-gateway/wrangler.jsonc) |
| **Rust Core (`mbrowser-core`)** | Rust `edition = "2021"` (`rust-version = "1.86"`), `libmbrowser_core.so` (`cdylib` + `rlib`), `cargo-ndk 4.1.2` (Linux/macOS/CI); ключевые крейты: `jni 0.21`, `tokio 1.42`, `reqwest 0.12`, `adblock 0.13`, `image 0.25`, `zip 9`, `sentencepiece-rs 0.2.2`, `rar-reader 0.1.0`, `wasmi 2.0.6`, `mbrowser-plugin-sdk` | [Cargo.toml](rust/mbrowser-core/Cargo.toml), [Cargo.lock](rust/mbrowser-core/Cargo.lock), [docs/plugins.md](docs/plugins.md) |
| **Native C++ LLM (`mbrowser_offline_llm`)** | C++17 (`libmbrowser_offline_llm.so`), `llama.cpp` из архива `llama-cpp-sys-2 0.1.155` с проверкой SHA-256 | [CMakeLists.txt](android/app/src/main/cpp/CMakeLists.txt) |
| **On-device ML / OCR / Документы** | `onnxruntime-android 1.21.1` (с поддержкой XNNPACK), `litert 2.4.0`, `tesseract4android 4.9.0`, ML Kit (`translate 17.0.3`, `language-id 17.0.6`, `text-recognition* 16.0.1`), `pdfbox-android 2.0.27.0`, `zxing:core 3.5.3` (инпейнтинг текста выполнен в Rust `inpaint.rs`) | [android/gradle/libs.versions.toml](android/gradle/libs.versions.toml), [inpaint.rs](rust/mbrowser-core/src/inpaint.rs), [android/engine/ml/build.gradle.kts](android/engine/ml/build.gradle.kts), [android/engine/documents/build.gradle.kts](android/engine/documents/build.gradle.kts) |
| **Фоновые задачи, сериализация, хранилище** | `work-runtime-ktx 2.9.1`, `kotlinx-serialization-json 1.7.3`, `kotlinx-coroutines-android 1.9.0`, `exifinterface 1.3.7`, `profileinstaller 1.4.1`, `security-crypto 1.1.0` (только миграция старого vault) | [android/gradle/libs.versions.toml](android/gradle/libs.versions.toml), [SecureVault.kt](android/core/data/src/main/java/app/mbrowser/data/SecureVault.kt) |
| **Линтеры, покрытие и SBOM (Android)** | Detekt `2.0.0-alpha.7` (зафиксирован для Kotlin 2.4 / AGP 9; нулевой baseline, отдельный CI job), задачи `verifyCodeModularity` (`<= 600` строк на production-файл по всему репозиторию, с узким allowlist для 2 статических таблиц словарей), `verifyUiModularity` (`<= 600` строк на UI `.kt`) и `verifyLocalizationParity` (`values/` ↔ `values-ru/`), Kover `0.9.11` (`minBound(58)` корень + пороги по 7 модулям), CycloneDX BOM Plugin `3.6.1`, Android Lint, `junit 4.13.2`, Robolectric + Compose UI Test, `androidx.test:runner 1.6.2` | [android/gradle/libs.versions.toml](android/gradle/libs.versions.toml), [android/build.gradle.kts](android/build.gradle.kts), [detekt.yml](android/config/detekt.yml) |
| **WebExtension-тесты и линт** | Node.js `22`, ESLint `10` (`eslint ^10.17.0`, `globals ^17.15.0`), `node:test` + `jsdom ^31.3.0`, V8-покрытие (`node:inspector`: `background.js >= 94%`, `content.js >= 79%`) | [webextension/package.json](webextension/package.json), [test-coverage.mjs](webextension/test-coverage.mjs) |
| **Утилиты моделей, плагинов и SBOM** | Python 3 (`tools/translation/`: `export_marian.py`, `verify_marian.py`, `generate_catalog.py`; `tools/plugins/build_plugins.py`; `tools/sbom/merge_sbom.py` для CycloneDX 1.5) + `pytest` (`tools/translation/tests`, `tools/sbom/tests`, `tools/plugins/tests`) | [tools/translation/export_marian.py](tools/translation/export_marian.py), [tools/sbom/merge_sbom.py](tools/sbom/merge_sbom.py) |

Текущая версия приложения в коде: `versionCode = 20`, `versionName = "1.5.0"`, `applicationId = "app.mbrowser"` (в `debug`-сборке добавляется суффикс `.debug`).

---

## 2. Карта директорий и точки входа

```text
MBrowser/
├── .github/workflows/
│   ├── build-apk.yml                        # CI: repo-hygiene, Rust, Detekt, паритет локализации, Lint, unit/emulator тесты, Kover, 16 KiB
│   └── supply-chain.yml                     # CI: cargo-audit, cargo-deny, npm audit, CycloneDX 1.5 SBOM и OSV-Scanner
├── android/
│   ├── build.gradle.kts / settings.gradle.kts / gradle.properties
│   ├── gradle/libs.versions.toml            # Единый каталог версий (AGP 9.5.3, Kotlin 2.4.21, Detekt 2.0.0-alpha.7, Kover 0.9.11)
│   ├── config/detekt.yml                    # Правила Detekt (нулевой baseline)
│   ├── core/
│   │   ├── rust/                            # RustBridge (JNI-объявления к libmbrowser_core.so)
│   │   ├── model/                           # Общие модели (Models.kt)
│   │   ├── data/                            # SecureVault, DataBackupEngine, E2eeSyncEngine, AmoCatalogClient, TorTransportHelper, LocalNetworkAccessHelper, OpdsParser, DownloadManagerEngine, AppUpdateEngine
│   │   └── designsystem/                    # Тема и дизайн-система Compose (MBrowserTheme)
│   ├── engine/
│   │   ├── documents/                       # BookNarrationService, EpubZipReader, OfflineWordDictionary, ComicReaderEngine, PdfStateStore и читалки документов
│   │   └── ml/                              # OfflineAgent 2.0, OcrEngineManager, перевод/ретушь (FastVisionPipeline, HybridAtlasVlmClient), LocalDubbingStreamServer
│   └── app/
│       ├── build.gradle.kts & proguard-rules.pro
│       └── src/
│           ├── main/
│           │   ├── AndroidManifest.xml
│           │   ├── assets/                  # translation-models.json, словари, лицензии, mbrowser_ext/
│           │   ├── cpp/                     # CMakeLists.txt + offline_llm.cpp, offline_llm_session.cpp, offline_llm_inference.cpp (JNI к llama.cpp, streaming)
│           │   ├── java/app/mbrowser/
│           │   │   ├── MBrowserApplication.kt # Однократное применение restore + фоновый warmup RustBridge
│           │   │   ├── MainActivity.kt      # Точка входа Android, VIEW/SEND/PROCESS_TEXT intents, Autofill, Edge-to-Edge, trim-memory hooks
│           │   │   ├── data/                # MBrowserRepository, DataMemory
│           │   │   ├── engine/              # MBrowserGeckoEngine, GeckoAddonsController (AMO), AdBlockSubscriptionStore, Proxy, Update Center, PDF/Docs
│           │   │   ├── ui/                  # MBrowserRootScreen, screens/ (ExtensionsScreen, CloudSyncSection, TorTransportCard и др.)
│           │   │   └── viewmodel/           # MBrowserViewModel, координаторы (вкл. CloudSync/Extensions/Tor/Opds), UiProjections
│           │   ├── baseline-prof.txt & startup-prof.txt
│           │   └── res/
│           ├── test/java/app/mbrowser/      # JVM unit-тесты и Robolectric Compose UI-тесты
│           └── androidTest/java/app/mbrowser/ # Инструментальные тесты (SmallTest smoke/startup и e2e/ LargeTest)
├── webextension/                            # ESLint 10 + Node 22 node:test/jsdom harness для mbrowser_ext/
├── workers/sync-gateway/                    # Опциональный Cloudflare Workers E2EE Sync Gateway + KV и node:test
├── rust/
│   ├── mbrowser-core/
│   │   ├── .cargo/config.toml               # 16 KiB ELF alignment для 64-bit Android
│   │   ├── Cargo.toml & Cargo.lock
│   │   └── src/                             # lib.rs, jni_bridge/, proxy_and_adblock/, cache_and_archive/,
│   │                                        # bookmarks_and_privacy/, ai_orchestrator/ (вкл. agent_turn/),
│   │                                        # translation_core.rs, translation_document.rs, comic_archive.rs,
│   │                                        # inpaint.rs, russian_g2p/, plugin_system/
│   ├── mbrowser-plugin-sdk/                 # Общий SDK (trait MBrowserPlugin, HostCommand, permissions, WASM ABI)
│   └── plugins/                             # Эталонные Rust WASM-плагины (privacy-shield, page-studio, ai-reader-copilot)
├── tools/
│   ├── plugins/                             # Сборщик и упаковщик .mbplugin (build_plugins.py)
│   ├── sbom/                                # Генератор объединённого CycloneDX 1.5 SBOM (merge_sbom.py) и pytest
│   └── translation/                         # Скрипты экспорта/проверки MarianMT ONNX и каталога моделей
├── docs/                                    # Логотип, баннер и скриншоты интерфейса
├── build-apk.ps1 / build-apk.sh             # Сборка Rust + Android APK
├── DESIGN.md                                # Дизайн-система MBrowser v1.3
├── ARCHITECTURE.md                          # Архитектура, границы, контракты, схемы хранения
├── SECURITY.md                              # Модель безопасности, усиление агента и политика SBOM
├── DEPLOY.md                                # Релизы, подпись, 16 KiB-верификация, миграции и откат
└── CHANGELOG.md                             # История изменений
```

Ключевые точки входа:
* **Android UI & Lifecycle:** [`MBrowserApplication`](android/app/src/main/java/app/mbrowser/MBrowserApplication.kt) (однократное применение отложенного восстановления и фоновый прогрев `RustBridge`) и [`MainActivity`](android/app/src/main/java/app/mbrowser/MainActivity.kt) (Compose UI, `http`/`https`/`content` `VIEW`-интенты и реакции `onTrimMemory`).
* **Состояние и команды:** [`MBrowserViewModel`](android/app/src/main/java/app/mbrowser/viewmodel/MBrowserViewModel.kt) (тонкий composition root `<= 600` строк + доменные координаторы) и [`UiProjections`](android/app/src/main/java/app/mbrowser/viewmodel/UiProjections.kt).
* **Веб-движок:** [`MBrowserGeckoEngine`](android/app/src/main/java/app/mbrowser/engine/MBrowserGeckoEngine.kt) + WebExtension `mbrowser_ext` (`manifest.json`, `background.js` + `bg/`, `content.js` + `content/`).
* **JNI-мост Rust:** [`RustBridge`](android/core/rust/src/main/java/app/mbrowser/rust/RustBridge.kt) ↔ [`jni_bridge/mod.rs`](rust/mbrowser-core/src/jni_bridge/mod.rs) + [`lib.rs`](rust/mbrowser-core/src/lib.rs).
* **JNI-мост офлайн-LLM:** [`OfflineAgent`](android/engine/ml/src/main/java/app/mbrowser/engine/agent/OfflineAgent.kt) ↔ [`offline_llm.cpp`](android/app/src/main/cpp/offline_llm.cpp) (`offline_llm_session.cpp`, `offline_llm_inference.cpp`).

---

## 3. Команды разработки, проверки и сборки

### Первоначальная настройка окружения

1. Установите JDK 21, Android SDK (`platforms;android-37.2`, `build-tools;37.0.0`, `cmake;3.22.1`, `ndk;27.2.12479018`) и Rust (`rustup`).
2. Добавьте целевые архитектуры Rust для Android:
   ```bash
   rustup target add aarch64-linux-android x86_64-linux-android
   ```
   При сборке `armeabi-v7a` дополнительно установите `armv7-linux-androideabi`.
3. На Linux / macOS установите `cargo-ndk` версии из CI:
   ```bash
   cargo install cargo-ndk --version 4.1.2 --locked
   ```

### Полная сборка APK (Rust + C++ + Android)

* **Windows (PowerShell):**
  ```powershell
  # Debug APK (по умолчанию ABI: arm64-v8a)
  powershell -ExecutionPolicy Bypass -File .\build-apk.ps1

  # Release APK (неподписанный, с R8 и unit-тестами)
  powershell -ExecutionPolicy Bypass -File .\build-apk.ps1 -Abis arm64-v8a -Release

  # С несколькими ABI и использованием прокси Gradle
  powershell -ExecutionPolicy Bypass -File .\build-apk.ps1 -Abis arm64-v8a,x86_64 -UseGradleProxy
  ```
* **Linux / macOS:**
  ```bash
  bash build-apk.sh
  ```

### Проверки и тесты Rust (`rust/mbrowser-core`, `rust/mbrowser-plugin-sdk`, `rust/plugins`)

```bash
cd rust/mbrowser-plugin-sdk && cargo test
cd ../mbrowser-core
cargo check --locked
cargo test --locked
cargo test --locked <test_name>   # точечный запуск теста
# Сборка и упаковка эталонных WASM-плагинов (.mbplugin) в assets/plugins/:
cd ../.. && python tools/plugins/build_plugins.py
```

Кросс-компиляция `libmbrowser_core.so` в `android/app/src/main/jniLibs` (Linux / macOS / CI):
```bash
cd rust/mbrowser-core
cargo ndk --platform 26 -t arm64-v8a -t x86_64 -o ../../android/app/src/main/jniLibs build --release --locked
```

### Проверки, линтинг и тесты Android (`android/`)

На Windows вместо `./gradlew` используйте `.\gradlew.bat`.

* **Статический анализ, локализация и модульность (`verifyCodeModularity`, `verifyUiModularity`, `verifyLocalizationParity` + Detekt по всем 7 модулям):**
  ```bash
  cd android
  ./gradlew verifyCodeModularity verifyUiModularity verifyLocalizationParity detekt -PmbrowserAbis=arm64-v8a --continue
  ```
* **Android Lint, JVM unit-тесты и проверка покрытия Kover (корень и все 7 модулей):**
  ```bash
  cd android
  ./gradlew lintDebug test testDebugUnitTest :koverXmlReport :koverHtmlReport :koverLog :koverVerify :core:rust:koverVerify :core:model:koverVerify :core:data:koverVerifyDebug :core:designsystem:koverVerifyDebug :engine:documents:koverVerifyDebug :engine:ml:koverVerifyDebug :app:koverVerifyDebug -PmbrowserAbis=arm64-v8a,x86_64 --continue
  ```
* **Точечный запуск JVM unit-теста:**
  ```bash
  cd android
  ./gradlew :core:data:testDebugUnitTest --tests "app.mbrowser.engine.DataBackupEngineTest"
  ```

### Проверка речевого перевода (`android/`)

```bash
./gradlew :engine:ml:testDebugUnitTest --tests "*Speech*" :app:testDebugUnitTest --tests "*DubbingFormTest"
./gradlew :app:connectedDebugAndroidTest -PmbrowserAbis=arm64-v8a,x86_64 -Pandroid.testInstrumentationRunnerArguments.class=app.mbrowser.engine.SpeechProcessorDeviceTest,app.mbrowser.e2e.SpeechOnPageE2ETest
```

Тесты устройства используют изолированный тестовый профиль и локальные HTTP-ответы. Запускайте на тестовом эмуляторе. Для проверки реальных голосов и распознавания установите отдельные пакеты по инструкции в [README.ru.md](README.ru.md#перевод-речи-в-аудио-и-видео).

### Тесты утилит перевода и SBOM (`tools/translation`, `tools/sbom`)

```bash
python -m pytest tools/translation/tests tools/sbom/tests tools/plugins/tests -v

# Генерация CycloneDX BOM Gradle и сборка объединённого CycloneDX 1.5 SBOM:
cd android && ./gradlew cyclonedxBom -PmbrowserAbis=arm64-v8a
cd .. && python tools/sbom/merge_sbom.py \
  --version 1.5.0 \
  --android android/build/reports/cyclonedx/bom.json \
  --cargo-lock rust/mbrowser-core/Cargo.lock \
  --cargo-lock rust/mbrowser-plugin-sdk/Cargo.lock \
  --cargo-lock rust/plugins/Cargo.lock \
  --cmake-file android/app/src/main/cpp/CMakeLists.txt \
  --models-json android/app/src/main/assets/translation-models.json \
  --npm-package webextension/package.json \
  --npm-package workers/sync-gateway/package.json \
  --requirements tools/translation/requirements-dev.txt \
  --out mbrowser-unified.cdx.json
```

### Линтинг и тесты WebExtension (`webextension/`) и Sync Worker (`workers/sync-gateway/`)

```bash
cd webextension
npm ci
npm run lint
npm run test:coverage

# Тесты шаблона Cloudflare Workers E2EE Sync Gateway (Node 24+)
cd ../workers/sync-gateway
node --test test/worker.test.mjs
```
* **Сборка Debug, AndroidTest и Release APK:**
  ```bash
  cd android
  ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease -PmbrowserAbis=arm64-v8a,x86_64
  ```
* **Инструментальные smoke (`SmallTest`) и Compose E2E (`LargeTest`) тесты на эмуляторе/устройстве:**
  ```bash
  cd android
  ./gradlew :app:connectedDebugAndroidTest -PmbrowserAbis=arm64-v8a,x86_64 -Pandroid.testInstrumentationRunnerArguments.annotation=androidx.test.filters.SmallTest
  ./gradlew :app:connectedDebugAndroidTest -PmbrowserAbis=arm64-v8a,x86_64 -Pandroid.testInstrumentationRunnerArguments.annotation=androidx.test.filters.LargeTest
  ```

### Gradle-свойства и локальные отличия от CI

* `-PmbrowserAbis=...` — список ABI через запятую (по умолчанию `arm64-v8a`).
* `-PmbrowserCompressNativeLibs=true|false` — упаковка нативных библиотек со сжатием (`useLegacyPackaging`, по умолчанию `true`).
* `-PmbrowserLlamaArchive=<path>` — путь к локальному архиву `llama-cpp-sys-2-0.1.155.crate` (для офлайн-сборки CMake без загрузки с `crates.io`; контрольная сумма SHA-256 всё равно проверяется).
* **Отличия `build-apk.ps1` от CI:** `build-apk.ps1` не требует `cargo-ndk` (задаёт `CARGO_TARGET_*_LINKER` и `CC_*`/`AR_*` напрямую на NDK `27.2.12479018`), по умолчанию собирает только `arm64-v8a`, запускает Gradle с `--no-daemon` и отключает системный прокси Gradle (`-Dhttp.nonProxyHosts=*`), если не передан флаг `-UseGradleProxy`. В CI дополнительно выполняются `webextension-check` (ESLint + `node:test` + V8-покрытие), `python-tools-check` (`pytest` для `tools/translation/tests` и `tools/sbom/tests`), изолированная джоба `detekt` с `verifyCodeModularity`, `verifyUiModularity` и `verifyLocalizationParity`, `lintDebug`, unit- и Robolectric UI-тесты с порогами Kover (`minBound(58)` корень + пороги 7 модулей), smoke- и E2E-тесты (`SmallTest` + `LargeTest`) на эмуляторе API 36, проверка выравнивания 16 KiB, гигиена Git-индекса (`repo-hygiene`), а в [`.github/workflows/supply-chain.yml`](.github/workflows/supply-chain.yml) — `cargo-audit`, `cargo-deny`, `npm audit`, генерация CycloneDX 1.5 SBOM и сканирование `osv-scanner`.

---

## 4. Соглашения по коду и качеству

* **Стиль Kotlin и модульность:** `kotlin.code.style=official`, `android.nonTransitiveRClass=true` ([android/gradle.properties](android/gradle.properties)), все production-файлы репозитория (Kotlin, Rust, JS/TS, C++/H, Python) ≤ 600 строк под контролем задачи `verifyCodeModularity` (с узким allowlist для 2 чистых статических словарей: `rust/mbrowser-core/src/russian_g2p/lexicon_data.rs` и `android/engine/documents/src/main/java/app/mbrowser/engine/book/OfflineWordLexiconData.kt`); Compose-файлы в `ui/` дополнительно проверяются `verifyUiModularity`, двуязычные строки `values/` (EN по умолчанию) ↔ `values-ru/` — `verifyLocalizationParity`, стабильные тестовые теги вынесены в [`MBrowserTestTags`](android/core/designsystem/src/main/java/app/mbrowser/ui/theme/MBrowserTestTags.kt).
* **Detekt и Kover:** конфиг [detekt.yml](android/config/detekt.yml) без baseline (0 нарушений во всех модулях; `@Composable`-функции освобождены от правила `FunctionNaming`). Версия `2.0.0-alpha.7` в [android/gradle/libs.versions.toml](android/gradle/libs.versions.toml) зафиксирована для совместимости с Kotlin 2.4 / AGP 9 и вынесена в отдельную CI-джобу `detekt`. Не добавляйте `@Suppress` для Detekt и поддерживайте пороги Kover (`minBound(58)` для корня, `72` для `:core:rust`, `79` для `:core:model`, `77` для `:core:data`, `89` для `:core:designsystem`, `67` для `:engine:documents`, `50` для `:engine:ml` и `50` для `:app`).
* **Дизайн-система UI:** все экраны Compose обязаны использовать токены, отступы, контрастность WCAG и контракты компонентов из [DESIGN.md](DESIGN.md).
* **Безопасность и хранение секретов:** пароли и API-ключи хранятся только в [`SecureVault`](android/core/data/src/main/java/app/mbrowser/data/SecureVault.kt) (Android Keystore AES-256-GCM) с атомарной записью (`AtomicFile` + `fd.sync()`); файлы настроек профилей и сессий также записываются атомарно.
* **16 KiB Page Size:** все 64-битные нативные библиотеки обязаны собираться с выравниванием ELF-сегментов `-Wl,-z,max-page-size=16384` ([.cargo/config.toml](rust/mbrowser-core/.cargo/config.toml) и [CMakeLists.txt](android/app/src/main/cpp/CMakeLists.txt)).
* **R8 full-mode:** при добавлении зависимостей с рефлексией (Room, WorkManager, ML Kit, SnakeYAML, JNI-классы) обновляйте правила в [proguard-rules.pro](android/app/proguard-rules.pro) и проверяйте `:app:assembleRelease`.
* **Приватность:** нулевая телеметрия; никаких фоновых аналитических SDK или несогласованных сетевых вызовов.
