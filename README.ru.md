<div align="center">

<img src="docs/assets/banner.svg" alt="MBrowser — Native Android Browser" width="100%" />

<br />

<h3>Нативный Android-браузер на Kotlin, Rust и GeckoView с приватностью, локальным ИИ, OCR и читалкой</h3>

<p>
  <a href="README.md">English</a> · <strong>Русский</strong>
</p>

<p>
  <a href="https://github.com/Blank12980/MBrowser/releases/latest"><img src="https://img.shields.io/badge/Скачать-APK-155B5D?style=for-the-badge&logo=github" alt="Скачать APK" /></a>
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
  <a href="https://github.com/Blank12980/MBrowser/releases/latest"><strong>Скачать APK для arm64-v8a</strong></a>
  &nbsp;·&nbsp;
  <a href="https://github.com/Blank12980/MBrowser/releases/tag/translation-models-v1">Пакеты офлайн-перевода</a>
  &nbsp;·&nbsp;
  <a href="#сравнение-android-браузеров">Сравнение и бенчмарки</a>
  &nbsp;·&nbsp;
  <a href="DESIGN.md">Дизайн-система</a>
  &nbsp;·&nbsp;
  <a href="ARCHITECTURE.md">Архитектура</a>
  &nbsp;·&nbsp;
  <a href="PASSPORT.md">Техпаспорт</a>
  &nbsp;·&nbsp;
  <a href="DEPLOY.md">Релизы и деплой</a>
  &nbsp;·&nbsp;
  <a href="SECURITY.md">Безопасность и SBOM</a>
  &nbsp;·&nbsp;
  <a href="CHANGELOG.md">История изменений</a>
</p>

</div>

---

**MBrowser** — нативный Android-браузер без телеметрии, объединяющий движок **Mozilla GeckoView**, интерфейс на **Jetpack Compose** и системное ядро на **Rust** через JNI. Приложение создано как самостоятельная рабочая среда: в одном APK совмещены браузер с посайтовым прокси и двойным блокировщиком рекламы, встроенный ИИ-ассистент (включая полностью локального агента на `llama.cpp`), офлайн-перевод страниц и комиксов, многодвижковый OCR, читалка книг/PDF/офисных документов с TTS-озвучкой и детальная диагностика памяти.

---

## Скриншоты

<table>
  <tr>
    <td align="center" width="33%">
      <img src="docs/screenshots/01-home-light.png" alt="Стартовая страница (светлая тема)" width="250" /><br />
      <sub><strong>Стартовая страница</strong> · Светлая тема</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/02-home-dark.png" alt="Стартовая страница (тёмная тема)" width="250" /><br />
      <sub><strong>Стартовая страница</strong> · Тёмная тема</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/03-web-browsing.png" alt="Просмотр сайта в GeckoView" width="250" /><br />
      <sub><strong>Просмотр сайта</strong> · GeckoView + нижняя панель</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="33%">
      <img src="docs/screenshots/04-browser-menu.png" alt="Меню браузера" width="250" /><br />
      <sub><strong>Меню браузера</strong> · Быстрые действия</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/05-ai-assistant.png" alt="Встроенный ИИ-ассистент" width="250" /><br />
      <sub><strong>ИИ-ассистент</strong> · Контекст страницы</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/06-privacy-proxy.png" alt="Приватность и блокировка" width="250" /><br />
      <sub><strong>Приватность</strong> · AdGuard, uBlock, прокси</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="33%">
      <img src="docs/screenshots/07-library.png" alt="Библиотека" width="250" /><br />
      <sub><strong>Библиотека</strong> · Закладки, книги, офлайн</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/08-models-ai.png" alt="Модели ИИ и офлайн-агент" width="250" /><br />
      <sub><strong>Модели ИИ</strong> · Офлайн Qwen3.5 и провайдеры</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/09-data-memory.png" alt="Данные и память" width="250" /><br />
      <sub><strong>Данные и память</strong> · Хранилище и RAM PSS</sub>
    </td>
  </tr>
</table>

---

## Возможности

### Веб-движок и редакционный интерфейс
- **Mozilla GeckoView без телеметрии** и встроенное WebExtension `mbrowser_ext` для контроля сетевых маршрутов, фильтрации заголовков/cookie, работы с DOM и устойчивой подгрузки длинных лент изображений при чтении манги.
- **Двуязычный EN / RU интерфейс и дизайн-система ([DESIGN.md](DESIGN.md))**: английский язык по умолчанию и русский (`values/` + `values-ru/`) с мгновенным переключением без пересоздания сессий (`AppLocaleManager`), 5 тем (Системная, Светлая, Светлая WCAG AAA, Тёмная, Тёмная OLED), 6 акцентных пресетов и ввод произвольного HEX с проверкой контраста.
- **Профили, навигация и системные возможности Android**: раздельные профили с динамическими ярлыками запуска, коллекции обычных и приватных вкладок, закрепление, сон, заморозка, группы, отмена закрытия («Вернуть»), поиск по странице, посайтовый масштаб, опциональный pull-to-refresh (по умолчанию выключен), режим чтения, Picture-in-Picture, печать, Android Autofill, подсказки поисковых систем, управление медиа в шторке (`MediaSession`), приём `SEND`/`PROCESS_TEXT` интентов и сворачиваемая нижняя панель.
- **Центр обновлений (GitHub Releases)**: проверка актуальных и предварительных сборок напрямую через GitHub Releases без телеметрии, подбор APK по ABI устройства, докачка через foreground-сервис и прокси, автоматическая сверка `SHA256SUMS.txt` и подписи APK, просмотр списка изменений и запуск системного установщика.
- **Резервная копия и облачная E2EE-синхронизация**: полный экспорт/импорт через Android SAF с поточным шифрованием `MBE2` / `MBVK` (`PBKDF2-HMAC-SHA256` + `AES-256-GCM`) и переносом между `debug`/`release`, а также опциональная сквозная E2EE-синхронизация закладок, списка чтения, каталогов OPDS, прогресса книг, правил прокси/AdBlock и паролей через собственный Cloudflare Worker ([workers/sync-gateway](workers/sync-gateway/)).
- **Расширения Mozilla Add-ons (AMO)**: поиск и установка WebExtensions из каталога Firefox Add-ons для Android и по прямой HTTPS-ссылке `.xpi`, управление включением, доступом в инкогнито и страницами настроек.
- **Гибридная система плагинов на Rust v2 ([docs/plugins.md](docs/plugins.md))**: установка изолированных пакетов Rust → WASM `.mbplugin` (`wasmi 2.0.6`, без W^X) и встроенные нативные Rust-плагины на едином trait `MBrowserPlugin` — 23 сквозных хука (сеть, заголовки, прокси, AdBlock, очистка URL, анти-фингерпринт, навигация, DOM, вкладки, загрузки, паки моделей ИИ, маршрутизация ИИ, шлюзы Cloudflare Workers/SaaS, динамические облачные/офлайн инструменты и перехват инструментов, перевод, документы, меню/виджеты/тема), 29 гранулярных прав, защита API-ключей от утечки на шлюзы, изоляция инкогнито по умолчанию, предупреждающие плашки в UI и 4 эталонных плагина (`Privacy Shield`, `Page Studio`, `AI & Reader Copilot`, `AI Gateway & Router`).
- **Настраиваемая стартовая страница**: цвет, встроенный или локальный фон, затемнение и отдельная подложка текста.

