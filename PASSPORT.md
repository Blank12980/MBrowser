# MBrowser · Технический паспорт проекта

Технический справочник для быстрого онбординга разработчиков и автоматизации проверок. Пользовательское описание находится в [README.md](README.md) ([English](README.en.md)), архитектура — в [ARCHITECTURE.md](ARCHITECTURE.md), дизайн-система — в [DESIGN.md](DESIGN.md), сборка релизов и эксплуатация — в [DEPLOY.md](DEPLOY.md).

---

## 1. Стек технологий и версии

| Компонент | Версия / конфигурация | Источник |
| --- | --- | --- |
| **Android Gradle Plugin (AGP)** | `9.5.3` | [android/build.gradle.kts](android/build.gradle.kts) |
| **Kotlin + Compose / Serialization** | `2.4.21` | [android/build.gradle.kts](android/build.gradle.kts) |
| **Gradle Wrapper** | `9.8.1` | [android/gradle/wrapper/gradle-wrapper.properties](android/gradle/wrapper/gradle-wrapper.properties) |
| **JDK / Bytecode target** | JDK `21` (CI, Temurin) / `JVM_17` (`sourceCompatibility` и `targetCompatibility`) | [.github/workflows/build-apk.yml](.github/workflows/build-apk.yml), [android/app/build.gradle.kts](android/app/build.gradle.kts) |
| **Android SDK / NDK / CMake** | `compileSdk 37` (`minorApiLevel = 2`, `platforms;android-37.2`), `targetSdk 36`, `minSdk 26`, `build-tools 37.0.0`, NDK `27.2.12479018`, CMake `3.22.1` | [android/app/build.gradle.kts](android/app/build.gradle.kts), [.github/workflows/build-apk.yml](.github/workflows/build-apk.yml) |
| **Jetpack Compose BOM** | `2026.11.01` (Material 3, Icons Extended, Activity Compose `1.9.3`, Lifecycle `2.8.6`) | [android/app/build.gradle.kts](android/app/build.gradle.kts) |
| **Mozilla GeckoView** | `161.0.20261118180411` + встроенный WebExtension `mbrowser-core@mbrowser.app` (`1.3.3`) | [android/app/build.gradle.kts](android/app/build.gradle.kts), [manifest.json](android/app/src/main/assets/extensions/mbrowser_ext/manifest.json) |
| **Rust Core (`mbrowser-core`)** | Rust `edition = "2021"`, `libmbrowser_core.so` (`cdylib` + `rlib`), `cargo-ndk 4.1.2` (Linux/macOS/CI); ключевые крейты: `jni 0.21`, `tokio 1.42`, `reqwest 0.12`, `adblock 0.13`, `image 0.25`, `zip 2.2`, `sentencepiece-rs 0.2.2`, `rar-reader 0.1.0` | [Cargo.toml](rust/mbrowser-core/Cargo.toml), [Cargo.lock](rust/mbrowser-core/Cargo.lock) |
| **Native C++ LLM (`mbrowser_offline_llm`)** | C++17 (`libmbrowser_offline_llm.so`), `llama.cpp` из архива `llama-cpp-sys-2 0.1.155` с проверкой SHA-256 | [CMakeLists.txt](android/app/src/main/cpp/CMakeLists.txt) |
| **On-device ML / OCR / Документы** | `onnxruntime-android 1.21.1`, `litert 2.4.0`, `tesseract4android 4.9.0`, `opencv 4.12.0`, ML Kit (`translate 17.0.3`, `language-id 17.0.6`, `text-recognition* 16.0.1`), `pdfbox-android 2.0.27.0`, `zxing:core 3.5.3` | [android/app/build.gradle.kts](android/app/build.gradle.kts) |
| **Фоновые задачи, сериализация, хранилище** | `work-runtime-ktx 2.9.1`, `kotlinx-serialization-json 1.7.3`, `kotlinx-coroutines-android 1.9.0`, `exifinterface 1.3.7`, `profileinstaller 1.4.1`, `security-crypto 1.1.0` (только миграция старого vault) | [android/app/build.gradle.kts](android/app/build.gradle.kts), [SecureVault.kt](android/app/src/main/java/app/mbrowser/data/SecureVault.kt) |
| **Линтеры и тесты** | Detekt `2.0.0-alpha.7` (baseline), Android Lint, `junit 4.13.2`, `androidx.test:runner 1.6.2` | [android/build.gradle.kts](android/build.gradle.kts), [detekt.yml](android/config/detekt.yml) |
| **Утилиты подготовки моделей** | Python 3 (`tools/translation/`: `export_marian.py`, `verify_marian.py`, `generate_catalog.py`) | [tools/translation/export_marian.py](tools/translation/export_marian.py) |

