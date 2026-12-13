# MBrowser · Архитектура системы

Документ описывает актуальную архитектуру MBrowser, границы модулей, контракты между слоями, потоки данных, схемы локального хранения и ключевые технические ограничения. Справочник команд и версий см. в [PASSPORT.md](PASSPORT.md), дизайн-систему — в [DESIGN.md](DESIGN.md), релизный процесс — в [DEPLOY.md](DEPLOY.md).

---

## 1. Обзор системы

MBrowser построен как автономный Android-клиент без телеметрии, разделённый на **7 ациклических Gradle-модулей** Kotlin/Compose, веб-движок Mozilla GeckoView с встроенным WebExtension (`mbrowser_ext`), нативное ядро на Rust (`libmbrowser_core.so`) и нативный C++ движок офлайн-LLM (`libmbrowser_offline_llm.so`).

### Ациклический граф Gradle-модулей (`android/`)

| Модуль | Ответственность | Зависимости внутри проекта |
| --- | --- | --- |
| `:core:rust` | JNI-обёртка `RustBridge`, сериализуемые DTO, extension-вызовы к `libmbrowser_core.so` | — |
| `:core:model` | Модели состояния/конфигураций, политики маршрутизации моделей ИИ, `ProfileStateWriter` | `:core:rust` |
| `:core:data` | `MBrowserRepository`, `SecureVault`, кэши, `DataBackupEngine`, `AppUpdateEngine`, `DownloadManagerEngine`, `OfflinePageHttpServer` | `:core:model`, `:core:rust` |
| `:core:designsystem` | `MBrowserTheme`, палитры, типографика и базовые Compose-компоненты по [DESIGN.md](DESIGN.md) | `:core:model` |
| `:engine:documents` | Парсеры/редакторы PDF/книг/офисных форматов, `PhotoEditorEngine`, `BookNarrationService` | `:core:data` |
| `:engine:ml` | OCR (`PaddleOCR`, `Tesseract 5`, `ML Kit`), `MarianMT`/`LiteRT`, `FastVisionPipeline`, `HybridAtlasVlmClient`, `OfflineAgent` | `:core:data`, `:engine:documents` |
| `:app` | `MainActivity`, Compose UI-экраны (`ui/`), `MBrowserViewModel` + координаторы, `MBrowserGeckoEngine` + делегаты, C++ JNI | все `:core:*` и `:engine:*` |

```mermaid
flowchart TB
    APP[":app (UI Compose, ViewModel + Coordinators, GeckoView, C++ JNI)"]
    DS[":core:designsystem"]
    ML[":engine:ml"]
    DOCS[":engine:documents"]
    DATA[":core:data"]
    MODEL[":core:model"]
    RUST[":core:rust ↔ libmbrowser_core.so"]

    APP --> DS
    APP --> ML
    APP --> DOCS
    APP --> DATA
    ML --> DOCS
    ML --> DATA
    DOCS --> DATA
    DS --> MODEL
    DATA --> MODEL
    DATA --> RUST
    MODEL --> RUST
```

---

## 2. Модули, границы и ответственность

### 2.1 UI и управление состоянием (`app.mbrowser.ui`, `app.mbrowser.viewmodel`)

