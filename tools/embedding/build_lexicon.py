# -*- coding: utf-8 -*-
"""Build the compact Chinese lexicon bundled with Elowen's archive lexical layer.

Source (audited locally):
  tmp/new-repos/Orbis-3.0.8/app/src/main/assets/simple_dict/jieba.dict.utf8
  (jieba dictionary, MIT License, Copyright (c) 2012 fxsjy; format: word freq pos)

Pruning for APK size / memory (runtime only ever does dictionary lookups + max-prob DAG):
  * every entity-ish word with POS nr / nrt / nrfg / nrf / ns / nt / nz and freq >= 5
    (person / place / organisation / proper noun; needed for clue hints and segmentation)
  * top 40,000 non-entity multi-character words by frequency
  * top 1,500 single characters by frequency (DAG fallback probabilities)
  * word must be CJK / ASCII alnum / a few joiners, freq > 0

Output: app/src/main/assets/archive-lexicon/jieba-lexicon.tsv.gz
  gzip(UTF-8 text), "#" comment lines, then  word<TAB>freq<TAB>pos  ("x" = generic).
  Deterministic gzip (mtime=0) so the SHA-256 printed below is reproducible.

Usage:
  python tools/embedding/build_lexicon.py [--source PATH] [--out PATH]
"""
import argparse
import gzip
import hashlib
import os
import sys

DEFAULT_SOURCE = os.path.join(
    os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))),
    "tmp", "new-repos", "Orbis-3.0.8", "app", "src", "main", "assets", "simple_dict", "jieba.dict.utf8",
)
DEFAULT_OUT = os.path.join(
    os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))),
    "app", "src", "main", "assets", "archive-lexicon", "jieba-lexicon.tsv.gz",
)
ENTITY_PREFIXES = ("nr", "ns", "nt", "nz")
ENTITY_MIN_FREQ = 5
GENERAL_TOP_N = 40000
SINGLE_TOP_N = 1500


def valid_word(word: str) -> bool:
    if not word:
        return False
    for ch in word:
        cp = ord(ch)
        if 0x4E00 <= cp <= 0x9FFF:
            continue
        if ch.isascii() and (ch.isalnum() or ch in "+#&._-'"):
            continue
        return False
    return True


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", default=DEFAULT_SOURCE)
    parser.add_argument("--out", default=DEFAULT_OUT)
    args = parser.parse_args()

    rows = []
    with open(args.source, encoding="utf-8") as fh:
        for line in fh:
            parts = line.rstrip("\n").split(" ")
            if len(parts) < 2:
                continue
            word = parts[0]
            try:
                freq = int(parts[1])
            except ValueError:
                continue
            pos = parts[2] if len(parts) > 2 else "x"
            if freq <= 0 or not valid_word(word):
                continue
            rows.append((word, freq, pos))

    entities = [r for r in rows if r[2][:2] in ENTITY_PREFIXES and r[1] >= ENTITY_MIN_FREQ]
    entity_ids = {id(r) for r in entities}
    general = sorted(
        (r for r in rows if id(r) not in entity_ids and len(r[0]) > 1 and r[2][:2] not in ENTITY_PREFIXES),
        key=lambda r: (-r[1], r[0]),
    )[:GENERAL_TOP_N]
    singles = sorted((r for r in rows if len(r[0]) == 1), key=lambda r: (-r[1], r[0]))[:SINGLE_TOP_N]

    entity_keys = {(word, freq, pos) for word, freq, pos in entities}
    out_rows = []
    seen = set()
    for word, freq, pos in entities + general + singles:
        if word in seen:
            continue
        seen.add(word)
        # keep POS for entities, normalise everything else to save bytes
        out_pos = pos if (word, freq, pos) in entity_keys else "x"
        out_rows.append(f"{word}\t{freq}\t{out_pos}")

    header = [
        "# elowen-archive-lexicon v1",
        "# source: jieba.dict.utf8 (jieba dictionary, MIT License, Copyright (c) 2012 fxsjy)",
        f"# pruning: entities(nr/ns/nt/nz, freq>={ENTITY_MIN_FREQ}) + top {GENERAL_TOP_N} general multi-char + top {SINGLE_TOP_N} single chars",
        "# format: word<TAB>freq<TAB>pos (pos=x for generic; nr=person ns=place nt=org nz=proper)",
        f"# entries: {len(out_rows)}",
    ]
    payload = ("\n".join(header + out_rows) + "\n").encode("utf-8")
    gz = gzip.compress(payload, compresslevel=9, mtime=0)

    os.makedirs(os.path.dirname(args.out), exist_ok=True)
    with open(args.out, "wb") as fh:
        fh.write(gz)

    print("source:", args.source)
    print("source rows:", len(rows), "kept:", len(out_rows), "entities:", len(entities),
          "general:", len(general), "singles:", len(singles))
    print("raw bytes:", len(payload), "gzip bytes:", len(gz))
    print("gzip sha256:", hashlib.sha256(gz).hexdigest())
    print("out:", args.out)
    return 0


if __name__ == "__main__":
    sys.exit(main())