### Приватность, блокировка рекламы и посайтовый прокси
- **Двойной блокировщик рекламы 2.0 в Rust** (`adblock` crate): движки **AdGuard** и **uBlock Origin** (подписки AdGuard Base/Tracking/Annoyances, uBlock Filters/Privacy, EasyList RU с автообновлением по ETag), пользовательские правила, схлопывание рекламных контейнеров и удаление трекинг-меток из URL.
- **Прокси для сайта и встроенный профиль Tor (Orbot).** Удерживайте HTTP- или HTTPS-ссылку и выберите «Прокси для сайта». В **Приватность → Прокси** доступен пресет `Tor (Orbot SOCKS5)` (`127.0.0.1:9050`) с проверкой локального порта без утечки DNS, запуском Orbot, Kill Switch и усилением анти-фингерпринта в одно касание. Подготовлено объявление `ACCESS_LOCAL_NETWORK` для Android 17.
- **Kill Switch, анти-фингерпринтинг, биометрия и камера**: Kill Switch блокирует утечки мимо назначенного прокси; вход в приложение можно защитить биометрией или системным PIN (`BiometricPrompt`); метаданные EXIF JPEG и MP4 `©xyz` очищаются или подменяются, секреты хранятся в Android Keystore (`SecureVault`).

### ИИ-ассистент и поддержка нескольких локальных LLM
- **Несколько локальных GGUF LLM (`llama.cpp` 0.1.155)**: каталог из 7 проверенных моделей с HTTPS + SHA-256 (`Qwen3.5-0.8B/2B`, `Qwen3-1.7B/4B`, `Llama-3.2-1B`, `Gemma-3-1B`, `Phi-4-mini`), импорт `.gguf` через SAF, загрузка по проверенному публичному HTTPS + SHA-256, потоковая инспекция заголовка `GgufHeaderInspector` (GGUF v2/v3) и тонкая настройка параметров для каждой модели (`ctxSize`, потоки, `maxTokens`, temperature, `topP`, `repeatPenalty`).
- **Усиленная безопасность ИИ-агента**: декларативные CSS и типизированные `dom_ops`-правки по белому списку без произвольного `eval`, привязка к `documentId`, редактирование секретов/учётных данных прокси, структурная изоляция промптов и двухуровневый taint-гейт подтверждения сетевых переходов, защита от SSRF и реестр JNI-дескрипторов в `offline_llm.cpp` с атомарной отменой (см. [SECURITY.md](SECURITY.md)).
- **Облачные OpenAI-совместимые провайдеры**: встроенные пресеты для **OpenRouter**, **OpenAI**, **Google Gemini**, **Anthropic (OpenAI-compat)**, **DeepSeek**, **Fish Audio** и любых пользовательских endpoint-ов.
- **Гибкая маршрутизация по задачам**: раздельное назначение основной и резервной моделей для перевода текста, перевода изображений, генерации, ассистента, Decision Gate, ASR и TTS.
- **Прозрачная телеметрия ИИ**: сводка расходов и экономии, токены (включая кэшированные), TTFT, скорость, тайминги стадий, инспектор сообщений, вложений, вызовов инструментов и reasoning.