* [`MBrowserRootScreen`](android/app/src/main/java/app/mbrowser/ui/MBrowserRootScreen.kt) и модульные экраны в `ui/screens/` (строго `<= 600` строк на UI `.kt`-файл под контролем Gradle-задачи `verifyUiModularity`) реализуют интерфейс на Jetpack Compose поверх токенов и компонентов из `:core:designsystem` ([`MBrowserTheme`](android/core/designsystem/src/main/java/app/mbrowser/ui/theme/MBrowserTheme.kt), стабильные селекторы [`MBrowserTestTags`](android/core/designsystem/src/main/java/app/mbrowser/ui/theme/MBrowserTestTags.kt), спецификация — [DESIGN.md](DESIGN.md)).
* На холодном старте [`MBrowserApplication`](android/app/src/main/java/app/mbrowser/MBrowserApplication.kt) однократно применяет отложенное восстановление и запускает фоновый прогрев `RustBridge` (`isNativeLoaded`), после чего [`MBrowserRootScreen`](android/app/src/main/java/app/mbrowser/ui/MBrowserRootScreen.kt) и профиль `baseline-prof.txt` / `startup-prof.txt` готовят первый кадр без блокировки UI. Подготовка профиля выполняется на `Dispatchers.IO`; высокочастотные поля (`pageProgress`, `activePageLoads`, `downloadsFlow`, `totalBlockedCount`, `translationProgress`, `imageTranslationStatuses`, `agentLiveReply`, `appLogs`, `blockedEvents`, `archiveProgress`) исключены из [`UiProjections`](android/app/src/main/java/app/mbrowser/viewmodel/UiProjections.kt) и собираются только листовыми composable-компонентами.
* [`MBrowserViewModel`](android/app/src/main/java/app/mbrowser/viewmodel/MBrowserViewModel.kt) выступает тонким composition root (`< 500` строк), объединяя общее состояние через `UiStateHolder`, порты (`ProfilePersistencePort`) и сборку в [`MBrowserViewModelWiring`](android/app/src/main/java/app/mbrowser/viewmodel/MBrowserViewModelWiring.kt). Прикладная логика разделена между специализированными доменными координаторами (`NavigationTabsCoordinator`, `BrowserChromeCoordinator`, `LibraryBookmarksCoordinator`, `ArchiveDownloadsCoordinator`, `LocalDocumentCoordinator`, `PrivacyProxyCoordinator`, `ProfileCustomizationCoordinator`, `AiModelsCoordinator`, `AiAgentCoordinator`, `OfflineAgentCoordinator`, `TranslationModelsCoordinator`, `WebPageTranslationCoordinator`, `PointMediaActionsCoordinator`, `PointTextAudioCoordinator`, `DataMemoryDiagnosticsCoordinator`, `UpdateBackupCoordinator`), [`UiProjections`](android/app/src/main/java/app/mbrowser/viewmodel/UiProjections.kt) и [`ChromeVisibilityPolicy`](android/core/model/src/main/java/app/mbrowser/viewmodel/ChromeVisibilityPolicy.kt).
* [`MainActivity`](android/app/src/main/java/app/mbrowser/MainActivity.kt) выступает единственной `Activity` (`singleTask`): настраивает edge-to-edge, делегат Android-разрешений для GeckoView, передаёт события `onTrimMemory` в `MemoryMaintenanceCoordinator` и обрабатывает `http`/`https`/`content` `VIEW`-интенты.

### 2.2 Веб-движок и WebExtension (`MBrowserGeckoEngine`, `mbrowser_ext`)

* [`MBrowserGeckoEngine`](android/app/src/main/java/app/mbrowser/engine/MBrowserGeckoEngine.kt) делегирует управление жизненным циклом сессий (включая LRU-ограничение до 4 живых `GeckoSession` в `GeckoSessionController` и настроенные кэши в `GeckoEnginePolicies`), промптами, навигацией и мостом сообщений WebExtension специализированным коллабораторам (`GeckoSessionController`, `GeckoSessionDelegates`, `GeckoNavigationDelegate`, `GeckoPromptDelegate`, `GeckoExtensionBridge`, `GeckoExtensionMessageHandler`, `GeckoStorageController`, `GeckoSelectionController`, `GeckoOfflinePageBridge`, `AndroidDeviceActions`).
* Встроенное расширение [`mbrowser_ext`](android/app/src/main/assets/extensions/mbrowser_ext/manifest.json) (`mbrowser-core@mbrowser.app`, `manifest_version: 2`, `incognito: "spanning"`) работает через разрешения `geckoViewAddons`, `nativeMessaging`, `nativeMessagingFromContent`, `proxy`, `webRequest`, `webRequestBlocking`:
  * `background.js` перехватывает запросы (с быстрым `DIRECT`-пропуском только при подтверждённом `hasProxyRoutes === false` в обычных вкладках и жёстким fail-closed для прокси/инкогнито), применяет решения блокировщика и посайтового прокси, фильтрует заголовки/трекинг и обменивается сообщениями с Kotlin-слоем;
  * `content.js` работает во всех фреймах начиная с `document_start`, применяет косметический CSS, анти-фингерпринт JS, использует `MutationObserver` вместо интервального опроса готовности страницы, выполняет извлечение/подмену DOM при переводе и обработку длинных лент изображений;
  * качество и поведение WebExtension проверяются изолированным набором ESLint 9 и `node:test` + `jsdom` в [`webextension/`](webextension/package.json).
