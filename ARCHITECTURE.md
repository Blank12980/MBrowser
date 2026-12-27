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
| `:core:data` | `MBrowserRepository`, `SecureVault`, кэши, `DataBackupEngine`, `E2eeSyncEngine`, `AmoCatalogClient`, `TorTransportHelper`, `LocalNetworkAccessHelper`, `OpdsParser`, `DownloadManagerEngine`, `AppUpdateEngine`, `OfflinePageHttpServer` | `:core:model`, `:core:rust` |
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

* [`MBrowserRootScreen`](android/app/src/main/java/app/mbrowser/ui/MBrowserRootScreen.kt) и модульные экраны в `ui/screens/` (строго `<= 600` строк на UI `.kt`-файл под контролем Gradle-задачи `verifyUiModularity`, а также на все production-файлы репозитория под контролем `verifyCodeModularity`; включая единый хаб настроек [`AiHubScreen`](android/app/src/main/java/app/mbrowser/ui/screens/AiHubScreen.kt) для «Перевод и распознавание», «Модели ИИ» и «Статистика и журнал ИИ», а также единый лист перевода [`TranslatorSheetDialog`](android/app/src/main/java/app/mbrowser/ui/screens/TranslatorSheetDialog.kt)) реализуют интерфейс на Jetpack Compose поверх токенов и компонентов из `:core:designsystem` ([`MBrowserTheme`](android/core/designsystem/src/main/java/app/mbrowser/ui/theme/MBrowserTheme.kt), стабильные селекторы [`MBrowserTestTags`](android/core/designsystem/src/main/java/app/mbrowser/ui/theme/MBrowserTestTags.kt), спецификация — [DESIGN.md](DESIGN.md)).
* На холодном старте [`MBrowserApplication`](android/app/src/main/java/app/mbrowser/MBrowserApplication.kt) однократно применяет отложенное восстановление и запускает фоновый прогрев `RustBridge` (`isNativeLoaded`), после чего [`MBrowserRootScreen`](android/app/src/main/java/app/mbrowser/ui/MBrowserRootScreen.kt) и профиль `baseline-prof.txt` / `startup-prof.txt` готовят первый кадр без блокировки UI. Подготовка профиля выполняется на `Dispatchers.IO`; высокочастотные поля (`pageProgress`, `activePageLoads`, `downloadsFlow`, `totalBlockedCount`, `translationProgress`, `imageTranslationStatuses`, `agentLiveReply`, `appLogs`, `blockedEvents`, `archiveProgress`) исключены из [`UiProjections`](android/app/src/main/java/app/mbrowser/viewmodel/UiProjections.kt) и собираются только листовыми composable-компонентами.
* [`MBrowserViewModel`](android/app/src/main/java/app/mbrowser/viewmodel/MBrowserViewModel.kt) выступает тонким composition root (`<= 600` строк), объединяя общее состояние через `UiStateHolder`, порты (`ProfilePersistencePort`) и сборку в [`MBrowserViewModelWiring`](android/app/src/main/java/app/mbrowser/viewmodel/MBrowserViewModelWiring.kt) / [`Level3CoordinatorsWiring`](android/app/src/main/java/app/mbrowser/viewmodel/Level3CoordinatorsWiring.kt). Прикладная логика разделена между специализированными доменными координаторами (`NavigationTabsCoordinator`, `BrowserChromeCoordinator`, `LibraryBookmarksCoordinator`, `ArchiveDownloadsCoordinator`, `LocalDocumentCoordinator`, `PrivacyProxyCoordinator`, `TorTransportCoordinator`, `ProfileCustomizationCoordinator`, `AiModelsCoordinator`, `LocalLlmCoordinator`, `AiAgentCoordinator`, `OfflineAgentCoordinator`, `TranslationModelsCoordinator`, `WebPageTranslationCoordinator`, `PointMediaActionsCoordinator`, `PointTextAudioCoordinator`, `DataMemoryDiagnosticsCoordinator`, `UpdateBackupCoordinator`, `CloudSyncCoordinator`, `ExtensionsCoordinator`, `OpdsCatalogCoordinator`, `DubbingCoordinator`), [`UiProjections`](android/app/src/main/java/app/mbrowser/viewmodel/UiProjections.kt) и [`ChromeVisibilityPolicy`](android/core/model/src/main/java/app/mbrowser/viewmodel/ChromeVisibilityPolicy.kt).
* Двуязычная локализация EN (по умолчанию) / RU реализована через [`AppLocaleManager`](android/core/data/src/main/java/app/mbrowser/engine/AppLocaleManager.kt) (`values/` + `values-ru/`, синхронизация `LocaleManager` / `mbrowser_app_prefs`, хук уведомления `mbrowser_ext` без пересоздания активных `GeckoSession`), `biStr(...)` в моделях и проверку паритета ключей/форматов в Gradle `verifyLocalizationParity`.
* В [`AgentActionsHandler`](android/app/src/main/java/app/mbrowser/viewmodel/AgentActionsHandler.kt) и [`AgentPatchValidator`](android/core/data/src/main/java/app/mbrowser/engine/AgentPatchValidator.kt) произвольный `eval(domPatchJs)` полностью отключён: правки страниц ограничены декларативным CSS и типизированными `dom_ops` по белому списку с привязкой к исходному `documentId`, вкладке и URL.
* [`MainActivity`](android/app/src/main/java/app/mbrowser/MainActivity.kt) выступает единственной `Activity` (`singleTask`): настраивает edge-to-edge, `BiometricLockGate`, делегат Android-разрешений для GeckoView, передаёт события `onTrimMemory` в `MemoryMaintenanceCoordinator` и обрабатывает `VIEW`/`SEND`/`PROCESS_TEXT`-интенты и динамические `AppShortcutsManager`.

