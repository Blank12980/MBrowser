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
        '[[package]]\nname = "lru"\nversion = "0.19.2"\nsource = "registry+https://github.com/rust-lang/crates.io-index"\nchecksum = "abcdef"\n',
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
    py_list = merge_sbom.parse_python_requirements(req_txt)
    py_by_name = {c["name"]: c for c in py_list}
    assert py_by_name["requests"]["purl"] == "pkg:pypi/requests@2.32.0"
    assert py_by_name["pytest"]["purl"] == "pkg:pypi/pytest"
    assert py_by_name["pytest"]["version"] == ">=8.0,<9.0"
    assert py_by_name["pytest"]["properties"] == [{"name": "mbrowser:versionSpecifier", "value": ">=8.0,<9.0"}]
    assert py_by_name["foo_bar"]["purl"] == "pkg:pypi/foo-bar@1.2.3"

    try:
        merge_sbom.build_unified_sbom("1.4.3", cargo_lock=tmp_path / "missing-Cargo.lock")
    except FileNotFoundError:
        pass
    else:
        raise AssertionError("Expected FileNotFoundError for missing --cargo-lock")


def test_merge_sbom_pep508_specifiers_and_edge_cases(tmp_path):
    req_txt = tmp_path / "reqs.txt"
    req_txt.write_text(
        "\n".join([
            "pkgA<=1.0",
            "pkgB<2.0",
            "pkgC!=1.5",
            "pkgD>0.1",
            "pkgE",
            "pkgF>=1.2.3",
            "pkgG~=2.3",
            "pkgH == 1.2.*",
            "pkgI === 3.4.5 ; python_version >= '3.12'",
            "-r base.txt",
            "--index-url https://pypi.org/simple",
            "pkgJ >= 1.0, < 2.0 # trailing comment",
        ]) + "\n",
        encoding="utf-8",
    )
    by_name = {c["name"]: c for c in merge_sbom.parse_python_requirements(req_txt)}
    assert set(by_name) == {"pkgA", "pkgB", "pkgC", "pkgD", "pkgE", "pkgF", "pkgG", "pkgH", "pkgI", "pkgJ"}
    assert by_name["pkgA"]["purl"] == "pkg:pypi/pkga"
    assert by_name["pkgA"]["version"] == "<=1.0"
    assert by_name["pkgB"]["version"] == "<2.0"
    assert by_name["pkgC"]["version"] == "!=1.5"
    assert by_name["pkgD"]["version"] == ">0.1"
    assert by_name["pkgE"]["purl"] == "pkg:pypi/pkge"
    assert by_name["pkgE"]["version"] == "unpinned"
    assert "properties" not in by_name["pkgE"]
    assert by_name["pkgF"]["purl"] == "pkg:pypi/pkgf"
    assert by_name["pkgF"]["version"] == ">=1.2.3"
    assert by_name["pkgG"]["version"] == "~=2.3"
    assert by_name["pkgH"]["purl"] == "pkg:pypi/pkgh"
    assert by_name["pkgH"]["version"] == "==1.2.*"
    assert by_name["pkgI"]["purl"] == "pkg:pypi/pkgi@3.4.5"
    assert by_name["pkgI"]["version"] == "3.4.5"
    assert by_name["pkgJ"]["purl"] == "pkg:pypi/pkgj"
    assert by_name["pkgJ"]["version"] == ">=1.0,<2.0"


