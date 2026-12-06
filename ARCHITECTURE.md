# MBrowser · Архитектура системы

Документ описывает актуальную архитектуру MBrowser, границы модулей, контракты между слоями, потоки данных, схемы локального хранения и ключевые технические ограничения. Справочник команд и версий см. в [PASSPORT.md](PASSPORT.md), дизайн-систему — в [DESIGN.md](DESIGN.md), релизный процесс — в [DEPLOY.md](DEPLOY.md).

---

## 1. Обзор системы

MBrowser построен как автономный Android-клиент без телеметрии, разделённый на Kotlin/Compose-приложение, веб-движок Mozilla GeckoView с встроенным WebExtension, нативное ядро на Rust (`libmbrowser_core.so`) и нативный C++ движок офлайн-LLM (`libmbrowser_offline_llm.so`).

```mermaid
flowchart TB
    UI["Jetpack Compose UI (ui/, MBrowserTheme, DESIGN.md)"]
    VM["State & Projections (MBrowserViewModel, UiProjections, ChromeVisibilityPolicy)"]
    Engine["GeckoView 161 + mbrowser_ext (WebExtension) + OfflinePageHttpServer"]
    Rust["Rust Core · libmbrowser_core.so (JNI + Tokio + Reqwest + Adblock)"]
    LLM["C++17 JNI · libmbrowser_offline_llm.so (llama.cpp + Qwen3.5-0.8B)"]
    ML["On-Device ML & OCR (ONNX Runtime, LiteRT, Tesseract 5, ML Kit, OpenCV)"]
    Docs["Local Docs, Media & Books (PDFBox, FB2/EPUB/OOXML, BookNarrationService)"]
    Store["Local Storage & Crypto (MBrowserRepository, SecureVault, SAF Backup)"]

    UI --> VM
    VM --> Engine
    VM --> Rust
    VM --> LLM
    VM --> ML
    VM --> Docs
    VM --> Store
    Engine -->|"nativeMessaging / WebRequest / Proxy"| VM
    Docs --> ML
    Rust -->|"AdGuard + uBlock · SOCKS5/HTTP · SitePartitionedCache · AI Orchestrator"| Engine
```

---

## 2. Модули, границы и ответственность

### 2.1 UI и управление состоянием (`app.mbrowser.ui`, `app.mbrowser.viewmodel`)

* [`MBrowserRootScreen`](android/app/src/main/java/app/mbrowser/ui/MBrowserRootScreen.kt) и экраны в `ui/screens/` реализуют интерфейс исключительно на Jetpack Compose поверх токенов, сетки и контрактов из [DESIGN.md](DESIGN.md) ([`MBrowserTheme`](android/app/src/main/java/app/mbrowser/ui/theme/MBrowserTheme.kt)).
* [`MBrowserViewModel`](android/app/src/main/java/app/mbrowser/viewmodel/MBrowserViewModel.kt) владеет жизненным циклом вкладок, профилей, сетевых операций, ИИ-сессий, перевода и миграций; [`UiProjections`](android/app/src/main/java/app/mbrowser/viewmodel/UiProjections.kt) формирует иммутабельные проекции для UI, а [`ChromeVisibilityPolicy`](android/app/src/main/java/app/mbrowser/viewmodel/ChromeVisibilityPolicy.kt) управляет плавным скрытием и возвратом нижней панели при прокрутке.
* [`MainActivity`](android/app/src/main/java/app/mbrowser/MainActivity.kt) выступает единственной `Activity` (`singleTask`): до инициализации интерфейса вызывает `DataBackupEngine.applyPendingRestoreIfPresent`, настраивает edge-to-edge, делегат Android-разрешений для GeckoView и обработку `http`/`https`/`content` `VIEW`-интентов.

### 2.2 Веб-движок и WebExtension (`MBrowserGeckoEngine`, `mbrowser_ext`)