### 2.2 Веб-движок и WebExtension (`MBrowserGeckoEngine`, `mbrowser_ext`, AMO)

* [`MBrowserGeckoEngine`](android/app/src/main/java/app/mbrowser/engine/MBrowserGeckoEngine.kt) делегирует управление жизненным циклом сессий (включая LRU-ограничение до 4 живых `GeckoSession` в `GeckoSessionController` и кэши `GeckoEnginePolicies`), промптами, Autofill, печатью и мостом сообщений специализированным коллабораторам (`GeckoSessionController`, `GeckoSessionDelegates`, `GeckoNavigationDelegate`, `GeckoPromptDelegate`, `GeckoAutofillBridge`, `GeckoPrintBridge`, `GeckoMediaSessionBridge`, `GeckoExtensionBridge`, `GeckoAddonsController`, `GeckoExtensionMessageHandler`, `GeckoStorageController`, `GeckoSelectionController`, `GeckoOfflinePageBridge`, `AndroidDeviceActions`).
* **Обновление страницы жестом (pull-to-refresh):** опция `CustomizationConfig.pullToRefreshEnabled` (по умолчанию `false`). [`GeckoViewportTouchHelper`](android/app/src/main/java/app/mbrowser/ui/screens/BrowserGeckoViewport.kt) «вооружает» жест на `ACTION_DOWN` только если вкладка неподвижно лежит в самом верху (`GeckoPageActionsBridge.isTabSettledAtScrollTop`: `scrollY` из `ScrollDelegate` ≤ 6 px и без изменений 250 мс по `GeckoSharedState.sessionScrollChangedAtMs`), отменяет его при уходе от верха, движении вверх, горизонтальном уклоне или втором пальце и срабатывает после оттягивания на 112 dp за ≥ 350 мс.
* Встроенное расширение [`mbrowser_ext`](android/app/src/main/assets/extensions/mbrowser_ext/manifest.json) (`mbrowser-core@mbrowser.app`) работает совместно с [`AdBlockSubscriptionStore`](android/core/data/src/main/java/app/mbrowser/engine/AdBlockSubscriptions.kt) и [`GeckoAddonsController`](android/app/src/main/java/app/mbrowser/engine/GeckoAddonsController.kt). `GeckoAddonsController` сериализует установки расширений, ограничивает ожидание тайм-аутом, отклоняет запрос при отсутствии обработчика промпта (fail-closed) и сверяет `WebExtension.location` с канонизированным HTTPS URL ожидаемой установки. Блокировка экрана при потере или временной недоступности биометрии/PIN также остаётся в fail-closed режиме до восстановления защиты в настройках Android.
  * `background.js` (с модулями в `bg/`) применяет блокировку, маршрутизацию и фильтрацию заголовков. Быстрый пропуск `DIRECT` разрешён только при подтверждённом `hasProxyRoutes === false` в обычных вкладках. Для прокси и инкогнито действует fail-closed. Совпадающие проверки Rust делят один запрос в пределах текущей конфигурации, режима приватности, типа ресурса, исходного хоста и URL. Тайм-аут и разрыв соединения не создают запись в кэше решений.
  * `content.js` (с модулями в `content/`) запускается во всех фреймах на `document_start`. Основной веб-документ получает язык, антифингерпринтинг, косметический CSS, масштаб и режим кэша изображений через `getDocumentConfig`. `GeckoExtensionBridge` буферизует `applyCosmeticResources` до подключения порта. CSS формируется группами по 64 правила. `MutationObserver` отслеживает готовность страницы и добавленные узлы, а после восстановления страницы из истории возобновляет наблюдение за рекламными блоками. Для структурных селекторов и крупных изменений выполняется полный обход. Пустые рекламные обёртки сворачиваются до шести уровней вверх. Скрипт также обрабатывает DOM при переводе и длинные ленты изображений.
  * качество и поведение WebExtension проверяются изолированным набором ESLint 10 и `node:test` + `jsdom` в [`webextension/`](webextension/package.json).
