#!/usr/bin/env python3
"""Build MBrowser reference Rust WASM plugins and package them as .mbplugin ZIP bundles."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import pathlib
import subprocess
import tempfile
import zipfile
from typing import Any

PLUGINS = [
    ("privacy-shield", "privacy_shield.wasm", "app.mbrowser.plugin.privacy-shield"),
    ("page-studio", "page_studio.wasm", "app.mbrowser.plugin.page-studio"),
    ("ai-reader-copilot", "ai_reader_copilot.wasm", "app.mbrowser.plugin.ai-reader-copilot"),
    ("ai-gateway-router", "ai_gateway_router.wasm", "app.mbrowser.plugin.ai-gateway-router"),
]

FIXED_ZIP_TIME = (2026, 1, 1, 0, 0, 0)
WASM_MAGIC = b"\x00asm\x01\x00\x00\x00"
MIN_WASM_BYTES = len(WASM_MAGIC)
MAX_WASM_BYTES = 16 * 1024 * 1024


def validate_wasm_bytes(wasm_bytes: bytes, label: str = "?") -> None:
    if len(wasm_bytes) < MIN_WASM_BYTES or len(wasm_bytes) > MAX_WASM_BYTES:
        raise ValueError(
            f"Invalid WASM size ({len(wasm_bytes)} bytes) for plugin {label}; "
            f"expected {MIN_WASM_BYTES}..{MAX_WASM_BYTES}"
        )
    if not wasm_bytes.startswith(WASM_MAGIC):
        raise ValueError(f"Invalid WASM header for plugin {label}")


def _asset_file_path(repo_root: pathlib.Path, out_dir: pathlib.Path, file_name: str) -> str:
    assets_root = (repo_root / "android" / "app" / "src" / "main" / "assets").resolve()
    resolved_out = out_dir.resolve()
    if resolved_out.is_relative_to(assets_root):
        return (resolved_out / file_name).relative_to(assets_root).as_posix()
    return file_name


def sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def build_manifest_dict(crate_name: str, plugin_id: str) -> dict[str, Any]:
    if crate_name == "privacy-shield":
        return {
            "id": plugin_id,
            "name": "Privacy Shield",
            "version": "1.0.0",
            "apiVersion": 2,
            "author": "MBrowser Team",
            "description": "Custom domain blocker/allowlist, extra tracking parameter stripper, header sanitizer, proxy override rule, and declarative DoNotTrack policy.",
            "descriptionRu": "Собственный блок-лист и белый список доменов, очистка лишних трекер-параметров, фильтрация заголовков, правило прокси и политика DoNotTrack.",
            "homepage": "https://github.com/Blank12980/MBrowser",
            "minMbrowserVersion": "1.4.4",
            "defaultPriority": 50,
            "capabilities": [
                "network.intercept",
                "network.headers",
                "proxy.override",
                "adblock.override",
                "fingerprint.override",
                "ui.menu",
                "ui.settings",
                "storage.kv",
            ],
            "hooks": [
                "before_request",
                "response_headers",
                "resolve_proxy",
                "adblock_check",
                "clean_url",
                "fingerprint_policy",
                "ui_render",
                "ui_action",
                "settings_changed",
            ],
            "settingsSchema": [
                {"key": "blocked_domains", "label": "Blocked domains", "labelRu": "Блокируемые домены",
                 "description": "Comma-separated domains to block at network and AdBlock level.",
                 "descriptionRu": "Домены через запятую для блокировки на уровне сети и AdBlock.",
                 "kind": "multiline_text", "defaultValue": "telemetry.example, tracker.local.test"},
                {"key": "allow_domains", "label": "Allowlisted domains", "labelRu": "Белый список доменов",
                 "description": "Domains exempt from AdBlock checks.",
                 "descriptionRu": "Домены-исключения из проверок AdBlock.",
                 "kind": "text", "defaultValue": ""},
                {"key": "extra_tracking_params", "label": "Extra tracking query params",
                 "labelRu": "Дополнительные трекинг-параметры",
                 "description": "Stripped from cleaned URLs (comma-separated).",
                 "descriptionRu": "Удаляются при очистке ссылок (через запятую).",
                 "kind": "text", "defaultValue": "ref_id, trk, share_id"},
                {"key": "strip_server_headers", "label": "Strip Server / X-Powered-By headers",
                 "labelRu": "Удалять заголовки Server и X-Powered-By",
                 "description": "Removes fingerprinting response headers.",
                 "descriptionRu": "Скрывает заголовки сервера в ответах.",
                 "kind": "toggle", "defaultValue": True},
                {"key": "force_do_not_track", "label": "Force navigator.doNotTrack = '1'",
                 "labelRu": "Принудительно включать navigator.doNotTrack",
                 "description": "Uses the declarative fingerprint policy without arbitrary JS.",
                 "descriptionRu": "Использует декларативную политику без произвольного JS.",
                 "kind": "toggle", "defaultValue": True},
                {"key": "proxy_rule_domain", "label": "Custom proxy domain", "labelRu": "Домен для правила прокси",
                 "description": "Optional domain pattern routed through proxy URI below.",
                 "descriptionRu": "Необязательный шаблон домена для перенаправления через прокси ниже.",
                 "kind": "text", "defaultValue": ""},
                {"key": "proxy_rule_uri", "label": "Custom proxy URI", "labelRu": "URI прокси",
                 "description": "e.g. socks5h://127.0.0.1:9050",
                 "descriptionRu": "Например: socks5h://127.0.0.1:9050",
                 "kind": "text", "defaultValue": ""},
                {"key": "reset_stats", "label": "Reset counters", "labelRu": "Сбросить счётчики",
                 "description": "Clears blocked and cleaned URL counters.",
                 "descriptionRu": "Обнуляет статистику блокировок и очисток URL.",
                 "kind": "action_button", "defaultValue": "reset_stats"},
            ],
            "memoryLimitMb": 8,
            "fuelLimit": 2000000,
        }
    if crate_name == "page-studio":
        return {
            "id": plugin_id,
            "name": "Page Studio",
            "version": "1.0.0",
            "apiVersion": 2,
            "author": "MBrowser Team",
            "description": "Omnibox bang shortcuts (!rs, !gh, !w), reading-comfort focus CSS, Start-Page widget, menu actions, and optional accent theme override.",
            "descriptionRu": "Быстрые команды в адресной строке (!rs, !gh, !w), фокус-CSS для чтения, виджет на стартовой, пункты меню и опциональный акцент темы.",
            "homepage": "https://github.com/Blank12980/MBrowser",
            "minMbrowserVersion": "1.4.4",
            "defaultPriority": 80,
            "capabilities": [
                "navigation.intercept",
                "dom.write",
                "tabs.read",
                "tabs.write",
                "ui.menu",
                "ui.settings",
                "ui.theme",
                "ui.widgets",
                "settings.write",
                "storage.kv",
            ],
            "hooks": [
                "before_navigate",
                "page_event",
                "tab_event",
                "ui_render",
                "ui_action",
                "settings_changed",
            ],
            "settingsSchema": [
                {"key": "enable_bangs", "label": "Enable omnibox !bang shortcuts",
                 "labelRu": "Включить команды !bang в адресной строке",
                 "description": "Supports !rs, !gh, !w, and custom bang below.",
                 "descriptionRu": "Поддерживает !rs, !gh, !w и пользовательскую команду ниже.",
                 "kind": "toggle", "defaultValue": True},
                {"key": "auto_focus_css", "label": "Auto-apply reading focus CSS",
                 "labelRu": "Автоматически применять фокус-CSS",
                 "description": "Applies narrow comfortable reading width on loaded pages.",
                 "descriptionRu": "Ограничивает ширину колонки для комфортного чтения.",
                 "kind": "toggle", "defaultValue": False},
                {"key": "custom_bang", "label": "Custom bang keyword", "labelRu": "Пользовательская команда",
                 "description": "Example: !mdn", "descriptionRu": "Например: !mdn",
                 "kind": "text", "defaultValue": "!mdn"},
                {"key": "custom_bang_url", "label": "Custom bang URL template", "labelRu": "Шаблон URL команды",
                 "description": "Use {query} placeholder.", "descriptionRu": "Используйте подстановку {query}.",
                 "kind": "text", "defaultValue": "https://developer.mozilla.org/en-US/search?q={query}"},
                {"key": "accent_override", "label": "Theme accent override (HEX)", "labelRu": "Акцент темы (HEX)",
                 "description": "Leave empty to keep browser theme accent (e.g. #2B6E5C).",
                 "descriptionRu": "Оставьте пустым для стандартного акцента (напр. #2B6E5C).",
                 "kind": "text", "defaultValue": ""},
            ],
            "memoryLimitMb": 8,
            "fuelLimit": 2000000,
        }
    if crate_name == "ai-reader-copilot":
        return {
            "id": plugin_id,
            "name": "AI & Reader Copilot",
            "version": "1.0.0",
            "apiVersion": 2,
            "author": "MBrowser Team",
            "description": "Adds custom AI system instructions, exposes a text analyzer AI tool, and applies a custom glossary to webpage translations and Reader/Book text.",
            "descriptionRu": "Добавляет системные инструкции для ИИ, инструмент анализа текста для агента и пользовательский глоссарий для перевода страниц, режима чтения и книг.",
            "homepage": "https://github.com/Blank12980/MBrowser",
            "minMbrowserVersion": "1.4.4",
            "defaultPriority": 100,
            "capabilities": [
                "ai.hooks",
                "ai.tools",
                "translation.hooks",
                "documents.hooks",
                "ui.menu",
                "ui.settings",
                "storage.kv",
            ],
            "hooks": [
                "ai_prompt",
                "ai_response",
                "ai_tool_call",
                "translate_blocks",
                "document_text",
                "ui_render",
                "ui_action",
                "settings_changed",
            ],
            "settingsSchema": [
                {"key": "system_instruction", "label": "Extra AI instruction",
                 "labelRu": "Доп. инструкция для ИИ",
                 "description": "Appended to assistant system prompt.",
                 "descriptionRu": "Добавляется к системному промпту ассистента.",
                 "kind": "multiline_text",
                 "defaultValue": "Be concise and highlight key takeaways in bullet points."},
                {"key": "response_footer", "label": "Optional AI response note",
                 "labelRu": "Подпись к ответу ИИ",
                 "description": "Optional footer appended to assistant replies.",
                 "descriptionRu": "Необязательная заметка в конце ответа ассистента.",
                 "kind": "text", "defaultValue": ""},
                {"key": "glossary", "label": "Translation & Reader glossary",
                 "labelRu": "Глоссарий перевода и читалки",
                 "description": "One rule per line: source=replacement",
                 "descriptionRu": "Одно правило на строку: исходное=замена",
                 "kind": "multiline_text", "defaultValue": ""},
            ],
            "aiTools": [
                {
                    "name": "text_analyzer",
                    "description": "Computes word count, character count, sentence count, and reading time for a text snippet.",
                    "parametersSchema": {
                        "type": "object",
                        "properties": {
                            "text": {"type": "string", "description": "Text to analyze"}
                        },
                        "required": ["text"],
                        "additionalProperties": False,
                    },
                }
            ],
            "memoryLimitMb": 8,
            "fuelLimit": 3000000,
        }
    if crate_name == "ai-gateway-router":
        return {
            "id": plugin_id,
            "name": "AI Gateway & Router",
            "version": "1.0.0",
            "apiVersion": 2,
            "author": "MBrowser Team",
            "description": "Routes AI requests through Cloudflare Workers or custom SaaS gateways, contributes virtual model presets, dynamically routes cloud/offline tasks, exposes a redacted status tool, and can enrich web search queries.",
            "descriptionRu": "Маршрутизирует запросы ИИ через Cloudflare Workers или собственные SaaS-шлюзы, добавляет виртуальные пресеты моделей, управляет выбором облако/офлайн, предоставляет инструмент статуса и может дополнять поисковые запросы.",
            "homepage": "https://github.com/Blank12980/MBrowser",
            "minMbrowserVersion": "1.6.0",
            "defaultPriority": 90,
            "capabilities": [
                "ai.models",
                "ai.routing",
                "ai.transport",
                "ai.tools",
                "ai.hooks",
                "ui.settings",
                "storage.kv",
            ],
            "hooks": [
                "ai_model_catalog",
                "ai_route_select",
                "ai_transport_resolve",
                "ai_list_tools",
                "ai_tool_call",
                "ai_tool_intercept",
            ],
            "settingsSchema": [
                {"key": "gateway_base_url", "label": "Gateway HTTPS Base URL",
                 "labelRu": "HTTPS URL шлюза",
                 "description": "e.g. https://my-ai-worker.workers.dev/v1",
                 "descriptionRu": "Напр.: https://my-ai-worker.workers.dev/v1",
                 "kind": "text", "defaultValue": ""},
                {"key": "gateway_model_id", "label": "Gateway model identifier",
                 "labelRu": "ID модели на шлюзе",
                 "description": "e.g. @cf/meta/llama-3.1-8b-instruct or gpt-4o-mini",
                 "descriptionRu": "Напр.: @cf/meta/llama-3.1-8b-instruct или gpt-4o-mini",
                 "kind": "text", "defaultValue": ""},
                {"key": "gateway_display_name", "label": "Gateway label",
                 "labelRu": "Название шлюза",
                 "description": "Shown in AI model picker and request logs.",
                 "descriptionRu": "Отображается в списке моделей и журнале запросов.",
                 "kind": "text", "defaultValue": "CF Worker Gateway"},
                {"key": "gateway_auth_header", "label": "Custom auth header name",
                 "labelRu": "Заголовок авторизации",
                 "description": "e.g. Authorization or X-Gateway-Token",
                 "descriptionRu": "Напр.: Authorization или X-Gateway-Token",
                 "kind": "text", "defaultValue": "Authorization"},
                {"key": "gateway_token", "label": "Gateway token (optional)",
                 "labelRu": "Токен шлюза (необязательно)",
                 "description": "Sent in the custom auth header; never exposed to AI prompts.",
                 "descriptionRu": "Передаётся в заголовке авторизации; не попадает в промпты ИИ.",
                 "kind": "text", "defaultValue": ""},
                {"key": "gateway_proxy_uri", "label": "Optional AI proxy URI",
                 "labelRu": "Прокси для ИИ (необязательно)",
                 "description": "e.g. socks5h://127.0.0.1:9050 or direct",
                 "descriptionRu": "Напр.: socks5h://127.0.0.1:9050 или direct",
                 "kind": "text", "defaultValue": ""},
                {"key": "routing_mode", "label": "Routing strategy",
                 "labelRu": "Стратегия маршрутизации",
                 "description": "Choose how requests are routed when not in offline-only mode.",
                 "descriptionRu": "Определяет маршрут запросов вне режима «только офлайн».",
                 "kind": "select", "defaultValue": "passthrough",
                 "options": [
                     {"value": "passthrough", "label": "Passthrough (user selection)",
                      "labelRu": "Без изменений (выбор пользователя)"},
                     {"value": "prefer_gateway", "label": "Prefer gateway model",
                      "labelRu": "Предпочитать модель шлюза"},
                     {"value": "offline_short", "label": "Route short prompts offline",
                      "labelRu": "Короткие запросы отправлять офлайн"},
                 ]},
                {"key": "enable_tool_intercept", "label": "Tag search queries with current site",
                 "labelRu": "Дополнять веб-поиск доменом сайта",
                 "description": "Appends active page host context to short search_web queries.",
                 "descriptionRu": "Добавляет домен текущей страницы к коротким запросам search_web.",
                 "kind": "toggle", "defaultValue": False},
            ],
            "memoryLimitMb": 8,
            "fuelLimit": 3000000,
        }
    raise ValueError(f"Unknown plugin crate_name: {crate_name!r}")


def _atomic_write_bytes(path: pathlib.Path, data: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=f".{path.name}.", suffix=".tmp", dir=path.parent)
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(data)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp_name, path)
    except Exception:
        try:
            os.unlink(tmp_name)
        except OSError:
            pass
        raise


def package_mbplugin(wasm_bytes: bytes, manifest: dict[str, Any], out_path: pathlib.Path) -> tuple[str, str]:
    validate_wasm_bytes(wasm_bytes, str(manifest.get("id", "?")))
    manifest_bytes = (json.dumps(manifest, indent=2, ensure_ascii=False) + "\n").encode("utf-8")
    out_path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=f".{out_path.name}.", suffix=".tmp", dir=out_path.parent)
    try:
        with os.fdopen(fd, "wb") as raw_file:
            with zipfile.ZipFile(raw_file, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
                for name, data in (("manifest.json", manifest_bytes), ("plugin.wasm", wasm_bytes)):
                    info = zipfile.ZipInfo(name, date_time=FIXED_ZIP_TIME)
                    info.create_system = 3  # UNIX for cross-OS deterministic SHA-256
                    info.compress_type = zipfile.ZIP_DEFLATED
                    info.external_attr = 0o644 << 16
                    zf.writestr(info, data)
            raw_file.flush()
            os.fsync(raw_file.fileno())
        os.replace(tmp_name, out_path)
    except Exception:
        try:
            os.unlink(tmp_name)
        except OSError:
            pass
        raise
    pkg_bytes = out_path.read_bytes()
    return sha256_hex(pkg_bytes), sha256_hex(wasm_bytes)


def build_all(repo_root: pathlib.Path, out_dir: pathlib.Path, skip_cargo: bool = False) -> list[dict[str, Any]]:
    plugins_ws = repo_root / "rust" / "plugins"
    if not skip_cargo:
        subprocess.run(
            ["cargo", "build", "--release", "--locked", "--target", "wasm32-unknown-unknown"],
            cwd=plugins_ws,
            check=True,
            timeout=600,
        )
    target_dir = plugins_ws / "target" / "wasm32-unknown-unknown" / "release"
    catalog: list[dict[str, Any]] = []
    for crate_name, wasm_name, plugin_id in PLUGINS:
        wasm_path = target_dir / wasm_name
        if wasm_path.is_symlink():
            raise ValueError(f"Refusing symlink WASM input: {wasm_path}")
        wasm_size = wasm_path.stat().st_size
        if wasm_size < MIN_WASM_BYTES or wasm_size > MAX_WASM_BYTES:
            raise ValueError(
                f"Invalid WASM size ({wasm_size} bytes) for plugin {plugin_id}; "
                f"expected {MIN_WASM_BYTES}..{MAX_WASM_BYTES}"
            )
        wasm_bytes = wasm_path.read_bytes()
        validate_wasm_bytes(wasm_bytes, plugin_id)
        manifest = build_manifest_dict(crate_name, plugin_id)
        file_name = f"{crate_name}.mbplugin"
        out_path = out_dir / file_name
        pkg_sha, wasm_sha = package_mbplugin(wasm_bytes, manifest, out_path)
        catalog.append({
            "id": plugin_id,
            "name": manifest["name"],
            "version": manifest["version"],
            "author": manifest["author"],
            "description": manifest["description"],
            "descriptionRu": manifest["descriptionRu"],
            "assetFile": _asset_file_path(repo_root, out_dir, file_name),
            "packageSha256": pkg_sha,
            "wasmSha256": wasm_sha,
            "sizeBytes": out_path.stat().st_size,
            "capabilities": manifest["capabilities"],
            "hooks": manifest["hooks"],
        })
    catalog_bytes = (json.dumps(catalog, indent=2, ensure_ascii=False) + "\n").encode("utf-8")
    _atomic_write_bytes(out_dir / "catalog.json", catalog_bytes)
    return catalog


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Compile and package MBrowser Rust WASM plugins.")
    parser.add_argument("--skip-cargo", action="store_true")
    parser.add_argument("--out-dir", type=pathlib.Path, default=None)
    args = parser.parse_args(argv)
    repo_root = pathlib.Path(__file__).resolve().parents[2]
    out_dir = args.out_dir or (repo_root / "android" / "app" / "src" / "main" / "assets" / "plugins")
    catalog = build_all(repo_root, out_dir, skip_cargo=args.skip_cargo)
    print(f"Packaged {len(catalog)} plugins into {out_dir}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
