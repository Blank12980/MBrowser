# История изменений (Changelog)

Все заметные изменения в MBrowser документируются в этом файле. Формат основан на [Keep a Changelog](https://keepachangelog.com/ru/1.1.0/), а версионирование следует [Semantic Versioning](https://semver.org/lang/ru/).

## [Unreleased]

## [1.6.0] - 2026-12-27

### Добавлено

- **Plugin System v2 (`PLUGIN_API_VERSION = 2`, обратная совместимость с v1 `.mbplugin`):**
  - В [`rust/mbrowser-plugin-sdk`](rust/mbrowser-plugin-sdk/src/lib.rs) добавлены 3 новых разрешения (`ai.models`, `ai.routing` — `Elevated`, `ai.transport` — `High`) и 5 хуков (`AiModelCatalog`, `AiRouteSelect`, `AiListTools`, `AiTransportResolve`, `AiToolIntercept`; итого 29 прав и 23 хука).
  - Реализованы кастомные облачные/SaaS провайдеры и виртуальные пресеты моделей ИИ (`plugin:<id>:<slug>`), SHA-256-проверяемые локальные паки GGUF/перевода (кэш по `state_version`), динамическая маршрутизация облако↔офлайн с соблюдением `offlineOnly` и лимитов, динамические инструменты `plugin_*` (в облачном и офлайн ИИ-агенте через валидируемую GBNF-грамматику `^plugin_[a-z0-9_]{1,56}$`), перехват встроенных инструментов (`before`/`after`, `allow`/`block`/`modify_arguments`/`short_circuit`/`modify_output`), а также реальный `host_browser_query` (`browser_snapshot.rs`) с разделением прав и изоляцией инкогнито.
  - Реализован перехват сетевого транспорта ИИ (`transport_hook.rs` в Rust и `PluginAiTransportJava.kt` в Android): Cloudflare Workers, пользовательские SaaS-шлюзы, прокси (`socks5://`→`socks5h://`), кастомные заголовки/авторизация и ограниченные патчи тела запроса (`messages`/`tools`/`prompt`/`system` защищены от перезаписи).
  - Добавлен 4-й эталонный WASM-плагин [`rust/plugins/ai-gateway-router`](rust/plugins/ai-gateway-router/src/lib.rs) (`app.mbrowser.plugin.ai-gateway-router`), пересобраны все 4 `.mbplugin` пакета и `catalog.json`.
  - В `PluginPermissionSheet`, `PluginDetailScreen`, `PluginsScreen`, `ModelsScreen` и `AgentScreen` добавлены предупреждающие плашки (`WARNING`/`ERROR`, паритет EN/RU) и явный opt-in переключатель `allow_api_key_forwarding` (по умолчанию выключен).

### Исправлено

- Закрыты пробелы Plugin System v1: обработка `pluginCommands` из `AiResponse` и `AiToolCallResult.commands` в облачном и офлайн-агенте (с подтверждением пользователя для исходящих команд при taint), реальная реализация `host_browser_query` вместо заглушки `None`, а также добавление `extraHeaders` в `BookTtsMarkupClient`, `TtsRequestSpecBuilder` и `XiaomiOcrEngine`.
- Безопасность Plugin API v2: WASM-плагин никогда не получает `api_key` или учетные данные прокси; при смене домена (`base_url_override`) `Authorization` удаляется автоматически без явного opt-in `allow_api_key_forwarding` (при отзыве `ai.transport` флаг сбрасывается в `false`); отключены редиректы на перенаправленном транспорте (`Policy::none()` / `instanceFollowRedirects = false`); сохранена абсолютная блокировка Kill Switch и запрет обхода `offlineOnly` / `modify_code`.

## [1.5.0] - 2026-12-27

### Добавлено

- **Гибридная система плагинов на Rust (`wasmi 2.0.6` + нативный trait SDK):**
  - Создан общий крейт [`rust/mbrowser-plugin-sdk`](rust/mbrowser-plugin-sdk/src/lib.rs) с trait `MBrowserPlugin`, 18 сквозными хуками, 26 гранулярными разрешениями (`Standard`/`Elevated`/`High`), декларативными настройками/UI-вкладами, `HostCommand` и макросом `export_plugin!`.
  - В [`rust/mbrowser-core/src/plugin_system/`](rust/mbrowser-core/src/plugin_system/mod.rs) реализован песочный рантайм `wasmi 2.0.6` с лимитами топлива и памяти, проверкой `.mbplugin` ZIP (path traversal, 16/32 МиБ, dry-run WASM, SHA-256), изолированным KV-хранилищем (`filesDir/profiles/<profileId>/plugins/`), автоотключением после 5 последовательных сбоев, SSRF-защищённым потоковым `http.fetch` на отдельном потоке и встроенным нативным плагином `Core Diagnostics`.
  - Добавлены 3 эталонных Rust WASM-плагина в [`rust/plugins/`](rust/plugins/Cargo.toml) (`privacy-shield`, `page-studio`, `ai-reader-copilot`), сборщик [`tools/plugins/build_plugins.py`](tools/plugins/build_plugins.py) и упакованный каталог в `android/app/src/main/assets/plugins/`.
  - Выполнена сквозная интеграция с Android (`RustPluginBridge`, `PluginModels`, `PluginPackageRepository`, `PluginsCoordinator`, `PluginCommandExecutor`), `mbrowser_ext` (`pluginBeforeRequest`, `pluginResponseHeaders`, `applyPluginPatch`/`undoPluginPatch`), навигацией, вкладками, загрузками, облачным/офлайн ИИ-агентом (с учётом `isIncognito`), переводом, читалкой и UI Compose (`PluginsScreen`, `PluginDetailScreen`, `PluginPermissionSheet`, пункты меню, виджеты стартовой, акцент темы) с полным паритетом EN/RU.
  - Добавлено руководство разработчика и пользователя [docs/plugins.md](docs/plugins.md).

### Изменено

- **Полномасштабная декомпозиция кодовой базы (лимит `<= 600` строк на production-файл):**
  - Декомпозированы все 55 крупных production-файлов во всех 5 подсистемах без изменения поведения, публичных API и JNI-сигнатур: Cloudflare Sync Gateway (`workers/sync-gateway/src/`), нативный C++ JNI-движок (`offline_llm.cpp`, `offline_llm_session.cpp`, `offline_llm_inference.cpp`), встроенное расширение `mbrowser_ext` (`bg/` и `content/`), Rust-ядро и Plugin SDK (`rust/mbrowser-core/src/{jni_bridge,proxy_and_adblock,cache_and_archive,bookmarks_and_privacy,ai_orchestrator,russian_g2p}/`, `rust/mbrowser-plugin-sdk/src/events/`), а также все 7 Gradle-модулей Android (`:core:model`, `:core:rust`, `:core:data`, `:engine:documents`, `:engine:ml`, `:app`).
  - В [`android/build.gradle.kts`](android/build.gradle.kts) и [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml) добавлена общерепозиторная проверка `verifyCodeModularity` (`<= 600` строк для Kotlin, Rust, JS/TS, C++/H и Python, конфигурационно-кэшируемая, с узким allowlist для 2 статических таблиц словарей: `rust/mbrowser-core/src/russian_g2p/lexicon_data.rs` и `android/engine/documents/src/main/java/app/mbrowser/engine/book/OfflineWordLexiconData.kt`).
- **Покрытие тестами `> 50%` во всех подсистемах:** расширены тесты и усилены пороги покрытия во всех 7 Android-модулях (корневой порог Kover поднят до `minBound(58)` с индивидуальными порогами для `:core:rust`, `:core:model`, `:core:data`, `:core:designsystem`, `:engine:documents`, `:engine:ml`, `:app`), в WebExtension (`background` `>= 94%`, `content` `>= 79%`), в Sync Gateway, в Rust и в Python-утилитах (`tools/translation`, `tools/sbom`, `tools/plugins`).

### Исправлено

- **Критические исправления (`B01`, `B18`, `B19`, `B228`, `B280`, `B344`):**
  - `B01`: в `wasm_runtime.rs` добавлена защита от реентерабельного вызова host-импортов из `mb_alloc` (предотвращает переполнение нативного стека `0xC00000FD` в `wasmi 2.0.6`).
  - `B18`: `ProfileSwitchHooks.switchRustCacheDir` теперь передаёт новый `profile.id` в `PluginsCoordinator.initForProfile`, исключая смешивание плагинов и KV между профилями.
  - `B19`: `FingerprintPatch.extra_js` требует одновременно `fingerprint.override` и `dom.js`; добавлено декларативное поле `do_not_track`, на которое переведён эталонный плагин `privacy-shield` (пересобраны `.mbplugin`).
  - `B228`: в `BookAudioChunkStore` закрыт path traversal через `".."` / `"."` / `fileExtension` / `manifest.json` с канонической проверкой вложенности путей.
  - `B280`: `overwriteLocalDocumentFile` выполняет атомарную замену через уникальный временный файл с `fd.sync()` и `Files.move(REPLACE_EXISTING)` без предварительного удаления оригинала.
  - `B344`: в `MBrowserRootScreen` скрыты `RootOverlaysHost` и `RootBottomStatusOverlay` (с автосбросом открытых листов/диалогов), пока инкогнито заблокирован биометрией.
- **Усиление безопасности и исправления гибридной системы плагинов (`B02`–`B62`):**
  - **Rust Core / SDK / эталонные плагины:** соблюдение прокси и fail-closed Kill Switch в `http.fetch` (`socks5h://`, общий Tokio-рантайм, лимиты хост-топлива и `EnforcedLimits::strict()`, `allow_start_fn(false)` при инспекции), эфемерные инкогнито-инстансы/KV, `RwLock` с освобождением блокировок при валидации, сохранение `fault_disabled`, защита от подмены встроенного ID и проверка `wasm_sha256` при загрузке, RFC 9110 валидация заголовков и CSS, строгие проверки редиректов/`clean_url`, TOCTOU-безопасный `dispatch_ai_tool_call` с дедупликацией имён, защита `ai_prompt` и пометка `has_untrusted_content`, JSON-лимит KV с откатом и бэкап-запись файлов, а также исправления `privacy-shield`, `page-studio`, `ai-reader-copilot`, `Core Diagnostics` и детерминированная сборка `build_plugins.py`.
  - **WebExtension (`mbrowser_ext`):** передача `incognito` в `checkAdblock`, связка `adblock.override` и `pluginBeforeRequest`, блокировка SSRF-редиректов, замена заголовков вместо дублирования, очистка `pluginPendingReqHeaders` при ошибках и запрет `applyPluginPatch` JS на `/mb-offline/`.
  - **Android-интеграция и UI:** поддержка `snake_case`/`camelCase` в `PluginCommandExecutor`, изоляция инкогнито-команд, отдельный `pluginHookExecutor`, синхронизация порядка старта и инвалидации кэша анти-фингерпринта по `stateVersion`, исправление SSRF/SHA-256/`profileId` в `PluginPackageRepository`, UI-доработки `PluginsScreen`, `PluginDetailScreen` (`select`/`number`, баннер статуса, подтверждение удаления) и `PluginPermissionSheet` (переводы EN/RU).
- **Усиление безопасности, надёжности и UX (Batch 2 Bug Hunt — волны 1–8):**
  - **Rust Core / C++ / WebExtension / Sync Gateway:** исправлены правила AdBlock, парсеры/валидация прокси и заголовков, потоковая безопасность `offline_llm.cpp`, изоляция `mbrowser_ext` в инкогнито и офлайн-документах, опциональный `SyncSlotObject` Durable Object для атомарного CAS в `workers/sync-gateway` с сохранением KV-fallback.
  - **`:core:data`, `:engine:ml`, `:engine:documents` и координаторы:** усилены `usesCleartextTraffic="false"`/`HTTPS_ONLY_PRIVATE`/`enterpriseRootsEnabled(false)`, атомарное резервное копирование/синхронизация, `suppressNextBackgroundLockForSystemPicker()` для SAF-пикера бэкапов, `isIncognito` в OCR/наррации/кэшах, именованные параметры `OcrModelStore` с прокси-маршрутизацией, `OfflineWordDictionary` async-методы, `ComicTranslatedPageCache` с ключом `targetLang`, исходные координаты размытия/разметки в `PhotoEditorEngine` и `isDecryptedCopy`/`originalSourceFile`/`originalSourceUri` в `PdfViewerSession`.
  - **`MainActivity`, `:app` UI, `:core:designsystem` и EN/RU локализация:** очередь Android-разрешений с защитой от пустого результата (`B325`), проверка `FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY` и `setIntent` (`B326`), синхронный расчёт `FLAG_SECURE` для `AI_HUB`/`AI_STATS`/`AI_REQUEST_DETAIL`/`DEVELOPER_LOGS` (`B333`), проверка raw + decoded сегментов в `isUntrustedIncomingUri` (`B367`), очистка метаданных до записи в `HalfScreenCameraCaptureHelper`/`MediaPickerStaging` (`B301`), обмен исходного зашифрованного PDF и отмена печати (`B327`/`B343`/`B383`), безопасные снепшоты сохранения и предупреждение о потере данных в редакторах (`B297`/`B328`/`B329`/`B338`–`B341`), TimSort-безопасная сортировка таблиц (`B295`), `CropOverlayBox` без двойной обрезки и с фиксацией пропорций (`B292`/`B293`/`B331`/`B336`/`B337`), `onRelease` для `WebView` (`B334`/`B335`), маскировка секретных полей (`B345`), исправление `%%` и русских плюралей (`B346`/`B362`), скрытие приватных загрузок и заблокированной кнопки `+` (`B347`/`B350`), подтверждения удаления `ConfirmDeleteDialog` (`B357`), `dismissible` в `MBrowserBottomSheet` (`B349`/`B355`), вынесение OCR-загрузок в `OcrDownloadController` (`B354`), исправления a11y/семантики/тем (`B351`–`B364`).

## [1.4.4] - 2026-12-25

### Безопасность и зависимости

- Обновлён движок Mozilla GeckoView до `162.0.1` (`162.0.20261214154921`, PR #33).
- Обновлены зависимости Rust (`base64 0.23.1`, `tokio 1.54.2`, `zip 9.10.0`) и инструменты проверки WebExtension (`eslint 10.17.0`, `globals 17.15.0`).

### Исправлено

- **Комплексные исправления по итогам 3-итерационного аудита BugHunt по всем 8 подсистемам:**
  - **C++ JNI (`offline_llm.cpp`):** добавлен контроль переполнения `int64_t` при расчёте длины токенов, динамический ограниченный буфер `llama_token_to_piece` (до 8 КБ), проверка `ExceptionCheck()` и лимит 4 МиБ в `formatChat`.
  - **Rust Core (`rust/mbrowser-core/`):** добавлена обработка `res.exceptions` и кросс-движкового `$generichide` в AdBlock (`proxy_and_adblock.rs`), регистронезависимая проверка SSE `Content-Type`, пустые `data:` keepalive и сброс незавершённой строки в `agent_turn.rs`, учёт границ слов и буквенно-цифровых токенов в `russian_g2p.rs`, корректная обработка непарных backticks и пунктуации в конце URL в `translation_core.rs`, ограниченное декодирование изображений и дедупликация имён файлов в ZIP (`cache_and_archive.rs`), возврат ошибки при частичном сбое тайла ретуши и строгое соблюдение `safe_max` при чанкинге (`ai_orchestrator.rs`).
  - **WebExtension (`mbrowser_ext`):** ранний отказ от anti-fingerprint на офлайн-страницах, расширенный список запрещённых пользовательских заголовков и защита от CRLF-инъекции, сохранение приватности счётчика блокировок в инкогнито, политика `strict-origin-when-cross-origin`, fail-closed проверка `expectedHost` при автозаполнении, защита `tryEmitCapturedCredentials` (`topFrame` + HTTPS), nonce-токены `@import` и экранирование `url()` в `rewriteCss`, потоковый лимит 25 МиБ в `fetchMediaBase64` (с безопасным чтением заголовков), обработка нечётных/пустых PCM-буферов и проверка устаревшей сессии дубляжа.
  - **Sync Gateway (`workers/sync-gateway`):** строгое соблюдение RFC 9110 для слабых `ETag` в `If-Match`, wildcard-предусловий (`*`) и множественных `ETag` в `If-None-Match`, потоковое чтение метаданных слота.
  - **Python-утилиты (`tools/translation/`, `tools/sbom/`):** исправления в `generate_catalog.py`, `verify_marian.py` и `merge_sbom.py` с регрессионными тестами.
  - **Android Core (`:core:data`):** изоляция и освобождение `ThreadLocal` прокси-аутентификации, обработка `EOFException` и пустого GZIP в `ProxyHttpExecutor`, профильные ключи API/прокси в `SecureVault` без отравления кэша на сбое, безопасное закрытие отменённых потоков и очистка `.mbrowser-part` при `EOFException` в `DownloadManagerEngine`, расширенная редакция секретов в `AgentSecretRedactor`, учёт `incognito_pdf` в `DataMemoryMeter`, исправления `NetworkAddressPolicy`, `OfflinePageHttpServer`, `LocalNetworkAccessHelper` и `DataBackupEngine`.
  - **Документы и ML (`:engine:documents`, `:engine:ml`):** отложенное закрытие сессий `PdfTextSession`/`PdfViewerSession`, учёт поворота 90°/270° в `PdfTextExtractor`, лимит текста 48 МиБ и сохранение `<svg><image>` в `EpubZipReader`, разбор `extra_data_flags` в MOBI, фильтрация не-MPEG контейнеров в `StreamingAudioSupport`, проверка границ `drawPrivacyBlur`, fail-closed `Mp4MetadataCodec`, EXIF-кодек JPEG и `LocalHtmlDocument`; в ML — `NonCancellable` в `PrioritySlotMultiplexer`, потокобезопасное освобождение `PiperLocalTtsSynthesizer`, откат `HybridFinalizeHelper` при отмене, защищённый XML-парсер и UTF-16 в `PackagedDocumentTranslation`, запрет редиректов и лимит 4 МиБ в `XiaomiOcrEngine`, исправления `FastVisionPipeline`, `LocalLlmStore`, `GgufHeaderInspector`, `PaddleOnnxOcrEngine` и `OfflineAgent`.
  - **Движок приложения, координаторы и UI (`:app`):** защита от подмены адресной строки/TLS, запрет обхода прокси для loopback с публичных страниц, обработка `dataCollectionPermissions` и `addons.dispose()`, совместимая с API 37 проверка биометрии API 28, SSRF-проверка `fetchSnapshotAsset`, проверка `profileId` и слияние правок в `CloudSyncCoordinator`, обработка ошибок `launchCloudAgentTurn`, очистка хранилища на main-потоке в `GeckoStorageController`, обработка отмены файловых и фоновых промптов в `GeckoPromptDelegate`, очистка колбэков разрешений и защита от повторного интента в `MainActivity`, загрузка `skillFilePath` в `DubbingCoordinator`, защита от утечки инкогнито при биометрической блокировке, изоляция `LocalHtmlWebViewSandbox`, исправление фоторедактора, сортировки таблиц (`sortRevision`) и сброса dead-zone pull-to-refresh.

## [1.4.3] - 2026-12-23

### Добавлено

- **Изолированный просмотрщик локальных HTML/XHTML/MHTML** ([`LocalHtmlDocument`](android/engine/documents/src/main/java/app/mbrowser/engine/LocalHtmlDocument.kt), [`LocalHtmlViewer`](android/app/src/main/java/app/mbrowser/ui/screens/LocalHtmlViewer.kt), [`LocalHtmlWebViewSandbox`](android/app/src/main/java/app/mbrowser/ui/screens/LocalHtmlWebViewSandbox.kt), [`LocalHtmlViewerSheets`](android/app/src/main/java/app/mbrowser/ui/screens/LocalHtmlViewerSheets.kt)):
  - Поддержка `html`, `htm`, `xhtml`, `mhtml`, `mht` (включая извлечение основного `text/html` из MHTML с `quoted-printable` / `base64` и фильтры `ACTION_VIEW` для `application/xhtml+xml` и `multipart/related`).
  - Три режима просмотра (**Просмотр**, **Чтение**, **Код** с номерами строк, переносом, форматированием и копированием), 5 тем оформления (`Original`, `Light`, `Sepia`, `Dark`, `AMOLED`), переключение **Мобильный / ПК-вид**, масштаб 50%–250% и поиск по странице.
  - **Инспектор** документа (вкладки **Оглавление**, **Инфо и песочница**, **Ссылки**), безопасные переходы по якорям (`JSONObject.quote` при включённом встроенном JS и `about:blank#<anchor>` при выключенном) и баннер подтверждения перед открытием внешних ссылок.
  - Подсветка синтаксиса HTML/XML/SVG вынесена в [`CodeSyntaxHighlight.kt`](android/app/src/main/java/app/mbrowser/ui/screens/CodeSyntaxHighlight.kt); живой предпросмотр в `CodeAndTextEditor` переведён на ту же изолированную песочницу `WebView` (`default-src 'none'`, JS выключен по умолчанию, `blockNetworkLoads`/`blockNetworkImage`, запрет `http`/`https`/`file`/`content` подзапросов).

### Исправлено

- **Комплексные исправления по итогам аудита BugHunt (PR #39):**
  - **C++ JNI (`offline_llm.cpp`):** исправлено преждевременное прерывание инференса/открытия сессии при `callback == nullptr`, заменены вызовы `NewStringUTF` на безопасную сборку `String(byte[], "UTF-8")` (`newUtf8String`) для 4-байтового UTF-8 (эмодзи/доп. плоскости), добавлена санитизация `NaN`/`Inf` параметров сэмплера и освобождение локальной ссылки `jclass` в `fail()`.
  - **Rust Core (`rust/mbrowser-core/`):** `test_proxy_connectivity` отклоняет некорректные URI (`reachable: false`), `parse_proxy_uri` декодирует percent-encoded учётные данные прокси, `domain_matches_pattern` отбрасывает завершающую точку FQDN (`.`), `read_public_page` нормализует регистр `Content-Type`, `nativeChunkText` ограничивает отрицательные `jint` через `.max(0)`, удалена неиспользуемая зависимость `thiserror` и устранены все 19 предупреждений Clippy.
  - **WebExtension (`background.js`):** удаление `Referer` при понижении `https:` → не-`https:` в политике `strict-origin`, включение `hasAnyIncognitoTabs` в условие регистрации `onBeforeSendHeaders` для удаления `Cookie` в инкогнито и строгая проверка типа `tabId`/`policyId` в `bindPrivateTab`.
  - **Sync Gateway (`workers/sync-gateway/src/index.ts`):** регистронезависимая проверка схемы `Bearer` (RFC 7235) и возврат `412 Precondition Failed` при пустом заголовке `If-Match`.
  - **Android Kotlin:** поддержка 0-байтных шифротекстов в `BackupVaultCrypto.decryptBytes`, нормализация query-only путей (`?foo=bar` → `/?foo=bar`) и закрытие `SSLSocket` при ошибке верификации в `ProxyHttpExecutor`, константное сравнение префикса токена в `OfflinePageHttpServer`, строгий возврат `431 Request Header Fields Too Large` при превышении длины строки запроса/заголовка в `OfflinePageHttpServer` и `LocalDubbingStreamServer` (`AsciiLine`), а также fallback на исходный текст в `PackagedDocumentTranslation` при пропуске блока переводчиком.
- **Режим чтения:** сохраняется активное или ожидающее состояние режима чтения при повторном `onPageStarted` для той же страницы (`15025e2`).

### Безопасность

- В `webextension/` обновлена dev-зависимость `jsdom` (`25.0.1` → `31.3.0`, PR #35) для устранения уязвимости высокой критичности в транзитивной зависимости `parse5` (`GHSA-wp8c-jm64-5g84`).

## [1.4.2] - 2026-12-20

### Изменено

- При запуске браузера Rust и GeckoView используют один набор правил блокировки. Обновление ярлыков Android перенесено в фоновый поток.
- Встроенное расширение запрашивает настройки страницы одним сообщением, объединяет одновременные проверки одинаковых ресурсов и ограничивает повторный поиск рекламных блоков изменёнными участками страницы, когда это допускают селекторы.
- Сводка кэша сайтов повторно используется до изменения данных. Перезапись одного ключа больше не накапливает записи в очереди вытеснения.

### Исправлено

- **Безопасность (аудит):**
  - Защита блокировкой экрана переведена в fail-closed режим при удалении или временной недоступности биометрии/PIN на устройстве.
  - Усилена установка расширений `.xpi`: сериализация пересекающихся установок, тайм-ауты, отмена устаревших промптов, fail-closed отказ без обработчика и привязка промпта к канонизированному HTTPS `WebExtension.location`.
  - Усилен проксированный `read_public_page`: `socks5h://` + `.no_proxy()`, fail-closed Kill Switch, отклонение IP-reflection доменов и обязательное подтверждение пользователя `confirmFetch`.
- **Браузер, вкладки, режим чтения и медиа:**
  - Изолированы статьи режима чтения по вкладкам, добавлена защита от устаревших ответов после навигации, сброс `readerMode` при сохранении/восстановлении профиля и однопроходное декодирование HTML-сущностей (включая числовые и astral code points).
  - Согласованы `showNewTabHome`, `addressInput`, `pageProgress` (монотонный по вкладке) и целевой `undo-tab` при создании, переключении, закрытии, массовом закрытии незакреплённых вкладок и восстановлении; сохраняются приватные стартовые экраны и пустые новые вкладки при смене домашнего адреса; недавние вкладки сортируются по `lastActiveAtMs`, а закреплённые защищены от ложного «Убрать».
  - Исправлены отложенное создание снимков кэша при загрузке соседней вкладки, повторное создание снимка после очистки кэша, очистка отложенных сохранений сессий и `firstPaintTabs` при закрытии вкладки.
  - Добавлена валидация URL домашней страницы и шаблона поисковика, минимум 1 мин для автосна вкладок, сохранение независимых переключателей (включая загрузку моделей только по безлимитной сети) при «Сбросить пределы», исправлены поиск по странице (устаревшие ответы, `null`-ошибка, очистка прежней вкладки), поисковые подсказки (выбранный движок, вставка из буфера, устойчивость к некорректным элементам), PiP/полноэкранный режим (разделение с PiP, изоляция вкладок, запрет видео-PiP для аудио) и мост медиасессий (по вкладкам, без повторных `startForegroundService`, пересчёт фонового воспроизведения).
- **Перевод, архивы, загрузки, синхронизация и библиотека:**
  - Исправлены быстрый перевод выделения (проверка `ok` при подстановке/восстановлении, передача выбранного языка, поколения запросов, точный флаг «из кэша»), подтверждение пропущенных/ошибочных блоков автоперевода при переключении вкладки и соблюдение лимита в 1 параллельный запрос.
  - Исправлены удаление ZIP-архивов и sidecar-файлов `.mbrowser-part.ranges(.new)`, отмена незавершённых архивов без возвращения в загрузки, упаковка изображений в резервном ZIP-писателе, проверка `Content-Length`/`Content-Encoding` и EOF-размера прямого потока, сохранение прогресса/`resumable=false` при сбоях, закрытие отменённого потока и терминальное состояние + кнопка «Повторить» после остановки службы.
  - Исправлены синхронизация E2EE, сохранение секретов и undo закладок/паролей, OPDS-навигация и импорт/распознавание форматов книг (включая полные SHA-256 хеши и `.djvu`/`.djv`), а также 24 исправления в `content.js` и тест `workers/sync-gateway`.
- При одинаковом времени записи кэш мог вытеснить только что обновлённый ресурс. Теперь порядок вытеснения учитывает последовательность записей. При перезапуске дубликаты файлов метаданных больше не завышают размер кэша и не приводят к преждевременному удалению данных.
- При переходе между сайтами масштаб выбирается по адресу открываемой страницы, даже если вкладка ещё сообщает предыдущий адрес.
- После возврата по истории вновь обрабатываются динамические рекламные блоки. Тайм-ауты проверки и ответы по старым правилам больше не попадают в кэш решений.
- При удалении меток отслеживания сохраняются кодировка остальных параметров, флаги без значения и якорь ссылки.
- Стресс-тест допускает повторный запуск после немедленной остановки. Счётчик завершённых операций исключает ошибки и пропущенную часть прерванного раунда.

## [1.4.1] - 2026-12-14

### Changed

- Обновление страницы жестом (pull-to-refresh) теперь **выключено по умолчанию** и включается в «Настройки → Внешний вид → Обновление жестом» (`CustomizationConfig.pullToRefreshEnabled`; старые сохранённые настройки читаются с `false`).
- Жест стал осознанным: он «вооружается» только если касание началось на странице, уже неподвижно лежащей в самом верху (`GeckoPageActionsBridge.isTabSettledAtScrollTop`, 250 мс без прокрутки), отменяется при любом уходе от верха, движении вверх, втором пальце или горизонтальном уклоне, а быстрый свайп (< 350 мс) считается прокруткой, а не обновлением. Это устраняет ложные перезагрузки при быстрой прокрутке к началу страницы. Индикатор появляется только после 32 dp намеренного оттягивания.

## [1.4.0] - 2026-12-14

### Security

- Проведён сквозной аудит безопасности кодовой базы и устранены выявленные уязвимости: исправлено экранирование шаблонного скриптлета AdBlock в [`proxy_and_adblock.rs`](rust/mbrowser-core/src/proxy_and_adblock.rs) и `build_anti_fingerprint_script` в [`bookmarks_and_privacy.rs`](rust/mbrowser-core/src/bookmarks_and_privacy.rs), усилены проверки биометрических блокировок перед отключением/экспортом секретов, белые списки восстановления `BackupRestoreStaging` (защита `mbrowser_vault_v1`), проверка финального чанка и `isFinal` в `BackupChunkStream`, AAD по заголовку и контексту в `MBVK`/`MBE2` v2, стриппинг `Authorization`/`Cookie` при кросс-оригин редиректах, проверка обновлений расширений на эскалацию разрешений, изоляция инкогнито в Autofill и разрешениях сайтов, а также строгая валидация хостов/заголовков/метаданных (JPEG EXIF / MP4 `moov/meta`, `workers/sync-gateway`, Rust-парсеры).
- Усилена безопасность облачного и офлайн ИИ-агентов: полностью удалён `eval(domPatchJs)` и превью-усечение, добавлен [`AgentPatchValidator`](android/core/data/src/main/java/app/mbrowser/engine/AgentPatchValidator.kt) для декларативного CSS и типизированных `dom_ops` с привязкой к `documentId`, [`AgentSecretRedactor`](android/core/data/src/main/java/app/mbrowser/engine/AgentSecretRedactor.kt) и структурные nonce-разделители промптов в [`agent_turn.rs`](rust/mbrowser-core/src/agent_turn.rs), двухуровневый taint-гейт подтверждения для `read_public_page` и сетевых действий офлайн-агента, отключение серверных веб-инструментов OpenRouter, SSRF-проверки + DNS-пининг изображений, изоляция инкогнито и очистка KV-кэша, а также реестр дескрипторов и атомарная отмена в [`offline_llm.cpp`](android/app/src/main/cpp/offline_llm.cpp).
- Настроен автоматический аудит цепочки поставок и публикация объединённого **CycloneDX 1.5 SBOM**: добавлены [SECURITY.md](SECURITY.md), workflow [`.github/workflows/supply-chain.yml`](.github/workflows/supply-chain.yml) (`cargo-audit`, `cargo-deny`, `npm audit`, `osv-scanner`), конфигурация `rust/mbrowser-core/deny.toml`, Gradle-плагин `cyclonedx` и [`tools/sbom/merge_sbom.py`](tools/sbom/merge_sbom.py).
- Устранены уязвимости в транзитивных зависимостях Rust и Android по результатам `cargo-audit` / `osv-scanner`: `zip 9.9.0`, замена `chrono` на [`utc_time.rs`](rust/mbrowser-core/src/utc_time.rs) поверх `std::time`, обновление `serde_json 1.0.157`, ограничения Gradle для `bouncycastle 1.87`, `guava 33.7.2-android`, `okhttp 4.12.0` / `okio 3.6.0` и `commons-lang3 3.18.0`.

### Added

- Реализована поддержка нескольких локальных GGUF LLM поверх `llama.cpp`: модели и конфигурация инференса [`LocalLlmModels`](android/core/model/src/main/java/app/mbrowser/data/LocalLlmModels.kt), потоковый парсер заголовка [`GgufHeaderInspector`](android/engine/ml/src/main/java/app/mbrowser/engine/llm/GgufHeaderInspector.kt), [`LocalLlmStore`](android/engine/ml/src/main/java/app/mbrowser/engine/llm/LocalLlmStore.kt) и [`LocalLlmCoordinator`](android/app/src/main/java/app/mbrowser/viewmodel/LocalLlmCoordinator.kt) (7 моделей в курируемом каталоге с HTTPS + SHA-256, импорт через SAF, загрузка по проверенному HTTPS-URL, маршрутизация `local:<id>` и настройки `ctxSize`, потоков, `maxTokens`, temperature, `topP`, `repeatPenalty` на уровне каждой модели в UI).
- Добавлена двуязычная локализация интерфейса с английским языком по умолчанию (`values/strings.xml`) и русским переводом (`values-ru/strings.xml`) во всех ресурсных модулях, мгновенным переключением языка без пересоздания `GeckoSession` ([`AppLocaleManager`](android/core/data/src/main/java/app/mbrowser/engine/AppLocaleManager.kt)) и Gradle-проверкой паритета ключей и спецификаторов формата `verifyLocalizationParity`.
- Расширено тестовое покрытие критических модулей и порогов Kover (поднята корневая граница до `minBound(33)` и добавлены пороговые проверки `koverVerify` во всех 7 Gradle-модулях, а также регрессионные тесты в Kotlin, Rust, Python, WebExtension и Sync Worker).

## [1.3.1] - 2026-12-14

### Fixed

- Устранена причина появления пустых блоков на страницах манги: добавлены валидация стандартных CSS-селекторов и чанкинг косметических правил AdBlock (в Rust и Kotlin), буферизация `applyCosmeticResources` в `GeckoExtensionBridge` до подключения порта вкладки, сворачивание пустых рекламных обёрток до 6 уровней вверх (в том числе при скрытии косметическими правилами и динамической подгрузке через `MutationObserver`) с защитой контентных блоков манги, а также восстановлены щадящие лимиты кэша изображений GeckoView (`surfacecache` 256 МиБ, `browser.cache.memory` 96 МиБ) и сохранение живого кэша изображений при плановом обслуживании памяти.
- Сериализована атомарная запись файлов подписок AdBlock с уникальными временными файлами и корректной защитой от отмены корутин.

### Changed

- В настройках три разрозненных ИИ-раздела («Перевод страниц», «Модели ИИ», «Статистика и журнал ИИ») объединены в единый пункт [`AiHubScreen`](android/app/src/main/java/app/mbrowser/ui/screens/AiHubScreen.kt) («ИИ и перевод»), а экран «Перевод страниц» переименован в «Перевод и распознавание».
- В меню браузера убрана отдельная строка «Перевод речи», а кнопка «Перевод» теперь открывает единый лист [`TranslatorSheetDialog`](android/app/src/main/java/app/mbrowser/ui/screens/TranslatorSheetDialog.kt) с тремя вкладками: «Страница», «Речь» (плеер и медиафайлы) и «Текст и файлы» (быстрый перевод текста, фото/комиксов и документов).

### Изменено (Документация)

- Основным `README.md` стала англоязычная версия, а русскоязычная документация перенесена в `README.ru.md` (с удалением `README.en.md` и обновлением перекрёстных ссылок).
- Оба README актуализированы до версии **1.3.0** (`6e9ac13`): обновлены таблицы возможностей, размеров APK (`127,9 МиБ` arm64 / `135,7 МиБ` x86_64) и стека (`GeckoView 162.0`, `Rust Telea FMM`, `workers/sync-gateway/`), а также добавлены актуальные замеры MBrowser `1.3.0` на Android 14 и Android 17 при сохранении базового среза конкурентов от 8 декабря 2026 года.

## [1.3.0] - 2026-12-13

### Added
* **Облачная E2EE-синхронизация и шаблон Cloudflare Workers ([workers/sync-gateway](workers/sync-gateway/)):**
  * Серверный zero-knowledge шлюз на Cloudflare Workers + KV с `timingSafeEqual` проверкой Bearer-токена (`SYNC_BEARER_TOKEN`), принудительной проверкой заголовка шифротекста `MBVK`, ограничением размера (`4 MiB`), оптимистичной блокировкой по `ETag`/`If-Match` (`412`) и `If-None-Match` (`304`).
  * Клиент [`E2eeSyncEngine`](android/core/data/src/main/java/app/mbrowser/engine/E2eeSyncEngine.kt) + [`CloudSyncCoordinator`](android/app/src/main/java/app/mbrowser/viewmodel/CloudSyncCoordinator.kt) в разделе «Резервная копия и перенос»: локальное шифрование снимка через [`BackupVaultCrypto`](android/core/data/src/main/java/app/mbrowser/engine/BackupCryptoAndPaths.kt) (`PBKDF2-HMAC-SHA256` 210k + `AES-256-GCM`), хранение секретов в `SecureVault` ([`SyncCredentialsStore`](android/core/data/src/main/java/app/mbrowser/data/SyncCredentialsStore.kt)), маршрутизация запросов через посайтовый прокси и недеструктивное слияние закладок, групп вкладок, списка офлайн-чтения, каталогов OPDS, прогресса книг, правил прокси/масштаба, правил AdBlock и (опционально) паролей.
* **Каталог и менеджер расширений Mozilla Add-ons (AMO):**
  * [`AmoCatalogClient`](android/core/data/src/main/java/app/mbrowser/engine/AmoCatalogClient.kt), [`GeckoAddonsController`](android/app/src/main/java/app/mbrowser/engine/GeckoAddonsController.kt) (через `GeckoRuntime.webExtensionController` с защитой встроенного ядра `mbrowser-core@mbrowser.app` и fail-closed `PromptDelegate`), [`ExtensionsCoordinator`](android/app/src/main/java/app/mbrowser/viewmodel/ExtensionsCoordinator.kt) и экран [`ExtensionsScreen`](android/app/src/main/java/app/mbrowser/ui/screens/ExtensionsScreen.kt): поиск в AMO API v5 (через прокси), подборка популярных Android-дополнений, установка по HTTPS `.xpi`, включение/отключение, разрешение в инкогнито, переход на страницу настроек дополнения и удаление.
* **Транспортный профиль Tor (Orbot), Android 17 `ACCESS_LOCAL_NETWORK` и Baseline Profile:**
  * Встроенный профиль `Tor (Orbot SOCKS5)` (`127.0.0.1:9050`) в [`DefaultData`](android/core/model/src/main/java/app/mbrowser/data/DefaultData.kt), [`TorTransportHelper`](android/core/data/src/main/java/app/mbrowser/engine/TorTransportHelper.kt) и [`TorTransportCard`](android/app/src/main/java/app/mbrowser/ui/screens/TorTransportCard.kt) с локальной проверкой SOCKS5 без утечки DNS, запуском Orbot и включением Kill Switch + усиленного анти-фингерпринта (WebRTC, Client Hints, сторонние cookies) в одно касание.
  * Подготовка к Android 17 (`ACCESS_LOCAL_NETWORK` в [`AndroidManifest.xml`](android/app/src/main/AndroidManifest.xml) и [`LocalNetworkAccessHelper`](android/core/data/src/main/java/app/mbrowser/engine/LocalNetworkAccessHelper.kt) с классификацией RFC 1918 / ULA / `.local` и 5-й самопроверкой в диагностике), расширенные [`baseline-prof.txt`](android/app/src/main/baseline-prof.txt) / [`startup-prof.txt`](android/app/src/main/startup-prof.txt) и [`StartupPerformanceSmokeTest`](android/app/src/androidTest/java/app/mbrowser/StartupPerformanceSmokeTest.kt).
* **Офлайн-агент 2.0, читалки книг (EPUB/OPDS/словарь), комиксов и PDF:**
  * Потоковая генерация токенов офлайн-LLM в [`offline_llm.cpp`](android/app/src/main/cpp/offline_llm.cpp) (`completeStreaming`), [`OfflineJsonStreamExtractor`](android/engine/ml/src/main/java/app/mbrowser/engine/agent/OfflineJsonStreamExtractor.kt), поддержка вложений и 6 новых офлайн-инструментов агента (`SUMMARIZE_DOCUMENT`, `SEARCH_BOOK`, `BOOKMARKS`, `TRANSLATE_PAGE`, `READER_MODE`, `TOGGLE_PROXY`).
  * Потоковый парсер EPUB 2/3 ([`EpubZipReader`](android/engine/documents/src/main/java/app/mbrowser/engine/book/EpubZipReader.kt) без ограничения 32 МиБ, метаданные OPF, иерархическое оглавление `nav.xhtml`/`toc.ncx`, обложки), клиент **OPDS 1.2/2.0** поверх посайтового прокси ([`OpdsParser`](android/core/data/src/main/java/app/mbrowser/engine/OpdsParser.kt), `LibraryOpdsSection`), а также офлайн-словарь по тапу слова в книге ([`OfflineWordDictionary`](android/engine/documents/src/main/java/app/mbrowser/engine/book/OfflineWordDictionary.kt), [`BookWordDictionarySheet`](android/app/src/main/java/app/mbrowser/ui/screens/BookWordDictionarySheet.kt)).
  * **Читалка комиксов 2.0** ([`ComicReaderEngine`](android/engine/documents/src/main/java/app/mbrowser/engine/comic/ComicReaderEngine.kt)): режимы LTR / Манга RTL / Вебтун, пинч-зум, автопредзагрузка, дисковый кэш переведённых страниц (до 128 МиБ) и экспорт переведённого `CBZ`; исправлено извлечение CJK- и кириллических терминов в [`SeriesGlossaryCache`](android/engine/ml/src/main/java/app/mbrowser/engine/translation/SeriesGlossaryCache.kt).
  * **Постоянное состояние PDF:** [`PdfStateStore`](android/engine/documents/src/main/java/app/mbrowser/engine/pdf/PdfStateStore.kt) сохраняет закладки, заметки и выделения; [`PdfAnnotator`](android/engine/documents/src/main/java/app/mbrowser/engine/pdf/PdfAnnotator.kt) формирует стандартные PDF-выделения `PDAnnotationTextMarkup`.
* **Речь (Русский G2P, офлайн-озвучка, транскрибация, бинарный Web Dubbing):**
  * Нативный модуль русской фонетики [`russian_g2p.rs`](rust/mbrowser-core/src/russian_g2p.rs) + [`RustSpeechBridge`](android/core/rust/src/main/java/app/mbrowser/rust/RustSpeechBridge.kt), офлайн-озвучка книг и PDF голосами Piper без облака, режим `TRANSCRIBE_ONLY` с автоопределением языка, 1,5-с перекрытием окон и экспортом в `SRT` / `Markdown`, fallback на SenseVoice, бинарный loopback-сервер [`LocalDubbingStreamServer`](android/engine/ml/src/main/java/app/mbrowser/engine/sts/LocalDubbingStreamServer.kt) и поддержка живого захвата MSE/HLS + субтитров в `WebDubbing`.
* **AdBlock 2.0 и системная интеграция Android:**
  * Живые подписки фильтров (`AdBlockSubscriptionStore` — AdGuard Base/Tracking/Annoyances, uBlock Filters/Privacy, EasyList RU с ETag и 24-ч автообновлением в `RustBridge`), поиск по странице (`FindInPage`), биометрическая блокировка приложения (`BiometricLockGate`), Android Autofill (`GeckoAutofillBridge`), системная печать страниц (`GeckoPrintBridge`), `MediaSession` (`WebMediaPlaybackService`), ярлыки профилей (`AppShortcutsManager`), поисковые подсказки (`SearchSuggestionsEngine`), посайтовый масштаб, pull-to-refresh, Picture-in-Picture, приём `SEND`/`PROCESS_TEXT` интентов и foreground-сервис загрузок (`FileDownloadService`).

## [1.2.2] - 2026-12-13

### Changed / Performance

* **Сокращение размера APK на 56,7% (arm64-v8a release: со `309 116 723` байт / 294,8 МиБ в `v1.2.1` до `133 774 666` байт / 127,6 МиБ без учёта подписи):**
  * Зависимость OpenCV (`libopencv_java4.so`, ~22,4 МБ) полностью заменена на нативный Rust Telea FMM инпейнтинг ([`inpaint.rs`](rust/mbrowser-core/src/inpaint.rs) + `RustBridge.MediaOps.inpaintRgba`), удалён неиспользуемый пакет `material-icons-extended`, сужены правила R8 в [proguard-rules.pro](android/app/proguard-rules.pro).
  * Включено сжатие нативных библиотек (`useLegacyPackaging = true`, переопределяется `-PmbrowserCompressNativeLibs`), общий `c++_shared` STL, `-O3` + `--gc-sections` + [`offline_llm.map`](android/app/src/main/cpp/offline_llm.map) для `libmbrowser_offline_llm.so` (3,48 МиБ) и оптимизация по размеру `opt-level = "s"` с удалением лишних фич в `rust/mbrowser-core/Cargo.toml` (`libmbrowser_core.so`: 7,60 МиБ) при сохранении 16 KiB выравнивания всех ELF-сегментов.
* **Ускорение офлайн-ИИ, OCR, речи и перевода:**
  * `llama.cpp` переведён на `GGML_TYPE_Q8_0` KV-кэш, `n_batch=512`/`n_ubatch=256`, порционный prefill и повторное использование префикса токенов `Session::cachedTokens`; [`OfflineAgent`](android/engine/ml/src/main/java/app/mbrowser/engine/agent/OfflineAgent.kt) синхронизирован через `OfflineMlRuntimePool.withLocalSlm`.
  * Кэширование экземпляров `SentencePieceProcessor` (`SPM_CACHE`, LRU 8) в Rust, включение XNNPACK и динамического числа потоков (`2..4`) для ONNX Runtime (MarianMT, PaddleOCR, Whisper/SenseVoice, Piper), кэширование сессии детектора текста в `PaddleOnnxOcrEngine`, вытеснение простаивающих моделей при прогреве `SpeechModels.prepare()` и сброс чистых полотен на диск (`PreparedCleanCanvas.spillToDisk()`) в двухпроходном `OfflineDualGearRunner`.
* **Холодный старт, память GeckoView и расширение `mbrowser_ext`:**
  * Вынесена точка входа [`MBrowserApplication`](android/app/src/main/java/app/mbrowser/MBrowserApplication.kt) (однократное применение отложенного restore и фоновый прогрев `RustBridge.isNativeLoaded`), расширены [`baseline-prof.txt`](android/app/src/main/baseline-prof.txt) и [`startup-prof.txt`](android/app/src/main/startup-prof.txt), в `MainActivity.onTrimMemory` добавлен вызов `handleBackgroundCacheTrim()`.
  * Введена LRU-ротация живых `GeckoSession` (до 4 активных сессий в `GeckoSessionController`), уменьшены лимиты кэшей GeckoView в `GeckoEnginePolicies`, добавлены пороги RSS/PSS процесса (`450`/`650` МиБ `appBytes`) в `MemoryMaintenanceCoordinator`, кэш картинок сайтов по умолчанию отключён (`cacheSiteImagesByDefault = false`).
  * В `background.js` добавлен fast-path `savedNoProxyConfirmed` для обычных вкладок без прокси (с сохранением fail-closed для инкогнито и активных маршрутов), в `content.js` 350-мс интервальный опрос готовности страницы заменён на `MutationObserver` с дебаунсом и отсечкой 2,5 с.
* **Rust-ядро, хранилище, Compose UI и читалки документов:**
  * Добавлены LRU-кэш ZIP/страниц комиксов (24 МиБ) в `comic_archive.rs`, fast-path автосжатия JPEG для крупных непрозрачных кадров, потоковая запись архивов страниц прямо в ZIP-файл (`archive_page_to_zip_file`) и `VecDeque`-очередь вытеснения в `SitePartitionedCache` (`cache_and_archive.rs`), пул HTTP-клиентов и `spawn_blocking` для обработки изображений в `ai_orchestrator.rs`/`agent_turn.rs`.
  * Крупные data-URL изображений из `aiLogs` выносятся в боковые файлы `ai_log_media/<sha256>.txt` с очисткой сирот (`MBrowserRepository`), `ProfilePersistenceAdapter` дедуплицирует неизменённые сохранения.
  * Вынесены высокочастотные потоки `downloadsFlow`, `totalBlockedCount`, `translationProgress`, `imageTranslationStatuses` в [`UiProjections`](android/app/src/main/java/app/mbrowser/viewmodel/UiProjections.kt), изолирован таймер `BrowserPageLoaderOverlay`, проверка буфера в `AddressEditorScreen` переведена на тихий `hasClipboardText()` без преждевременного чтения буфера.
  * Оптимизированы PDF (`PdfTextSession` с общим `PDDocument`, ленивые пропорции страниц, потоковое чтение `content://` URI, дебаунс поиска 250 мс, `cache = false` для OCR-рендеров), асинхронное декодирование иллюстраций книг с `LruCache` и кэширование манифестов в `BookAudioChunkStore` с остановкой опроса `BookNarrationReserveManager` на паузе.

## [1.2.1] - 2026-12-13

### Security

* **Запрет тихого даунгрейда HTTPS→HTTP:** убран автоматический откат на небезопасный HTTP при ошибках TLS/сертификатов в `GeckoNavigationDelegate`; редиректы при загрузке ресурсов прокси и обновлений (`PrivacyProxyCoordinator`, `AppUpdateInstaller`) теперь также блокируют понижение HTTPS→HTTP и привязываются к настройкам приватного прокси исходной вкладки.
* **Усиление IPC и изоляции WebExtension:** в `background.js`, `GeckoExtensionBridge` и `GeckoExtensionMessageHandler` закрыты подмена привилегированных сообщений, гонка завершения `tabCommand` с проверкой порта и отмена тихого снятия паролей на событиях `change`/обычных кнопках (оставлены только submit формы и кнопки отправки). Антифингерпринт-скрипт регистрируется раньше через `browser.contentScripts.register` с защитой от повторного внедрения и проверкой `inIncognitoContext`.
* **Хранилище секретов и приватность экрана:** логины/пароли прокси и API-ключ Xiaomi OCR перенесены из `state.json` в `SecureVault` (с синхронизированным кэшем в памяти и авто-миграцией со старых JSON), включён `FLAG_SECURE` для вкладок инкогнито и раздела паролей, а копирование паролей в буфер помечается как `EXTRA_IS_SENSITIVE`. Загрузки инкогнито исключены из `state.json`.
* **Fail-closed центр обновлений:** удалён откат выбора APK на несовместимый ABI; проверка обновлений требует доступности и совпадения `SHA256SUMS.txt`, проверяет совпадение подписи скачанного APK с установленным приложением до запуска установщика, санитизирует имена файлов ассетов и не отправляет `Proxy-Authorization` по открытому соединению при HTTPS-редиректах.
* **Целостность и шифрование резервных копий:** добавлены пофрагментные SHA-256 контрольные суммы чанков, потоковое шифрование `MBE2` (`AES-256-GCM`, кадры по 256 КиБ) и шифрование `prefs.enc` при заданной парольной фразе (при сохранении совместимости со старым форматом), верхний предел `PBKDF2` (`MAX_ITERATIONS = 1_000_000`), белый список восстанавливаемых `SharedPreferences` и откат подмены каталогов при сбое.
* **Валидация DOM-правок, сетевых границ и метаданных:** в `AgentActionsHandler` запрещены сетевые, хранилищные и динамические вызовы JS в `domPatchJs`; в `ProxyHttpExecutor` ограничены длины строк/заголовков/ответов и распаковка GZIP (32 МиБ), запрещён CRLF-инжект в заголовках; `Mp4MetadataCodec` всегда вырезает QuickTime `moov/meta/keys/ilst` GPS/локацию даже при отключённом удалении метаданных устройства; `rust/mbrowser-core` экранирует JSON ошибок через `serde_json`.

### Fixed

* **Надёжность сохранения состояния и загрузок:** убрано скрытие ошибок ввода-вывода в `saveProfileState()`, добавлено резервирование повреждённого `state.json` в `.corrupt.*`, атомарная запись списка профилей, потоковая запись прямых загрузок GeckoView без загрузки всего ответа в память и корректная очистка временных файлов/директорий при удалении загрузки.
* **Офлайн-агент, VLM, PDF и экспорт текста:** исправлен захват DOM-снимков для локального HTTP-сервера офлайн-страниц и удалено обновление мёртвого состояния в `OfflineAgentCoordinator`; в `HybridAtlasVlmClient` очередь слотов переведена на приоритетный `PrioritySlotMultiplexer`, а `hedgeMs` по умолчанию увеличен до `4500 мс`; `PdfAnnotator` учитывает поворот страницы и сохраняет текст заметок в `PDAnnotationText`; `exportTextDocumentToPdf` гарантированно закрывает `PdfDocument`.

## [1.2.0] - 2026-12-12

### Добавлено
- «Перевод речи» для доступных аудио и видео на странице и локальных файлов. Облачный и гибридный режимы используют настроенные модели ИИ. Офлайн-перевод на русский работает с пакетами SenseVoice, MarianMT и Piper из каталога моделей.
- Синхронизация озвучки с плеером страницы, сохранение локального перевода в MP4 с дополнительной исходной дорожкой по выбору и экспорт субтитров SRT.

## [1.1.6] - 2026-12-12

### Добавлено
- Настройка маршрута целевого сайта при долгом нажатии на ссылку без перехода и перезагрузки открытой страницы.
- Переключатель Kill Switch для назначенных прокси в «Приватность → Прокси». Защита включена по умолчанию, в том числе при обновлении профиля.
- Разделы «В планах» и «Сравнение Android-браузеров» (сравнение возможностей, стенд, методика и результаты бенчмарков MBrowser 1.1.5 против Chrome, Firefox, Brave и Яндекс Браузера на Android 14 и 17) в [README.md](README.md) и `README.en.md`.

### Изменено
- Убрана минимальная длительность заставки. Стартовая страница может отрисоваться до прогрева GeckoView.
- Прокси для ресурсов страницы, файловых загрузок, OCR и ИИ-моделей учитывает маршрут и Kill Switch через `ProxyRouting`. Встроенное расширение больше не сохраняет данные авторизации прокси в своём локальном кэше.

### Исправлено
- Асинхронное ожидание подтверждения ревизии расширения в `GeckoNavigationDelegate.onLoadRequest` для защищённых переходов и новых приватных вкладок, а также защита от обхода Kill Switch на IPv6-прокси и при старте приватных запросов.
- После повторного открытия приложения расширение переподключается к действующему профилю. Сбой прокси больше не запускает новый цикл автоповторов при пересоздании сессии.

### Безопасность
- GeckoView обновлён до `162.0.20261204170453` с исправлениями движка Gecko ([MFSA 2026-136](https://www.mozilla.org/en-US/security/advisories/mfsa2026-136/)).

---

## [1.1.5] - 2026-12-07

### Добавлено
- Gradle-проверка модульности UI `verifyUiModularity` в [android/build.gradle.kts](android/build.gradle.kts) (ограничение `<= 600` строк для каждого Compose-файла в `ui/`) и централизованные семантические теги [`MBrowserTestTags`](android/core/designsystem/src/main/java/app/mbrowser/ui/theme/MBrowserTestTags.kt) в `:core:designsystem`.
- Расширенное покрытие JVM/Robolectric/доменных тестов Android (включая 4 набора Robolectric Compose UI-тестов, тесты `:core:data` `MBrowserRepositoryTest`, `:engine:documents` `PhotoEditorEngineTest` / `LocalDocumentReaderTest`, медиа и переводов) с повышением порога Kover до `minBound(28)`.
- Контур V8 line coverage в [`webextension/test-coverage.mjs`](webextension/test-coverage.mjs) (минимальные пороги: `background.js >= 75%`, `content.js >= 65%`) и дополнительные тестовые наборы `background-lifecycle.test.mjs`, `content-reader-and-archive.test.mjs`, `content-media-and-translation.test.mjs`.
- Дополнительные unit-тесты Rust в `comic_archive.rs`, `bookmarks_and_privacy.rs` и `proxy_and_adblock.rs` (офлайн, без внешних зависимостей), а также офлайн `pytest`-тесты для скриптов перевода в `tools/translation/tests/test_translation_tools.py` и новая CI-джоба `python-tools-check`.
- 5 наборов Compose Instrumentation E2E-тестов `@LargeTest` в `android/app/src/androidTest/java/app/mbrowser/e2e/` (`BrowserNavigationE2ETest`, `LibraryAndOfflineE2ETest`, `SettingsAndDiagnosticsE2ETest`, `AiAssistantAndModelsE2ETest`, `ReaderAndLocalDocumentE2ETest`) с локальным HTTP-сервером [`LocalLoopbackTestServer`](android/app/src/androidTest/java/app/mbrowser/e2e/LocalLoopbackTestServer.kt) и интеграцией в CI на эмуляторе API 36.

### Изменено
- Все 23 монолитных Compose UI-файла (`>= 700` строк) декомпозированы на сфокусированные модули по `<= 600` строк без добавления аннотаций `@Suppress` для Detekt.

---

## [1.1.4] - 2026-12-07

### Добавлено
- Инженерная документация репозитория: [PASSPORT.md](PASSPORT.md), [ARCHITECTURE.md](ARCHITECTURE.md), [DEPLOY.md](DEPLOY.md) и `CHANGELOG.md`, а также перекрёстные ссылки в [README.md](README.md) и `README.en.md`.
- Полный перечень исключений для локальной рабочей директории разработки, многомодульных артефактов сборки (`android/**/build/`, `android/**/.cxx/`) и служебных файлов AI-инструментов в [.gitignore](.gitignore).
- Задача `repo-hygiene` в [.github/workflows/build-apk.yml](.github/workflows/build-apk.yml) для проверки `git ls-files` на отсутствие локальных рабочих директорий и конфигураций/инструкций AI-агентов (расширена также на запрет `webextension/node_modules/` и `android/config/detekt-baseline.xml`).
- Контур проверки покрытия кода Kover `0.9.11` в [android/build.gradle.kts](android/build.gradle.kts) с порогом `minBound(17)` и расширенным набором JVM unit-тестов координаторов ViewModel и компонентов UI.
- Контур линтинга и тестирования встроенного WebExtension (`webextension/`): ESLint 9 и `node:test` + `jsdom` в отдельной задаче CI `webextension-check`.

### Изменено
- Android-проект разделён на 7 ациклических Gradle-модулей (`:core:rust`, `:core:model`, `:core:data`, `:core:designsystem`, `:engine:documents`, `:engine:ml`, `:app`) с централизованным каталогом версий [android/gradle/libs.versions.toml](android/gradle/libs.versions.toml).
- Декомпозированы [`MBrowserViewModel`](android/app/src/main/java/app/mbrowser/viewmodel/MBrowserViewModel.kt) (сведён к тонкому composition root `< 500` строк и доменным координаторам) и [`MBrowserGeckoEngine`](android/app/src/main/java/app/mbrowser/engine/MBrowserGeckoEngine.kt) (разделён на сфокусированных коллабораторов и делегаты).
- Удалён `detekt-baseline.xml` (2 569 накопленных записей), все 7 модулей очищены до 0 нарушений Detekt без обхода через `@Suppress`; Detekt (`2.0.0-alpha.7`) закреплён под Kotlin 2.4 / AGP 9 и вынесен в отдельную CI-задачу `detekt`.

### Исправлено
- Проверена актуальность [`DataBackupEngine`](android/core/data/src/main/java/app/mbrowser/engine/DataBackupEngine.kt) после выноса в модуль `:core:data` и восстановлены зависимости компиляции для `androidTest` в [android/app/build.gradle.kts](android/app/build.gradle.kts).

---

## [1.1.3] - 2026-12-06

### Изменено и исправлено
- Переведена логика таймаута загрузки страницы на докоммитную модель [`PageLoadResiliencePolicy`](android/app/src/main/java/app/mbrowser/engine/PageLoadResiliencePolicy.kt): сохранён живой прогресс-рендер и кэш изображений во время активной загрузки, добавлена кнопка «Показать страницу».
- Повышена отказоустойчивость при слабой сети в [`MBrowserGeckoEngine`](android/app/src/main/java/app/mbrowser/engine/MBrowserGeckoEngine.kt) и WebExtension `mbrowser_ext` (`1.3.3`): увеличены таймауты HTTP/2 и TCP keep-alive, добавлены автоповторы транзиентных сбоев и защита потоковой загрузки `<img>`.

---

## [1.1.2] - 2026-12-06

### Добавлено
- Полноценное резервное копирование и миграция данных через системный выбор папки Android (SAF) в [`DataBackupEngine`](android/core/data/src/main/java/app/mbrowser/engine/DataBackupEngine.kt) и экране [`DataBackupScreen`](android/app/src/main/java/app/mbrowser/ui/screens/DataBackupScreen.kt): профили, закладки, книги, медиа, сессии и cookies GeckoView, многогигабайтные модели перевода/OCR и `SharedPreferences`.
- Шифрованный экспорт и импорт секретов `SecureVault` (`vault.enc`, PBKDF2-HMAC-SHA256 + AES-256-GCM) с автоматическим переписыванием путей пакета при переносе между `debug`- и релизной сборкой и поэтапным применением при следующем запуске (`pending_data_restore`).

---

## [1.1.1] - 2026-12-06

### Исправлено
- Правила R8 full-mode в [proguard-rules.pro](android/app/proguard-rules.pro): сохранены конструкторы и reflection-классы для `RoomDatabase`, `WorkManager` (`InputMerger`), Firebase/ML Kit (`ComponentRegistrar`), а также `SnakeYAML` и `GeckoView DebugConfig`.

---

## [1.1.0] - 2026-12-06

### Добавлено
- Центр обновлений через GitHub Releases ([`AppUpdateEngine`](android/core/data/src/main/java/app/mbrowser/engine/AppUpdateEngine.kt), [`UpdateCenterScreen`](android/app/src/main/java/app/mbrowser/ui/screens/UpdateCenterScreen.kt)): просмотр стабильных и предварительных сборок, выбор APK по ABI устройства, загрузка с докачкой через прокси, проверка контрольной суммы `SHA256SUMS.txt` и запуск системного установщика.
- Оптимальные конвейеры перевода изображений и комиксов (`FastVisionPipeline`, `HybridAtlasVlmClient`) с глоссарием серии (`SeriesGlossaryCache`).

### Исправлено
- Устойчивость загрузки длинных лент изображений при чтении манги и комиксов.

---

## [1.0.1] - 2026-12-05

### Изменено и исправлено
- Плавное скрытие и возврат гибкой нижней панели браузера при прокрутке (`ChromeVisibilityPolicy`).
- Исправления утечек и удержания памяти при длительных браузерных сессиях.

---

## [1.0.0] - 2026-12-04

### Добавлено
- Нативный Android-браузер на базе Mozilla GeckoView, Jetpack Compose и ядра на Rust (`libmbrowser_core.so` через JNI) с нулевой телеметрией.
- Дизайн-система [DESIGN.md](DESIGN.md) (версия 1.3): 5 тем (включая повышенный контраст WCAG AAA и тёмную OLED), 6 акцентных пресетов и произвольный HEX с проверкой контрастности.
- Двойной блокировщик рекламы в Rust (`AdGuard` + `uBlock Origin`, косметический CSS), удаление трекинг-меток из URL, анти-фингерпринт JS и посайтовая маршрутизация SOCKS5/HTTP (включая принудительный прокси для режима Инкогнито).
- Встроенный ИИ-ассистент с поддержкой облачных OpenAI-совместимых провайдеров, телеметрией расходов/токенов и полностью локальным офлайн-агентом на `llama.cpp` + `Qwen3.5-0.8B` (`libmbrowser_offline_llm.so`).
- Офлайн-перевод текста и страниц (`MarianMT ONNX INT8`, `LiteRT`, `ML Kit`, локальный SLM), перевод комиксов/изображений с ретушью через OpenCV и многодвижковый OCR (`PaddleOCR ONNX`, `Tesseract 5`, `ML Kit`).
- Встроенная библиотека, просмотрщики PDF (`pdfbox-android`), книг (`EPUB`, `FB2`/`FB2.ZIP`, `MOBI`/`PRC`/`AZW`/`AZW3`), комиксов (`CBZ`/`CBR`), офисных/текстовых документов и фоновая TTS-озвучка книг (`BookNarrationService`).
- Очистка EXIF и `©xyz` метаданных камеры (`CameraMetadataEngine`), раздел «Данные и память» с замером RAM PSS и выгрузкой фоновых вкладок, шифрованное хранилище секретов `SecureVault` на Android Keystore с миграцией старого формата, поддержка 16 KiB Page Size, лицензия Apache-2.0 и CI-пайплайн с Detekt, Android Lint, Rust/Android unit-тестами и smoke-тестами на эмуляторе API 36.

[Unreleased]: https://github.com/Blank12980/MBrowser/compare/v1.2.1...HEAD
[1.2.1]: https://github.com/Blank12980/MBrowser/compare/v1.2.0...v1.2.1
[1.2.0]: https://github.com/Blank12980/MBrowser/compare/v1.1.6...v1.2.0
[1.1.6]: https://github.com/Blank12980/MBrowser/compare/v1.1.5...v1.1.6
[1.1.5]: https://github.com/Blank12980/MBrowser/compare/v1.1.4...v1.1.5
[1.1.4]: https://github.com/Blank12980/MBrowser/compare/v1.1.3...v1.1.4
[1.1.3]: https://github.com/Blank12980/MBrowser/compare/v1.1.2...v1.1.3
[1.1.2]: https://github.com/Blank12980/MBrowser/compare/v1.1.1...v1.1.2
[1.1.1]: https://github.com/Blank12980/MBrowser/compare/v1.1.0...v1.1.1
[1.1.0]: https://github.com/Blank12980/MBrowser/compare/v1.0.1...v1.1.0
[1.0.1]: https://github.com/Blank12980/MBrowser/compare/v1.0.0...v1.0.1
[1.0.0]: https://github.com/Blank12980/MBrowser/releases/tag/v1.0.0