* [`MBrowserGeckoEngine`](android/app/src/main/java/app/mbrowser/engine/MBrowserGeckoEngine.kt) инкапсулирует `GeckoRuntime` и сессии `GeckoSession` (отдельные контексты для обычных и приватных вкладок, сохранение/восстановление состояния сессии).
* Встроенное расширение [`mbrowser_ext`](android/app/src/main/assets/extensions/mbrowser_ext/manifest.json) (`mbrowser-core@mbrowser.app`, `manifest_version: 2`, `incognito: "spanning"`) работает через разрешения `geckoViewAddons`, `nativeMessaging`, `nativeMessagingFromContent`, `proxy`, `webRequest`, `webRequestBlocking`:
  * `background.js` перехватывает запросы, применяет решения блокировщика и посайтового прокси, фильтрует заголовки/трекинг и обменивается сообщениями с Kotlin-слоем;
  * `content.js` работает во всех фреймах начиная с `document_start`, применяет косметический CSS, анти-фингерпринт JS, извлечение/подмену DOM при переводе страниц и обработку длинных лент изображений.
* [`OfflinePageHttpServer`](android/app/src/main/java/app/mbrowser/engine/OfflinePageHttpServer.kt) поднимает эфемерный HTTP-сервер строго на `127.0.0.1` с 128-битным токеном экземпляра и жёсткой политикой CSP `default-src 'none'`. Это позволяет GeckoView надёжно инжектировать `content.js` в сохранённые офлайн-снимки HTML (в отличие от ограничений `file://`), сохраняя полную сетевую изоляцию.

### 2.3 Нативное ядро на Rust (`rust/mbrowser-core` ↔ `RustBridge`)

[`RustBridge`](android/app/src/main/java/app/mbrowser/rust/RustBridge.kt) взаимодействует с `libmbrowser_core.so` через 38 JNI-функций `Java_app_mbrowser_rust_RustBridge_*` в [`jni_bridge.rs`](rust/mbrowser-core/src/jni_bridge.rs). Центральное состояние [`MBrowserKernel`](rust/mbrowser-core/src/lib.rs) разделено по областям ответственности:

* **Блокировка рекламы и посайтовый прокси** ([`proxy_and_adblock.rs`](rust/mbrowser-core/src/proxy_and_adblock.rs)): `DualAdBlockEngine` (AdGuard + uBlock Origin поверх крейта `adblock`) защищён `RwLock` для параллельного чтения без взаимных блокировок; при перезагрузке правил движок пересобирается вне блокировки и подменяется атомарно. Там же реализованы парсинг/резолв SOCKS5/HTTP маршрутов, проверка доступности прокси и очистка URL от трекинг-параметров.
* **Секционированный кэш и архивы** ([`cache_and_archive.rs`](rust/mbrowser-core/src/cache_and_archive.rs), [`comic_archive.rs`](rust/mbrowser-core/src/comic_archive.rs)): `SitePartitionedCache` (ленивая инициализация под `Mutex<KernelCache>`) с глобальными и посайтовыми квотами, TTL, промежуточным сжатием изображений WebP/JPEG, упаковкой офлайн-страниц в ZIP и распаковкой комиксов CBR/CBZ (`rar-reader`, `zip`).
* **Закладки и анти-фингерпринтинг** ([`bookmarks_and_privacy.rs`](rust/mbrowser-core/src/bookmarks_and_privacy.rs)): экспорт/импорт Netscape HTML с папками, тегами и заметками, генерация анти-фингерпринт JS.
* **ИИ-оркестратор и агентский цикл** ([`ai_orchestrator.rs`](rust/mbrowser-core/src/ai_orchestrator.rs), [`agent_turn.rs`](rust/mbrowser-core/src/agent_turn.rs)): параллельные HTTP-вызовы OpenAI-совместимых API (`tokio` + `reqwest` + `rustls` + `socks`), расчёт стоимости/кэш-токенов, ASR/TTS-клиент, таблица бенчмарков и многошаговый агентский цикл.
* **Перевод и токенизация** ([`translation_core.rs`](rust/mbrowser-core/src/translation_core.rs), [`translation_document.rs`](rust/mbrowser-core/src/translation_document.rs)): чанкинг текста, планирование документов/окон перевода, батчевый перевод и `SentencePiece`-токенизация (`sentencepiece-rs`).

### 2.4 Офлайн-LLM и локальный агент (`cpp/offline_llm.cpp`, `OfflineAgent`)

