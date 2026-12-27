"""Offline unit tests for Marian translation model export, catalog, and verification tools."""

import hashlib
import importlib
import json
import sys
import types
import zipfile
from pathlib import Path

import pytest


TOOLS_DIR = Path(__file__).resolve().parents[1]


def _install_fake_ml_modules(monkeypatch, tmp_path):
    """Stub heavy ML dependencies so export_marian and verify_marian import offline."""
    model_src = tmp_path / "hf_model"
    model_src.mkdir(exist_ok=True)
    for name in ("source.spm", "target.spm", "vocab.json", "config.json", "generation_config.json", "README.md", "LICENSE"):
        if name == "config.json":
            (model_src / name).write_text(
                json.dumps({"eos_token_id": 2, "pad_token_id": 0, "decoder_start_token_id": 0}),
                encoding="utf-8",
            )
        elif name == "vocab.json":
            (model_src / name).write_text(json.dumps({"<unk>": 1, "Пр": 3, "ив": 4}), encoding="utf-8")
        else:
            (model_src / name).write_text(f"dummy-{name}", encoding="utf-8")

    hf_mod = types.ModuleType("huggingface_hub")
    hf_mod.snapshot_download = lambda repo, revision=None, allow_patterns=None: str(model_src)
    monkeypatch.setitem(sys.modules, "huggingface_hub", hf_mod)

    optimum_mod = types.ModuleType("optimum")
    optimum_exporters = types.ModuleType("optimum.exporters")
    optimum_onnx = types.ModuleType("optimum.exporters.onnx")

    def fake_main_export(src, dst, **_kwargs):
        Path(dst).mkdir(parents=True, exist_ok=True)
        for g in ("encoder_model", "decoder_model", "decoder_with_past_model"):
            (Path(dst) / f"{g}.onnx").write_bytes(b"float-onnx")

    optimum_onnx.main_export = fake_main_export
    monkeypatch.setitem(sys.modules, "optimum", optimum_mod)
    monkeypatch.setitem(sys.modules, "optimum.exporters", optimum_exporters)
    monkeypatch.setitem(sys.modules, "optimum.exporters.onnx", optimum_onnx)

    ort_mod = types.ModuleType("onnxruntime")
    quant_mod = types.ModuleType("onnxruntime.quantization")
    quant_mod.QuantType = types.SimpleNamespace(QInt8="QInt8")

    def fake_quantize_dynamic(src_path, dst_path, **_kwargs):
        Path(dst_path).write_bytes(b"int8:" + Path(src_path).read_bytes())

    quant_mod.quantize_dynamic = fake_quantize_dynamic

    class FakeNode:
        def __init__(self, name):
            self.name = name

    class _LogitsArray:
        def __init__(self, scores):
            self._scores = list(scores)

        def __getitem__(self, _idx):
            return self._scores

    class FakeSession:
        step = 0

        def __init__(self, path, **_kwargs):
            self.name = Path(path).name

        def get_inputs(self):
            return [
                FakeNode("input_ids"),
                FakeNode("encoder_attention_mask"),
                FakeNode("encoder_hidden_states"),
            ]

        def get_outputs(self):
            return [FakeNode("logits")]

        def run(self, _outputs, _inputs):
            if "encoder_model" in self.name:
                return [[[0.1, 0.2]]]
            FakeSession.step += 1
            if FakeSession.step == 1:
                return [_LogitsArray([-1e9, -1e9, -1e9, 10.0, 0.0])]
            return [_LogitsArray([-1e9, -1e9, 10.0, 0.0, 0.0])]

    ort_mod.SessionOptions = lambda: types.SimpleNamespace(intra_op_num_threads=1)
    ort_mod.InferenceSession = FakeSession
    monkeypatch.setitem(sys.modules, "onnxruntime", ort_mod)
    monkeypatch.setitem(sys.modules, "onnxruntime.quantization", quant_mod)

    spm_mod = types.ModuleType("sentencepiece")

    class FakeSpm:
        def __init__(self, model_file):
            self.model_file = model_file

        def encode_as_pieces(self, _text):
            return ["Пр"]

        def decode_pieces(self, pieces):
            return "".join(pieces) + "вет"

    spm_mod.SentencePieceProcessor = FakeSpm
    monkeypatch.setitem(sys.modules, "sentencepiece", spm_mod)

    np_mod = types.ModuleType("numpy")
    np_mod.int64 = "int64"
    np_mod.inf = float("inf")
    np_mod.ones = lambda shape, dtype=None: [[1] * shape[1]]
    np_mod.array = lambda data, dtype=None: data

    class _Scores(list):
        def __setitem__(self, idx, val):
            super().__setitem__(idx, val)

    def fake_argmax(arr):
        return max(range(len(arr)), key=lambda i: arr[i])

    np_mod.argmax = fake_argmax
    monkeypatch.setitem(sys.modules, "numpy", np_mod)

    if str(TOOLS_DIR) not in sys.path:
        monkeypatch.syspath_prepend(str(TOOLS_DIR))