Текущая версия приложения в коде: `versionCode = 5`, `versionName = "1.1.2"`, `applicationId = "app.mbrowser"` (в `debug`-сборке добавляется суффикс `.debug`).

---

## 2. Карта директорий и точки входа

```text
MBrowser/
├── .github/workflows/build-apk.yml          # CI: repo-hygiene, Rust, Detekt, Lint, unit/emulator тесты, 16 KiB
├── android/
│   ├── build.gradle.kts / settings.gradle.kts / gradle.properties
│   ├── config/detekt.yml & detekt-baseline.xml
│   └── app/
│       ├── build.gradle.kts & proguard-rules.pro
│       └── src/
│           ├── main/
│           │   ├── AndroidManifest.xml
│           │   ├── assets/                  # translation-models.json, словари, лицензии, mbrowser_ext/
│           │   ├── cpp/                     # CMakeLists.txt + offline_llm.cpp (JNI к llama.cpp)
│           │   ├── java/app/mbrowser/
│           │   │   ├── MainActivity.kt      # Точка входа Android, VIEW intents, staged restore
│           │   │   ├── data/                # MBrowserRepository, SecureVault, Models, DataMemory
│           │   │   ├── engine/              # GeckoView, Update Center, Backup, Proxy, PDF/Docs, agent/, book/, ocr/, translation/
│           │   │   ├── rust/RustBridge.kt   # JNI-объявления к libmbrowser_core.so
│           │   │   ├── ui/                  # MBrowserRootScreen, screens/, theme/
│           │   │   └── viewmodel/           # MBrowserViewModel, UiProjections, ChromeVisibilityPolicy
│           │   └── res/
│           ├── test/java/app/mbrowser/      # JVM unit-тесты
│           └── androidTest/java/app/mbrowser/ # Инструментальные тесты (SmallTest smoke и др.)
├── rust/mbrowser-core/
│   ├── .cargo/config.toml                   # 16 KiB ELF alignment для 64-bit Android
│   ├── Cargo.toml & Cargo.lock
│   └── src/                                 # lib.rs, jni_bridge.rs, proxy_and_adblock.rs, cache_and_archive.rs,
│                                            # bookmarks_and_privacy.rs, ai_orchestrator.rs, agent_turn.rs,
│                                            # translation_core.rs, translation_document.rs, comic_archive.rs
├── tools/translation/                       # Скрипты экспорта/проверки MarianMT ONNX и каталога моделей
├── docs/                                    # Логотип, баннер и скриншоты интерфейса
├── build-apk.ps1 / build-apk.sh             # Сборка Rust + Android APK
├── DESIGN.md                                # Дизайн-система MBrowser v1.3
├── ARCHITECTURE.md                          # Архитектура, границы, контракты, схемы хранения
├── DEPLOY.md                                # Релизы, подпись, 16 KiB-верификация, миграции и откат
└── CHANGELOG.md                             # История изменений
```

Ключевые точки входа:
* **Android UI & Lifecycle:** [`MainActivity`](android/app/src/main/java/app/mbrowser/MainActivity.kt) — применяет отложенное восстановление резервной копии до старта движка, поднимает Compose UI и пробрасывает `http`/`https` и `content` `VIEW`-интенты.
* **Состояние и команды:** [`MBrowserViewModel`](android/app/src/main/java/app/mbrowser/viewmodel/MBrowserViewModel.kt) и [`UiProjections`](android/app/src/main/java/app/mbrowser/viewmodel/UiProjections.kt).
* **Веб-движок:** [`MBrowserGeckoEngine`](android/app/src/main/java/app/mbrowser/engine/MBrowserGeckoEngine.kt) + WebExtension `mbrowser_ext` (`manifest.json`, `background.js`, `content.js`).
* **JNI-мост Rust:** [`RustBridge`](android/app/src/main/java/app/mbrowser/rust/RustBridge.kt) ↔ [`jni_bridge.rs`](rust/mbrowser-core/src/jni_bridge.rs) + [`lib.rs`](rust/mbrowser-core/src/lib.rs).
* **JNI-мост офлайн-LLM:** [`OfflineAgent`](android/app/src/main/java/app/mbrowser/engine/agent/OfflineAgent.kt) ↔ [`offline_llm.cpp`](android/app/src/main/cpp/offline_llm.cpp).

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

