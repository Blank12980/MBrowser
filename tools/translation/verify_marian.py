"""Verify package integrity and translate one sentence per exported Marian model."""

import argparse
import hashlib
import json
from pathlib import Path
import re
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


def run(package, root):
    model = json.loads((root / "config.json").read_text(encoding="utf-8"))
    vocab = json.loads((root / "vocab.json").read_text(encoding="utf-8"))
    source = spm.SentencePieceProcessor(model_file=str(root / "source.spm"))
    target = spm.SentencePieceProcessor(model_file=str(root / "target.spm"))
    inverse = {value: key for key, value in vocab.items()}
    eos = model["eos_token_id"]
    pad = model["pad_token_id"]
    ids = [vocab.get(piece, vocab["<unk>"]) for piece in source.encode_as_pieces(SAMPLES[package["source"]])] + [eos]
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
    assert token == eos and result, package["id"]
    text = target.decode_pieces(result)
    assert re.search("[А-Яа-яЁё]{3,}", text), (package["id"], text)
    return text


def main():
    arg = argparse.ArgumentParser(description=__doc__)
    arg.add_argument("directory", type=Path)
    args = arg.parse_args()
    for path in sorted(args.directory.glob("marian-*-ru.json")):
        pack = json.loads(path.read_text(encoding="utf-8"))
        with tempfile.TemporaryDirectory(prefix=pack["id"]) as stage:
            root = Path(stage)
            with zipfile.ZipFile(path.with_suffix(".zip")) as archive:
                assert set(archive.namelist()) == {file["name"] for file in pack["files"]}
                for file in pack["files"]:
                    assert "/" not in file["name"] and "\\" not in file["name"]
                    archive.extract(file["name"], root)
                    extracted = root / file["name"]
                    assert extracted.stat().st_size == file["bytes"]
                    with extracted.open("rb") as stream:
                        assert hashlib.file_digest(stream, "sha256").hexdigest() == file["sha256"]
            print(f"{pack['id']} · {run(pack, root)}", flush=True)


if __name__ == "__main__":
    main()
