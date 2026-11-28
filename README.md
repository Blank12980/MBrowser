# MBrowser — Native Android Browser (Kotlin + Rust + GeckoView)

Нативный Android-браузер **MBrowser**, построенный на **Kotlin (Jetpack Compose + Mozilla GeckoView без телеметрии)** и **Rust (`rust/mbrowser-core` через JNI)** в дизайн-системе **Apple HIG + minimalist-skill**.

## Ключевые модули
- `rust/mbrowser-core/src/proxy_and_adblock.rs` — движки AdGuard + uBlock Origin, посайтовая изоляция SOCKS5/HTTP, принудительный прокси Инкогнито, очистка трекинг-параметров URL.
- `rust/mbrowser-core/src/cache_and_archive.rs` — промежуточное сжатие WebP/JPEG, посайтовый LRU-кэш с квотами, фоновая архивация страниц в ZIP.
- `rust/mbrowser-core/src/ai_orchestrator.rs` — параллельный пул Tokio, чанкинг 25–30к символов, Decision Model оптимизация, 3 режима перевода, точечный перевод фото и текста, ASR/TTS, браузерный агент и полная телеметрия логов.
- `rust/mbrowser-core/src/bookmarks_and_privacy.rs` — Netscape HTML импорт/экспорт закладок с папками/тегами/заметками, генератор анти-фингерпринт JS.
- `android/app/src/main/assets/extensions/mbrowser_ext/` — встроенное WebExtension для проксирования всех соединений сайта, фильтрации заголовков/куки и DOM-перевода.
- `android/app/src/main/java/app/mbrowser/` — Jetpack Compose UI, GeckoView движок, WorkManager архивация, возобновляемые загрузки, шифрованный менеджер паролей.

## Сборка
На Windows (PowerShell):
```powershell
.\build-apk.ps1
```
На Linux / macOS:
```bash
chmod +x build-apk.sh && ./build-apk.sh
```