def test_export_marian_and_verify_roundtrip(monkeypatch, tmp_path):
    _install_fake_ml_modules(monkeypatch, tmp_path)
    export_marian = importlib.reload(importlib.import_module("export_marian"))
    verify_marian = importlib.reload(importlib.import_module("verify_marian"))

    out_dir = tmp_path / "built_packs"
    out_dir.mkdir()
    export_marian.export("en", out_dir)

    manifest_path = out_dir / "marian-en-ru.json"
    zip_path = out_dir / "marian-en-ru.zip"
    assert manifest_path.is_file()
    assert zip_path.is_file()

    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    assert manifest["id"] == "marian-en-ru"
    assert manifest["runtime"] == "marian"
    assert len(manifest["files"]) == len(export_marian.GRAPHS) + len(export_marian.VOCABULARY) + 2

    with zipfile.ZipFile(zip_path) as archive:
        names = set(archive.namelist())
        assert "encoder_model_int8.onnx" in names
        assert "LICENSE" in names
        for entry in manifest["files"]:
            payload = archive.read(entry["name"])
            assert hashlib.sha256(payload).hexdigest() == entry["sha256"]

    monkeypatch.setattr(sys, "argv", ["verify_marian.py", str(out_dir)])
    verify_marian.main()


def test_export_marian_rejects_output_inside_workspace(monkeypatch, tmp_path):
    _install_fake_ml_modules(monkeypatch, tmp_path)
    export_marian = importlib.reload(importlib.import_module("export_marian"))
    inside_dir = TOOLS_DIR / "should_reject"
    monkeypatch.setattr(sys, "argv", ["export_marian.py", str(inside_dir)])
    with pytest.raises(SystemExit):
        export_marian.main()


def test_generate_catalog_builds_manifest_and_validates_ocr_sha(monkeypatch, tmp_path):
    yaml_mod = types.ModuleType("yaml")
    yaml_mod.safe_load = lambda raw: {"PostProcess": {"character_dict": ["a", "b", "я"]}}
    monkeypatch.setitem(sys.modules, "yaml", yaml_mod)
    if str(TOOLS_DIR) not in sys.path:
        monkeypatch.syspath_prepend(str(TOOLS_DIR))

    generate_catalog = importlib.reload(importlib.import_module("generate_catalog"))

    yml_bytes = b"PostProcess:\n  character_dict: [a, b]\n"
    yml_sha = hashlib.sha256(yml_bytes).hexdigest()

    def fake_fetch(url):
        if "api/models/" in url:
            repo_part = url.split("api/models/", 1)[1].split("?", 1)[0]
            siblings = [
                {"rfilename": f, "size": 12, "lfs": {"sha256": f"sha-{f}"}}
                for f in (
                    "model.tflite", "source.spm", "target.spm", "vocab.json", "config.json",
                    "generation_config.json", "onnx/encoder_model_quantized.onnx",
                    "onnx/decoder_model_quantized.onnx", "onnx/decoder_with_past_model_quantized.onnx",
                    "sentencepiece.bpe.model", "tokenizer.json", "encoder_model.onnx", "decoder_model.onnx",
                    "preprocessor_config.json", "vocab.txt", "detector.onnx", "inference.onnx", "lama_fp32.onnx",
                )
            ]
            siblings.append({"rfilename": "inference.yml", "size": len(yml_bytes)})
            return json.dumps({
                "sha": "rev123",
                "cardData": {"license": "mit"},
                "siblings": siblings,
                "repo": repo_part,
            }).encode("utf-8")
        return yml_bytes

    monkeypatch.setattr(generate_catalog, "fetch", fake_fetch)

    tiny_entry = generate_catalog.tiny("fra-eng")
    assert tiny_entry["id"] == "opus-mt_tiny_fra-eng"
    assert tiny_entry["source"] == "fr"
    assert tiny_entry["target"] == "en"
    assert tiny_entry["runtime"] == "tflite"
    assert tiny_entry["revision"] == "rev123"
    assert {f["name"] for f in tiny_entry["files"]} == {
        "model.tflite", "source.spm", "target.spm", "vocab.json", "config.json"
    }
    assert all(f["sha256"] == f"sha-{f['name']}" for f in tiny_entry["files"])

    fake_root = tmp_path / "repo"
    (fake_root / "tools/translation").mkdir(parents=True)
    (fake_root / "android/app/src/main/assets").mkdir(parents=True)
    monkeypatch.setattr(generate_catalog, "__file__", str(fake_root / "tools/translation/generate_catalog.py"))

    marian_dir = tmp_path / "marian"
    marian_dir.mkdir()
    (marian_dir / "marian-en-ru.json").write_text(
        json.dumps({"id": "marian-en-ru", "runtime": "marian", "files": []}),
        encoding="utf-8",
    )

    speech = {"id": "sts-sensevoice", "runtime": "speech", "files": []}
    (fake_root / "android/app/src/main/assets/translation-models.json").write_text(
        json.dumps([speech]), encoding="utf-8",
    )
    monkeypatch.setattr(sys, "argv", ["generate_catalog.py", "--marian-directory", str(marian_dir)])
    generate_catalog.main()

    catalog = json.loads((fake_root / "android/app/src/main/assets/translation-models.json").read_text(encoding="utf-8"))
    dicts = json.loads(
        (fake_root / "android/app/src/main/assets/translation-ocr-dictionaries.json").read_text(encoding="utf-8")
    )
    assert any(p["id"] == "marian-en-ru" for p in catalog)
    assert catalog.count(speech) == 1
    assert dicts["paddle-v6-rec"] == ["a", "b", "я"]
    assert hashlib.sha256(yml_bytes).hexdigest() == yml_sha