* [`OfflinePageHttpServer`](android/core/data/src/main/java/app/mbrowser/engine/OfflinePageHttpServer.kt) поднимает эфемерный HTTP-сервер строго на `127.0.0.1` с 128-битным токеном экземпляра и жёсткой политикой CSP `default-src 'none'`. Это позволяет GeckoView надёжно инжектировать `content.js` в сохранённые офлайн-снимки HTML (в отличие от ограничений `file://`), сохраняя полную сетевую изоляцию.

### 2.3 Нативное ядро на Rust (`rust/mbrowser-core` ↔ `RustBridge`)

[`RustBridge`](android/core/rust/src/main/java/app/mbrowser/rust/RustBridge.kt) взаимодействует с `libmbrowser_core.so` через **61 JNI-экспорт** (`47` в [`jni_bridge/mod.rs`](rust/mbrowser-core/src/jni_bridge/mod.rs) + `14` в [`plugin_system/jni.rs`](rust/mbrowser-core/src/plugin_system/jni.rs)); на стороне Kotlin объявлено **60 `external fun`** (`45` в `RustBridge.kt` + `1` в `RustSpeechBridge.kt` + `14` в `RustPluginBridge.kt`). Центральное состояние [`MBrowserKernel`](rust/mbrowser-core/src/lib.rs) разделено по областям ответственности:

