"""Build the four downloadable Marian packages in a directory outside the worktree."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import tempfile
import urllib.parse
import urllib.request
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
FIXED_ZIP_TIME = (2020, 1, 1, 0, 0, 0)
APACHE_2_URL = "https://www.apache.org/licenses/LICENSE-2.0.txt"
DEFAULT_LICENSE = "apache-2.0"
MAX_LICENSE_BYTES = 2 * 1024 * 1024


class _HttpsOnlyRedirectHandler(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        _require_https(newurl)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def _require_https(url):
    parsed = urllib.parse.urlsplit(url)
    if parsed.scheme.lower() != "https" or not parsed.netloc:
        raise ValueError(f"Refusing non-HTTPS URL: {url!r}")


def _download_https_bytes(url, timeout=20, max_bytes=MAX_LICENSE_BYTES, expected_sha256=None):
    _require_https(url)
    opener = urllib.request.build_opener(_HttpsOnlyRedirectHandler())
    with opener.open(url, timeout=timeout) as response:
        final_url = response.geturl()
        if final_url:
            _require_https(final_url)
        chunks = []
        total = 0
        while True:
            chunk = response.read(65536)
            if not chunk:
                break
            total += len(chunk)
            if total > max_bytes:
                raise ValueError(f"Download exceeds maximum allowed size of {max_bytes} bytes")
            chunks.append(chunk)
    data = b"".join(chunks)
    if expected_sha256 is not None and hashlib.sha256(data).hexdigest() != expected_sha256.lower():
        raise ValueError(f"SHA-256 mismatch for downloaded resource: {url}")
    return data


def _copy_regular_file(src, dst):
    if src.is_symlink():
        raise ValueError(f"Refusing to copy symlink: {src}")
    if not src.is_file():
        raise ValueError(f"Expected regular file: {src}")
    shutil.copyfile(src, dst, follow_symlinks=False)


def export(source, output, license_name=DEFAULT_LICENSE, fallback_license_sha256=None):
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
            if file.exists() or file.is_symlink():
                _copy_regular_file(file, staging / filename)
        licenses = list(model.glob("LICENSE*"))
        if licenses:
            for file in licenses:
                _copy_regular_file(file, staging / file.name)
        elif license_name.lower() == "apache-2.0":
            license_bytes = _download_https_bytes(
                APACHE_2_URL, timeout=20, expected_sha256=fallback_license_sha256
            )
            (staging / "LICENSE.txt").write_bytes(license_bytes)
        else:
            raise ValueError(f"No LICENSE* file found in {repo} for license {license_name!r}")
        contents = []
        pack_rev = revision + "-onnx1"
        release = "https://github.com/Blank12980/MBrowser/releases/download/translation-models-v1"
        zip_path = output / f"{pack_id}.zip"
        fd, tmp_zip = tempfile.mkstemp(prefix=f".{zip_path.name}.", suffix=".tmp", dir=output)
        try:
            with os.fdopen(fd, "wb") as raw_file:
                with zipfile.ZipFile(raw_file, "w", zipfile.ZIP_DEFLATED, compresslevel=1) as archive:
                    for file in sorted(staging.iterdir()):
                        if file.is_symlink():
                            raise ValueError(f"Refusing to archive symlink: {file}")
                        if not file.is_file():
                            raise ValueError(f"Refusing to archive non-regular file: {file}")
                        data = file.read_bytes()
                        digest = hashlib.sha256(data).hexdigest()
                        contents.append(dict(name=file.name, url=f"{release}/{pack_id}.zip",
                                             bytes=len(data), sha256=digest))
                        info = zipfile.ZipInfo(file.name, date_time=FIXED_ZIP_TIME)
                        info.create_system = 3
                        info.compress_type = zipfile.ZIP_DEFLATED
                        info.external_attr = 0o644 << 16
                        archive.writestr(info, data)
                raw_file.flush()
                os.fsync(raw_file.fileno())
            os.replace(tmp_zip, zip_path)
        except Exception:
            try:
                os.unlink(tmp_zip)
            except OSError:
                pass
            raise
        manifest = dict(id=pack_id, source=source, target="ru", runtime="marian",
                        repository=repo, revision=pack_rev, license=license_name,
                        archiveUrl=f"{release}/{pack_id}.zip", files=contents)
        (output / f"{pack_id}.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--source", choices=tuple(MODELS))
    parser.add_argument("--license", default=DEFAULT_LICENSE)
    args = parser.parse_args()
    output = args.output.resolve()
    if output.is_relative_to(Path(__file__).resolve().parents[2]):
        parser.error("Model artifacts must be built outside the workspace.")
    if not args.license.strip():
        parser.error("--license must be non-empty.")
    output.mkdir(parents=True, exist_ok=True)
    for source in (args.source,) if args.source else MODELS:
        export(source, output, license_name=args.license.strip())


if __name__ == "__main__":
    main()