def test_generate_catalog_preserves_external_packs_and_handles_null_card_data(monkeypatch, tmp_path):
    yaml_mod = types.ModuleType("yaml")
    yaml_mod.safe_load = lambda raw: {"PostProcess": {"character_dict": ["a"]}}
    monkeypatch.setitem(sys.modules, "yaml", yaml_mod)
    if str(TOOLS_DIR) not in sys.path:
        monkeypatch.syspath_prepend(str(TOOLS_DIR))
    generate_catalog = importlib.reload(importlib.import_module("generate_catalog"))

    yml_bytes = b"PostProcess:\n  character_dict: [a]\n"

    def fake_fetch(url):
        if "api/models/" in url:
            siblings = [
                {"rfilename": f, "size": 12, "lfs": {"sha256": f"sha-{f}"}}
                for f in (
                    "model.tflite", "source.spm", "target.spm", "vocab.json", "config.json",
                    "generation_config.json", "onnx/encoder_model_quantized.onnx",
                    "onnx/decoder_model_quantized.onnx", "onnx/decoder_with_past_model_quantized.onnx",
                    "sentencepiece.bpe.model", "tokenizer.json", "encoder_model.onnx", "decoder_model.onnx",
                    "preprocessor_config.json", "vocab.txt", "detector.onnx", "inference.onnx", "lama_fp32.onnx",
                )
            ]
            siblings.append({"rfilename": "inference.yml", "size": len(yml_bytes)})
            return json.dumps({"sha": "rev999", "cardData": None, "siblings": siblings}).encode("utf-8")
        return yml_bytes

    monkeypatch.setattr(generate_catalog, "fetch", fake_fetch)

    fake_root = tmp_path / "repo2"
    (fake_root / "tools/translation").mkdir(parents=True)
    (fake_root / "android/app/src/main/assets").mkdir(parents=True)
    monkeypatch.setattr(generate_catalog, "__file__", str(fake_root / "tools/translation/generate_catalog.py"))

    marian_dir = tmp_path / "marian_partial"
    marian_dir.mkdir()
    (marian_dir / "marian-en-ru.json").write_text(
        json.dumps({"id": "marian-en-ru", "runtime": "marian", "files": []}),
        encoding="utf-8",
    )

    existing_packs = [
        {"id": "sts-sensevoice", "runtime": "speech", "files": []},
        {"id": "offline-agent-qwen35", "runtime": "offline_agent", "files": []},
        {"id": "local-llm-qwen3-1.7b", "runtime": "local_llm", "files": []},
        {"id": "marian-ja-ru", "runtime": "marian", "files": []},
    ]
    (fake_root / "android/app/src/main/assets/translation-models.json").write_text(
        json.dumps(existing_packs), encoding="utf-8",
    )
    monkeypatch.setattr(sys, "argv", ["generate_catalog.py", "--marian-directory", str(marian_dir)])
    generate_catalog.main()

    catalog = json.loads((fake_root / "android/app/src/main/assets/translation-models.json").read_text(encoding="utf-8"))
    ids = {p["id"] for p in catalog}
    assert {"sts-sensevoice", "offline-agent-qwen35", "local-llm-qwen3-1.7b", "marian-en-ru", "marian-ja-ru"}.issubset(ids)


def test_verify_marian_rejects_empty_dir_and_duplicate_zip_entries(monkeypatch, tmp_path):
    _install_fake_ml_modules(monkeypatch, tmp_path)
    verify_marian = importlib.reload(importlib.import_module("verify_marian"))

    empty_dir = tmp_path / "empty_packs"
    empty_dir.mkdir()
    monkeypatch.setattr(sys, "argv", ["verify_marian.py", str(empty_dir)])
    with pytest.raises(ValueError, match="No marian-\\*-ru.json manifests"):
        verify_marian.main()

    dup_dir = tmp_path / "dup_packs"
    dup_dir.mkdir()
    payload = b"abc"
    sha = hashlib.sha256(payload).hexdigest()
    (dup_dir / "marian-en-ru.json").write_text(
        json.dumps({"id": "marian-en-ru", "files": [{"name": "config.json", "bytes": 3, "sha256": sha}]}),
        encoding="utf-8",
    )
    with zipfile.ZipFile(dup_dir / "marian-en-ru.zip", "w") as archive:
        archive.writestr("config.json", payload)
        archive.writestr("config.json", payload)
    monkeypatch.setattr(sys, "argv", ["verify_marian.py", str(dup_dir)])
    with pytest.raises(ValueError, match="Duplicate entries"):
        verify_marian.main()