* **Блокировка рекламы и посайтовый прокси** ([`proxy_and_adblock/mod.rs`](rust/mbrowser-core/src/proxy_and_adblock/mod.rs)): `DualAdBlockEngine` (AdGuard + uBlock Origin поверх крейта `adblock`) защищён `RwLock` для параллельного чтения без взаимных блокировок; при перезагрузке правил движок пересобирается вне блокировки и подменяется атомарно. Там же реализованы парсинг/резолв SOCKS5/HTTP маршрутов, проверка доступности прокси и очистка URL от трекинг-параметров.
* **Секционированный кэш, архивы и инпейнтинг** ([`cache_and_archive/mod.rs`](rust/mbrowser-core/src/cache_and_archive/mod.rs), [`comic_archive.rs`](rust/mbrowser-core/src/comic_archive.rs), [`inpaint.rs`](rust/mbrowser-core/src/inpaint.rs)). В `SitePartitionedCache` единый упорядоченный индекс хранит по одной записи на ключ. При превышении глобальной или посайтовой квоты первым вытесняется самый давно записанный объект. Чтение меняет только порядок LRU в оперативной памяти. Сводки статистики размером до 256 КиБ сохраняются до изменения индекса, включая удаление по TTL. Модуль также поддерживает сжатие WebP/JPEG, потоковую упаковку страниц в ZIP (`archive_page_to_zip_file`), кэш дескрипторов и 24 МиБ страниц CBZ/CBR и ретушь Telea FMM.
* **Закладки и анти-фингерпринтинг** ([`bookmarks_and_privacy/mod.rs`](rust/mbrowser-core/src/bookmarks_and_privacy/mod.rs)): экспорт/импорт Netscape HTML с папками, тегами и заметками, генерация анти-фингерпринт JS.
* **ИИ-оркестратор и агентский цикл** ([`ai_orchestrator/mod.rs`](rust/mbrowser-core/src/ai_orchestrator/mod.rs), [`ai_orchestrator/agent_turn/mod.rs`](rust/mbrowser-core/src/ai_orchestrator/agent_turn/mod.rs)): параллельные HTTP-вызовы OpenAI-совместимых API (`tokio` + `reqwest` + `rustls` + `socks`) с единым пулом HTTP-соединений, выносом декодирования/нарезки изображений в `spawn_blocking`, расчётом стоимости/кэш-токенов, ASR/TTS-клиентом, таблицей бенчмарков и многошаговым агентским циклом. Граница агента усилена структурными nonce-тегами недоверенных данных, редактированием секретов и учётных данных прокси, отключением серверных веб-инструментов OpenRouter, двухуровневым taint-гейтом подтверждения `read_public_page` и проверкой SSRF с пиннингом публичного IP. Для проксированных вызовов `read_public_page` сохраняется удалённый DNS (`socks5h://`, `.no_proxy()`, fail-closed Kill Switch), дополнительно проверяются хост/редиректы (с отклонением IP-reflection доменов) и всегда требуется подтверждение пользователя (`confirmFetch`).
* **Перевод, токенизация и фонетика** ([`translation_core.rs`](rust/mbrowser-core/src/translation_core.rs), [`translation_document.rs`](rust/mbrowser-core/src/translation_document.rs), [`russian_g2p/mod.rs`](rust/mbrowser-core/src/russian_g2p/mod.rs)): чанкинг текста, планирование документов/окон перевода, `SentencePiece`-токенизация (`SPM_CACHE`) и русская G2P-фонетизация для офлайн-TTS Piper ([`RustSpeechBridge`](android/core/rust/src/main/java/app/mbrowser/rust/RustSpeechBridge.kt)).
* **Гибридная система плагинов на Rust (Plugin API v2, совместимость с v1)** ([`plugin_system/`](rust/mbrowser-core/src/plugin_system/mod.rs), [`mbrowser-plugin-sdk`](rust/mbrowser-plugin-sdk/src/lib.rs), [`RustPluginBridge`](android/core/rust/src/main/java/app/mbrowser/rust/RustPluginBridge.kt), руководство — [docs/plugins.md](docs/plugins.md)): встроенный интерпретатор **`wasmi 2.0.6`** для динамических `.mbplugin` (Rust → `wasm32-unknown-unknown`) с лимитами топлива CPU, памяти и автоотключением после 5 последовательных сбоев плюс единый trait `MBrowserPlugin` для компилируемых нативных плагинов (`builtin_plugins.rs`). 23 хука (`active_hook_mask()`, включая `ai_model_catalog`, `ai_route_select`, `ai_list_tools`, `ai_transport_resolve`, `ai_tool_intercept`), 29 гранулярных прав (`ai.models`, `ai.routing`, High-risk `ai.transport` с zero-leak защитой API-ключей и opt-in `allow_api_key_forwarding`), реальный `host_browser_query` (`browser_snapshot.rs`), 4 эталонных WASM-плагина (`privacy-shield`, `page-studio`, `ai-reader-copilot`, `ai-gateway-router`), динамические `plugin_*` инструменты в облачном и офлайн ИИ-агенте (валидируемая GBNF-грамматика), исполнение `pluginCommands` с проверками taint/capability, и предупреждающие плашки в UI (`PluginPermissionSheet`, `PluginDetailScreen`, `PluginsScreen`, `ModelsScreen`, `AgentScreen`).

