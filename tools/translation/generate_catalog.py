"""Regenerate app model manifests from the model repositories.

Downloads metadata only. The Android app downloads the pinned model files on request.
"""

import argparse
import concurrent.futures
import hashlib
import json
import os
from pathlib import Path
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import yaml


DEFAULT_MAX_FETCH_BYTES = 16 * 1024 * 1024
_READ_CHUNK_BYTES = 65536


TINY_PAIRS = (
    "fra-eng kor-eng eng-rus eng-fra deu-eng ita-eng eng-deu nld-eng rus-eng "
    "ara-eng zho-eng cat-spa cat-eng spa-glg spa-eus ell-eng eng-tur tur-eng "
    "spa-cat eng-spa spa-eng eng-cat eng-nld eng-ita eng-ell"
).split()

LANGUAGES = dict(zip(
    "fra eng kor rus deu ita nld ara zho cat spa glg eus ell tur".split(),
    "fr en ko ru de it nl ar zh ca es gl eu el tr".split(),
))


class _HttpsOnlyRedirectHandler(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        _require_https(newurl)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def _require_https(url):
    parsed = urllib.parse.urlsplit(url)
    if parsed.scheme.lower() != "https" or not parsed.netloc:
        raise ValueError(f"Refusing non-HTTPS URL: {url!r}")


def _read_bounded(response, max_bytes):
    chunks = []
    total = 0
    while True:
        chunk = response.read(_READ_CHUNK_BYTES)
        if not chunk:
            break
        total += len(chunk)
        if total > max_bytes:
            raise ValueError(f"Response exceeds maximum allowed size of {max_bytes} bytes")
        chunks.append(chunk)
    return b"".join(chunks)


def _atomic_write_text(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=f".{path.name}.", suffix=".tmp", dir=path.parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as stream:
            stream.write(text)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(tmp_name, path)
    except Exception:
        try:
            os.unlink(tmp_name)
        except OSError:
            pass
        raise


def fetch(url, max_bytes=DEFAULT_MAX_FETCH_BYTES):
    _require_https(url)
    opener = urllib.request.build_opener(_HttpsOnlyRedirectHandler())
    for attempt in range(3):
        try:
            with opener.open(url, timeout=20) as response:
                final_url = response.geturl()
                if final_url:
                    _require_https(final_url)
                return _read_bounded(response, max_bytes)
        except (urllib.error.URLError, OSError):
            if attempt == 2:
                raise
            time.sleep(1 << attempt)
    raise AssertionError()


def package(pack_id, repo, runtime, files, source="", target=""):
    info = json.loads(fetch(f"https://huggingface.co/api/models/{repo}?blobs=true"))
    revision = info["sha"]
    siblings = {entry["rfilename"]: entry for entry in info["siblings"]}
    contents = []
    for name in files:
        entry = siblings[name]
        url = f"https://huggingface.co/{repo}/resolve/{revision}/{name}"
        if entry.get("lfs"):
            digest = entry["lfs"].get("sha256") or entry["lfs"]["oid"]
            size = entry["size"]
        else:
            data = fetch(url)
            digest = hashlib.sha256(data).hexdigest()
            size = len(data)
        contents.append(dict(name=name, url=url, bytes=size, sha256=digest))
    card = info.get("cardData") or {}
    raw_license = card.get("license")
    if isinstance(raw_license, list):
        license_str = " OR ".join(str(item).strip() for item in raw_license if str(item).strip())
    else:
        license_str = str(raw_license or "")
    return dict(id=pack_id, source=source, target=target, runtime=runtime, repository=repo,
                revision=revision, license=license_str,
                files=contents)


def tiny(pair):
    source, target = map(LANGUAGES.__getitem__, pair.split("-"))
    model = "opus-mt_tiny_" + pair
    return package(model, "Helsinki-NLP/" + model, "tflite",
                   ["model.tflite", "source.spm", "target.spm", "vocab.json", "config.json"],
                   source, target)


EXTRA_PACKS = [
    ("nllb-200-600m", "Xenova/nllb-200-distilled-600M", "nllb",
     ["onnx/encoder_model_quantized.onnx", "onnx/decoder_model_quantized.onnx",
      "onnx/decoder_with_past_model_quantized.onnx", "sentencepiece.bpe.model", "tokenizer.json",
      "config.json", "generation_config.json"]),
    ("manga-ocr", "mayocream/manga-ocr-onnx", "ocr",
     ["encoder_model.onnx", "decoder_model.onnx", "preprocessor_config.json", "vocab.txt",
      "config.json", "generation_config.json"]),
    ("comic-detector", "ogkalu/comic-text-and-bubble-detector", "detector",
     ["detector.onnx"]),
    ("paddle-v6-det", "PaddlePaddle/PP-OCRv6_small_det_onnx", "detector",
     ["inference.onnx", "inference.yml"]),
    ("paddle-v6-rec", "PaddlePaddle/PP-OCRv6_small_rec_onnx", "ocr",
     ["inference.onnx", "inference.yml"]),
    ("paddle-v5-ko", "PaddlePaddle/korean_PP-OCRv5_mobile_rec_onnx", "ocr",
     ["inference.onnx", "inference.yml"]),
    ("paddle-v5-cyrillic", "PaddlePaddle/cyrillic_PP-OCRv5_mobile_rec_onnx", "ocr",
     ["inference.onnx", "inference.yml"]),
    ("lama", "Carve/LaMa-ONNX", "inpaint", ["lama_fp32.onnx"]),
]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--marian-directory", type=Path)
    args = parser.parse_args()
    with concurrent.futures.ThreadPoolExecutor(max_workers=12) as pool:
        tiny_jobs = [pool.submit(tiny, pair) for pair in TINY_PAIRS]
        extra_jobs = [pool.submit(package, *spec) for spec in EXTRA_PACKS]
        entries = [job.result() for job in tiny_jobs + extra_jobs]
    root = Path(__file__).resolve().parents[2]
    assets = root / "android/app/src/main/assets"
    catalog = assets / "translation-models.json"
    existing = json.loads(catalog.read_text(encoding="utf-8")) if catalog.exists() else []
    if not isinstance(existing, list):
        raise ValueError("Existing catalog must be a JSON array")
    for pack in existing:
        if not isinstance(pack, dict):
            raise ValueError("Existing catalog entry must be a JSON object")
    if args.marian_directory is not None:
        for path in sorted(args.marian_directory.glob("marian-*-ru.json")):
            pack = json.loads(path.read_text(encoding="utf-8"))
            if not isinstance(pack, dict):
                raise ValueError(f"Marian manifest must be a JSON object: {path}")
            entries.append(pack)
    generated_ids = {pack["id"] for pack in entries if isinstance(pack, dict) and pack.get("id")}
    # Preserve external packs (speech, local_llm, offline_agent, slm_gguf, detectors, untouched marian).
    entries.extend(pack for pack in existing if pack.get("id") not in generated_ids)
    # Verify OCR inference.yml SHA-256 values before atomically updating the catalog.
    dictionaries = {}
    for entry in entries:
        if entry.get("id") not in {"paddle-v6-rec", "paddle-v5-ko", "paddle-v5-cyrillic"}:
            continue
        config = next(file for file in entry["files"] if file["name"] == "inference.yml")
        raw = fetch(config["url"])
        if hashlib.sha256(raw).hexdigest() != config["sha256"]:
            raise ValueError(f"Unexpected Paddle configuration for {entry['id']}")
        dictionaries[entry["id"]] = yaml.safe_load(raw)["PostProcess"]["character_dict"]
    _atomic_write_text(catalog, json.dumps(entries, ensure_ascii=False, indent=2) + "\n")
    _atomic_write_text(
        assets / "translation-ocr-dictionaries.json",
        json.dumps(dictionaries, ensure_ascii=False, separators=(",", ":")) + "\n",
    )


if __name__ == "__main__":
    main()
