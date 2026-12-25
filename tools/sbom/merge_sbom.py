#!/usr/bin/env python3
"""Merge Android Gradle, Rust Cargo.lock, Node, Python, and ML asset inventories into one CycloneDX 1.5 SBOM."""

from __future__ import annotations

import argparse
import hashlib
import json
import pathlib
import re
import tomllib
import uuid
from typing import Any

SPEC_VERSION = "1.5"
REQ_LINE_RE = re.compile(r"^\s*([A-Za-z0-9_.-]+)(?:\[[^\]]+\])?\s*(?:==|>=|~=)\s*([^\s;#,]+)")


def _spdx_license(raw: str) -> list[dict[str, Any]]:
    clean = (raw or "").strip()
    if not clean:
        return []
    known_spdx = {
        "apache-2.0": "Apache-2.0",
        "mit": "MIT",
        "bsd-2-clause": "BSD-2-Clause",
        "bsd-3-clause": "BSD-3-Clause",
        "isc": "ISC",
        "mpl-2.0": "MPL-2.0",
        "cc-by-nc-4.0": "CC-BY-NC-4.0",
    }
    key = clean.lower()
    if key in known_spdx:
        return [{"license": {"id": known_spdx[key]}}]
    return [{"license": {"name": clean}}]


def load_android_sbom(path: pathlib.Path) -> list[dict[str, Any]]:
    data = json.loads(path.read_text(encoding="utf-8"))
    out: list[dict[str, Any]] = []
    for comp in data.get("components", []):
        if isinstance(comp, dict) and comp.get("name"):
            item = dict(comp)
            if not item.get("bom-ref"):
                item["bom-ref"] = item.get("purl") or f"android:{item['name']}@{item.get('version', 'unknown')}"
            out.append(item)
    return out


def parse_cargo_lock(path: pathlib.Path) -> list[dict[str, Any]]:
    data = tomllib.loads(path.read_text(encoding="utf-8"))
    components: list[dict[str, Any]] = []
    for pkg in data.get("package", []):
        name = pkg.get("name")
        version = pkg.get("version")
        if not name or not version:
            continue
        purl = f"pkg:cargo/{name}@{version}"
        comp: dict[str, Any] = {
            "type": "library",
            "bom-ref": purl,
            "name": name,
            "version": version,
            "purl": purl,
        }
        checksum = pkg.get("checksum")
        if checksum:
            comp["hashes"] = [{"alg": "SHA-256", "content": checksum}]
        components.append(comp)
    return components


def parse_npm_packages(package_json_path: pathlib.Path) -> list[dict[str, Any]]:
    components: list[dict[str, Any]] = []
    lock_path = package_json_path.parent / "package-lock.json"
    if lock_path.is_file():
        lock = json.loads(lock_path.read_text(encoding="utf-8"))
        for pkg_key, meta in lock.get("packages", {}).items():
            if not pkg_key or not isinstance(meta, dict):
                continue
            name = meta.get("name") or pkg_key.split("node_modules/")[-1]
            version = meta.get("version")
            if not name or not version:
                continue
            purl = f"pkg:npm/{name.replace('@', '%40')}@{version}"
            comp: dict[str, Any] = {
                "type": "library",
                "bom-ref": purl,
                "name": name,
                "version": version,
                "purl": purl,
            }
            if meta.get("license"):
                comp["licenses"] = _spdx_license(str(meta["license"]))
            components.append(comp)
        if components:
            return components

    pkg = json.loads(package_json_path.read_text(encoding="utf-8"))
    for section in ("dependencies", "devDependencies"):
        for name, ver in (pkg.get(section) or {}).items():
            clean_ver = str(ver).lstrip("^~>=< ")
            purl = f"pkg:npm/{name.replace('@', '%40')}@{clean_ver}"
            components.append({
                "type": "library",
                "bom-ref": purl,
                "name": name,
                "version": clean_ver,
                "purl": purl,
            })
    return components


def parse_python_requirements(req_path: pathlib.Path) -> list[dict[str, Any]]:
    components: list[dict[str, Any]] = []
    for line in req_path.read_text(encoding="utf-8").splitlines():
        stripped = line.split("#", 1)[0].strip()
        if not stripped:
            continue
        match = REQ_LINE_RE.match(stripped)
        if not match:
            continue
        name, version = match.group(1), match.group(2)
        normalized_name = re.sub(r"[-_.]+", "-", name).lower()
        purl = f"pkg:pypi/{normalized_name}@{version}"
        components.append({
            "type": "library",
            "bom-ref": purl,
            "name": name,
            "version": version,
            "purl": purl,
        })
    return components