### 2.4 Несколько локальных GGUF LLM и офлайн-агент (`cpp/offline_llm.cpp`, `LocalLlmStore`)

* Нативная библиотека `libmbrowser_offline_llm.so` ([`CMakeLists.txt`](android/app/src/main/cpp/CMakeLists.txt), [`offline_llm.cpp`](android/app/src/main/cpp/offline_llm.cpp), [`offline_llm_session.cpp`](android/app/src/main/cpp/offline_llm_session.cpp), [`offline_llm_inference.cpp`](android/app/src/main/cpp/offline_llm_inference.cpp), [`offline_llm.map`](android/app/src/main/cpp/offline_llm.map)) компилируется с C++17 против `llama.cpp` (`llama-cpp-sys-2 0.1.155`), использует `GGML_TYPE_Q8_0` KV-кэш, `n_batch=512`/`n_ubatch=256`, переиспользование префикса токенов (`Session::cachedTokens`), явный реестр дескрипторов сессий с ограничением входных размеров и неблокирующую атомарную отмену генерации (`completeStreaming`).
* Подсистема локальных моделей ([`LocalLlmModels`](android/core/model/src/main/java/app/mbrowser/data/LocalLlmModels.kt), [`LocalLlmStore`](android/engine/ml/src/main/java/app/mbrowser/engine/llm/LocalLlmStore.kt), [`GgufHeaderInspector`](android/engine/ml/src/main/java/app/mbrowser/engine/llm/GgufHeaderInspector.kt), [`LocalLlmCoordinator`](android/app/src/main/java/app/mbrowser/viewmodel/LocalLlmCoordinator.kt)) поддерживает каталог из 7 проверенных моделей с HTTPS + SHA-256, импорт `.gguf` через SAF, загрузку по проверенному публичному HTTPS + SHA-256, потоковую проверку заголовка GGUF v2/v3, маршрутизацию по ID с префиксом `local:` и индивидуальные параметры [`LocalLlmConfig`](android/core/model/src/main/java/app/mbrowser/data/LocalLlmModels.kt) (`ctxSize`, потоки, `maxTokens`, temperature, `topP`, `repeatPenalty`).
* [`OfflineAgent`](android/engine/ml/src/main/java/app/mbrowser/engine/agent/OfflineAgent.kt) работает через `OfflineMlRuntimePool.withLocalSlm(...)` (с эвакуацией KV-кэша в инкогнито и очисткой активной модели при смене весов/параметров) и [`OfflineJsonStreamExtractor`](android/engine/ml/src/main/java/app/mbrowser/engine/agent/OfflineJsonStreamExtractor.kt), управляя вкладками, закладками, книгами, переводом страниц (с подтверждением в кастомных/устаревших конвейерах), режимом чтения и прокси с двухуровневой защитой от эксфильтрации.

### 2.5 Офлайн-ML, OCR и конвейеры перевода (`:engine:ml`: `engine/ocr/`, `engine/translation/`)

* **OCR** (`engine/ocr/`): единый менеджер [`OcrEngineManager`](android/engine/ml/src/main/java/app/mbrowser/engine/ocr/OcrEngineManager.kt) маршрутизирует распознавание между **PaddleOCR (ONNX Runtime с XNNPACK и кэшируемой сессией детектора)**, **Tesseract 5**, **Google ML Kit** (Latin / Chinese / Japanese / Korean) и fallback-адаптером **Xiaomi / Vision AI**.
* **Перевод текста и изображений** (`engine/translation/`): поддержка **MarianMT ONNX INT8 (XNNPACK)**, **LiteRT**, **ML Kit Translate**, локального SLM-переводчика и облачных LLM; для комиксов и длинных полос используются конвейеры [`FastVisionPipeline`](android/engine/ml/src/main/java/app/mbrowser/engine/translation/FastVisionPipeline.kt) и [`HybridAtlasVlmClient`](android/engine/ml/src/main/java/app/mbrowser/engine/translation/HybridAtlasVlmClient.kt), кэш глоссария серии [`SeriesGlossaryCache`](android/engine/ml/src/main/java/app/mbrowser/engine/translation/SeriesGlossaryCache.kt) и нативная ретушь/перерисовка текста на базе Rust Telea FMM ([`TranslationRetouching`](android/engine/ml/src/main/java/app/mbrowser/engine/translation/TranslationRetouching.kt)); промежуточные буферы чистых полотен при серийной обработке сбрасываются во временные PNG на диске (`PreparedCleanCanvas.spillToDisk()`).

