"""Unit tests for the .mbplugin packager script."""

from __future__ import annotations

import pathlib
import sys
import zipfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))
import build_plugins  # noqa: E402


def test_package_mbplugin_deterministic_and_valid(tmp_path: pathlib.Path) -> None:
    manifest = build_plugins.build_manifest_dict("privacy-shield", "app.mbrowser.plugin.privacy-shield")
    wasm_stub = b"\x00asm\x01\x00\x00\x00"
    out_a = tmp_path / "a.mbplugin"
    out_b = tmp_path / "b.mbplugin"
    sha_a, wasm_sha_a = build_plugins.package_mbplugin(wasm_stub, manifest, out_a)
    sha_b, wasm_sha_b = build_plugins.package_mbplugin(wasm_stub, manifest, out_b)
    assert sha_a == sha_b
    assert wasm_sha_a == wasm_sha_b
    with zipfile.ZipFile(out_a, "r") as zf:
        assert set(zf.namelist()) == {"manifest.json", "plugin.wasm"}
        assert zf.read("plugin.wasm") == wasm_stub


def test_build_all_with_stub_wasm(tmp_path: pathlib.Path) -> None:
    repo = tmp_path / "repo"
    rel_dir = repo / "rust" / "plugins" / "target" / "wasm32-unknown-unknown" / "release"
    rel_dir.mkdir(parents=True)
    for _, wasm_name, _ in build_plugins.PLUGINS:
        (rel_dir / wasm_name).write_bytes(b"\x00asm\x01\x00\x00\x00")
    out_dir = tmp_path / "assets"
    catalog = build_plugins.build_all(repo, out_dir, skip_cargo=True)
    assert len(catalog) == 3
    assert (out_dir / "catalog.json").is_file()
    for entry in catalog:
        asset_name = pathlib.Path(entry["assetFile"]).name
        asset_path = out_dir / asset_name
        assert asset_path.is_file()
        assert len(entry["packageSha256"]) == 64
        with zipfile.ZipFile(asset_path, "r") as zf:
            assert all(info.create_system == 3 for info in zf.infolist())
    assert b"\r\n" not in (out_dir / "catalog.json").read_bytes()


def test_package_mbplugin_rejects_invalid_wasm(tmp_path: pathlib.Path) -> None:
    manifest = build_plugins.build_manifest_dict("privacy-shield", "app.mbrowser.plugin.privacy-shield")
    out_path = tmp_path / "bad.mbplugin"
    try:
        build_plugins.package_mbplugin(b"not-wasm", manifest, out_path)
    except ValueError:
        assert not out_path.exists()
    else:
        raise AssertionError("Expected ValueError for invalid WASM header")


def test_build_manifest_dict_rejects_unknown_crate() -> None:
    try:
        build_plugins.build_manifest_dict("unknown-crate-name", "app.mbrowser.plugin.unknown")
    except ValueError as exc:
        assert "unknown-crate-name" in str(exc)
    else:
        raise AssertionError("Expected ValueError for unknown crate_name")


def test_asset_file_path_respects_out_dir(tmp_path: pathlib.Path) -> None:
    repo = tmp_path / "repo"
    inside = repo / "android" / "app" / "src" / "main" / "assets" / "custom_plugins"
    inside.mkdir(parents=True)
    assert build_plugins._asset_file_path(repo, inside, "demo.mbplugin") == "custom_plugins/demo.mbplugin"

    outside = tmp_path / "outside_dir"
    outside.mkdir()
    assert build_plugins._asset_file_path(repo, outside, "demo.mbplugin") == "demo.mbplugin"