* Нативная библиотека `libmbrowser_offline_llm.so` ([`CMakeLists.txt`](android/app/src/main/cpp/CMakeLists.txt), [`offline_llm.cpp`](android/app/src/main/cpp/offline_llm.cpp)) компилируется с C++17 против исходников `llama.cpp` из проверенного по SHA-256 архива `llama-cpp-sys-2` (`0.1.155`).
* [`OfflineAgent`](android/app/src/main/java/app/mbrowser/engine/agent/OfflineAgent.kt) запускает локальную модель `Qwen3.5-0.8B` (GGUF) через типизированный протокол `OfflineCommand` / `OfflineAction` со строгой валидацией на границе: `NONE` (без аргументов), `TEXT` (непустая строка длиной ≤ 3 200 символов) и `ID` (целое число `1..100`).

### 2.5 Офлайн-ML, OCR и конвейеры перевода (`engine/ocr/`, `engine/translation/`)

* **OCR** (`engine/ocr/`): единый менеджер [`OcrEngineManager`](android/app/src/main/java/app/mbrowser/engine/ocr/OcrEngineManager.kt) маршрутизирует распознавание между **PaddleOCR (ONNX Runtime)**, **Tesseract 5**, **Google ML Kit** (Latin / Chinese / Japanese / Korean) и fallback-адаптером **Xiaomi / Vision AI**.
* **Перевод текста и изображений** (`engine/translation/`): поддержка **MarianMT ONNX INT8**, **LiteRT**, **ML Kit Translate**, локального SLM-переводчика и облачных LLM; для комиксов и длинных полос используются конвейеры [`FastVisionPipeline`](android/app/src/main/java/app/mbrowser/engine/translation/FastVisionPipeline.kt) и [`HybridAtlasVlmClient`](android/app/src/main/java/app/mbrowser/engine/translation/HybridAtlasVlmClient.kt), кэш глоссария серии [`SeriesGlossaryCache`](android/app/src/main/java/app/mbrowser/engine/translation/SeriesGlossaryCache.kt) и ретушь/перерисовка текста на OpenCV ([`TranslationRetouching`](android/app/src/main/java/app/mbrowser/engine/translation/TranslationRetouching.kt)).

### 2.6 Документы, медиа, читалка и TTS (`engine/`, `engine/book/`)

* Локальные просмотрщики и экспортёры: PDF (`pdfbox-android` — текст, регионы изображений, аннотации, экспорт переведённого PDF), книги (`EPUB`, `FB2`/`FB2.ZIP`, `MOBI`/`PRC`/`AZW`/`AZW3`), комиксы (`CBZ`/`CBR`), офисные и текстовые форматы (`DOCX`, `XLSX`, `PPTX`, `ODT`, `ODS`, `ODP`, `RTF`, `Markdown`, `JSON`, `HTML`, `CSV/TSV`, исходный код).
* Очистка и подмена метаданных медиафайлов (`CameraMetadataEngine` — EXIF в JPEG и `©xyz` в MP4) и встроенный фоторедактор (`PhotoEditorEngine`).
* [`BookNarrationService`](android/app/src/main/java/app/mbrowser/engine/book/BookNarrationService.kt) работает как foreground-сервис (`foregroundServiceType="mediaPlayback"`), буферизуя аудио-чанки наперёд через `BookAudioChunkStore` и `TtsSynthesisClient`.

### 2.7 Загрузки, центр обновлений и резервное копирование

* [`DownloadManagerEngine`](android/app/src/main/java/app/mbrowser/engine/DownloadManagerEngine.kt) и [`ModelDownloadService`](android/app/src/main/java/app/mbrowser/engine/translation/ModelDownloads.kt) (`foregroundServiceType="dataSync"`) загружают файлы и ML-модели с поддержкой докачки, прокси-маршрутов и проверки SHA-256.
* [`AppUpdateEngine`](android/app/src/main/java/app/mbrowser/engine/AppUpdateEngine.kt) опрашивает GitHub Releases API, фильтрует стабильные/pre-release сборки, выбирает APK под ABI устройства и сверяет хэш по `SHA256SUMS.txt` перед передачей в системный установщик ([`AppUpdateInstaller`](android/app/src/main/java/app/mbrowser/engine/AppUpdateInstaller.kt)).
* [`DataBackupEngine`](android/app/src/main/java/app/mbrowser/engine/DataBackupEngine.kt) выполняет потоковый экспорт/импорт данных через Android SAF (`BackupChunkStream`, `BackupRestoreStaging`, `BackupVaultCrypto`, `BackupPathRewriter`).