* [`OfflinePageHttpServer`](android/core/data/src/main/java/app/mbrowser/engine/OfflinePageHttpServer.kt) поднимает эфемерный HTTP-сервер строго на `127.0.0.1` с 128-битным токеном экземпляра и жёсткой политикой CSP `default-src 'none'`. Это позволяет GeckoView надёжно инжектировать `content.js` в сохранённые офлайн-снимки HTML (в отличие от ограничений `file://`), сохраняя полную сетевую изоляцию.

### 2.3 Нативное ядро на Rust (`rust/mbrowser-core` ↔ `RustBridge`)

[`RustBridge`](android/core/rust/src/main/java/app/mbrowser/rust/RustBridge.kt) взаимодействует с `libmbrowser_core.so` через 40 JNI-функций `Java_app_mbrowser_rust_RustBridge_*` в [`jni_bridge.rs`](rust/mbrowser-core/src/jni_bridge.rs). Центральное состояние [`MBrowserKernel`](rust/mbrowser-core/src/lib.rs) разделено по областям ответственности:

* **Блокировка рекламы и посайтовый прокси** ([`proxy_and_adblock.rs`](rust/mbrowser-core/src/proxy_and_adblock.rs)): `DualAdBlockEngine` (AdGuard + uBlock Origin поверх крейта `adblock`) защищён `RwLock` для параллельного чтения без взаимных блокировок; при перезагрузке правил движок пересобирается вне блокировки и подменяется атомарно. Там же реализованы парсинг/резолв SOCKS5/HTTP маршрутов, проверка доступности прокси и очистка URL от трекинг-параметров.
* **Секционированный кэш, архивы и инпейнтинг** ([`cache_and_archive.rs`](rust/mbrowser-core/src/cache_and_archive.rs), [`comic_archive.rs`](rust/mbrowser-core/src/comic_archive.rs), [`inpaint.rs`](rust/mbrowser-core/src/inpaint.rs)): `SitePartitionedCache` с очередью вытеснения `VecDeque`, глобальными и посайтовыми квотами и TTL; промежуточное сжатие изображений WebP/JPEG (с fast-path JPEG для крупных непрозрачных кадров), потоковая упаковка офлайн-страниц прямо в файл ZIP (`archive_page_to_zip_file`), кэширование дескрипторов и 24 МиБ страниц CBZ/CBR и быстрый алгоритм Telea FMM для ретуши текста на изображениях без OpenCV.
* **Закладки и анти-фингерпринтинг** ([`bookmarks_and_privacy.rs`](rust/mbrowser-core/src/bookmarks_and_privacy.rs)): экспорт/импорт Netscape HTML с папками, тегами и заметками, генерация анти-фингерпринт JS.
* **ИИ-оркестратор и агентский цикл** ([`ai_orchestrator.rs`](rust/mbrowser-core/src/ai_orchestrator.rs), [`agent_turn.rs`](rust/mbrowser-core/src/agent_turn.rs)): параллельные HTTP-вызовы OpenAI-совместимых API (`tokio` + `reqwest` + `rustls` + `socks`) с единым пулом HTTP-соединений и выносом декодирования/нарезки изображений в `spawn_blocking`, расчёт стоимости/кэш-токенов, ASR/TTS-клиент, таблица бенчмарков и многошаговый агентский цикл.
* **Перевод и токенизация** ([`translation_core.rs`](rust/mbrowser-core/src/translation_core.rs), [`translation_document.rs`](rust/mbrowser-core/src/translation_document.rs)): чанкинг текста, планирование документов/окон перевода, батчевый перевод и кэшируемая (`SPM_CACHE`) `SentencePiece`-токенизация (`sentencepiece-rs`).