def test_verify_marian_validates_entry_metadata_streams_before_move_and_handles_missing_unk(monkeypatch, tmp_path):
    _install_fake_ml_modules(monkeypatch, tmp_path)
    verify_marian = importlib.reload(importlib.import_module("verify_marian"))

    def _make_zip(path, entries):
        with zipfile.ZipFile(path, "w") as archive:
            for item in entries:
                name, data = item[0], item[1]
                info = zipfile.ZipInfo(name)
                if len(item) > 2:
                    info.external_attr = item[2]
                archive.writestr(info, data)

    # Reserved Windows names, trailing dot/space, and symlinks must be rejected without writing files.
    for bad_name in ("CON.json", "aux", "model.bin.", "model.bin "):
        zip_path = tmp_path / "bad.zip"
        payload = b"ok"
        sha = hashlib.sha256(payload).hexdigest()
        _make_zip(zip_path, [(bad_name, payload)])
        stage = tmp_path / "stage_bad"
        stage.mkdir(exist_ok=True)
        pack = {"id": "marian-en-ru", "files": [{"name": bad_name, "bytes": 2, "sha256": sha}]}
        with pytest.raises(ValueError, match="Unsafe"):
            verify_marian.extract_and_verify_archive(pack, zip_path, stage)
        assert list(stage.iterdir()) == []

    # NUL byte in entry name must be rejected directly even though zipfile truncates NUL on readback.
    stage_nul = tmp_path / "stage_nul"
    stage_nul.mkdir()
    with pytest.raises(ValueError, match="Unsafe"):
        verify_marian._validate_entry_name("bad\x00name", stage_nul)

    symlink_zip = tmp_path / "symlink.zip"
    payload = b"target"
    sha = hashlib.sha256(payload).hexdigest()
    _make_zip(symlink_zip, [("config.json", payload, 0o120777 << 16)])
    stage_sym = tmp_path / "stage_sym"
    stage_sym.mkdir()
    pack_sym = {"id": "marian-en-ru", "files": [{"name": "config.json", "bytes": len(payload), "sha256": sha}]}
    with pytest.raises(ValueError, match="Disallowed archive entry type"):
        verify_marian.extract_and_verify_archive(pack_sym, symlink_zip, stage_sym)
    assert list(stage_sym.iterdir()) == []

    # SHA-256 mismatch and size mismatch must leave staging dir completely empty (temp file cleaned up).
    bad_sha_zip = tmp_path / "bad_sha.zip"
    _make_zip(bad_sha_zip, [("config.json", b"abcd")])
    stage_sha = tmp_path / "stage_sha"
    stage_sha.mkdir()
    pack_sha = {"id": "marian-en-ru", "files": [{"name": "config.json", "bytes": 4, "sha256": "0" * 64}]}
    with pytest.raises(ValueError, match="SHA-256 mismatch"):
        verify_marian.extract_and_verify_archive(pack_sha, bad_sha_zip, stage_sha)
    assert list(stage_sha.iterdir()) == []

    bad_size_zip = tmp_path / "bad_size.zip"
    _make_zip(bad_size_zip, [("config.json", b"abcdef")])
    stage_size = tmp_path / "stage_size"
    stage_size.mkdir()
    pack_size = {"id": "marian-en-ru", "files": [{"name": "config.json", "bytes": 4, "sha256": hashlib.sha256(b"abcdef").hexdigest()}]}
    with pytest.raises(ValueError, match="Size mismatch"):
        verify_marian.extract_and_verify_archive(pack_size, bad_size_zip, stage_size)
    assert list(stage_size.iterdir()) == []

    # Missing <unk> without unk_token_id raises descriptive ValueError instead of KeyError.
    model_dir = tmp_path / "missing_unk"
    model_dir.mkdir()
    (model_dir / "config.json").write_text(json.dumps({"eos_token_id": 2, "pad_token_id": 0}), encoding="utf-8")
    (model_dir / "vocab.json").write_text(json.dumps({"Пр": 3}), encoding="utf-8")
    with pytest.raises(ValueError, match="missing '<unk>' token"):
        verify_marian.run({"id": "marian-en-ru", "source": "en"}, model_dir)