### Перевод страниц, изображений, комиксов и многодвижковый OCR
- **Офлайн-перевод текста и локальный SLM**: модели **MarianMT ONNX INT8** (`en`, `ja`, `ko`, `zh` → `ru` из релиза [translation-models-v1](https://github.com/Blank12980/MBrowser/releases/tag/translation-models-v1)), TFLite (`LiteRT`), ML Kit, локальный SLM-переводчик и облачный LLM с чанкингом и валидацией в Rust.
- **Перевод изображений, манги и комиксов**: оптимальные пайплайны **FastVision** и **Hybrid Atlas VLM** с CJK/кириллическим глоссарием серии (`SeriesGlossaryCache`), нативной ретушью текста через **Rust Telea FMM** (`inpaint.rs`) и нарезкой длинных полос без разрыва кадров.
- **Многодвижковый OCR**: **PaddleOCR (ONNX Runtime)**, **Tesseract 5**, **Google ML Kit** (Latin / Chinese / Japanese / Korean) и fallback на **Xiaomi-OCR-0 / Vision AI**.

### Перевод речи в аудио и видео

Откройте **Меню → Перевод речи**. На странице выберите воспроизводимый ролик или удерживайте нужный плеер и нажмите «Перевести речь». Для записи на устройстве нажмите «Выбрать файл». Проверьте режим, язык и голос перед запуском.

- **Облачный** отправляет фрагменты речи выбранной LLM с поддержкой аудио и передаёт перевод модели TTS. **Гибридный** распознаёт речь локально через SenseVoice и передаёт обеим моделям только текст. Настройте провайдеров в «Модели ИИ». Их запросы могут быть платными.
- **Офлайн** переводит с английского, японского, корейского или китайского на русский. В каталоге моделей установите SenseVoice, MarianMT для нужной языковой пары и голос Piper «Дмитрий» или «Ирина». Silero VAD можно установить для определения границ речи. Загрузка самого ролика на сайте по-прежнему требует сети.
- **На странице и транскрибация** поддерживаются прямая потоковая передача аудио в Web Audio через бинарный loopback-сервер, захват MSE/HLS-субтитров и режим `TRANSCRIBE_ONLY` для локальных записей и видео с экспортом в `SRT` и `Markdown`. Для больших статических файлов сервер должен поддерживать запросы диапазонов байтов. Защищённые DRM-потоки не поддерживаются.
- **Для файла** дождитесь завершения и сохраните MP4 и субтитры SRT до закрытия окна. В совместимом видео сохраняется исходная видеодорожка. Оригинальный звук можно добавить второй дорожкой.

### Библиотека, документы, книги, комиксы и TTS-озвучка
- **Закладки и архивы**: импорт/экспорт закладок в формате Netscape HTML (папки, теги, заметки), сохранение страниц офлайн, архивация сайта в ZIP и локальный HTTP-сервер для офлайн-просмотра.
- **Встроенные просмотрщики документов**:
  - **PDF** (`pdfbox-android`) с извлечением текста, OCR, постоянными закладками (`PdfStateStore`) и стандартными выделениями `PDAnnotationTextMarkup`;
  - **Книги**: потоковый парсер `EPUB` 2/3 (`EpubZipReader` без лимита 32 МиБ), `FB2`, `FB2.ZIP` / `FBZ`, `MOBI`, `PRC`, `AZW`, `AZW3`, встроенный клиент каталогов **OPDS 1.2/2.0** и офлайн-словарь по тапу на слово;
  - **Комиксы**: Читалка комиксов 2.0 (`CBZ` и `CBR` через Rust `rar-reader`) с режимами LTR / Манга RTL / Вебтун, зумом, дисковым кэшем переведённых страниц и экспортом переведённого `CBZ`;
  - **Офис и текст**: `DOCX`, `XLSX`, `PPTX`, `ODT`, `ODS`, `ODP`, `RTF`, `Markdown`, `JSON`, изолированный просмотрщик `HTML`/`XHTML`/`MHTML` (Просмотр, Чтение, Код, 5 тем, Инспектор), `CSV/TSV` и исходный код с подсветкой (включая HTML/XML/SVG).
- **Озвучка книг (TTS)**: фоновый сервис воспроизведения, упреждающая буферизация на несколько минут вперёд, офлайн-синтез голосами Piper через нативный модуль русской фонетики `russian_g2p/`, таймер сна и опциональная эмоциональная разметка через LLM.

### Контроль памяти, хранилища и 16 KiB Page Size
- **Раздел «Данные и память»**: разбивка хранилища по категориям, точный замер **RAM PSS** отдельно для основного процесса и процессов GeckoView, состояние Java/нативной кучи и выгрузка фоновых вкладок в одно касание (без затрагивания активной, закреплённых, замороженных и приватных вкладок).
- **Оптимизация трафика и кэша в Rust**: промежуточное сжатие изображений WebP/JPEG и посайтовый LRU-кэш с настраиваемыми квотами.
- **Полная поддержка 16 KiB Page Size (Android 15/16)**: выравнивание ELF-сегментов (`-Wl,-z,max-page-size=16384`) для Rust, C++ (`llama.cpp`) и всех нативных библиотек, а также 16 KiB `zipalign` APK.
- **Для разработчиков**: просмотр и экспорт журнала приложения (`TXT`/`JSON`), локальный стресс-тест и самодиагностика среды.

---

## В планах

- Интерактивное клонирование и сохранение тембра голоса автора в речевом переводе.
- Расширение API собственных плагинов MBrowser поверх WebExtensions.
- Нативная маршрутизация через оверлейные сети **GNUnet**, **ZeroNet**, **Freenet** и **I2P**.

---

## Сравнение Android-браузеров

Базовый срез конкурентов — от 8 декабря 2026 года; показатели **MBrowser 1.3.0** обновлены 13 декабря 2026 года ([коммит `6e9ac13`](https://github.com/Blank12980/MBrowser/commit/6e9ac13)). MBrowser 1.3.0 сравнивается с Chrome, Firefox, Brave и Яндекс Браузером на одинаковых сценариях в Android-эмуляторах. Таблица возможностей опирается на исходный код MBrowser и официальные справки производителей.

| Браузер | Движок | Отличительные возможности | Что важно при выборе |
| --- | --- | --- | --- |
| [**MBrowser**](https://github.com/Blank12980/MBrowser) | GeckoView | Посайтовый SOCKS5/HTTP-прокси и Tor (Orbot), расширения AMO, E2EE-синхронизация, локальный агент с инструментами браузера, OCR и читалка книг/комиксов/документов | Офлайн-модели и опциональный Cloudflare Worker синхронизации подключаются пользователем. Перенос данных работает через SAF-бэкапы и E2EE-синхронизацию с нулевым разглашением. [Архитектура](ARCHITECTURE.md) · [Sync Gateway](workers/sync-gateway/) |
| [**Google Chrome**](https://www.google.com/chrome/) | Chromium / Blink | Сохранение страниц для чтения офлайн, перевод Google, Lens и интеграция с аккаунтом Google | Перевод страницы отправляет текст в Google Translate. Доступность Gemini в Chrome на Android зависит от региона, версии приложения, аккаунта и устройства. [Сохранение страниц](https://support.google.com/chrome/answer/7343019?co=GENIE.Platform%3DAndroid) · [Перевод](https://support.google.com/chrome/answer/173424?co=GENIE.Platform%3DAndroid) · [Условия доступа к Gemini](https://support.google.com/gemini/answer/17140089?co=GENIE.Platform%3DAndroid) |
| [**Firefox**](https://www.mozilla.org/firefox/mobile/) | GeckoView | Расширения, Enhanced Tracking Protection, Mozilla Sync и локальный перевод веб-страниц | Перевод без сети доступен для скачанных языков. Экспериментальные сводки англоязычных страниц генерируются в облаке. [Расширения](https://support.mozilla.org/en-US/kb/find-and-install-add-ons-firefox-android) · [Перевод](https://support.mozilla.org/en-US/kb/android-translation) · [Синхронизация](https://support.mozilla.org/en-US/kb/sync) · [Сводки страниц](https://support.mozilla.org/en-US/kb/summarize-pages-android) |
| [**Brave**](https://brave.com/) | Chromium / Blink | Shields с блокировкой рекламы и трекеров из коробки, Brave Sync и ассистент Leo | Встроенный перевод и ответы Leo используют серверную обработку. [Shields](https://brave.com/shields/) · [Приватность и обработка данных](https://brave.com/privacy/browser/) · [Sync](https://support.brave.app/hc/en-us/articles/360021218111-How-do-I-set-up-Sync) |
| [**Яндекс Браузер**](https://browser.yandex.ru/) | Chromium / Blink | Алиса AI, перевод страниц, картинок и видео, встроенная фильтрация рекламы, расширения и синхронизация с Яндекс ID | Есть читалка EPUB, FB2 и MOBI с озвучкой. Страницы можно сохранять в PDF. [Перевод](https://yandex.ru/support/browser-mobile-android-phone/ru/navigation/translation) · [Читалка](https://yandex.ru/support/browser-mobile-android-phone/ru/navigation/reader) · [Фильтрация рекламы](https://yandex.ru/support/browser-mobile-android-phone/ru/security/adv-protection) · [Расширения](https://yandex.ru/support/browser-mobile-android-phone/ru/personal-settings/extensions) · [Синхронизация](https://yandex.ru/support/browser-mobile-android-phone/ru/devices/sync) |

Сильная сторона MBrowser — сочетание посайтового прокси (с профилем Tor/Orbot в одно касание), расширений Mozilla Add-ons (AMO), собственной облачной E2EE-синхронизации, офлайн-архива веб-страниц, читалки комиксов, книг и офисных документов и локального агента, который управляет вкладками и ищет по книгам и сохранённым страницам. Firefox тоже переводит страницы локально, Яндекс Браузер переводит изображения и видео и озвучивает книги, а Brave предлагает блокировку с готовыми настройками. После замены OpenCV на нативную ретушь в Rust и оптимизации нативных библиотек в версии `1.3.0` установочный x86_64 APK MBrowser уменьшился с 351,7 МиБ до 135,7 МиБ (ARM64 — 127,9 МиБ), сравнявшись с Firefox и став существенно легче Chrome, Яндекс Браузера и Brave. Веса офлайн-моделей при этом скачиваются отдельно, а для облачной E2EE-синхронизации используется собственный Cloudflare Worker вместо учётной записи вендора.

### Стенд и методика

| Профиль | Android | Виртуальные ресурсы | Размер страницы памяти |
| --- | --- | --- | --- |
| Ограниченный | Android 14, API 34, Google Play r14 | 2 vCPU, 2 ГиБ RAM | 4 КиБ |
| Расширенный | Android 17, API 37.0, Google Play r4 | 4 vCPU, 4 ГиБ RAM | 16 КиБ |

Стенд — Windows 11 26H1, Intel Core i5-14400F, 32 ГиБ RAM, Android Emulator 36.5.11, WHPX и программная графика SwiftShader. Оба профиля x86_64, 1080 × 2400, 60 Гц. Сценарии выполнялись последовательно, по одному активному эмулятору. Браузеры прошли первичную настройку без входа в аккаунты и без дополнительно установленных расширений. Различия между профилями включают сразу версию Android, объём RAM, число vCPU и размер страницы памяти.

| Браузер | Версия на обоих профилях | Установочные файлы x86_64, МиБ | Источник сборки |
| --- | --- | ---: | --- |
| **MBrowser** | 1.3.0 | 135,7 | Release с R8 и локальной подписью, исходники [`6e9ac13`](https://github.com/Blank12980/MBrowser/commit/6e9ac13) ([релиз v1.3.0](https://github.com/Blank12980/MBrowser/releases/tag/v1.3.0)) |
| Chrome | 145.0.7632.218 | 267,9 | APK и Trichrome из образа Android 17, установленные на обоих профилях ([Google Chrome](https://www.google.com/chrome/) · [Google Play](https://play.google.com/store/apps/details?id=com.android.chrome)) |
| Firefox | 161.0.1 | 136,2 | [Архив Mozilla](https://archive.mozilla.org/pub/fenix/releases/161.0.1/android/fenix-161.0.1-android-x86_64/) |
| Brave | 1.100.62 | 388,0 | [Релиз Brave для Android](https://github.com/brave/brave-browser/releases/tag/v1.100.62), `BraveMonox64.apk` |
| Яндекс Браузер | 26.11.2.62 | 273,4 | [Google Play](https://play.google.com/store/apps/details?id=com.yandex.browser) через Aurora Store, базовый APK и два установленных split APK с подписью Яндекса |

ARM64-релиз MBrowser 1.3.0 занимает 127,9 МиБ (после 293,4 МиБ в версии 1.1.5). Сборки конкурентов сохраняют базовый срез от 8 декабря 2026 года. Размеры в таблице относятся к файлам, использованным на стенде, включая Trichrome для Chrome. Объём установленного приложения, кэша и загруженных моделей зависит от устройства и сценария. Chrome 145 соответствует версии образа, тогда как стабильная ветка Chrome для Android на дату декабрьского базового среза достигла 158. [Chrome Releases](https://chromereleases.googleblog.com/2026/12/chrome-for-android-update.html)

- **Холодный запуск.** `adb shell am start -W -S` открывает одинаковую локальную страницу через Android Intent. `TotalTime` показывает время до первого отображения Activity. Отдельно замерен интервал от запуска команды на хосте до запроса, который отправляет JavaScript страницы. В него входит задержка ADB. [Метрики запуска Android](https://developer.android.com/topic/performance/issues/launch-time)
- **DOM и Canvas.** 30 измеряемых изменений разметки на 2 400 элементах после 5 разогревочных проходов. Каждый проход изменяет отступы, переписывает часть текста и читает геометрию. Canvas 2D рисует 1 800 прямоугольников на кадр в буфере 720 × 480. После 20 разогревочных кадров оцениваются p95 интервала между `requestAnimationFrame` и доля интервалов строго дольше 25 мс.
- **Память.** PSS — сумма, которую Android сообщает для процессов пакета в `dumpsys meminfo --package` после завершения нагрузки. Это снимок в конкретный момент. Отдельно замеряется состояние при нагрузке вкладками.
- **Данные и сеть.** Cache Storage записывает, читает и проверяет 20 файлов по 1 МиБ. Локальный HTTP-сервер сначала прерывает ответ на 32 КиБ из объявленных 256 КиБ, затем выдаёт полный файл порциями по 32 КиБ с паузой 40 мс. Повтор отправляет тестовая страница. Все страницы нагрузки отдаются с хоста через `adb reverse`.
- **Вкладки и перезапуск.** Страница открывает следующую вкладку по нажатию на ссылку с `target="_blank"`. Каждая тестовая вкладка создаёт 200 элементов и заполняет буфер на 8 МиБ. Счётчик подтверждает, сколько страниц исполнили JavaScript. После записи ключа в `localStorage` тест ждёт пять секунд, останавливает процесс и проверяет чтение ключа при новом запуске. Затем проверяются три возврата из фона через Home.
- **Speedometer 3.1.** Локальная копия BrowserBench из ревизии `1386415`, полный набор подзадач, три итерации в одном запуске. В альбомной ориентации с плотностью 180 dpi всем браузерам задано `width=device-width, initial-scale=1`. Внутреннее окно нагрузки 800 × 600 CSS px. В таблицу включены измерения с видимой страницей и внешней областью просмотра от 850 × 650 CSS px. [Speedometer 3.1](https://www.browserbench.org/Speedometer3.1/)
- **JetStream 3.0.** Локальная копия BrowserBench из ревизии `06785cf`. Во всех браузерах запускались четыре задачи `8bitbench-wasm`, `web-ssr`, `typescript-lib` и `regexp-octane`. Балл рассчитывается по этой выборке. [JetStream 3.0](https://www.browserbench.org/JetStream3.0/)

### Запуск, DOM, отрисовка и память

Все пять браузеров завершили по пять повторов на каждом профиле (MBrowser 1.3.0 измерен 13 декабря 2026 года; Chrome, Firefox, Brave и Яндекс Браузер приведены по базовому замеру от 8 декабря 2026 года). Числа в ячейках — медиана и диапазон `[минимум–максимум]`. Для DOM и Canvas сначала рассчитан p95 внутри каждого прогона. Меньшее значение лучше.

| Android | Браузер | Прогоны | До первого экрана, мс | До сигнала JS, мс | DOM p95, мс | Canvas p95, мс | Интервалы Canvas >25 мс из 180 | PSS, МиБ |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 14 | **MBrowser** | 5/5 | 1077 [944–1898] | 3922 [3625–8250] | 38,0 [34,0–176,0] | 66,7 [66,7–166,7] | 180 [179–180] | 435 [325–455] |
| 14 | Chrome | 5/5 | 1566 [1337–1823] | 3046 [3031–3641] | 31,5 [26,8–50,4] | 33,3 [16,8–33,3] | 10 [4–11] | 391 [382–503] |
| 14 | Firefox | 5/5 | 2673 [2563–3213] | 4079 [3907–4703] | 35,0 [32,0–58,0] | 66,7 [66,7–66,7] | 180 [179–180] | 461 [446–467] |
| 14 | Brave | 5/5 | 1695 [1626–1860] | 3625 [3360–3875] | 52,8 [34,1–76,7] | 16,8 [16,8–33,2] | 9 [3–11] | 444 [439–454] |
| 14 | Яндекс Браузер | 5/5 | 1897 [1610–2002] | 4157 [3797–4250] | 53,8 [49,7–102,3] | 33,4 [33,3–33,4] | 29 [22–36] | 437 [424–440] |
| 17 | **MBrowser** | 5/5 | 800 [642–1063] | 2000 [1875–4719] | 29,0 [26,0–73,0] | 66,7 [66,7–216,7] | 180 [177–180] | 408 [407–439] |
| 17 | Chrome | 5/5 | 1168 [1064–1265] | 2219 [2078–2906] | 32,0 [25,0–55,0] | 66,7 [66,6–66,8] | 180 [180–180] | 470 [371–480] |
| 17 | Firefox | 5/5 | 1821 [1684–2088] | 1985 [1734–2296] | 28,0 [27,0–33,0] | 66,7 [66,7–66,7] | 180 [180–180] | 415 [408–486] |
| 17 | Brave | 5/5 | 1125 [1103–1255] | 2453 [2265–2484] | 38,9 [34,0–45,9] | 66,7 [66,6–66,7] | 180 [180–180] | 228 [223–233] |
| 17 | Яндекс Браузер | 5/5 | 1020 [992–1430] | 1907 [1781–2984] | 42,7 [36,3–122,6] | 66,7 [66,7–83,3] | 179 [178–179] | 492 [468–510] |

MBrowser 1.3.0 показал самую низкую медиану до первого экрана на **обоих** профилях: **1077 мс** на Android 14 (на 489 мс быстрее Chrome) и **800 мс** на Android 17 (на 220 мс быстрее Яндекс Браузера и на 309 мс быстрее MBrowser 1.1.5). На Android 17 время до сигнала JS также снизилось с 2578 до **2000 мс** — быстрее Chrome (2219 мс) и Brave (2453 мс) и в пределах 15–93 мс от Firefox и Яндекс Браузера. После основной нагрузки PSS MBrowser составил **435 МиБ** на Android 14 (меньше, чем у Firefox, Brave и Яндекс Браузера) и **408 МиБ** на Android 17 (меньше, чем у Firefox, Chrome и Яндекс Браузера; меньше только у Brave — 228 МиБ). Диапазоны запуска нескольких браузеров пересекаются.

### Бенчмарки BrowserBench

Чем выше балл, тем лучше. Знак ± обозначает полуширину 95% доверительного интервала, рассчитанного самим Speedometer по трём итерациям. Интервалы этих прогонов пересекаются внутри каждого профиля. Для выборки JetStream выполнен один запуск на браузер и профиль.

| Браузер | Speedometer 3.1 · Android 14 | Speedometer 3.1 · Android 17 | Выборка JetStream 3.0 · Android 14 | Выборка JetStream 3.0 · Android 17 |
| --- | ---: | ---: | ---: | ---: |
| **MBrowser** | 7,55 ± 1,0 | 10,80 ± 3,7 | 35,22 | 48,91 |
| Chrome | 8,73 ± 0,33 | 10,70 ± 2,5 | 38,34 | 46,36 |
| Firefox | 8,98 ± 3,4 | 12,10 ± 3,5 | 40,07 | 49,17 |
| Brave | 8,93 ± 2,2 | 12,00 ± 1,5 | 34,65 | 61,58 |
| Яндекс Браузер | 6,48 ± 2,3 | 9,04 ± 1,8 | 25,65 | 51,28 |

В выборке задач JavaScript и WebAssembly результат MBrowser 1.3.0 на Android 14 вырос более чем вдвое — с 17,33 до **35,22** (выше Brave 34,65 и Яндекс Браузера 25,65). На Android 17 балл составил **48,91**, обойдя Chrome (46,36) и вплотную приблизившись к Firefox (49,17), а доверительные интервалы Speedometer 3.1 у ведущих браузеров пересекаются.

### Стресс-тесты и восстановление

Проверка кэша выполнялась в каждом основном прогоне. Сценарии вкладок и обрыва HTTP выполнены по одному разу на комбинацию браузера и профиля. Число вкладок показывает прохождение цепочки. Android и браузер могли выгружать фоновые страницы по ходу теста.

| Android | Браузер | Целостность 20 МиБ кэша | Обрыв HTTP, первый ответ | Данные с повтора | Вкладки | PSS после вкладок, МиБ | Ключ пережил остановку | Возвраты из фона |
| --- | --- | ---: | --- | ---: | ---: | ---: | --- | --- |
| 14 | **MBrowser** | 5/5 | 32 КиБ без ошибки | 256 КиБ | 20/20 | 576 | Да | 3/3 |
| 14 | Chrome | 5/5 | Ошибка `fetch` | 256 КиБ | 20/20 | 684 | Да | 3/3 |
| 14 | Firefox | 5/5 | 32 КиБ без ошибки | 256 КиБ | 20/20 | 667 | Да | 3/3 |
| 14 | Brave | 5/5 | Ошибка `fetch` | 256 КиБ | 20/20 | 744 | Да | 3/3 |
| 14 | Яндекс Браузер | 5/5 | Ошибка `fetch` | 256 КиБ | 20/20 | 944 | Да | 3/3 |
| 17 | **MBrowser** | 5/5 | 32 КиБ без ошибки | 256 КиБ | 20/20 | 499 | Да | 3/3 |
| 17 | Chrome | 5/5 | Ошибка `fetch` | 256 КиБ | 20/20 | 791 | Да | 3/3 |
| 17 | Firefox | 5/5 | 32 КиБ без ошибки | 256 КиБ | 20/20 | 578 | Да | 3/3 |
| 17 | Brave | 5/5 | Ошибка `fetch` | 256 КиБ | 20/20 | 232 | Да | 3/3 |
| 17 | Яндекс Браузер | 5/5 | Ошибка `fetch` | 256 КиБ | 20/20 | 999 | Да | 3/3 |

В этом сценарии HTTP/1.0 MBrowser и Firefox вернули неполное тело ответа без исключения при чтении через `fetch`. Chrome, Brave и Яндекс Браузер сообщили об ошибке. После повторного запроса все пять браузеров получили и побайтно проверили 256 КиБ. В версии 1.3.0 расход памяти после цепочки из 20 вкладок у MBrowser дополнительно снизился до **576 МиБ** на Android 14 (**лучший** результат среди всех пяти браузеров) и до **499 МиБ** на Android 17 (второй результат после Brave, экономичнее Firefox, Chrome и Яндекс Браузера).

В лёгкой контрольной сцене с одним перемещаемым прямоугольником у MBrowser 1.3.0 p95 составил 33,3 мс на Android 14 и 16,7 мс на Android 17 (против 16,7–16,8 мс в декабрьском базовом срезе). В тяжёлой сцене Canvas на Android 14 у обоих браузеров на GeckoView заметно больше интервалов дольше 25 мс, чем у трёх браузеров на Chromium. На Android 17 показатели p95 тяжёлой сцены почти сравнялись у всех браузеров на уровне 66,7 мс.

### Встроенные проверки MBrowser

Локальный смешанный стресс-тест Rust/JNI проверяет правила блокировки рекламы, очищает метки URL, ищет запись в каталоге бенчмарков моделей и читает статистику кэша. Высокая нагрузка — 240 раундов по 200 операций. Задержки в таблице относятся к целому раунду. На каждом профиле выполнено по одному запуску в release-сборке.

| Android | Операции | Ошибки | Полное время, мс | Среднее, мс | p95, мс | Максимум, мс |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 14 | 48 000 | 0 | 1544 | 6,28 | 17,98 | 43,47 |
| 17 | 48 000 | 0 | 723 | 2,96 | 6,71 | 17,33 |

Тестовый APK прошёл по **7** `@SmallTest` smoke-тестов и **13** `@LargeTest` Compose/device E2E-тестов на каждом профиле. Покрыты старт, миграция хранилища, докачка, запуск локального рантайма, каталог перевода, навигация и вкладки, офлайн-сохранение, чтение локального документа, настройки, перевод речи и экраны ИИ. На хосте прошли **60** тестов Rust командой `cargo test --locked --jobs 2`. [Команды и состав тестов](PASSPORT.md#3-команды-разработки-проверки-и-сборки)

Физические ARM64-устройства, расход батареи, DRM, качество перевода и ответы моделей находятся вне этого замера. Сетевые цифры относятся к локальному HTTP-сценарию. Функции аккаунтов, облачных провайдеров и расширений описаны по источникам из таблицы возможностей. На этапе подготовки ARM64-пакет Яндекс Браузера 26.12.0.205 из RuStore падал на Android 17 в `libndk_translation`. Для сравнения использовалась нативная x86_64-сборка 26.11.2.62 на обоих профилях.

### Источники

- **MBrowser**: [GitHub](https://github.com/Blank12980/MBrowser) · [Релиз v1.3.0](https://github.com/Blank12980/MBrowser/releases/tag/v1.3.0) · [Коммит `6e9ac13`](https://github.com/Blank12980/MBrowser/commit/6e9ac13)
- **Google Chrome**: [Официальный сайт](https://www.google.com/chrome/) · [Google Play](https://play.google.com/store/apps/details?id=com.android.chrome) · [Chrome Releases](https://chromereleases.googleblog.com/2026/12/chrome-for-android-update.html)
- **Mozilla Firefox**: [Официальный сайт](https://www.mozilla.org/firefox/mobile/) · [Google Play](https://play.google.com/store/apps/details?id=org.mozilla.firefox) · [Архив Mozilla (161.0.1 x86_64)](https://archive.mozilla.org/pub/fenix/releases/161.0.1/android/fenix-161.0.1-android-x86_64/)
- **Brave**: [Официальный сайт](https://brave.com/) · [Google Play](https://play.google.com/store/apps/details?id=com.brave.browser) · [Релиз GitHub v1.100.62](https://github.com/brave/brave-browser/releases/tag/v1.100.62)
- **Яндекс Браузер**: [Официальный сайт](https://browser.yandex.ru/) · [Google Play](https://play.google.com/store/apps/details?id=com.yandex.browser)
- **Бенчмарки и методика**: [Speedometer 3.1](https://www.browserbench.org/Speedometer3.1/) · [JetStream 3.0](https://www.browserbench.org/JetStream3.0/) · [Метрики запуска Android](https://developer.android.com/topic/performance/issues/launch-time)

---

## Архитектура

Подробное описание модулей, границ, потоков данных и схем хранения см. в [ARCHITECTURE.md](ARCHITECTURE.md).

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

## Стек технологий

| Слой | Технологии |
| --- | --- |
| **Android UI & State** | Kotlin, Jetpack Compose (`BOM 2026.11.01`), Material 3, StateFlow, WorkManager |
| **Web Engine** | Mozilla GeckoView (`162.0`), встроенное WebExtension (`mbrowser_ext`) |
| **Native Rust Core** | Rust 2021, `jni`, `tokio`, `reqwest` (`rustls` + `socks`), `adblock`, `image`, `zip`, `rar-reader`, `sentencepiece-rs`, Telea FMM (`inpaint.rs`), русская фонетика (`russian_g2p/`) |
| **On-Device LLM** | C++17 JNI-обвязка + `llama.cpp` (`llama-cpp-sys-2 0.1.155`) + `Qwen3.5-0.8B` GGUF (`Q4_K_M`) |
| **OCR, Vision & Translation** | ONNX Runtime (`1.21.1`), LiteRT (`2.4.0`), Tesseract 5 (`4.9.0`), Google ML Kit |
| **Documents** | `pdfbox-android` (`2.0.27.0`), потоковые парсеры EPUB/FB2/MOBI/OPDS/OOXML/ODF/RTF/Markdown |
| **Cloud E2EE Sync (опционально)** | Cloudflare Workers + Workers KV ([workers/sync-gateway](workers/sync-gateway/)), `AES-256-GCM` без разглашения ключей |

---

## Установка

1. Откройте [последний релиз MBrowser](https://github.com/Blank12980/MBrowser/releases/latest).
2. Скачайте подписанный APK `MBrowser-*-arm64-v8a.apk` для устройств Android 8.0+ с архитектурой `arm64-v8a`. Поддерживаются страницы памяти 4 KiB и 16 KiB.
3. *(Рекомендуется)* Проверьте контрольную сумму файла по `SHA256SUMS.txt`:
   ```bash
   sha256sum -c SHA256SUMS.txt
   ```
4. Установите APK на устройство.
5. После первой установки обновления можно проверять, скачивать и устанавливать прямо из **Настройки → Центр обновлений** (с автоматической проверкой подписи SHA-256 по `SHA256SUMS.txt`).
6. *(Опционально)* Модели для полностью офлайн-перевода (`MarianMT ONNX INT8`) и веса офлайн-ассистента (`Qwen3.5-0.8B GGUF`) загружаются по требованию прямо из настроек приложения (**Настройки → Модели ИИ** и **Настройки → Перевод страниц**) или вручную из релиза [`translation-models-v1`](https://github.com/Blank12980/MBrowser/releases/tag/translation-models-v1).

---

## Сборка из исходников

Подробные команды разработки и проверки перечислены в [PASSPORT.md](PASSPORT.md), а процедуры релизной сборки, подписи, проверки 16 KiB и отката — в [DEPLOY.md](DEPLOY.md). История релизов ведётся в [CHANGELOG.md](CHANGELOG.md).

### Предварительные требования
- **JDK 21** и **Gradle Wrapper 9.8.1** из репозитория
- **Android SDK** (`compileSdk 37.2`, `targetSdk 36`, `minSdk 26`, `build-tools 37.0.0`, `CMake 3.22.1`, **NDK `27.2.12479018`**)
- **Rust** (`rustup` + цели `aarch64-linux-android`, при необходимости `x86_64-linux-android` / `armv7-linux-androideabi`)
- На Linux/macOS — [`cargo-ndk`](https://github.com/bbqsrc/cargo-ndk)

### Windows (PowerShell)
```powershell
# Debug APK (по умолчанию arm64-v8a)
powershell -ExecutionPolicy Bypass -File .\build-apk.ps1

# Release APK (с R8-оптимизацией и тестами)
powershell -ExecutionPolicy Bypass -File .\build-apk.ps1 -Abis arm64-v8a -Release
```

### Linux / macOS
```bash
bash build-apk.sh
```

Запуск юнит-тестов Rust вручную:
```bash
cd rust/mbrowser-core && cargo test --locked
```

### Проверки CI и безопасность цепочки поставок

GitHub Actions запускает проверки гигиены репозитория (`repo-hygiene`), линт, тесты и V8-покрытие WebExtension (`webextension-check`, Node 22 + ESLint 10 + `node:test`), тесты Python-утилит моделей и SBOM (`python-tools-check`, `pytest`), изолированную задачу `detekt` (`verifyCodeModularity`, `verifyUiModularity`, `verifyLocalizationParity` и нулевой baseline Detekt по всем 7 Gradle-модулям), а в основном контуре `build` — Rust-тесты, multi-module Android Lint, JVM и Robolectric Compose UI-тесты, контроль покрытия Kover (`minBound(58)` для корня + пороговые правила по каждому из 7 модулей) и инструментальные `@SmallTest` + `@LargeTest` E2E-тесты на эмуляторе API 36. Отдельный workflow [`supply-chain.yml`](.github/workflows/supply-chain.yml) выполняет `cargo-audit`, `cargo-deny`, `npm audit`, генерацию объединённого **CycloneDX 1.5 SBOM** (`cyclonedxBom` + `tools/sbom/merge_sbom.py`) и сканирование `osv-scanner` (см. [SECURITY.md](SECURITY.md)).

Из каталога `android` запустите `./gradlew verifyCodeModularity verifyUiModularity verifyLocalizationParity detekt lintDebug test testDebugUnitTest :koverVerify` (в Windows используйте `.\gradlew.bat`), а для WebExtension в `webextension/` — `npm ci && npm run lint && npm run test:coverage`. Подробный справочник команд находится в [PASSPORT.md](PASSPORT.md).

`security-crypto:1.1.0` служит для чтения формата старых версий. При обновлении приложение переносит данные в хранилище Android Keystore и удаляет старое после записи нового. Подготовка к `targetSdk 37` включает поддержку разрешения `ACCESS_LOCAL_NETWORK` для LAN-адресов, прокси и локальных сервисов на Android 17.

---

## Структура проекта

```text
MBrowser/
├── .github/workflows/
│   ├── build-apk.yml                 # Сборка, Detekt, паритет локализации, Kover, эмулятор и 16 KiB
│   └── supply-chain.yml              # cargo-audit, cargo-deny, npm audit, CycloneDX 1.5 SBOM и osv-scanner
├── android/
│   ├── core/                         # :core:rust, :core:model, :core:data, :core:designsystem
│   ├── engine/                       # :engine:documents и :engine:ml
│   └── app/src/                      # :app (MainActivity, Compose UI, ViewModel-координаторы, GeckoView, C++, тесты)
├── webextension/                     # ESLint 10 и node:test + jsdom тесты для mbrowser_ext
├── workers/sync-gateway/             # Опциональный шаблон Cloudflare Worker + KV для E2EE-синхронизации
├── rust/mbrowser-core/               # Нативное ядро на Rust (libmbrowser_core.so)
│   └── src/                          # AdGuard/uBlock, прокси, кэш/ZIP, FMM-ретушь, G2P, OCR/перевод, AI, JNI
├── tools/
│   ├── sbom/                         # Генератор объединённого CycloneDX 1.5 SBOM и тесты
│   └── translation/                  # Утилиты экспорта и валидации MarianMT ONNX и каталога моделей
├── docs/                             # Ассеты бренда и скриншоты интерфейса
├── README.md                         # Документация на английском (основная)
├── README.ru.md                      # Документация на русском
├── SECURITY.md                       # Модель безопасности, защита агента и политика SBOM
├── ARCHITECTURE.md                   # Архитектура 7 модулей, контракты и схемы хранения
├── CHANGELOG.md                      # История релизов и изменений
├── DEPLOY.md                         # Релизная сборка, подпись, 16 KiB и откат
├── DESIGN.md                         # Спецификация дизайн-системы MBrowser v1.3
├── PASSPORT.md                       # Технический паспорт и команды разработчика
├── build-apk.ps1 / build-apk.sh      # Скрипты кросс-компиляции и сборки APK
└── LICENSE                           # Лицензия Apache-2.0
```

---

## Дизайн-система и атрибуция

- Визуальные токены, контрастность, сетка, навигация и контракты компонентов описаны в [DESIGN.md](DESIGN.md).
- Исходный код распространяется по лицензии [Apache License 2.0](LICENSE).
- В приложении используются сторонние открытые проекты и модели, включая **Mozilla GeckoView**, **llama.cpp**, **adblock-rust**, **ONNX Runtime**, **Tesseract**, **PaddleOCR**, **PDFBox-Android** и чекпоинты **Helsinki-NLP / MarianMT**.
