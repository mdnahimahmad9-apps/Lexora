"""Builds the Model2Vec static table (assets/models/model2vec.bin) and the
sorted-hash tokenizer index (assets/models/model2vec.tok) for Lexora.

Source model: minishlab/potion-multilingual-128M (dim 256, 500353 tokens).
Both outputs are read-only and memory mapped by the app, so no download and no
extra RAM are needed on the phone.

Usage:
    python tools/build_model2vec.py <model.safetensors> <tokenizer.json> <assets-dir>
"""
import json
import os
import struct
import sys

import numpy as np
from safetensors.numpy import load_file


def fnv1a(data: bytes) -> int:
    h = 0xCBF29CE484222325
    for b in data:
        h ^= b
        h = (h * 0x100000001B3) & 0xFFFFFFFFFFFFFFFF
    return h


def main(model_path: str, tokenizer_path: str, out_dir: str) -> None:
    os.makedirs(out_dir, exist_ok=True)
    tok = json.load(open(tokenizer_path))
    vocab = tok["model"]["vocab"]
    table = np.asarray(load_file(model_path)["embeddings"], dtype=np.float32)
    assert table.shape[0] == len(vocab), (table.shape, len(vocab))
    rows, dim = table.shape

    maxabs = np.abs(table).max(axis=1)
    scale = np.where(maxabs < 1e-8, 1.0, maxabs / 127.0).astype(np.float32)
    q = np.clip(np.rint(table / scale[:, None]), -127, 127).astype(np.int8)
    with open(os.path.join(out_dir, "model2vec.bin"), "wb") as f:
        f.write(b"M2V1")
        f.write(struct.pack("<III", rows, dim, 1))
        f.write(scale.tobytes())
        f.write(q.tobytes())

    blob = bytearray()
    entries = []
    maxlen = 0
    for row, (piece, score) in enumerate(vocab):
        raw = piece.encode("utf-8")
        maxlen = max(maxlen, len(raw))
        off = len(blob)
        blob += raw
        entries.append((fnv1a(raw), off, len(raw), row, float(score)))
    entries.sort(key=lambda e: e[0])
    with open(os.path.join(out_dir, "model2vec.tok"), "wb") as f:
        f.write(b"M2T1")
        f.write(struct.pack("<II", len(entries), maxlen))
        f.write(struct.pack("<Q", len(blob)))
        f.write(bytes(blob))
        for h, off, ln, row, score in entries:
            f.write(struct.pack("<QIHIf", h, off, ln, row, score))
    print("rows", rows, "dim", dim, "tokens", len(entries), "maxlen", maxlen)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2], sys.argv[3])