def test_generate_catalog_security_and_atomic_write(monkeypatch, tmp_path):
    yaml_mod = types.ModuleType("yaml")
    yaml_mod.safe_load = lambda raw: {"PostProcess": {"character_dict": ["a"]}}
    monkeypatch.setitem(sys.modules, "yaml", yaml_mod)
    if str(TOOLS_DIR) not in sys.path:
        monkeypatch.syspath_prepend(str(TOOLS_DIR))
    generate_catalog = importlib.reload(importlib.import_module("generate_catalog"))

    # HTTP URLs and HTTPS->HTTP redirects must be rejected.
    with pytest.raises(ValueError, match="non-HTTPS"):
        generate_catalog.fetch("http://example.com/model.yml")

    handler = generate_catalog._HttpsOnlyRedirectHandler()
    with pytest.raises(ValueError, match="non-HTTPS"):
        handler.redirect_request(None, None, 302, "Found", {}, "http://example.com/downgrade")

    class _LargeResp:
        def __init__(self, chunk, count):
            self._chunks = [chunk] * count

        def read(self, _n):
            return self._chunks.pop(0) if self._chunks else b""

    with pytest.raises(ValueError, match="exceeds maximum allowed size"):
        generate_catalog._read_bounded(_LargeResp(b"x" * 1024, 5), 2048)

    # Bad inference.yml SHA-256 must abort BEFORE overwriting existing catalog.json.
    import threading
    yml_bytes = b"PostProcess:\n  character_dict: [a]\n"
    yml_lock = threading.Lock()
    yml_fetches = 0

    def fake_fetch(url):
        nonlocal yml_fetches
        if "api/models/" in url:
            siblings = [
                {"rfilename": f, "size": 12, "lfs": {"sha256": f"sha-{f}"}}
                for f in (
                    "model.tflite", "source.spm", "target.spm", "vocab.json", "config.json",
                    "generation_config.json", "onnx/encoder_model_quantized.onnx",
                    "onnx/decoder_model_quantized.onnx", "onnx/decoder_with_past_model_quantized.onnx",
                    "sentencepiece.bpe.model", "tokenizer.json", "encoder_model.onnx", "decoder_model.onnx",
                    "preprocessor_config.json", "vocab.txt", "detector.onnx", "inference.onnx", "lama_fp32.onnx",
                )
            ]
            siblings.append({"rfilename": "inference.yml", "size": len(yml_bytes)})
            return json.dumps({"sha": "rev1", "cardData": {"license": "mit"}, "siblings": siblings}).encode("utf-8")
        with yml_lock:
            yml_fetches += 1
            count = yml_fetches
        # 4 EXTRA_PACKS fetch inference.yml during package(); later verification fetches get tampered bytes.
        return yml_bytes if count <= 4 else b"tampered-yml"

    monkeypatch.setattr(generate_catalog, "fetch", fake_fetch)
    fake_root = tmp_path / "repo_atomic"
    (fake_root / "tools/translation").mkdir(parents=True)
    assets_dir = fake_root / "android/app/src/main/assets"
    assets_dir.mkdir(parents=True)
    catalog_path = assets_dir / "translation-models.json"
    original_content = json.dumps([{"id": "keep-me", "runtime": "speech", "files": []}])
    catalog_path.write_text(original_content, encoding="utf-8")
    monkeypatch.setattr(generate_catalog, "__file__", str(fake_root / "tools/translation/generate_catalog.py"))
    monkeypatch.setattr(sys, "argv", ["generate_catalog.py"])
    with pytest.raises(ValueError, match="Unexpected Paddle configuration"):
        generate_catalog.main()
    assert catalog_path.read_text(encoding="utf-8") == original_content

    # Non-dict existing entry (null) must fail with ValueError instead of AttributeError.
    catalog_path.write_text("[null]", encoding="utf-8")
    with pytest.raises(ValueError, match="JSON object"):
        generate_catalog.main()


