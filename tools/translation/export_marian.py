"""Build the four downloadable Marian packages in a directory outside the worktree."""

import argparse
import hashlib
import json
from pathlib import Path
import shutil
import tempfile
import zipfile

from huggingface_hub import snapshot_download
from optimum.exporters.onnx import main_export
from onnxruntime.quantization import QuantType, quantize_dynamic

MODELS = {
    "en": ("Helsinki-NLP/opus-mt-en-ru", "bb09c99d180016eac6819df3dae68edb1690fdee"),
    "ja": ("Helsinki-NLP/opus-mt-ja-ru", "a6c096d3caf5f4506aaf7e8a398f5f59c773a522"),
    "ko": ("Helsinki-NLP/opus-mt-ko-ru", "308e208964bb8fd1ece7e62a055f59f59ba42f99"),
    "zh": ("Hosstia/opus-mt-zh-ru-opus-mp", "59840593fe28cd4d8e099b9747b3852cc73f33dc"),
}
GRAPHS = ("encoder_model", "decoder_model", "decoder_with_past_model")
VOCABULARY = ("source.spm", "target.spm", "vocab.json", "config.json", "generation_config.json")


def export(source, output):
    repo, revision = MODELS[source]
    model = Path(snapshot_download(repo, revision=revision, allow_patterns=[
        *VOCABULARY, "tokenizer_config.json", "special_tokens_map.json",
        "model.safetensors", "pytorch_model.bin", "README.md", "LICENSE*",
    ]))
    pack_id = f"marian-{source}-ru"
    with tempfile.TemporaryDirectory(prefix=pack_id) as temporary:
        work = Path(temporary)
        main_export(str(model), work / "float", task="text2text-generation-with-past",
                    opset=17, no_post_process=True, device="cpu", do_validation=True)
        staging = work / "package"
        staging.mkdir()
        for graph in GRAPHS:
            quantize_dynamic(
                work / "float" / f"{graph}.onnx", staging / f"{graph}_int8.onnx",
                weight_type=QuantType.QInt8, per_channel=True, op_types_to_quantize=["MatMul"],
                extra_options={"MatMulConstBOnly": True},
            )
        for filename in (*VOCABULARY, "README.md"):
            file = model / filename
            if file.exists():
                shutil.copyfile(file, staging / filename)
        licenses = list(model.glob("LICENSE*"))
        if licenses:
            for file in licenses:
                shutil.copyfile(file, staging / file.name)
        else:
            from urllib.request import urlretrieve
            urlretrieve("https://www.apache.org/licenses/LICENSE-2.0.txt", staging / "LICENSE.txt")
        contents = []
        pack_rev = revision + "-onnx1"
        release = "https://github.com/Blank12980/MBrowser/releases/download/translation-models-v1"
        with zipfile.ZipFile(output / f"{pack_id}.zip", "w", zipfile.ZIP_DEFLATED, compresslevel=1) as archive:
            for file in sorted(staging.iterdir()):
                with file.open("rb") as stream:
                    digest = hashlib.file_digest(stream, "sha256").hexdigest()
                contents.append(dict(name=file.name, url=f"{release}/{pack_id}.zip",
                                     bytes=file.stat().st_size, sha256=digest))
                archive.write(file, arcname=file.name)
        manifest = dict(id=pack_id, source=source, target="ru", runtime="marian",
                        repository=repo, revision=pack_rev, license="apache-2.0",
                        archiveUrl=f"{release}/{pack_id}.zip", files=contents)
        (output / f"{pack_id}.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--source", choices=tuple(MODELS))
    args = parser.parse_args()
    output = args.output.resolve()
    if output.is_relative_to(Path(__file__).resolve().parents[2]):
        parser.error("Model artifacts must be built outside the workspace.")
    output.mkdir(parents=True, exist_ok=True)
    for source in (args.source,) if args.source else MODELS:
        export(source, output)


if __name__ == "__main__":
    main()
