# История изменений (Changelog)

Все заметные изменения в MBrowser документируются в этом файле. Формат основан на [Keep a Changelog](https://keepachangelog.com/ru/1.1.0/), а версионирование следует [Semantic Versioning](https://semver.org/lang/ru/).

## [Unreleased]

## [1.2.0] - 2026-12-12

### Добавлено
- «Перевод речи» для доступных аудио и видео на странице и локальных файлов. Облачный и гибридный режимы используют настроенные модели ИИ. Офлайн-перевод на русский работает с пакетами SenseVoice, MarianMT и Piper из каталога моделей.
- Синхронизация озвучки с плеером страницы, сохранение локального перевода в MP4 с дополнительной исходной дорожкой по выбору и экспорт субтитров SRT.

## [1.1.6] - 2026-12-12

### Добавлено
- Настройка маршрута целевого сайта при долгом нажатии на ссылку без перехода и перезагрузки открытой страницы.
- Переключатель Kill Switch для назначенных прокси в «Приватность → Прокси». Защита включена по умолчанию, в том числе при обновлении профиля.
- Разделы «В планах» и «Сравнение Android-браузеров» (сравнение возможностей, стенд, методика и результаты бенчмарков MBrowser 1.1.5 против Chrome, Firefox, Brave и Яндекс Браузера на Android 14 и 17) в [README.md](README.md) и [README.en.md](README.en.md).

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
- Инженерная документация репозитория: [PASSPORT.md](PASSPORT.md), [ARCHITECTURE.md](ARCHITECTURE.md), [DEPLOY.md](DEPLOY.md) и `CHANGELOG.md`, а также перекрёстные ссылки в [README.md](README.md) и [README.en.md](README.en.md).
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

[Unreleased]: https://github.com/Blank12980/MBrowser/compare/v1.1.6...HEAD
[1.1.6]: https://github.com/Blank12980/MBrowser/compare/v1.1.5...v1.1.6
[1.1.5]: https://github.com/Blank12980/MBrowser/compare/v1.1.4...v1.1.5
[1.1.4]: https://github.com/Blank12980/MBrowser/compare/v1.1.3...v1.1.4
[1.1.3]: https://github.com/Blank12980/MBrowser/compare/v1.1.2...v1.1.3
[1.1.2]: https://github.com/Blank12980/MBrowser/compare/v1.1.1...v1.1.2
[1.1.1]: https://github.com/Blank12980/MBrowser/compare/v1.1.0...v1.1.1
[1.1.0]: https://github.com/Blank12980/MBrowser/compare/v1.0.1...v1.1.0
[1.0.1]: https://github.com/Blank12980/MBrowser/compare/v1.0.0...v1.0.1
[1.0.0]: https://github.com/Blank12980/MBrowser/releases/tag/v1.0.0