def test_export_marian_deterministic_zip_license_and_https_fallback(monkeypatch, tmp_path):
    _install_fake_ml_modules(monkeypatch, tmp_path)
    export_marian = importlib.reload(importlib.import_module("export_marian"))

    # Remove LICENSE from stub model so fallback HTTPS download path runs.
    license_file = tmp_path / "hf_model" / "LICENSE"
    license_file.unlink()

    called_urls = []
    real_download = export_marian._download_https_bytes

    def fake_download(url, timeout=20, max_bytes=export_marian.MAX_LICENSE_BYTES, expected_sha256=None):
        called_urls.append((url, timeout))
        return b"Apache License 2.0\n"

    monkeypatch.setattr(export_marian, "_download_https_bytes", fake_download)
    out_dir = tmp_path / "out_det"
    out_dir.mkdir()
    export_marian.export("en", out_dir, license_name="apache-2.0")
    assert called_urls == [(export_marian.APACHE_2_URL, 20)]

    with zipfile.ZipFile(out_dir / "marian-en-ru.zip") as archive:
        for info in archive.infolist():
            assert info.date_time == (2020, 1, 1, 0, 0, 0)
            assert info.create_system == 3

    # Non-apache custom license without repo LICENSE* file must fail loudly.
    with pytest.raises(ValueError, match="No LICENSE\\* file found"):
        export_marian.export("en", out_dir, license_name="mit")

    # Symlink guard on copy rejects symlinks when platform supports creating them.
    target = tmp_path / "real.txt"
    target.write_text("data", encoding="utf-8")
    link = tmp_path / "link.txt"
    try:
        link.symlink_to(target)
    except OSError:
        pass
    else:
        with pytest.raises(ValueError, match="symlink"):
            export_marian._copy_regular_file(link, tmp_path / "copied.txt")

    # HTTP URL rejected by redirect/initial check.
    with pytest.raises(ValueError, match="non-HTTPS"):
        real_download("http://example.com/LICENSE.txt")

    # HTTPS->HTTP redirect rejected by _HttpsOnlyRedirectHandler.
    handler = export_marian._HttpsOnlyRedirectHandler()
    with pytest.raises(ValueError, match="non-HTTPS"):
        handler.redirect_request(None, None, 302, "Found", {}, "http://example.com/downgrade")


def test_export_marian_download_limits_errors_and_cli(monkeypatch, tmp_path):
    _install_fake_ml_modules(monkeypatch, tmp_path)
    export_marian = importlib.reload(importlib.import_module("export_marian"))
    import urllib.request

    # _HttpsOnlyRedirectHandler accepts HTTPS redirect.
    handler = export_marian._HttpsOnlyRedirectHandler()
    req = urllib.request.Request("https://example.com/start")
    redirected = handler.redirect_request(req, None, 302, "Found", {}, "https://example.com/final")
    assert redirected is not None and redirected.full_url == "https://example.com/final"

    class _FakeResp:
        def __init__(self, chunks, final_url="https://example.com/file"):
            self._chunks = list(chunks)
            self._url = final_url

        def __enter__(self):
            return self

        def __exit__(self, *_exc):
            return False

        def geturl(self):
            return self._url

        def read(self, _n):
            return self._chunks.pop(0) if self._chunks else b""

    class _FakeOpener:
        def __init__(self, resp):
            self._resp = resp

        def open(self, _url, timeout=20):
            return self._resp

    # Chunked HTTPS download succeeds with matching SHA-256.
    data = b"hello-apache-license"
    sha = hashlib.sha256(data).hexdigest()
    monkeypatch.setattr(urllib.request, "build_opener", lambda *_h: _FakeOpener(_FakeResp([b"hello-", b"apache-license"])))
    assert export_marian._download_https_bytes("https://example.com/lic", expected_sha256=sha) == data

    # Oversized download and SHA-256 mismatch fail loudly.
    monkeypatch.setattr(urllib.request, "build_opener", lambda *_h: _FakeOpener(_FakeResp([b"12345", b"67890"])))
    with pytest.raises(ValueError, match="maximum allowed size"):
        export_marian._download_https_bytes("https://example.com/lic", max_bytes=6)

    monkeypatch.setattr(urllib.request, "build_opener", lambda *_h: _FakeOpener(_FakeResp([b"wrong"])))
    with pytest.raises(ValueError, match="SHA-256 mismatch"):
        export_marian._download_https_bytes("https://example.com/lic", expected_sha256=sha)

    # Non-regular file checks in _copy_regular_file and staging archive cleanup on failure.
    dir_src = tmp_path / "subdir_src"
    dir_src.mkdir()
    with pytest.raises(ValueError, match="regular file"):
        export_marian._copy_regular_file(dir_src, tmp_path / "out_copy")

    import os
    out_dir = tmp_path / "out_fail_replace"
    out_dir.mkdir()
    orig_replace = os.replace
    monkeypatch.setattr(os, "replace", lambda _s, _d: (_ for _ in ()).throw(OSError("disk error")))
    with pytest.raises(OSError, match="disk error"):
        export_marian.export("en", out_dir)
    assert list(out_dir.glob("*.tmp")) == []
    monkeypatch.setattr(os, "replace", orig_replace)

    # Blank --license rejected; valid CLI invokes export() for requested --source.
    cli_out = tmp_path / "cli_out"
    monkeypatch.setattr(sys, "argv", ["export_marian.py", str(cli_out), "--license", "   "])
    with pytest.raises(SystemExit):
        export_marian.main()

    called = []
    monkeypatch.setattr(export_marian, "export", lambda src, out, license_name: called.append((src, out, license_name)))
    monkeypatch.setattr(sys, "argv", ["export_marian.py", str(cli_out), "--source", "en", "--license", "Apache-2.0"])
    export_marian.main()
    assert called == [("en", cli_out.resolve(), "Apache-2.0")]