#### Речевой перевод

[`DubbingCoordinator`](android/app/src/main/java/app/mbrowser/viewmodel/DubbingCoordinator.kt) запускает одну операцию по явному действию пользователя. Для страницы [`WebDubbing`](android/app/src/main/java/app/mbrowser/viewmodel/WebDubbing.kt) привязывает команды к вкладке, документу и идентификатору сеанса. Расширение читает только источник выбранного HTML-плеера блоками до 512 КиБ. Если сервер возвращает весь файл, допустим ответ до 16 МиБ с известным размером. Смена источника, вкладки или профиля завершает сеанс. Web Audio воспроизводит реплики по часам плеера и возвращает исходную громкость при паузе и остановке. Перемотка за пределы буфера перезапускает декодирование.

[`SpeechProcessor`](android/engine/ml/src/main/java/app/mbrowser/engine/sts/SpeechProcessor.kt) принимает файловый URI через SAF или `MediaDataSource`. MediaExtractor и MediaCodec выдают первое окно до четырёх секунд, следующие до десяти. Для распознавания используется моно PCM 16 кГц. Границы реплик определяет Silero VAD или анализ энергии. Облачный путь передаёт WAV в Chat Completions, гибридный передаёт только текст SenseVoice. Оба используют настроенные маршруты моделей и `TtsSynthesisClient`. Локальный путь использует SenseVoice, MarianMT и Piper с упрощёнными правилами русской фонетики. Установка моделей выполняется отдельно.

Перевод и синтез работают с ограничением параллелизма. Реплики возвращаются в исходном порядке. Бюджет символов, сокращение пауз, свободный интервал и WSOLA помогают уложить их в таймлайн. При экспорте MediaMuxer объединяет AAC с совместимой видеодорожкой и, по выбору, исходной аудиодорожкой. До явного сохранения через SAF результаты находятся в отдельной подпапке `cacheDir`. Страница получает озвучку без ключей провайдеров.

### 2.6 Документы, медиа, читалка и TTS (`:engine:documents`: `engine/`, `engine/book/`)

* Локальные просмотрщики и экспортёры: PDF ([`PdfStateStore`](android/engine/documents/src/main/java/app/mbrowser/engine/PdfStateStore.kt), [`PdfAnnotator`](android/engine/documents/src/main/java/app/mbrowser/engine/PdfAnnotator.kt) с закладками и `PDAnnotationTextMarkup`), изолированный просмотрщик HTML/XHTML/MHTML ([`LocalHtmlDocument`](android/engine/documents/src/main/java/app/mbrowser/engine/LocalHtmlDocument.kt), [`LocalHtmlViewer`](android/app/src/main/java/app/mbrowser/ui/screens/LocalHtmlViewer.kt), [`LocalHtmlWebViewSandbox`](android/app/src/main/java/app/mbrowser/ui/screens/LocalHtmlWebViewSandbox.kt) — режимы Preview/Reader/Source, CSP `default-src 'none'`, 5 тем и инспектор документа), книги (`EpubZipReader`, `FB2`/`MOBI`/`AZW3`, `OfflineWordDictionary`), комиксы ([`ComicReaderEngine`](android/engine/documents/src/main/java/app/mbrowser/engine/book/ComicReaderEngine.kt) для `CBZ`/`CBR`, LTR/RTL/Webtoon, 128 МиБ кэш и экспорт CBZ) и офисные форматы.
* Библиотека дополнена клиентом **OPDS 1.2/2.0** ([`OpdsParser`](android/engine/documents/src/main/java/app/mbrowser/engine/book/OpdsParser.kt), [`ProxyHttpGetClient`](android/core/data/src/main/java/app/mbrowser/engine/ProxyHttpGetClient.kt)) с хранением паролей каталогов в `SecureVault`.
* Очистка и подмена метаданных медиафайлов (`CameraMetadataEngine` — EXIF в JPEG и `©xyz` в MP4) и встроенный фоторедактор (`PhotoEditorEngine`).
* [`BookNarrationService`](android/engine/documents/src/main/java/app/mbrowser/engine/book/BookNarrationService.kt) работает как foreground-сервис (`foregroundServiceType="mediaPlayback"`), поддерживая как облачный TTS, так и локальный Piper с [`russian_g2p/`](rust/mbrowser-core/src/russian_g2p/mod.rs), а [`LocalDubbingStreamServer`](android/app/src/main/java/app/mbrowser/engine/LocalDubbingStreamServer.kt) обеспечивает бинарную потоковую озвучку видео на странице.