### 2.4 Офлайн-LLM и локальный агент (`cpp/offline_llm.cpp`, `OfflineAgent`)

* Нативная библиотека `libmbrowser_offline_llm.so` ([`CMakeLists.txt`](android/app/src/main/cpp/CMakeLists.txt), [`offline_llm.cpp`](android/app/src/main/cpp/offline_llm.cpp), [`offline_llm.map`](android/app/src/main/cpp/offline_llm.map)) компилируется с C++17 (`c++_shared`, `-O3`, `--gc-sections`, version-script) против исходников `llama.cpp` из проверенного по SHA-256 архива `llama-cpp-sys-2` (`0.1.155`), использует `GGML_TYPE_Q8_0` KV-кэш, `n_batch=512`/`n_ubatch=256` и переиспользование общего префикса токенов (`Session::cachedTokens`).
* [`OfflineAgent`](android/engine/ml/src/main/java/app/mbrowser/engine/agent/OfflineAgent.kt) разделяет память с остальными локальными ML-рантаймами через `OfflineMlRuntimePool.withLocalSlm(...)` и запускает локальную модель `Qwen3.5-0.8B` (GGUF) через типизированный протокол `OfflineCommand` / `OfflineAction` со строгой валидацией на границе: `NONE` (без аргументов), `TEXT` (непустая строка длиной ≤ 3 200 символов) и `ID` (целое число `1..100`).

### 2.5 Офлайн-ML, OCR и конвейеры перевода (`:engine:ml`: `engine/ocr/`, `engine/translation/`)

* **OCR** (`engine/ocr/`): единый менеджер [`OcrEngineManager`](android/engine/ml/src/main/java/app/mbrowser/engine/ocr/OcrEngineManager.kt) маршрутизирует распознавание между **PaddleOCR (ONNX Runtime с XNNPACK и кэшируемой сессией детектора)**, **Tesseract 5**, **Google ML Kit** (Latin / Chinese / Japanese / Korean) и fallback-адаптером **Xiaomi / Vision AI**.
* **Перевод текста и изображений** (`engine/translation/`): поддержка **MarianMT ONNX INT8 (XNNPACK)**, **LiteRT**, **ML Kit Translate**, локального SLM-переводчика и облачных LLM; для комиксов и длинных полос используются конвейеры [`FastVisionPipeline`](android/engine/ml/src/main/java/app/mbrowser/engine/translation/FastVisionPipeline.kt) и [`HybridAtlasVlmClient`](android/engine/ml/src/main/java/app/mbrowser/engine/translation/HybridAtlasVlmClient.kt), кэш глоссария серии [`SeriesGlossaryCache`](android/engine/ml/src/main/java/app/mbrowser/engine/translation/SeriesGlossaryCache.kt) и нативная ретушь/перерисовка текста на базе Rust Telea FMM ([`TranslationRetouching`](android/engine/ml/src/main/java/app/mbrowser/engine/translation/TranslationRetouching.kt)); промежуточные буферы чистых полотен при серийной обработке сбрасываются во временные PNG на диске (`PreparedCleanCanvas.spillToDisk()`).

#### Речевой перевод

[`DubbingCoordinator`](android/app/src/main/java/app/mbrowser/viewmodel/DubbingCoordinator.kt) запускает одну операцию по явному действию пользователя. Для страницы [`WebDubbing`](android/app/src/main/java/app/mbrowser/viewmodel/WebDubbing.kt) привязывает команды к вкладке, документу и идентификатору сеанса. Расширение читает только источник выбранного HTML-плеера блоками до 512 КиБ. Если сервер возвращает весь файл, допустим ответ до 16 МиБ с известным размером. Смена источника, вкладки или профиля завершает сеанс. Web Audio воспроизводит реплики по часам плеера и возвращает исходную громкость при паузе и остановке. Перемотка за пределы буфера перезапускает декодирование.

