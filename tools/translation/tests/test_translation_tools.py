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