def test_merge_sbom_local_cargo_null_files_duplicate_merge_cmake_and_serial(tmp_path):
    lock1 = tmp_path / "Cargo1.lock"
    lock1.write_text(
        '[[package]]\nname = "mbrowser-local"\nversion = "1.0.0"\n'
        '[[package]]\nname = "serde"\nversion = "1.0.219"\nsource = "registry+https://github.com/rust-lang/crates.io-index"\nchecksum = "111111"\n',
        encoding="utf-8",
    )
    lock2 = tmp_path / "Cargo2.lock"
    lock2.write_text(
        '[[package]]\nname = "itoa"\nversion = "1.0.15"\nsource = "registry+https://github.com/rust-lang/crates.io-index"\nchecksum = "222222"\n',
        encoding="utf-8",
    )
    local_comps = merge_sbom.parse_cargo_lock(lock1)
    local_item = next(c for c in local_comps if c["name"] == "mbrowser-local")
    assert local_item["type"] == "application"
    assert local_item["bom-ref"] == "local-cargo:mbrowser-local@1.0.0"
    assert "purl" not in local_item

    models_json = tmp_path / "models.json"
    models_json.write_text(json.dumps([None, {"id": "empty-files", "files": None}]), encoding="utf-8")
    ml_comps = merge_sbom.parse_ml_catalog(models_json)
    assert len(ml_comps) == 1
    assert ml_comps[0]["name"] == "empty-files"
    assert "hashes" not in ml_comps[0]

    g1 = [{"type": "library", "purl": "pkg:cargo/foo@1.0", "name": "foo", "version": "1.0"}]
    g2 = [{
        "type": "library",
        "purl": "pkg:cargo/foo@1.0",
        "name": "foo",
        "version": "1.0",
        "description": "Foo crate",
        "hashes": [{"alg": "SHA-256", "content": "ab" * 32}],
        "licenses": [{"license": {"id": "MIT"}}],
    }]
    merged = merge_sbom.merge_components([g1, g2])
    assert merged[0]["hashes"] == [{"alg": "SHA-256", "content": "ab" * 32}]
    assert merged[0]["licenses"] == [{"license": {"id": "MIT"}}]
    assert merged[0]["description"] == "Foo crate"
    assert "hashes" not in g1[0]

    cmake = tmp_path / "CMakeLists.txt"
    sha = "d59ed2a770245cf16526a8643c79872701fc6115556e5d8e675d9248752a1394"
    cmake.write_text(
        f'set(llama_version "0.1.155")\nset(llama_sha256 "{sha.upper()}")\n',
        encoding="utf-8",
    )
    out = tmp_path / "out.cdx.json"
    assert merge_sbom.main([
        "--cargo-lock", str(lock1),
        "--cargo-lock", str(lock2),
        "--cmake-file", str(cmake),
        "--out", str(out),
    ]) == 0
    bom = json.loads(out.read_text(encoding="utf-8"))
    assert bom["metadata"]["component"]["version"] == "1.5.0"
    refs = {c["bom-ref"]: c for c in bom["components"]}
    assert "local-cargo:mbrowser-local@1.0.0" in refs
    assert "pkg:cargo/serde@1.0.219" in refs
    assert "pkg:cargo/itoa@1.0.15" in refs
    assert refs["pkg:cargo/llama-cpp-sys-2@0.1.155"]["hashes"][0]["content"] == sha

    lock_diff = tmp_path / "CargoDiff.lock"
    lock_diff.write_text(
        '[[package]]\nname = "different"\nversion = "9.9.9"\n',
        encoding="utf-8",
    )
    bom_a = merge_sbom.build_unified_sbom("1.4.4", cargo_lock=lock2)
    bom_a2 = merge_sbom.build_unified_sbom("1.4.4", cargo_lock=lock2)
    bom_b = merge_sbom.build_unified_sbom("1.4.4", cargo_lock=lock_diff)
    assert bom_a["serialNumber"] == bom_a2["serialNumber"]
    assert bom_a["serialNumber"] != bom_b["serialNumber"]

    bad_cmake = tmp_path / "BadCMake.txt"
    bad_cmake.write_text("cmake_minimum_required(VERSION 3.22)\n", encoding="utf-8")
    try:
        merge_sbom.parse_cmake_llama(bad_cmake)
    except ValueError:
        pass
    else:
        raise AssertionError("Expected ValueError for CMakeLists.txt missing llama pins")