def test_generate_catalog_retry_list_license_and_error_paths(monkeypatch, tmp_path):
    yaml_mod = types.ModuleType("yaml")
    yaml_mod.safe_load = lambda raw: {"PostProcess": {"character_dict": ["a"]}}
    monkeypatch.setitem(sys.modules, "yaml", yaml_mod)
    if str(TOOLS_DIR) not in sys.path:
        monkeypatch.syspath_prepend(str(TOOLS_DIR))
    generate_catalog = importlib.reload(importlib.import_module("generate_catalog"))
    import os
    import time
    import urllib.error
    import urllib.request

    # _HttpsOnlyRedirectHandler accepts HTTPS redirect.
    handler = generate_catalog._HttpsOnlyRedirectHandler()
    req = urllib.request.Request("https://example.com/start")
    assert handler.redirect_request(req, None, 302, "Found", {}, "https://example.com/ok").full_url == "https://example.com/ok"

    # _fetch retries transient URLError and succeeds; 3 consecutive failures re-raise.
    slept = []
    monkeypatch.setattr(time, "sleep", lambda s: slept.append(s))

    class _OkResp:
        def __enter__(self):
            return self

        def __exit__(self, *_exc):
            return False

        def geturl(self):
            return "https://example.com/ok"

        def read(self, _n):
            data = getattr(self, "_done", False)
            self._done = True
            return b"" if data else b"payload"

    attempts = 0

    class _FlakyOpener:
        def open(self, _url, timeout=20):
            nonlocal attempts
            attempts += 1
            if attempts < 2:
                raise urllib.error.URLError("transient")
            return _OkResp()

    monkeypatch.setattr(urllib.request, "build_opener", lambda *_h: _FlakyOpener())
    assert generate_catalog.fetch("https://example.com/ok") == b"payload"
    assert slept == [1]

    class _AlwaysFailOpener:
        def open(self, _url, timeout=20):
            raise urllib.error.URLError("down")

    monkeypatch.setattr(urllib.request, "build_opener", lambda *_h: _AlwaysFailOpener())
    with pytest.raises(urllib.error.URLError):
        generate_catalog.fetch("https://example.com/down")

    # _atomic_write_text cleans up temporary file on failure.
    orig_replace = os.replace
    monkeypatch.setattr(os, "replace", lambda _s, _d: (_ for _ in ()).throw(OSError("atomic fail")))
    with pytest.raises(OSError, match="atomic fail"):
        generate_catalog._atomic_write_text(tmp_path / "cat.json", "[]")
    assert list(tmp_path.glob("*.tmp")) == []
    monkeypatch.setattr(os, "replace", orig_replace)

    # package() fetches non-LFS file bytes and joins list-typed license with OR.
    monkeypatch.setattr(
        generate_catalog,
        "fetch",
        lambda url: json.dumps({
            "sha": "abc",
            "cardData": {"license": ["apache-2.0", " ", "mit"]},
            "siblings": [{"rfilename": "cfg.json"}],
        }).encode("utf-8") if "api/models/" in url else b"cfg-data",
    )
    pkg = generate_catalog.package("p1", "org/p1", "onnx", ["cfg.json"], "en", "ru")
    assert pkg["license"] == "apache-2.0 OR mit"
    assert pkg["files"][0]["bytes"] == len(b"cfg-data")
    assert pkg["files"][0]["sha256"] == hashlib.sha256(b"cfg-data").hexdigest()

    # Non-array existing catalog and non-object Marian manifest fail clearly.
    monkeypatch.setattr(
        generate_catalog,
        "fetch",
        lambda url: json.dumps({
            "sha": "r",
            "cardData": {"license": "mit"},
            "siblings": [
                {"rfilename": f, "size": 1, "lfs": {"sha256": "0" * 64}}
                for f in (
                    "model.tflite", "source.spm", "target.spm", "vocab.json", "config.json",
                    "generation_config.json", "onnx/encoder_model_quantized.onnx",
                    "onnx/decoder_model_quantized.onnx", "onnx/decoder_with_past_model_quantized.onnx",
                    "sentencepiece.bpe.model", "tokenizer.json", "encoder_model.onnx", "decoder_model.onnx",
                    "preprocessor_config.json", "vocab.txt", "detector.onnx", "inference.onnx", "lama_fp32.onnx",
                    "inference.yml",
                )
            ],
        }).encode("utf-8"),
    )
    fake_root = tmp_path / "repo_errs"
    (fake_root / "tools/translation").mkdir(parents=True)
    assets = fake_root / "android/app/src/main/assets"
    assets.mkdir(parents=True)
    cat = assets / "translation-models.json"
    monkeypatch.setattr(generate_catalog, "__file__", str(fake_root / "tools/translation/generate_catalog.py"))

    cat.write_text("{}", encoding="utf-8")
    monkeypatch.setattr(sys, "argv", ["generate_catalog.py"])
    with pytest.raises(ValueError, match="JSON array"):
        generate_catalog.main()

    cat.write_text("[]", encoding="utf-8")
    marian_dir = tmp_path / "marian_bad"
    marian_dir.mkdir()
    (marian_dir / "marian-en-ru.json").write_text("[]", encoding="utf-8")
    monkeypatch.setattr(sys, "argv", ["generate_catalog.py", "--marian-directory", str(marian_dir)])
    with pytest.raises(ValueError, match="JSON object"):
        generate_catalog.main()


