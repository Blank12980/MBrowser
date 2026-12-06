<div align="center">

<img src="docs/assets/banner.svg" alt="MBrowser — Native Android Browser" width="100%" />

<br />

<h3>Нативный Android-браузер на Kotlin, Rust и GeckoView с приватностью, локальным ИИ, OCR и читалкой</h3>

<p>
  <strong>Русский</strong> · <a href="README.en.md">English</a>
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
  <img src="https://img.shields.io/badge/Engine-GeckoView%20161-FF7139?style=flat-square&logo=firefox&logoColor=white" alt="GeckoView" />
  <img src="https://img.shields.io/badge/Offline%20LLM-llama.cpp%20%2B%20Qwen3.5-155B5D?style=flat-square" alt="llama.cpp" />
  <img src="https://img.shields.io/badge/OCR%20%26%20Translate-ONNX%20%2B%20Tesseract%20%2B%20OpenCV-20231F?style=flat-square" alt="OCR & Translation" />
</p>

<p>
  <a href="https://github.com/Blank12980/MBrowser/releases/latest"><strong>Скачать APK для arm64-v8a</strong></a>
  &nbsp;·&nbsp;
  <a href="https://github.com/Blank12980/MBrowser/releases/tag/translation-models-v1">Пакеты офлайн-перевода</a>
  &nbsp;·&nbsp;
  <a href="DESIGN.md">Дизайн-система</a>
  &nbsp;·&nbsp;
  <a href="ARCHITECTURE.md">Архитектура</a>
  &nbsp;·&nbsp;
  <a href="PASSPORT.md">Техпаспорт</a>
  &nbsp;·&nbsp;
  <a href="DEPLOY.md">Релизы и деплой</a>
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
- **Дизайн-система ([DESIGN.md](DESIGN.md))**: 5 тем (Системная, Светлая, Светлая повышенного контраста WCAG AAA, Тёмная, Тёмная OLED повышенного контраста), 6 акцентных пресетов и ввод произвольного HEX с автоматической проверкой контраста.
- **Профили и вкладки**: раздельные профили с независимыми настройками, коллекции обычных и приватных вкладок, закрепление, сон, заморозка, группы, отмена закрытия («Вернуть»), режим чтения и сворачиваемая с плавными переходами нижняя панель (включая возврат по двойному/тройному тапу или кнопке «Назад»).
- **Центр обновлений (GitHub Releases)**: проверка актуальных и предварительных сборок напрямую через GitHub Releases без телеметрии, подбор APK по ABI устройства, докачка через прокси, автоматическая сверка `SHA256SUMS.txt`, просмотр списка изменений и запуск системного установщика.
- **Резервная копия и перенос**: полный экспорт и импорт данных через системную папку Android (SAF) с поддержкой многогигабайтных моделей перевода/OCR, сессии и cookies GeckoView, автоматическим переписыванием путей между `debug`- и релизной сборкой и шифрованием паролей/API-ключей `SecureVault` паролем (PBKDF2-HMAC-SHA256 + AES-256-GCM).
- **Настраиваемая стартовая страница**: цвет, встроенный или локальный фон, затемнение и отдельная подложка текста.

### Приватность, блокировка рекламы и посайтовый прокси
- **Двойной блокировщик рекламы в Rust** (`adblock` crate): движки **AdGuard** и **uBlock Origin** (включая EasyList RU), пользовательские правила, схлопывание пустых контейнеров после блокировки рекламных слотов и удаление трекинг-меток из URL.
- **Посайтовая маршрутизация SOCKS5 / HTTP**: отдельные правила прокси по доменам, обязательный принудительный прокси для режима **Инкогнито** и проверка маршрута прямо из сведений о сайте.
- **Анти-фингерпринтинг и защита камеры**: генератор анти-фингерпринт JS в Rust, очистка EXIF-метаданных устройства/GPS в JPEG и ISO-BMFF `©xyz` в MP4 с подменой на пресет города, а также встроенный лист камеры.
- **Шифрованное локальное хранилище** паролей и API-ключей с ключом AES-256 в Android Keystore.