---

## 3. Основные потоки данных

1. **Запрос веб-страницы:** UI/ViewModel передаёт URL в `MBrowserGeckoEngine` → GeckoView запрашивает `mbrowser_ext/background.js` → фоновый скрипт через native messaging запрашивает `RustBridge.nativeCheckAdblock` и `RustBridge.nativeResolveProxy` → при блокировке запрос отклоняется, при прокси-правиле (или обязательном прокси Инкогнито) трафик направляется через SOCKS5/HTTP; на странице `content.js` применяет косметический CSS и анти-фингерпринт скрипт.
2. **Офлайн-снимок страницы:** сохранённый HTML/ресурсы регистрируются в `OfflinePageHttpServer` под одноразовым путём с 128-битным токеном на `127.0.0.1:<port>` → GeckoView загружает loopback-URL с `default-src 'none'` CSP → `content.js` инжектируется штатно и обеспечивает перевод и навигацию без доступа к сети.
3. **Перевод изображений / манги:** `content.js` или `LocalComicViewer` передаёт изображение → нарезка/компоновка кадров → OCR (`PaddleOCR` / `Tesseract` / `ML Kit`) или `FastVision` / `HybridAtlasVlmClient` → перевод через выбранный движок с учётом `SeriesGlossaryCache` → ретушь исходных облаков и отрисовка перевода на OpenCV.
4. **Цикл офлайн-агента:** пользовательский запрос + контекст страницы передаются в `OfflineAgent` → `libmbrowser_offline_llm.so` генерирует JSON-команду → `OfflineCommand.validated()` проверяет имя действия и границы аргументов → ViewModel/GeckoView выполняет шаг (прокрутка, поиск, вкладки, история, навигация) и возвращает текстовое наблюдение.
5. **Резервное копирование и перенос:** экспорт собирает профили, медиа, сессию GeckoView (`mozilla/` без transient lock/cache-файлов), модели, `SharedPreferences` и `SecureVault` в SAF-каталог → при импорте файлы распаковываются во временный `pending_data_restore` + `*.restore_tmp`, JSON-пути переписываются под целевой `filesDir` (`app.mbrowser` ↔ `app.mbrowser.debug`), выставляется маркер `.ready`, а при следующем холодном старте `MainActivity.onCreate` атомарно подменяет каталоги до инициализации GeckoView.

---

## 4. Схемы хранения и форматы данных

### Внутренняя файловая система (`context.filesDir` и `context.noBackupFilesDir`)

| Путь | Назначение |
| --- | --- |
| `filesDir/profiles_registry.json` | Реестр профилей браузера (`BrowserProfile`) |
| `filesDir/profiles/<profileId>/state.json` | Состояние профиля (вкладки, группы, закладки, настройки ИИ/перевода/прокси; JSON с `ignoreUnknownKeys = true`) |
| `filesDir/profiles/<profileId>/session_states/<tabId>.state` | Сериализованное состояние `GeckoSession` (записывается через `AtomicFile`) |
| `filesDir/{archives,backgrounds,book_audio,book_state,downloads,library_books,tts_skills,agent_attachments}` | Офлайн-архивы, фоны стартовой, аудиокэш TTS, загруженные файлы, книги и вложения чатов |
| `filesDir/mozilla/` | Профиль и кэш движка GeckoView |
| `filesDir/ocr_models/`, `filesDir/translation-models/` | Загруженные модели OCR и перевода |
| `noBackupFilesDir/com.google.mlkit.translate.models` | Офлайн-словари ML Kit Translate |
| `noBackupFilesDir/mbrowser_vault_v1` | Зашифрованное хранилище секретов (`SecureVault`) |

### Контракт `SecureVault` и миграция

