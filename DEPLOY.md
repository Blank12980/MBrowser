# MBrowser · Релизы, сборка и эксплуатация

Руководство по релизной сборке, верификации 16 KiB-выравнивания, подписи APK, публикации на GitHub Releases, обновлению пакетов моделей, диагностике и процедурам миграции и отката. Команды локальной разработки см. в [PASSPORT.md](PASSPORT.md), архитектуру — в [ARCHITECTURE.md](ARCHITECTURE.md).

---

## 1. Целевая платформа и артефакты релиза

* **Платформа:** Android `8.0+` (`minSdk 26`, `targetSdk 36`, `compileSdk 37.2`).
* **Канал распространения:** [GitHub Releases](https://github.com/Blank12980/MBrowser/releases) (`Blank12980/MBrowser`).
* **Публикуемые артефакты:**
  * подписанный релизный APK для `arm64-v8a`: `MBrowser-v<version>-arm64-v8a.apk` (при необходимости дополнительных ABI — отдельные или мульти-ABI APK с тем же соглашением именования);
  * файл контрольных сумм `SHA256SUMS.txt`, совместимый с парсером [`AppUpdateEngine`](android/core/data/src/main/java/app/mbrowser/engine/AppUpdateEngine.kt) (`<64-hex-sha256>  <filename>`);
  * опциональные пакеты офлайн-моделей перевода (`marian-*-ru`) в теге [`translation-models-v1`](https://github.com/Blank12980/MBrowser/releases/tag/translation-models-v1).
* **CI-артефакты (GitHub Actions):** на каждом push/PR в `main` в [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml) выполняются `repo-hygiene`, `webextension-check` (ESLint 10 + `node:test` + V8-покрытие), `python-tools-check` (`pytest` для `tools/translation/tests` и `tools/sbom/tests`), изолированная джоба `detekt` (`verifyCodeModularity` + `verifyUiModularity` + `verifyLocalizationParity` + `detekt`, `MBrowser-detekt-reports`), собирается `MBrowser-debug-apk` (`arm64-v8a,x86_64`) и публикуется `MBrowser-test-reports` (Android Lint, JVM/Robolectric unit-тесты, отчёты Kover с `minBound(58)` для корня и пороговыми проверками всех 7 модулей и результаты `@SmallTest` + `@LargeTest` на эмуляторе API 36). Дополнительно [`.github/workflows/supply-chain.yml`](.github/workflows/supply-chain.yml) (на push/PR, по расписанию и вручную) запускает `cargo-audit`, `cargo-deny`, `npm audit`, генерацию объединённого **CycloneDX 1.5 SBOM** (`cyclonedxBom` + [`tools/sbom/merge_sbom.py`](tools/sbom/merge_sbom.py)) и сканирование `osv-scanner`.

---

## 2. Переменные среды, Gradle-свойства и секреты

MBrowser — полностью клиентское приложение без собственного бэкенда и не использует runtime-файлы `.env`. Пользовательские API-ключи ИИ-провайдеров и пароли вводятся внутри приложения и шифруются в [`SecureVault`](android/core/data/src/main/java/app/mbrowser/data/SecureVault.kt).

Для сборки и подписи используются:

| Переменная / свойство | Назначение |
| --- | --- |
| `JAVA_HOME` | JDK 21 (в CI: Temurin 21) |
| `ANDROID_HOME` / `ANDROID_SDK_ROOT` | Каталог Android SDK (`platforms;android-37.2`, `build-tools;37.0.0`, `cmake;3.22.1`, `ndk;27.2.12479018`) |
| `ANDROID_NDK_HOME` / `ANDROID_NDK_ROOT` | Путь к NDK `27.2.12479018` для кросс-компиляции Rust |
| `-PmbrowserAbis` | Список ABI для сборки APK (по умолчанию `arm64-v8a`; в CI `arm64-v8a,x86_64`) |
| `-PmbrowserLlamaArchive` | Опциональный путь к локальному `.crate`-архиву `llama-cpp-sys-2-0.1.155` для офлайн-сборки CMake |
| Keystore подписи (`*.keystore`, `*.jks`) | Хранится строго вне репозитория (исключён в `.gitignore`) и никогда не коммитится |

---

## 3. Релизная сборка, проверка 16 KiB и подпись APK

### Шаг 1. Кросс-компиляция Rust и сборка release APK

* **Linux / macOS:**
  ```bash
  export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/27.2.12479018"
  export ANDROID_NDK_ROOT="$ANDROID_NDK_HOME"
  (cd rust/mbrowser-core && cargo test --locked && cargo ndk --platform 26 -t arm64-v8a -o ../../android/app/src/main/jniLibs build --release --locked)
  (cd android && ./gradlew :app:assembleRelease -PmbrowserAbis=arm64-v8a)
  ```
* **Windows (PowerShell):**
  ```powershell
  powershell -ExecutionPolicy Bypass -File .\build-apk.ps1 -Abis arm64-v8a -Release
  ```

Выходной неподписанный артефакт: `android/app/build/outputs/apk/release/app-release-unsigned.apk`.

### Шаг 2. Проверка 16 KiB-выравнивания (APK и ELF)

Перед подписью проверьте `zipalign` с шагом 16 KiB и выравнивание `LOAD`-сегментов во всех нативных `.so` (аналогично шагу CI в [.github/workflows/build-apk.yml](.github/workflows/build-apk.yml)):

```bash
apk="android/app/build/outputs/apk/release/app-release-unsigned.apk"
"$ANDROID_HOME/build-tools/37.0.0/zipalign" -c -P 16 4 "$apk"

unpacked=$(mktemp -d)
unzip -q "$apk" 'lib/*/*.so' -d "$unpacked"
objdump="$ANDROID_HOME/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-objdump"
for library in "$unpacked/lib/arm64-v8a/"*.so; do
  "$objdump" -p "$library" | awk '/^[[:space:]]*LOAD/ { seen=1; sub(/.*\*\*/, "", $0); if ($1 < 14) bad=1 } END { exit !seen || bad }'
done
test -f "$unpacked/lib/arm64-v8a/libmbrowser_core.so"
test -f "$unpacked/lib/arm64-v8a/libmbrowser_offline_llm.so"
rm -rf "$unpacked"
```

### Шаг 3. Подпись APK и генерация `SHA256SUMS.txt`

```bash
"$ANDROID_HOME/build-tools/37.0.0/apksigner" sign \
  --ks /path/to/mbrowser-release.jks \
  --ks-key-alias <key-alias> \
  --out MBrowser-v1.3.0-arm64-v8a.apk \
  android/app/build/outputs/apk/release/app-release-unsigned.apk

"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --verbose MBrowser-v1.3.0-arm64-v8a.apk
sha256sum MBrowser-v1.3.0-arm64-v8a.apk > SHA256SUMS.txt
```

На Windows для подсчёта хэша можно использовать `Get-FileHash -Algorithm SHA256`, записав результат в `SHA256SUMS.txt` в формате `<lowercase-hex>  MBrowser-v<version>-arm64-v8a.apk` (кодировка UTF-8 без BOM).

---

## 4. Порядок выпуска релиза (Rollout)

1. Обновите `versionCode` (монотонно возрастающее целое) и `versionName` (SemVer) в [android/app/build.gradle.kts](android/app/build.gradle.kts).
2. Перенесите записи из `## [Unreleased]` в новый версионный заголовок с датой в [CHANGELOG.md](CHANGELOG.md).
3. Выполните полный набор локальных проверок: `cargo test --locked`, `npm run lint && npm run test:coverage` (в `webextension/`), `python -m pytest tools/translation/tests tools/sbom/tests -v`, `./gradlew verifyCodeModularity verifyUiModularity verifyLocalizationParity detekt lintDebug test testDebugUnitTest :koverVerify :core:rust:koverVerify :core:model:koverVerify :core:data:koverVerifyDebug :core:designsystem:koverVerifyDebug :engine:documents:koverVerifyDebug :engine:ml:koverVerifyDebug :app:koverVerifyDebug cyclonedxBom :app:assembleDebugAndroidTest` (в `android/`), при наличии эмулятора/устройства — `:app:connectedDebugAndroidTest` (`SmallTest` и `LargeTest`), а также проверку чистоты Git-индекса (`git ls-files`) от локальных служебных файлов.
4. Убедитесь, что CI (`repo-hygiene`, `webextension-check`, `python-tools-check`, `detekt`, `build` в [`build-apk.yml`](.github/workflows/build-apk.yml) и `rust-audit`, `node-audit`, `sbom-and-osv` в [`supply-chain.yml`](.github/workflows/supply-chain.yml)) в GitHub Actions для целевого коммита на `main` прошёл успешно.
5. Соберите release APK, проверьте 16 KiB-выравнивание, подпишите APK и сгенерируйте `SHA256SUMS.txt`.
6. Создайте аннотированный тег `vX.Y.Z` и опубликуйте GitHub Release с прикреплёнными `MBrowser-vX.Y.Z-arm64-v8a.apk`, `SHA256SUMS.txt` и текстом изменений (для тестовых сборок обязательно включайте флаг **Pre-release**, чтобы стабильный канал [`AppUpdateEngine`](android/core/data/src/main/java/app/mbrowser/engine/AppUpdateEngine.kt) не предлагал их по умолчанию).

---

## 5. Подготовка пакетов офлайн-моделей (опционально)

Скрипты в `tools/translation/` запускаются только при обновлении каталога моделей:
* `tools/translation/export_marian.py` — выгрузка зафиксированных ревизий MarianMT и динамическое INT8-квантование ONNX;
* `tools/translation/verify_marian.py` — проверка целостности пакетов и контрольный прогон перевода для `en`, `ja`, `ko`, `zh`;
* `tools/translation/generate_catalog.py` — регенерация метаданных моделей в `android/app/src/main/assets/`.

---

Пакеты речевого перевода устанавливаются отдельно от APK. В [каталоге](android/app/src/main/assets/translation-models.json) зафиксированы имена, размеры и SHA‑256. Для SenseVoice и Piper поддерживаются исходные архивы TAR.BZ2 из релизов sherpa-onnx и ZIP с указанными файлами в корне. Для Silero используется отдельный файл при скачивании или ZIP при импорте. При смене весов обновите ревизию и контрольные суммы, проверьте условия распространения каждой модели и голосов. Генератор каталога сохраняет записи `speech` при обновлении MarianMT.

## 6. Проверки здоровья, диагностика и smoke-тесты

* **Автоматические smoke-тесты (Android API 36 в CI):** выполняются с фильтром `androidx.test.filters.SmallTest` и покрывают [`BrowserStartupTest`](android/app/src/androidTest/java/app/mbrowser/BrowserStartupTest.kt), [`SecureVaultDeviceTest`](android/app/src/androidTest/java/app/mbrowser/data/SecureVaultDeviceTest.kt), [`HttpFileTransferDeviceTest`](android/app/src/androidTest/java/app/mbrowser/engine/HttpFileTransferDeviceTest.kt), [`OfflineAgentDeviceTest`](android/app/src/androidTest/java/app/mbrowser/engine/agent/OfflineAgentDeviceTest.kt) и [`TranslationModelSmokeTest`](android/app/src/androidTest/java/app/mbrowser/engine/translation/TranslationModelSmokeTest.kt) без загрузки весов моделей.
* **Встроенная диагностика в приложении:** экран **Настройки → Для разработчиков** позволяет просмотреть и экспортировать журнал приложения (`TXT`/`JSON`), запустить локальный стресс-тест и самодиагностику среды; **Настройки → Данные и память** отображает фактическое распределение хранилища и RAM PSS.
* **Проверка Центра обновлений:** после публикации релиза откройте **Настройки → Центр обновлений** на устройстве с предыдущей версией и проверьте обнаружение тега, загрузку APK и прохождение сверки SHA-256.

---

## 7. Миграции, резервное копирование и откат

* **Автоматическая миграция `SecureVault`:** при обновлении со старых версий [`SecureVault`](android/core/data/src/main/java/app/mbrowser/data/SecureVault.kt) автоматически переносит секреты из `EncryptedSharedPreferences` (`mbrowser_secure_vault`) в `noBackupFilesDir/mbrowser_vault_v1` под ключом Android Keystore и удаляет старый файл только после успешной верифицированной записи.
* **Резервное копирование и перенос данных:** перед рискованными обновлениями или сменой ветки сборки (`debug` ↔ `release`) пользователи создают полный экспорт в системную папку (SAF) через **Настройки → Резервная копия и перенос**. При импорте `DataBackupEngine` автоматически переписывает пути пакета и применяет staged-восстановление при следующем холодном старте.
* **Процедура отката релиза:**
  * *На стороне распространения:* при обнаружении регрессии немедленно переведите проблемный GitHub Release в статус Draft/Pre-release (или удалите повреждённый ассет) и выпустите исправленный патч с более высоким `versionCode` и тегом `vX.Y.(Z+1)`.
  * *На устройстве пользователя:* Android запрещает установку APK с меньшим `versionCode` поверх установленного; для возврата к более ранней версии необходимо предварительно сделать резервную копию через SAF, удалить текущую сборку, установить предыдущий подписанный APK и восстановить копию при запуске.

---

## 8. Опциональный self-hosted E2EE Sync Gateway (`workers/sync-gateway`)

Для межустройственной E2EE-синхронизации без хранения расшифрованных данных на сервере используйте шаблон [`workers/sync-gateway/`](workers/sync-gateway/):

1. Установите зависимости в `workers/sync-gateway` (`npm install wrangler`).
2. **Хранилище:**
   - *KV-fallback (по умолчанию):* создайте KV-пространство (`npx wrangler kv namespace create SYNC_VAULT`) и пропишите полученный `id` в [`wrangler.jsonc`](workers/sync-gateway/wrangler.jsonc).
   - *Durable Object (рекомендуется для строгого атомарного CAS между PoP):* раскомментируйте секции `durable_objects` (`SYNC_SLOT_DO` → класс `SyncSlotObject`) и `migrations` (`new_sqlite_classes: ["SyncSlotObject"]`) в [`wrangler.jsonc`](workers/sync-gateway/wrangler.jsonc). При наличии биндинга `SYNC_SLOT_DO` все запросы `/v1/sync/:slotId` автоматически обслуживаются через `SyncSlotObject` вместо `SYNC_VAULT` KV.
3. Задайте секретный токен доступа через Wrangler secret (никогда не записывайте токен в `wrangler.jsonc` или код): `npx wrangler secret put SYNC_BEARER_TOKEN`.
4. Опубликуйте Worker командой `npx wrangler deploy` и укажите выданную конечную точку, идентификатор слота, `SYNC_BEARER_TOKEN` и локальный пароль шифрования в **Настройки → Резервная копия и перенос**.

Актуальные джобы CI: [`build-apk.yml`](.github/workflows/build-apk.yml) (`repo-hygiene`, `webextension-check`, `python-tools-check`, `detekt`, `build`) и [`supply-chain.yml`](.github/workflows/supply-chain.yml) (`rust-audit`, `node-audit`, `sbom-and-osv`).
