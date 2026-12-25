import json
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

import merge_sbom


def test_merge_sbom_unifies_all_ecosystems_and_deduplicates(tmp_path):
    android_json = tmp_path / "android-bom.json"
    android_json.write_text(json.dumps({
        "bomFormat": "CycloneDX",
        "specVersion": "1.5",
        "components": [
            {"type": "library", "name": "geckoview", "version": "162.0", "purl": "pkg:maven/org.mozilla.geckoview/geckoview@162.0"},
            {"type": "library", "name": "geckoview", "version": "162.0", "purl": "pkg:maven/org.mozilla.geckoview/geckoview@162.0"},
        ],
    }), encoding="utf-8")

    cargo_lock = tmp_path / "Cargo.lock"
    cargo_lock.write_text(
        '[[package]]\nname = "lru"\nversion = "0.19.2"\nchecksum = "abcdef"\n',
        encoding="utf-8",
    )

    models_json = tmp_path / "translation-models.json"
    models_json.write_text(json.dumps([
        {
            "id": "local-llm-qwen3-1.7b",
            "runtime": "local_llm",
            "repository": "bartowski/Qwen_Qwen3-1.7B-GGUF",
            "revision": "dcb19155b962dbb6389f4691a982043a8e651022",
            "license": "apache-2.0",
            "files": [{"name": "Qwen_Qwen3-1.7B-Q4_K_M.gguf", "sha256": "a" * 64}],
        }
    ]), encoding="utf-8")

    npm_dir = tmp_path / "webext"
    npm_dir.mkdir()
    pkg_json = npm_dir / "package.json"
    pkg_json.write_text(json.dumps({"name": "ext", "devDependencies": {"eslint": "^9.18.0"}}), encoding="utf-8")

    req_txt = tmp_path / "requirements-dev.txt"
    req_txt.write_text("pytest==9.0.3\n# comment\npyyaml==6.0.2\n", encoding="utf-8")

    out_path = tmp_path / "out" / "unified.cdx.json"
    rc = merge_sbom.main([
        "--android", str(android_json),
        "--cargo-lock", str(cargo_lock),
        "--models-json", str(models_json),
        "--npm-package", str(pkg_json),
        "--requirements", str(req_txt),
        "--version", "1.3.1",
        "--out", str(out_path),
    ])
    assert rc == 0

    bom = json.loads(out_path.read_text(encoding="utf-8"))
    assert bom["bomFormat"] == "CycloneDX"
    assert bom["specVersion"] == "1.5"
    assert bom["metadata"]["component"]["name"] == "MBrowser"

    comps = {c["bom-ref"]: c for c in bom["components"]}
    assert len(comps) == 6  # geckoview deduped + lru + ml + eslint + pytest + pyyaml
    assert comps["pkg:cargo/lru@0.19.2"]["hashes"][0]["content"] == "abcdef"
    ml_comp = comps["mbrowser-model:local-llm-qwen3-1.7b@dcb19155b962dbb6389f4691a982043a8e651022"]
    assert ml_comp["type"] == "machine-learning-model"
    assert ml_comp["licenses"][0]["license"]["id"] == "Apache-2.0"
    assert ml_comp["hashes"][0]["content"] == "a" * 64
    assert "pkg:pypi/pytest@9.0.3" in comps


def test_merge_sbom_dedups_ml_hashes_normalizes_pypi_and_rejects_missing_input(tmp_path):
    dup_sha = "b" * 64
    models_json = tmp_path / "models.json"
    models_json.write_text(json.dumps([
        {
            "id": "marian-zh-ru",
            "runtime": "marian",
            "repository": "org/marian",
            "revision": "rev1",
            "files": [
                {"name": "source.spm", "sha256": dup_sha},
                {"name": "target.spm", "sha256": dup_sha.upper()},
            ],
        }
    ]), encoding="utf-8")
    ml_comps = merge_sbom.parse_ml_catalog(models_json)
    assert len(ml_comps[0]["hashes"]) == 1
    assert ml_comps[0]["hashes"][0]["content"] == dup_sha

    req_txt = tmp_path / "reqs.txt"
    req_txt.write_text(
        "requests[security]==2.32.0\npytest>=8.0,<9.0\nfoo_bar==1.2.3\n",
        encoding="utf-8",
    )
    py_comps = {c["purl"] for c in merge_sbom.parse_python_requirements(req_txt)}
    assert "pkg:pypi/requests@2.32.0" in py_comps
    assert "pkg:pypi/pytest@8.0" in py_comps
    assert "pkg:pypi/foo-bar@1.2.3" in py_comps

    try:
        merge_sbom.build_unified_sbom("1.4.3", cargo_lock=tmp_path / "missing-Cargo.lock")
    except FileNotFoundError:
        pass
    else:
        raise AssertionError("Expected FileNotFoundError for missing --cargo-lock")