def test_build_all_skip_cargo_validates_wasm_magic_and_size(tmp_path: pathlib.Path) -> None:
    repo = tmp_path / "repo"
    rel_dir = repo / "rust" / "plugins" / "target" / "wasm32-unknown-unknown" / "release"
    rel_dir.mkdir(parents=True)
    out_dir = tmp_path / "out"

    for _, wasm_name, _ in build_plugins.PLUGINS:
        (rel_dir / wasm_name).write_bytes(b"bad")
    try:
        build_plugins.build_all(repo, out_dir, skip_cargo=True)
    except ValueError as exc:
        assert "size" in str(exc).lower()
    else:
        raise AssertionError("Expected ValueError for too-small WASM under --skip-cargo")

    for _, wasm_name, _ in build_plugins.PLUGINS:
        (rel_dir / wasm_name).write_bytes(b"not-a-wasm-file!")
    try:
        build_plugins.build_all(repo, out_dir, skip_cargo=True)
    except ValueError as exc:
        assert "header" in str(exc).lower()
    else:
        raise AssertionError("Expected ValueError for bad WASM magic under --skip-cargo")

    for _, wasm_name, _ in build_plugins.PLUGINS:
        (rel_dir / wasm_name).write_bytes(b"\x00asm\x01\x00\x00\x00" + b"\x00" * build_plugins.MAX_WASM_BYTES)
    try:
        build_plugins.build_all(repo, out_dir, skip_cargo=True)
    except ValueError as exc:
        assert "size" in str(exc).lower()
    else:
        raise AssertionError("Expected ValueError for oversized WASM under --skip-cargo")


def test_build_plugins_atomic_cleanup_symlink_cargo_and_cli(monkeypatch, tmp_path: pathlib.Path) -> None:
    import os
    import subprocess

    # Atomic write failure cleans up temp file and re-raises.
    target = tmp_path / "catalog.json"
    monkeypatch.setattr(os, "replace", lambda _src, _dst: (_ for _ in ()).throw(OSError("replace failed")))
    try:
        build_plugins._atomic_write_bytes(target, b"{}")
    except OSError as exc:
        assert "replace failed" in str(exc)
    else:
        raise AssertionError("Expected OSError from os.replace")
    assert list(tmp_path.glob("*.tmp")) == []

    # package_mbplugin failure cleans up temp file and re-raises.
    manifest = build_plugins.build_manifest_dict("privacy-shield", "app.mbrowser.plugin.privacy-shield")
    pkg_out = tmp_path / "fail.mbplugin"
    try:
        build_plugins.package_mbplugin(b"\x00asm\x01\x00\x00\x00", manifest, pkg_out)
    except OSError:
        pass
    else:
        raise AssertionError("Expected OSError from package_mbplugin")
    assert list(tmp_path.glob("*.tmp")) == []
    monkeypatch.undo()

    # Symlink WASM input is refused even on platforms without symlink privileges.
    repo = tmp_path / "repo"
    rel_dir = repo / "rust" / "plugins" / "target" / "wasm32-unknown-unknown" / "release"
    rel_dir.mkdir(parents=True)
    for _, wasm_name, _ in build_plugins.PLUGINS:
        (rel_dir / wasm_name).write_bytes(b"\x00asm\x01\x00\x00\x00")
    orig_is_symlink = pathlib.Path.is_symlink
    monkeypatch.setattr(
        pathlib.Path,
        "is_symlink",
        lambda self: self.name == "privacy_shield.wasm" or orig_is_symlink(self),
    )
    try:
        build_plugins.build_all(repo, tmp_path / "out_sym", skip_cargo=True)
    except ValueError as exc:
        assert "symlink" in str(exc).lower()
    else:
        raise AssertionError("Expected ValueError for symlink WASM input")
    monkeypatch.setattr(pathlib.Path, "is_symlink", orig_is_symlink)

    # Cargo build branch invokes subprocess.run with locked wasm32 release args.
    calls = []

    def fake_run(cmd, cwd=None, check=False, timeout=None):
        calls.append((cmd, cwd, check, timeout))
        return subprocess.CompletedProcess(cmd, 0)

    monkeypatch.setattr(subprocess, "run", fake_run)
    out_cargo = tmp_path / "out_cargo"
    catalog = build_plugins.build_all(repo, out_cargo, skip_cargo=False)
    assert len(catalog) == 3
    assert len(calls) == 1
    assert calls[0][0] == ["cargo", "build", "--release", "--locked", "--target", "wasm32-unknown-unknown"]
    assert calls[0][1] == repo / "rust" / "plugins"
    assert calls[0][2] is True

    # main() CLI path forwards --skip-cargo and --out-dir to build_all.
    seen = {}

    def fake_build_all(repo_root, out_dir, skip_cargo=False):
        seen["out_dir"] = out_dir
        seen["skip_cargo"] = skip_cargo
        return [{"id": "a"}]

    monkeypatch.setattr(build_plugins, "build_all", fake_build_all)
    rc = build_plugins.main(["--skip-cargo", "--out-dir", str(out_cargo)])
    assert rc == 0
    assert seen == {"out_dir": out_cargo, "skip_cargo": True}