def test_merge_sbom_npm_lockfile_custom_license_properties_and_missing_inputs(tmp_path):
    # Custom non-SPDX license falls back to {"license": {"name": ...}}.
    assert merge_sbom._spdx_license("Proprietary-Custom-1.0") == [
        {"license": {"name": "Proprietary-Custom-1.0"}}
    ]
    assert merge_sbom._spdx_license("   ") == []

    # package-lock.json v2/v3 parsing including scoped packages, missing version skip, and licenses.
    npm_dir = tmp_path / "npm_lock_dir"
    npm_dir.mkdir()
    (npm_dir / "package.json").write_text(json.dumps({"name": "root"}), encoding="utf-8")
    (npm_dir / "package-lock.json").write_text(json.dumps({
        "lockfileVersion": 3,
        "packages": {
            "": {"name": "root", "version": "1.0.0"},
            "node_modules/skip-non-dict": "invalid",
            "node_modules/no-version": {"name": "no-version"},
            "node_modules/@scope/pkg": {"version": "2.3.4", "license": "MIT"},
            "node_modules/plain": {"name": "plain-lib", "version": "0.1.0", "license": "Custom-Lic"},
        },
    }), encoding="utf-8")
    npm_comps = merge_sbom.parse_npm_packages(npm_dir / "package.json")
    by_name = {c["name"]: c for c in npm_comps}
    assert set(by_name) == {"@scope/pkg", "plain-lib"}
    assert by_name["@scope/pkg"]["purl"] == "pkg:npm/%40scope/pkg@2.3.4"
    assert by_name["@scope/pkg"]["licenses"] == [{"license": {"id": "MIT"}}]
    assert by_name["plain-lib"]["licenses"] == [{"license": {"name": "Custom-Lic"}}]

    # Android SBOM missing bom-ref and purl, malformed requirements lines, and cargo missing version.
    android_json = tmp_path / "android_noref.json"
    android_json.write_text(json.dumps({
        "components": [
            {"type": "library", "name": "local-aar", "version": "1.0"},
            "not-a-dict",
        ]
    }), encoding="utf-8")
    android_comps = merge_sbom.load_android_sbom(android_json)
    assert android_comps[0]["bom-ref"] == "android:local-aar@1.0"

    cargo_partial = tmp_path / "CargoPartial.lock"
    cargo_partial.write_text('[[package]]\nname = "no-ver"\n', encoding="utf-8")
    assert merge_sbom.parse_cargo_lock(cargo_partial) == []

    req_bad = tmp_path / "reqs_bad.txt"
    req_bad.write_text("!!!not-valid-req!!!\n", encoding="utf-8")
    assert merge_sbom.parse_python_requirements(req_bad) == []

    models_bad = tmp_path / "models_bad.json"
    models_bad.write_text(json.dumps([{"runtime": "marian"}, {"id": "ok", "files": ["bad"]}]), encoding="utf-8")
    assert [c["name"] for c in merge_sbom.parse_ml_catalog(models_bad)] == ["ok"]

    # Duplicate merge keeps unique properties across occurrences.
    merged = merge_sbom.merge_components([
        [{"type": "library", "purl": "pkg:pypi/demo", "name": "demo", "properties": [{"name": "a", "value": "1"}]}],
        [{"type": "library", "purl": "pkg:pypi/demo", "name": "demo", "properties": [{"name": "a", "value": "1"}, {"name": "b", "value": "2"}]}],
    ])
    assert merged[0]["properties"] == [{"name": "a", "value": "1"}, {"name": "b", "value": "2"}]

    # Every missing input raises FileNotFoundError.
    missing = tmp_path / "does_not_exist"
    for kwargs in (
        {"android_sbom": missing},
        {"cmake_file": missing},
        {"models_json": missing},
        {"npm_packages": [missing]},
        {"requirements": [missing]},
    ):
        try:
            merge_sbom.build_unified_sbom("1.4.4", **kwargs)
        except FileNotFoundError:
            pass
        else:
            raise AssertionError(f"Expected FileNotFoundError for {kwargs}")