def test_verify_marian_validation_branches_and_past_kv_step(monkeypatch, tmp_path):
    _install_fake_ml_modules(monkeypatch, tmp_path)
    verify_marian = importlib.reload(importlib.import_module("verify_marian"))

    stage = tmp_path / "stage_v"
    stage.mkdir()

    # Archive entry name checks: empty, slash, traversal.
    for bad in ("", "sub/file.bin", ".."):
        with pytest.raises(ValueError, match="Unsafe"):
            verify_marian._validate_entry_name(bad, stage)

    # Entry set mismatch, invalid declared size, invalid declared SHA-256.
    zp = tmp_path / "mismatch.zip"
    with zipfile.ZipFile(zp, "w") as zf:
        zf.writestr("config.json", b"{}")
    with pytest.raises(ValueError, match="Archive entries mismatch"):
        verify_marian.extract_and_verify_archive(
            {"id": "m", "files": [{"name": "other.json", "bytes": 2, "sha256": "0" * 64}]},
            zp,
            stage,
        )
    with pytest.raises(ValueError, match="Invalid declared size"):
        verify_marian.extract_and_verify_archive(
            {"id": "m", "files": [{"name": "config.json", "bytes": True, "sha256": "0" * 64}]},
            zp,
            stage,
        )
    with pytest.raises(ValueError, match="Invalid declared SHA-256"):
        verify_marian.extract_and_verify_archive(
            {"id": "m", "files": [{"name": "config.json", "bytes": 2, "sha256": "not-sha"}]},
            zp,
            stage,
        )

    # Exercise past_key_values -> present carry-over, missing EOS failure, and non-Cyrillic output failure.
    model_dir = tmp_path / "kv_model"
    model_dir.mkdir()
    (model_dir / "config.json").write_text(
        json.dumps({"eos_token_id": 2, "pad_token_id": 0, "decoder_start_token_id": 0}),
        encoding="utf-8",
    )
    (model_dir / "vocab.json").write_text(json.dumps({"<unk>": 1, "Пр": 3, "ив": 4}), encoding="utf-8")

    class _Node:
        def __init__(self, name):
            self.name = name

    class _Logits:
        def __init__(self, scores):
            self._s = list(scores)

        def __getitem__(self, _idx):
            return self._s

    def make_session_cls(mode):
        class _Sess:
            step = 0

            def __init__(self, path, **_kw):
                self.name = Path(path).name

            def get_inputs(self):
                if "with_past" in self.name:
                    return [_Node("input_ids"), _Node("past_key_values.0.key")]
                return [_Node("input_ids"), _Node("encoder_attention_mask"), _Node("encoder_hidden_states")]

            def get_outputs(self):
                return [_Node("logits"), _Node("present.0.key")]

            def run(self, _outs, inputs):
                if "encoder_model" in self.name:
                    return [[[0.1]]]
                _Sess.step += 1
                if "with_past" in self.name:
                    assert inputs["past_key_values.0.key"] == "kv-state"
                if mode == "no_eos":
                    return [_Logits([-1e9, -1e9, -1e9, 10.0, 0.0]), "kv-state"]
                return [_Logits([-1e9, -1e9, 10.0, 0.0, 0.0] if _Sess.step >= 2 else [-1e9, -1e9, -1e9, 10.0, 0.0]), "kv-state"]

        return _Sess

    import onnxruntime
    import sentencepiece

    monkeypatch.setattr(verify_marian, "InferenceSession", make_session_cls("ok"))
    assert verify_marian.run({"id": "marian-en-ru", "source": "en"}, model_dir) == "Првет"

    monkeypatch.setattr(verify_marian, "InferenceSession", make_session_cls("no_eos"))
    with pytest.raises(ValueError, match="EOS-terminated"):
        verify_marian.run({"id": "marian-en-ru", "source": "en"}, model_dir)

    class _LatinSpm:
        def __init__(self, model_file):
            pass

        def encode_as_pieces(self, _text):
            return ["Пр"]

        def decode_pieces(self, _pieces):
            return "abc"

    monkeypatch.setattr(verify_marian, "InferenceSession", make_session_cls("ok"))
    monkeypatch.setattr(verify_marian.spm, "SentencePieceProcessor", _LatinSpm)
    with pytest.raises(ValueError, match="unexpected output"):
        verify_marian.run({"id": "marian-en-ru", "source": "en"}, model_dir)