def parse_ml_catalog(models_json_path: pathlib.Path) -> list[dict[str, Any]]:
    items = json.loads(models_json_path.read_text(encoding="utf-8"))
    components: list[dict[str, Any]] = []
    for pack in items:
        pack_id = pack.get("id")
        if not pack_id:
            continue
        rev = str(pack.get("revision") or "main")
        seen_hashes: set[str] = set()
        hashes: list[dict[str, str]] = []
        for f in pack.get("files", []):
            if not isinstance(f, dict):
                continue
            sha = str(f.get("sha256", "")).strip()
            if re.fullmatch(r"[0-9a-fA-F]{64}", sha) and sha.lower() not in seen_hashes:
                seen_hashes.add(sha.lower())
                hashes.append({"alg": "SHA-256", "content": sha.lower()})
        comp: dict[str, Any] = {
            "type": "machine-learning-model",
            "bom-ref": f"mbrowser-model:{pack_id}@{rev}",
            "name": pack_id,
            "version": rev,
            "description": f"{pack.get('runtime', '')}: {pack.get('repository', '')}".strip(": "),
        }
        licenses = _spdx_license(str(pack.get("license", "")))
        if licenses:
            comp["licenses"] = licenses
        if hashes:
            comp["hashes"] = hashes
        components.append(comp)
    return components


def merge_components(groups: list[list[dict[str, Any]]]) -> list[dict[str, Any]]:
    merged: dict[str, dict[str, Any]] = {}
    for group in groups:
        for comp in group:
            key = str(
                comp.get("purl")
                or comp.get("bom-ref")
                or f"{comp.get('type', 'library')}:{comp.get('name', '')}@{comp.get('version', '')}"
            )
            if key not in merged:
                merged[key] = comp
    return [merged[k] for k in sorted(merged.keys())]


def build_unified_sbom(
    app_version: str,
    android_sbom: pathlib.Path | None = None,
    cargo_lock: pathlib.Path | None = None,
    models_json: pathlib.Path | None = None,
    npm_packages: list[pathlib.Path] | None = None,
    requirements: list[pathlib.Path] | None = None,
) -> dict[str, Any]:
    groups: list[list[dict[str, Any]]] = []
    if android_sbom is not None:
        if not android_sbom.is_file():
            raise FileNotFoundError(f"Missing SBOM input: {android_sbom}")
        groups.append(load_android_sbom(android_sbom))
    if cargo_lock is not None:
        if not cargo_lock.is_file():
            raise FileNotFoundError(f"Missing SBOM input: {cargo_lock}")
        groups.append(parse_cargo_lock(cargo_lock))
    if models_json is not None:
        if not models_json.is_file():
            raise FileNotFoundError(f"Missing SBOM input: {models_json}")
        groups.append(parse_ml_catalog(models_json))
    for pkg in npm_packages or []:
        if not pkg.is_file():
            raise FileNotFoundError(f"Missing SBOM input: {pkg}")
        groups.append(parse_npm_packages(pkg))
    for req in requirements or []:
        if not req.is_file():
            raise FileNotFoundError(f"Missing SBOM input: {req}")
        groups.append(parse_python_requirements(req))

    components = merge_components(groups)
    seed = hashlib.sha256(
        f"mbrowser:{app_version}:{len(components)}".encode("utf-8")
    ).hexdigest()[:32]
    serial = f"urn:uuid:{uuid.UUID(seed)}"
    return {
        "bomFormat": "CycloneDX",
        "specVersion": SPEC_VERSION,
        "serialNumber": serial,
        "version": 1,
        "metadata": {
            "component": {
                "type": "application",
                "bom-ref": f"pkg:android/app.mbrowser@{app_version}",
                "name": "MBrowser",
                "version": app_version,
                "licenses": [{"license": {"id": "Apache-2.0"}}],
            },
        },
        "components": components,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Merge ecosystem SBOMs into unified CycloneDX 1.5 JSON.")
    parser.add_argument("--android", type=pathlib.Path, default=None)
    parser.add_argument("--cargo-lock", type=pathlib.Path, default=None)
    parser.add_argument("--models-json", type=pathlib.Path, default=None)
    parser.add_argument("--npm-package", type=pathlib.Path, action="append", default=[])
    parser.add_argument("--requirements", type=pathlib.Path, action="append", default=[])
    parser.add_argument("--version", default="1.3.1")
    parser.add_argument("--out", type=pathlib.Path, required=True)
    args = parser.parse_args(argv)

    bom = build_unified_sbom(
        app_version=args.version,
        android_sbom=args.android,
        cargo_lock=args.cargo_lock,
        models_json=args.models_json,
        npm_packages=args.npm_package,
        requirements=args.requirements,
    )
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(bom, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