### 2.7 Загрузки, центр обновлений, резервное копирование и E2EE-синхронизация (`:core:data`)

* [`DownloadManagerEngine`](android/core/data/src/main/java/app/mbrowser/engine/DownloadManagerEngine.kt) (`FileDownloadService`) и [`ModelDownloadService`](android/engine/ml/src/main/java/app/mbrowser/engine/translation/ModelDownloads.kt) (`foregroundServiceType="dataSync"`) загружают файлы и ML-модели с поддержкой докачки, прокси-маршрутов и проверки SHA-256.
* [`AppUpdateEngine`](android/core/data/src/main/java/app/mbrowser/engine/AppUpdateEngine.kt) опрашивает GitHub Releases API, фильтрует стабильные/pre-release сборки, строго подбирает APK под ABI устройства, требует и проверяет хэш `SHA256SUMS.txt` (fail-closed) и сверяет сертификат подписи перед запуском [`AppUpdateInstaller`](android/core/data/src/main/java/app/mbrowser/engine/AppUpdateInstaller.kt).
* [`DataBackupEngine`](android/core/data/src/main/java/app/mbrowser/engine/DataBackupEngine.kt) выполняет потоковый экспорт/импорт данных через Android SAF, а [`E2eeSyncEngine`](android/core/data/src/main/java/app/mbrowser/engine/E2eeSyncEngine.kt) (`ProxyHttpSyncTransport`) синхронизирует зашифрованные в `MBVK` (`AES-256-GCM`) снимки с self-hosted шлюзом Cloudflare Workers + KV ([`workers/sync-gateway`](workers/sync-gateway/src/index.ts)).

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
| `filesDir/profiles/<profileId>/plugins/` | Реестр (`registry.json`), WASM-модули и изолированное KV-хранилище (`kv.json`, ≤ 2 МиБ) плагинов профиля |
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
* Набор чанков полезной нагрузки (`payloadChunks`) для устойчивой передачи многогигабайтных каталогов моделей и медиа; при задании парольной фразы (не менее 12 символов для новых записей) поток шифруется в кадровый формат `MBE2` v2 (`AES-256-GCM` с привязкой AAD к заголовку/кадру и обязательной проверкой `isFinal`), а подмена каталогов при восстановлении разрешает только белый список директорий и выполняет откат через `.old_bak` при сбое.
* Снимок настроек `BackupPrefsPayload` (`prefs.json` или зашифрованный `prefs.enc` при задании парольной фразы; при импорте применяется только белый список файлов `SharedPreferences`).
* Опциональный файл зашифрованного хранилища секретов (`vault.enc`) и снимки E2EE-синхронизации: заголовок `MBVK` (4 байта) + версия `2` (1 байт, с обратной совместимостью чтения `1`) + число итераций `PBKDF2WithHmacSHA256` (`210_000`, допустимый диапазон при чтении `10_000..1_000_000`, 4 байта) + 16-байтная соль + 12-байтный IV + шифротекст `AES-256-GCM` с 128-битным тегом и AAD по заголовку и контексту (`aadContext` / `sync:<slotId>`).

---

## 5. Внешние интеграции

