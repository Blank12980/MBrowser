"""Verify package integrity and translate one sentence per exported Marian model."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import tempfile
import zipfile

import numpy as np
from onnxruntime import InferenceSession, SessionOptions
import sentencepiece as spm


SAMPLES = {
    "en": "Good morning! Where is the train station?",
    "ja": "おはようございます。駅はどこですか？",
    "ko": "안녕하세요! 기차역은 어디에 있나요?",
    "zh": "早上好！火车站在哪里？",
}

_WINDOWS_RESERVED_NAMES = {
    "CON", "PRN", "AUX", "NUL",
    *(f"COM{i}" for i in range(1, 10)),
    *(f"LPT{i}" for i in range(1, 10)),
}
_SHA256_RE = re.compile(r"^[0-9a-fA-F]{64}$")
_READ_CHUNK_BYTES = 65536


def _validate_entry_name(name, root):
    if not isinstance(name, str) or not name:
        raise ValueError(f"Unsafe archive entry name: {name!r}")
    if (
        "\x00" in name
        or "/" in name
        or "\\" in name
        or ":" in name
        or name in {".", ".."}
        or name.endswith(".")
        or name.endswith(" ")
        or Path(name).name != name
    ):
        raise ValueError(f"Unsafe archive entry name: {name!r}")
    stem = name.split(".", 1)[0].upper()
    if stem in _WINDOWS_RESERVED_NAMES:
        raise ValueError(f"Unsafe Windows reserved archive entry name: {name!r}")
    extracted = (root / name).resolve()
    if not extracted.is_relative_to(root):
        raise ValueError(f"Archive entry escapes staging dir: {name!r}")
    return extracted


def _is_symlink_info(info):
    mode = (info.external_attr >> 16) & 0o170000
    return stat.S_ISLNK(mode)


def extract_and_verify_archive(pack, zip_path, root):
    root = Path(root).resolve()
    pack_id = pack["id"]
    with zipfile.ZipFile(zip_path) as archive:
        infos = archive.infolist()
        names = [info.filename for info in infos]
        if len(names) != len(set(names)):
            raise ValueError(f"Duplicate entries in archive for {pack_id}")
        expected_names = {file["name"] for file in pack["files"]}
        if set(names) != expected_names:
            raise ValueError(f"Archive entries mismatch for {pack_id}")
        info_by_name = {info.filename: info for info in infos}
        for file in pack["files"]:
            name = file["name"]
            expected_bytes = file.get("bytes")
            expected_sha = file.get("sha256")
            if isinstance(expected_bytes, bool) or not isinstance(expected_bytes, int) or expected_bytes < 0:
                raise ValueError(f"Invalid declared size for {pack_id}/{name}")
            if not isinstance(expected_sha, str) or not _SHA256_RE.match(expected_sha):
                raise ValueError(f"Invalid declared SHA-256 for {pack_id}/{name}")
            extracted = _validate_entry_name(name, root)
            info = info_by_name[name]
            if info.is_dir() or _is_symlink_info(info):
                raise ValueError(f"Disallowed archive entry type for {pack_id}/{name}")
            if info.file_size != expected_bytes:
                raise ValueError(f"Size mismatch for {pack_id}/{name}")
            fd, tmp_name = tempfile.mkstemp(prefix=".verify-", suffix=".tmp", dir=root)
            hasher = hashlib.sha256()
            total = 0
            try:
                with archive.open(info, "r") as src, os.fdopen(fd, "wb") as dst:
                    while True:
                        chunk = src.read(_READ_CHUNK_BYTES)
                        if not chunk:
                            break
                        total += len(chunk)
                        if total > expected_bytes:
                            raise ValueError(f"Entry exceeds declared size for {pack_id}/{name}")
                        hasher.update(chunk)
                        dst.write(chunk)
                if total != expected_bytes:
                    raise ValueError(f"Size mismatch for {pack_id}/{name}")
                if hasher.hexdigest() != expected_sha.lower():
                    raise ValueError(f"SHA-256 mismatch for {pack_id}/{name}")
                os.replace(tmp_name, extracted)
            except Exception:
                try:
                    os.unlink(tmp_name)
                except OSError:
                    pass
                raise


def run(package, root):
    model = json.loads((root / "config.json").read_text(encoding="utf-8"))
    vocab = json.loads((root / "vocab.json").read_text(encoding="utf-8"))
    source = spm.SentencePieceProcessor(model_file=str(root / "source.spm"))
    target = spm.SentencePieceProcessor(model_file=str(root / "target.spm"))
    inverse = {value: key for key, value in vocab.items()}
    eos = model["eos_token_id"]
    pad = model["pad_token_id"]
    unk_id = vocab.get("<unk>")
    if unk_id is None:
        unk_id = model.get("unk_token_id")
    if unk_id is None:
        raise ValueError(f"Model {package['id']} vocab is missing '<unk>' token")
    ids = [vocab.get(piece, unk_id) for piece in source.encode_as_pieces(SAMPLES[package["source"]])] + [eos]
    options = SessionOptions()
    options.intra_op_num_threads = 2
    encoder, decoder, continued = [
        InferenceSession(str(root / f"{name}_int8.onnx"), sess_options=options,
                         providers=["CPUExecutionProvider"])
        for name in ("encoder_model", "decoder_model", "decoder_with_past_model")
    ]
    mask = np.ones((1, len(ids)), dtype=np.int64)
    memory = encoder.run(["last_hidden_state"], {
        "input_ids": np.array([ids], dtype=np.int64), "attention_mask": mask,
    })[0]
    token = model.get("decoder_start_token_id", pad)
    result = []
    state = {}
    for index in range(160):
        step = decoder if index == 0 else continued
        inputs = {}
        for entry in step.get_inputs():
            name = entry.name
            if name in {"input_ids", "decoder_input_ids"}:
                inputs[name] = np.array([[token]], dtype=np.int64)
            elif name in {"encoder_attention_mask", "attention_mask"}:
                inputs[name] = mask
            elif name == "encoder_hidden_states":
                inputs[name] = memory
            else:
                inputs[name] = state[name.replace("past_key_values.", "present.", 1)]
        state.update(zip((x.name for x in step.get_outputs()), step.run(None, inputs)))
        scores = state["logits"][0, -1]
        scores[pad] = -np.inf
        token = int(np.argmax(scores))
        if token == eos:
            break
        result.append(inverse[token])
    if token != eos or not result:
        raise ValueError(f"Model {package['id']} failed to emit EOS-terminated translation")
    text = target.decode_pieces(result)
    if not re.search("[А-Яа-яЁё]{3,}", text):
        raise ValueError(f"Model {package['id']} produced unexpected output: {text!r}")
    return text


def main():
    arg = argparse.ArgumentParser(description=__doc__)
    arg.add_argument("directory", type=Path)
    args = arg.parse_args()
    manifests = sorted(args.directory.glob("marian-*-ru.json"))
    if not manifests:
        raise ValueError(f"No marian-*-ru.json manifests found in {args.directory}")
    for path in manifests:
        pack = json.loads(path.read_text(encoding="utf-8"))
        with tempfile.TemporaryDirectory(prefix=pack["id"]) as stage:
            root = Path(stage).resolve()
            extract_and_verify_archive(pack, path.with_suffix(".zip"), root)
            print(f"{pack['id']} · {run(pack, root)}", flush=True)


if __name__ == "__main__":
    main()