### Проверки и тесты Rust (`rust/mbrowser-core`)

```bash
cd rust/mbrowser-core
cargo check --locked
cargo test --locked
cargo test --locked <test_name>   # точечный запуск теста
```

Кросс-компиляция `libmbrowser_core.so` в `android/app/src/main/jniLibs` (Linux / macOS / CI):
```bash
cd rust/mbrowser-core
cargo ndk --platform 26 -t arm64-v8a -t x86_64 -o ../../android/app/src/main/jniLibs build --release --locked
```

### Проверки, линтинг и тесты Android (`android/`)

На Windows вместо `./gradlew` используйте `.\gradlew.bat`.

* **Статический анализ (Detekt + Android Lint) и JVM unit-тесты:**
  ```bash
  cd android
  ./gradlew :app:detekt :app:lintDebug :app:testDebugUnitTest -PmbrowserAbis=arm64-v8a,x86_64 --continue
  ```
* **Точечный запуск JVM unit-теста:**
  ```bash
  cd android
  ./gradlew :app:testDebugUnitTest --tests "app.mbrowser.engine.DataBackupEngineTest"
  ```
* **Сборка Debug, AndroidTest и Release APK:**
  ```bash
  cd android
  ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease -PmbrowserAbis=arm64-v8a,x86_64
  ```
* **Инструментальные smoke-тесты (`SmallTest`) на эмуляторе/устройстве:**
  ```bash
  cd android
  ./gradlew :app:connectedDebugAndroidTest -PmbrowserAbis=arm64-v8a,x86_64 -Pandroid.testInstrumentationRunnerArguments.annotation=androidx.test.filters.SmallTest
  ```

### Gradle-свойства и локальные отличия от CI

* `-PmbrowserAbis=...` — список ABI через запятую (по умолчанию `arm64-v8a`).
* `-PmbrowserLlamaArchive=<path>` — путь к локальному архиву `llama-cpp-sys-2-0.1.155.crate` (для офлайн-сборки CMake без загрузки с `crates.io`; контрольная сумма SHA-256 всё равно проверяется).
* **Отличия `build-apk.ps1` от CI:** `build-apk.ps1` не требует `cargo-ndk` (задаёт `CARGO_TARGET_*_LINKER` и `CC_*`/`AR_*` напрямую на NDK `27.2.12479018`), по умолчанию собирает только `arm64-v8a`, запускает Gradle с `--no-daemon` и отключает системный прокси Gradle (`-Dhttp.nonProxyHosts=*`), если не передан флаг `-UseGradleProxy`. В CI дополнительно выполняются `detekt`, `lintDebug`, smoke-тесты на эмуляторе API 36, проверка выравнивания 16 KiB и проверка гигиены Git-индекса (`repo-hygiene`).

---

## 4. Соглашения по коду и качеству

* **Стиль Kotlin и ресурсы:** `kotlin.code.style=official`, `android.nonTransitiveRClass=true` ([android/gradle.properties](android/gradle.properties)).
* **Detekt:** конфиг [detekt.yml](android/config/detekt.yml) и baseline [detekt-baseline.xml](android/config/detekt-baseline.xml); `@Composable`-функции освобождены от правила `FunctionNaming`. Новые нарушения блокируют CI — не расширяйте baseline без крайней необходимости и не подавляйте проверки без обоснования.
* **Дизайн-система UI:** все экраны Compose обязаны использовать токены, отступы, контрастность WCAG и контракты компонентов из [DESIGN.md](DESIGN.md).
* **Безопасность и хранение секретов:** пароли и API-ключи хранятся только в [`SecureVault`](android/app/src/main/java/app/mbrowser/data/SecureVault.kt) (Android Keystore AES-256-GCM) с атомарной записью (`AtomicFile` + `fd.sync()`); файлы настроек профилей и сессий также записываются атомарно.
* **16 KiB Page Size:** все 64-битные нативные библиотеки обязаны собираться с выравниванием ELF-сегментов `-Wl,-z,max-page-size=16384` ([.cargo/config.toml](rust/mbrowser-core/.cargo/config.toml) и [CMakeLists.txt](android/app/src/main/cpp/CMakeLists.txt)).
* **R8 full-mode:** при добавлении зависимостей с рефлексией (Room, WorkManager, ML Kit, SnakeYAML, JNI-классы) обновляйте правила в [proguard-rules.pro](android/app/proguard-rules.pro) и проверяйте `:app:assembleRelease`.
* **Приватность:** нулевая телеметрия; никаких фоновых аналитических SDK или несогласованных сетевых вызовов.