### ИИ-ассистент и полностью локальный офлайн-агент
- **Офлайн-агент на устройстве (`llama.cpp` + `Qwen3.5-0.8B` GGUF)**: выполняется локально без интернета, умеет работать с вкладками, историей, офлайн-копиями, поиском по странице, прокруткой, переходами по ссылкам и темой браузера через типизированные команды.
- **Облачные OpenAI-совместимые провайдеры**: встроенные пресеты для **OpenRouter**, **OpenAI**, **Google Gemini**, **Anthropic (OpenAI-compat)**, **DeepSeek**, **Fish Audio** и любых пользовательских endpoint-ов.
- **Гибкая маршрутизация по задачам**: раздельное назначение основной и резервной моделей для перевода текста, перевода изображений, генерации, ассистента, Decision Gate, ASR и TTS.
- **Прозрачная телеметрия ИИ**: сводка расходов и экономии, токены (включая кэшированные), TTFT, скорость, тайминги стадий, инспектор сообщений, вложений, вызовов инструментов и reasoning.

### Перевод страниц, изображений, комиксов и многодвижковый OCR
- **Офлайн-перевод текста и локальный SLM**: модели **MarianMT ONNX INT8** (`en`, `ja`, `ko`, `zh` → `ru` из релиза [translation-models-v1](https://github.com/Blank12980/MBrowser/releases/tag/translation-models-v1)), TFLite (`LiteRT`), ML Kit, локальный SLM-переводчик и облачный LLM с чанкингом и валидацией в Rust.
- **Перевод изображений, манги и комиксов**: оптимальные пайплайны **FastVision** и **Hybrid Atlas VLM** с глоссарием серии (`SeriesGlossaryCache`), автоматической ретушью и перерисовкой текста через **OpenCV** и нарезкой длинных полос без разрыва кадров.
- **Многодвижковый OCR**: **PaddleOCR (ONNX Runtime)**, **Tesseract 5**, **Google ML Kit** (Latin / Chinese / Japanese / Korean) и fallback на **Xiaomi-OCR-0 / Vision AI**.

### Библиотека, документы, книги, комиксы и TTS-озвучка
- **Закладки и архивы**: импорт/экспорт закладок в формате Netscape HTML (папки, теги, заметки), сохранение страниц офлайн, архивация сайта в ZIP и локальный HTTP-сервер для офлайн-просмотра.
- **Встроенные просмотрщики документов**:
  - **PDF** (`pdfbox-android`) с извлечением текста, аннотациями и OCR;
  - **Книги**: `EPUB`, `FB2`, `FB2.ZIP` / `FBZ`, `MOBI`, `PRC`, `AZW`, `AZW3`;
  - **Комиксы**: `CBZ` и `CBR` (распаковка в Rust через `rar-reader`) с цветовыми фильтрами и переводом страниц;
  - **Офис и текст**: `DOCX`, `XLSX`, `PPTX`, `ODT`, `ODS`, `ODP`, `RTF`, `Markdown`, `JSON`, `HTML`, `CSV/TSV` и исходный код с подсветкой.
- **Озвучка книг (TTS)**: фоновый сервис воспроизведения, упреждающая буферизация на несколько минут вперёд, предгенерация глав, таймер сна и опциональная эмоциональная разметка через LLM.

### Контроль памяти, хранилища и 16 KiB Page Size
- **Раздел «Данные и память»**: разбивка хранилища по категориям, точный замер **RAM PSS** отдельно для основного процесса и процессов GeckoView, состояние Java/нативной кучи и выгрузка фоновых вкладок в одно касание (без затрагивания активной, закреплённых, замороженных и приватных вкладок).
- **Оптимизация трафика и кэша в Rust**: промежуточное сжатие изображений WebP/JPEG и посайтовый LRU-кэш с настраиваемыми квотами.
- **Полная поддержка 16 KiB Page Size (Android 15/16)**: выравнивание ELF-сегментов (`-Wl,-z,max-page-size=16384`) для Rust, C++ (`llama.cpp`) и всех нативных библиотек, а также 16 KiB `zipalign` APK.
- **Для разработчиков**: просмотр и экспорт журнала приложения (`TXT`/`JSON`), локальный стресс-тест и самодиагностика среды.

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

## Стек технологий

| Слой | Технологии |
| --- | --- |
| **Android UI & State** | Kotlin, Jetpack Compose (`BOM 2026.11.01`), Material 3, StateFlow, WorkManager |
| **Web Engine** | Mozilla GeckoView (`161.0`), встроенное WebExtension (`mbrowser_ext`) |
| **Native Rust Core** | Rust 2021, `jni`, `tokio`, `reqwest` (`rustls` + `socks`), `adblock`, `image`, `zip`, `rar-reader`, `sentencepiece-rs` |
| **On-Device LLM** | C++17 JNI-обвязка + `llama.cpp` (`llama-cpp-sys-2 0.1.155`) + `Qwen3.5-0.8B` GGUF (`Q4_K_M`) |
| **OCR, Vision & Translation** | ONNX Runtime (`1.21.1`), LiteRT (`2.4.0`), Tesseract 5 (`4.9.0`), OpenCV (`4.12.0`), Google ML Kit |
| **Documents** | `pdfbox-android` (`2.0.27.0`), встроенные парсеры EPUB/FB2/OOXML/ODF/RTF/Markdown |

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

### Проверки CI

GitHub Actions запускает Rust-тесты, Detekt, Android Lint и модульные Android-тесты для PR в `main` и коммитов в `main`. Инструментальные smoke-тесты на эмуляторе API 36 проверяют запуск приложения, миграцию хранилища, loopback HTTP и JNI без загрузки моделей. Workflow публикует debug APK и отчёты, а у release APK проверяет выравнивание 16 KiB.

Из каталога `android` запустите `./gradlew :app:detekt :app:lintDebug :app:testDebugUnitTest`. В Windows используйте `.\gradlew.bat`. Detekt фиксирует существующие нарушения в baseline и останавливает CI при появлении новых.

`security-crypto:1.1.0` служит для чтения формата старых версий. При обновлении приложение переносит данные в хранилище Android Keystore и удаляет старое после записи нового. Переход на `targetSdk 37` требует поддержки разрешения `ACCESS_LOCAL_NETWORK` и проверки LAN-адресов, прокси и локальных сервисов на Android 17.

---

## Структура проекта

```text
MBrowser/
├── .github/workflows/build-apk.yml   # Сборка, анализ кода, тесты на эмуляторе и проверка 16 KiB
├── android/
│   ├── app/src/main/
│   │   ├── assets/                   # Каталоги моделей перевода/OCR, лицензии и WebExtension mbrowser_ext
│   │   ├── cpp/                      # CMake + C++ JNI-мост для llama.cpp (libmbrowser_offline_llm.so)
│   │   ├── java/app/mbrowser/
│   │   │   ├── data/                 # Модели данных, репозиторий, кэш переводов и замер памяти
│   │   │   ├── engine/               # GeckoView, офлайн-агент, OCR, перевод, книги/TTS, прокси, EXIF
│   │   │   ├── rust/                 # JNI-обёртка RustBridge
│   │   │   ├── ui/                   # Экраны Jetpack Compose и дизайн-система MBrowserTheme
│   │   │   └── viewmodel/            # MBrowserViewModel и проекции состояния
│   │   └── res/                      # Ресурсы, иконки, цвета бренда
│   └── app/src/test/                 # Модульные тесты JVM
├── rust/mbrowser-core/               # Нативное ядро на Rust (libmbrowser_core.so)
│   └── src/                          # AdGuard/uBlock, прокси, кэш/ZIP, OCR/перевод, AI-оркестратор, JNI
├── tools/translation/                # Утилиты экспорта и валидации MarianMT ONNX и каталога моделей
├── docs/                             # Ассеты бренда и скриншоты интерфейса
├── ARCHITECTURE.md                   # Архитектура модулей, контракты и схемы хранения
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
- В приложении используются сторонние открытые проекты и модели, включая **Mozilla GeckoView**, **llama.cpp**, **adblock-rust**, **ONNX Runtime**, **Tesseract**, **PaddleOCR**, **OpenCV**, **PDFBox-Android** и чекпоинты **Helsinki-NLP / MarianMT**.