* **Формат v1:** 12-байтный случайный IV + шифротекст `AES/GCM/NoPadding` (ключ 256 бит в `AndroidKeyStore` под alias `app.mbrowser.vault.v1`, тег 128 бит), внутри — JSON `Map<String, String>`. Запись идёт через `AtomicFile` с `stream.fd.sync()` и повторной проверкой чтения.
* **Миграция со старых версий:** при отсутствии `mbrowser_vault_v1` и наличии `SharedPreferences` `mbrowser_secure_vault` (`security-crypto:1.1.0`) записи однократно расшифровываются через `EncryptedSharedPreferences`, пересохраняются в `mbrowser_vault_v1`, после чего старый файл удаляется.

### Формат резервной копии (Backup Format v1)

Каталог резервной копии в SAF содержит:
* `manifest.json` ([`BackupManifest`](android/app/src/main/java/app/mbrowser/engine/BackupCryptoAndPaths.kt)): версия формата (`1`), `appVersionName`, `appVersionCode`, `sourcePackageName`, `sourceFilesDir`, `hasEncryptedVault`, `vaultEntryCount`, `profileCount`, `includedSections`, `totalFiles`, `totalBytes`, `payloadChunks`.
* Набор чанков полезной нагрузки (`payloadChunks`) для устойчивой передачи многогигабайтных каталогов моделей и медиа.
* Снимок настроек `BackupPrefsPayload`.
* Опциональный файл зашифрованного хранилища секретов (`vault.enc`): заголовок `MBVK` (4 байта) + версия `1` (1 байт) + число итераций `PBKDF2WithHmacSHA256` (`210_000`, минимум при чтении `10_000`, 4 байта) + 16-байтная соль + 12-байтный IV + шифротекст `AES-256-GCM` с 128-битным тегом.

---

## 5. Внешние интеграции

* **GitHub Releases API** (`https://api.github.com/repos/Blank12980/MBrowser/releases?per_page=20`): проверка обновлений и скачивание подписанных APK и `SHA256SUMS.txt` строго по HTTPS; поддерживается загрузка через настроенный в приложении прокси.
* **Каталоги и веса моделей:** `translation-models.json` и `translation-ocr-dictionaries.json` в `assets/` ссылаются на закреплённые ревизии в HuggingFace и релиз `translation-models-v1` (скачиваются только по явному действию пользователя).
* **Облачные OpenAI-совместимые провайдеры (опционально):** OpenRouter, OpenAI, Google Gemini, Anthropic (OpenAI-compat), DeepSeek, Fish Audio и пользовательские endpoint-ы — используются только при вводе пользователем ключа и выборе провайдера.
* **Зависимость времени сборки:** `CMakeLists.txt` при первой конфигурации загружает архив `llama-cpp-sys-2-0.1.155.crate` с `static.crates.io` (или из `-PmbrowserLlamaArchive`) с обязательной проверкой SHA-256.

---

## 6. Ключевые технические решения и ограничения

* **Отключение Android Auto Backup (`android:allowBackup="false"`):** системный бэкап отключён в [`AndroidManifest.xml`](android/app/src/main/AndroidManifest.xml); перенос данных выполняется только явно пользователем через зашифрованный SAF-экспорт (`DataBackupEngine`).
* **Совместимость с 16 KiB Page Size:** требование Android 15/16 обеспечивается флагами линковки `-Wl,-z,max-page-size=16384` в Rust и C++, а также проверкой `zipalign -c -P 16 4` и `llvm-objdump` в CI.
* **R8 full-mode:** для релизных сборок включены `isMinifyEnabled = true` и `isShrinkResources = true`; [`proguard-rules.pro`](android/app/proguard-rules.pro) явно сохраняет конструкторы и reflection-точки `RoomDatabase`, `WorkManager` `InputMerger`, ML Kit `ComponentRegistrar`, `SnakeYAML`, `GeckoView DebugConfig` и `RustBridge`.
* **Переход на Android 17 (`targetSdk 37`):** текущая сборка компилируется с `compileSdk 37.2` при `targetSdk 36`; повышение `targetSdk` до `37` потребует объявления и обработки разрешения `ACCESS_LOCAL_NETWORK` для локальных прокси, loopback-сервера и LAN-адресов.