[`SpeechProcessor`](android/engine/ml/src/main/java/app/mbrowser/engine/sts/SpeechProcessor.kt) принимает файловый URI через SAF или `MediaDataSource`. MediaExtractor и MediaCodec выдают первое окно до четырёх секунд, следующие до десяти. Для распознавания используется моно PCM 16 кГц. Границы реплик определяет Silero VAD или анализ энергии. Облачный путь передаёт WAV в Chat Completions, гибридный передаёт только текст SenseVoice. Оба используют настроенные маршруты моделей и `TtsSynthesisClient`. Локальный путь использует SenseVoice, MarianMT и Piper с упрощёнными правилами русской фонетики. Установка моделей выполняется отдельно.

Перевод и синтез работают с ограничением параллелизма. Реплики возвращаются в исходном порядке. Бюджет символов, сокращение пауз, свободный интервал и WSOLA помогают уложить их в таймлайн. При экспорте MediaMuxer объединяет AAC с совместимой видеодорожкой и, по выбору, исходной аудиодорожкой. До явного сохранения через SAF результаты находятся в отдельной подпапке `cacheDir`. Страница получает озвучку без ключей провайдеров.

### 2.6 Документы, медиа, читалка и TTS (`:engine:documents`: `engine/`, `engine/book/`)

* Локальные просмотрщики и экспортёры: PDF (`pdfbox-android` — текст, регионы изображений, аннотации, экспорт переведённого PDF), книги (`EPUB`, `FB2`/`FB2.ZIP`, `MOBI`/`PRC`/`AZW`/`AZW3`), комиксы (`CBZ`/`CBR`), офисные и текстовые форматы (`DOCX`, `XLSX`, `PPTX`, `ODT`, `ODS`, `ODP`, `RTF`, `Markdown`, `JSON`, `HTML`, `CSV/TSV`, исходный код).
* Очистка и подмена метаданных медиафайлов (`CameraMetadataEngine` — EXIF в JPEG и `©xyz` в MP4) и встроенный фоторедактор (`PhotoEditorEngine`).
* [`BookNarrationService`](android/engine/documents/src/main/java/app/mbrowser/engine/book/BookNarrationService.kt) работает как foreground-сервис (`foregroundServiceType="mediaPlayback"`), буферизуя аудио-чанки наперёд через `BookAudioChunkStore` и `TtsSynthesisClient`.

### 2.7 Загрузки, центр обновлений и резервное копирование (`:core:data`)

* [`DownloadManagerEngine`](android/core/data/src/main/java/app/mbrowser/engine/DownloadManagerEngine.kt) и [`ModelDownloadService`](android/engine/ml/src/main/java/app/mbrowser/engine/translation/ModelDownloads.kt) (`foregroundServiceType="dataSync"`) загружают файлы и ML-модели с поддержкой докачки, прокси-маршрутов и проверки SHA-256.
* [`AppUpdateEngine`](android/core/data/src/main/java/app/mbrowser/engine/AppUpdateEngine.kt) опрашивает GitHub Releases API, фильтрует стабильные/pre-release сборки, строго подбирает APK под ABI устройства без отката на чужую архитектуру, требует и проверяет хэш по `SHA256SUMS.txt` (fail-closed) и сверяет сертификат подписи APK с установленным приложением перед передачей в системный установщик ([`AppUpdateInstaller`](android/core/data/src/main/java/app/mbrowser/engine/AppUpdateInstaller.kt)).
* [`DataBackupEngine`](android/core/data/src/main/java/app/mbrowser/engine/DataBackupEngine.kt) выполняет потоковый экспорт/импорт данных через Android SAF (`BackupChunkStream`, `BackupRestoreStaging`, `BackupVaultCrypto`, `BackupPathRewriter`).

---

## 3. Основные потоки данных