* **GitHub Releases API** (`https://api.github.com/repos/Blank12980/MBrowser/releases?per_page=20`): проверка обновлений и скачивание подписанных APK и `SHA256SUMS.txt` строго по HTTPS; поддерживается загрузка через настроенный в приложении прокси.
* **Каталоги и веса моделей:** `translation-models.json` и `translation-ocr-dictionaries.json` в `assets/` ссылаются на закреплённые ревизии в HuggingFace и релиз `translation-models-v1` (скачиваются только по явному действию пользователя).
* **Облачные OpenAI-совместимые провайдеры (опционально):** OpenRouter, OpenAI, Google Gemini, Anthropic (OpenAI-compat), DeepSeek, Fish Audio и пользовательские endpoint-ы — используются только при вводе пользователем ключа и выборе провайдера.
* **Mozilla Add-ons API v5** (`https://addons.mozilla.org/api/v5/addons/`): поиск и получение URL подписанных `.xpi` расширений для Android через настроенный прокси приложения (`AmoCatalogClient`).
* **Self-hosted Cloudflare Workers Sync Gateway (опционально)** ([`workers/sync-gateway`](workers/sync-gateway/)): пользовательский Worker + KV, принимающий исключительно локально зашифрованные блобы `MBVK` с Bearer-аутентификацией и заголовками `If-Match`/`ETag`.
* **Orbot / Tor (опционально):** локальный SOCKS5 (`127.0.0.1:9050`) через [`TorTransportHelper`](android/core/data/src/main/java/app/mbrowser/engine/TorTransportHelper.kt).
* **Зависимость времени сборки:** `CMakeLists.txt` при первой конфигурации загружает архив `llama-cpp-sys-2-0.1.155.crate` с `static.crates.io` (или из `-PmbrowserLlamaArchive`) с обязательной проверкой SHA-256.

---

## 6. Ключевые технические решения и ограничения

* **Отключение Android Auto Backup (`android:allowBackup="false"`):** системный бэкап отключён в [`AndroidManifest.xml`](android/app/src/main/AndroidManifest.xml); перенос и синхронизация данных выполняются только явно пользователем через зашифрованный SAF-экспорт (`DataBackupEngine`) или E2EE-шлюз (`E2eeSyncEngine`).
* **Совместимость с 16 KiB Page Size:** требование Android 15/16 обеспечивается флагами линковки `-Wl,-z,max-page-size=16384` в Rust и C++, а также проверкой `zipalign -c -P 16 4` и `llvm-objdump` в CI.
* **R8 full-mode:** для релизных сборок включены `isMinifyEnabled = true` и `isShrinkResources = true`; [`proguard-rules.pro`](android/app/proguard-rules.pro) явно сохраняет конструкторы и reflection-точки `RoomDatabase`, `WorkManager` `InputMerger`, ML Kit `ComponentRegistrar`, `SnakeYAML`, `GeckoView DebugConfig` и `RustBridge` / JNI-стриминга `OfflineAgent`.
* **Многослойное тестирование и аудит цепочки поставок:** JVM unit-тесты и Compose UI-тесты на Robolectric с корневым порогом Kover (`minBound(58)`) и индивидуальными порогами во всех 7 Gradle-модулях, проверка паритета EN/RU ресурсов (`verifyLocalizationParity`), V8-покрытие WebExtension (`background.js >= 94%`, `content.js >= 79%`), тесты Sync Worker (`node:test`), модульные тесты Rust (`cargo test --locked`) и Python-утилит (`tools/translation/` и `tools/sbom/` через `pytest`), автоматизированный аудит зависимостей + объединённый CycloneDX 1.5 SBOM в [`.github/workflows/supply-chain.yml`](.github/workflows/supply-chain.yml), а также инструментальные `@SmallTest` (холодный старт и бюджет старта) и `@LargeTest` E2E-сценарии.
* **Подготовка к Android 17 (`ACCESS_LOCAL_NETWORK`):** в [`AndroidManifest.xml`](android/app/src/main/AndroidManifest.xml) объявлено разрешение `ACCESS_LOCAL_NETWORK`, а [`LocalNetworkAccessHelper`](android/core/data/src/main/java/app/mbrowser/engine/LocalNetworkAccessHelper.kt) и UI-баннер в «Приватность → Прокси» обрабатывают запрос доступа к LAN для локальных прокси и OPDS-серверов на устройствах API 37+.