1. **Запрос веб-страницы.** Kotlin формирует правила профиля через `ProxyRouting` и `GeckoExtensionConfigBuilder`. Перед загрузкой защищённой страницы `GeckoExtensionBridge` асинхронно ждёт подтверждения текущей ревизии от `mbrowser_ext` (в том числе в `onLoadRequest` для переходов и новых приватных вкладок). В `background.js` обработчик `proxy.onRequest` выбирает маршрут по правилу сайта, настройке приватной вкладки или общему профилю. Для SOCKS5 включён `proxyDNS`. При активном Kill Switch список прокси завершается `null`, а обработчики `webRequest` отменяют запрос при недоступной конфигурации или несовпадении фактического прокси. Правило для всех ресурсов защищённого документа имеет приоритет над маршрутом стороннего ресурса. Конечные точки ИИ-моделей и бенчмарков также разрешают прокси и Kill Switch через `ProxyRouting`. Состояние прокси не восстанавливается из кэша расширения. Для локальных копий используется прямой loopback. Счётчик автоповторов сохраняется при пересоздании GeckoSession до подтверждения навигации.
2. **Офлайн-снимок страницы:** сохранённый HTML/ресурсы регистрируются в `OfflinePageHttpServer` под одноразовым путём с 128-битным токеном на `127.0.0.1:<port>` → GeckoView загружает loopback-URL с `default-src 'none'` CSP → `content.js` инжектируется штатно и обеспечивает перевод и навигацию без доступа к сети.
3. **Перевод изображений / манги:** `content.js` или `LocalComicViewer` передаёт изображение → нарезка/компоновка кадров → OCR (`PaddleOCR` / `Tesseract` / `ML Kit`) или `FastVision` / `HybridAtlasVlmClient` → перевод через выбранный движок с учётом `SeriesGlossaryCache` → ретушь исходных облаков на Rust Telea FMM (`inpaint.rs`) и отрисовка перевода на Android `Canvas`.
4. **Цикл офлайн-агента:** пользовательский запрос + контекст страницы передаются в `OfflineAgent` → `libmbrowser_offline_llm.so` генерирует JSON-команду → `OfflineCommand.validated()` проверяет имя действия и границы аргументов → ViewModel/GeckoView выполняет шаг (прокрутка, поиск, вкладки, история, навигация) и возвращает текстовое наблюдение.
5. **Резервное копирование и перенос:** экспорт собирает профили, медиа, сессию GeckoView (`mozilla/` без transient lock/cache-файлов), модели, `SharedPreferences` и `SecureVault` в SAF-каталог → при импорте файлы распаковываются во временный `pending_data_restore` + `*.restore_tmp`, JSON-пути переписываются под целевой `filesDir` (`app.mbrowser` ↔ `app.mbrowser.debug`), выставляется маркер `.ready`, а при следующем холодном старте `MBrowserApplication.onCreate` атомарно подменяет каталоги до инициализации GeckoView.

---

## 4. Схемы хранения и форматы данных

### Внутренняя файловая система (`context.filesDir` и `context.noBackupFilesDir`)

| Путь | Назначение |
| --- | --- |
| `filesDir/profiles_registry.json` | Реестр профилей браузера (`BrowserProfile`) |
| `filesDir/profiles/<profileId>/state.json` | Состояние профиля (вкладки, группы, закладки, настройки ИИ/перевода/прокси; JSON с `ignoreUnknownKeys = true`) |
| `filesDir/profiles/<profileId>/ai_log_media/<sha256>.txt` | Вынесенные data-URL изображений телеметрии ИИ (`mb-log-img://<sha256>`, очистка сирот при сохранении) |
| `filesDir/profiles/<profileId>/session_states/<tabId>.state` | Сериализованное состояние `GeckoSession` (записывается через `AtomicFile`) |
| `filesDir/{archives,backgrounds,book_audio,book_state,downloads,library_books,tts_skills,agent_attachments}` | Офлайн-архивы, фоны стартовой, аудиокэш TTS, загруженные файлы, книги и вложения чатов |
| `filesDir/mozilla/` | Профиль и кэш движка GeckoView |
| `filesDir/ocr_models/`, `filesDir/translation-models/` | Загруженные модели OCR и перевода |
| `noBackupFilesDir/com.google.mlkit.translate.models` | Офлайн-словари ML Kit Translate |
| `noBackupFilesDir/mbrowser_vault_v1` | Зашифрованное хранилище секретов (`SecureVault`) |

Параметр `proxyKillSwitch` в `state.json` по умолчанию равен `true`, включая профили предыдущих версий. Защищённая файловая загрузка запоминает `requiredProxyId` без пароля и адреса страницы-источника. При возобновлении проверяется доступность профиля. Если прямая загрузка при перенаправлении попадает на защищённый домен, проверка маршрута останавливает её до открытия соединения. У старых загрузок без идентификатора маршрут определяется по URL.

### Контракт `SecureVault` и миграция

* **Формат v1:** 12-байтный случайный IV + шифротекст `AES/GCM/NoPadding` (ключ 256 бит в `AndroidKeyStore` под alias `app.mbrowser.vault.v1`, тег 128 бит), внутри — JSON `Map<String, String>` с синхронизированным кэшем в памяти. Помимо паролей сайтов и API-ключей, в `SecureVault` хранятся учётные данные прокси-профилей и ключ Xiaomi OCR. Запись идёт через `AtomicFile` с `stream.fd.sync()` и повторной проверкой чтения.
* **Миграция со старых версий:** при отсутствии `mbrowser_vault_v1` и наличии `SharedPreferences` `mbrowser_secure_vault` (`security-crypto:1.1.0`) записи однократно расшифровываются через `EncryptedSharedPreferences`, пересохраняются в `mbrowser_vault_v1`, после чего старый файл удаляется.

### Формат резервной копии (Backup Format v1)

Каталог резервной копии в SAF содержит:
* `manifest.json` ([`BackupManifest`](android/core/data/src/main/java/app/mbrowser/engine/BackupCryptoAndPaths.kt)): версия формата (`1`), `appVersionName`, `appVersionCode`, `sourcePackageName`, `sourceFilesDir`, `hasEncryptedVault`, `vaultEntryCount`, `profileCount`, `includedSections`, `totalFiles`, `totalBytes`, `payloadChunks` (с SHA-256 каждого чанка), `payloadEncrypted`.
* Набор чанков полезной нагрузки (`payloadChunks`) для устойчивой передачи многогигабайтных каталогов моделей и медиа; при задании парольной фразы поток шифруется в кадровый формат `MBE2` (`AES-256-GCM`), а подмена каталогов при восстановлении выполняет откат через `.old_bak` при сбое.
* Снимок настроек `BackupPrefsPayload` (`prefs.json` или зашифрованный `prefs.enc` при задании парольной фразы; при импорте применяется только белый список файлов `SharedPreferences`).
* Опциональный файл зашифрованного хранилища секретов (`vault.enc`): заголовок `MBVK` (4 байта) + версия `1` (1 байт) + число итераций `PBKDF2WithHmacSHA256` (`210_000`, допустимый диапазон при чтении `10_000..1_000_000`, 4 байта) + 16-байтная соль + 12-байтный IV + шифротекст `AES-256-GCM` с 128-битным тегом.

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
* **Многослойное тестирование:** JVM unit-тесты и Compose UI-тесты на Robolectric с общим порогом Kover (`minBound(28)`), V8-покрытие WebExtension (`background.js >= 75%`, `content.js >= 65%`), модульные тесты Rust (`cargo test --locked`) и Python-утилит (`pytest`), а также инструментальные `@SmallTest` (холодный старт) и `@LargeTest` E2E-сценарии на Compose UI против локального HTTP-сервера [`LocalLoopbackTestServer`](android/app/src/androidTest/java/app/mbrowser/e2e/LocalLoopbackTestServer.kt) (`127.0.0.1:0`).
* **Переход на Android 17 (`targetSdk 37`):** текущая сборка компилируется с `compileSdk 37.2` при `targetSdk 36`; повышение `targetSdk` до `37` потребует объявления и обработки разрешения `ACCESS_LOCAL_NETWORK` для локальных прокси, loopback-сервера и LAN-адресов.
