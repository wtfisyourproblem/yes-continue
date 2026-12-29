"""Compile unmodified hyph-utf8 files. Run with the directory containing hyph-*.tex."""
from pathlib import Path
import hashlib
import re
import struct
import sys

BASE = "https://raw.githubusercontent.com/hyphenation/tex-hyphen/master/hyph-utf8/tex/generic/hyph-utf8/patterns/tex/"
FILES = {
    "en-us": "f4ffcd96c5cbc886bdad23f95dcae8edc3cd3620eae62f7946eceda97c4e68f8",
    "de-1996": "374ad1ce3263f8a2791ec070ef9b516c532dae64456f3fb656e617e8ae53a9d3",
    "fr": "526cad6fe8f52fcd3caa3fcaf667cb1740cfc14bca198680e00dc343a84594de",
    "ru": "ce988fcc66e5e29d7474df5ab5b489d3f52a50ebccf570997f992d84221b922a",
    "es": "6a2e5f39a991a23d1cd8a23dbd0f6fe96a9f07561a6695f4f3320f47030e236c",
    "pt": "c110a39e501db372d1d755e1c64464321a2efa7d8e9617f66001000389b941f2",
    "it": "6ce56ed6ed2ca7c0688838e366e6595e0429f984f4fc6e96ec045cebb1e76a47",
    "nl": "d21499bfbee53e4d50e867ef92a41fd28b65725d7c91c980e4f8f02889bf6b2a",
    "pl": "83ddbbd21bc06a44bc4f4a4c49c38782e809cff5f026b764c044daa29e818843",
    "uk": "9f57d9593f4b8a93e033f7f9649aaf3abb49d17117cbd987692b626e13374c55",
    "el-monoton": "a3aa9ecba9c00dd958a2b1d1d3b3aa851701f6d0027ef9cc9d7365e432c5acb0",
    "tr": "9243b6fc1426b07dae71c6136bd7d4a907e01a36ab6326f349ee6c310e6bb2b5",
}
OUT = Path(__file__).resolve().parents[1] / "app/src/main/resources/hyphenation"


def compile_patterns(raw):
    # Reader enforces at least two letters on each side, even for Greek.
    left, right = (max(2, int(re.search(rf"%\s+{key}:\s*(\d+)", raw)[1])) for key in ("left", "right"))
    text = re.sub(r"%[^\n]*", "", raw)
    root = {}
    values = {}

    def put(key, weights):
        node = root
        for ch in key:
            node = node.setdefault(ch, {})
        values[id(node)] = bytes([len(weights), *weights])

    for pattern in re.search(r"\\patterns\{([^}]*)}", text)[1].split():
        key = ""
        scores = [0]
        for c in pattern:
            if c.isdigit():
                scores[-1] = int(c)
            else:
                key += c
                scores.append(0)
        if max(scores) > 8:
            raise ValueError(pattern)
        put(key, scores)
    # Anchored exception words override all normal scores, including prohibited breaks.
    for block in re.findall(r"\\hyphenation\{([^}]*)}", text):
        for word in block.split():
            key = "." + word.replace("-", "") + "."
            scores = [8] * (len(key) + 1)
            offset = 1
            for part in word.split("-")[:-1]:
                offset += len(part)
                scores[offset] = 9
            put(key, scores)

    nodes = [("", root)]
    first, marks, pool = [], [], bytearray()
    offsets = {}
    for _, node in nodes:
        first.append(len(nodes))
        nodes.extend(sorted(node.items()))
        value = values.get(id(node))
        if value and value not in offsets:
            offsets[value] = len(pool)
            pool.extend(value)
        marks.append(offsets.get(value, -1))
    first.append(len(nodes))
    letters = ("\0" + "".join(c for c, _ in nodes)).encode("utf-16be")
    return (struct.pack(">4sBBI", b"HYP1", left, right, len(nodes)) + letters +
            struct.pack(">%di" % (len(first) + len(marks)), *first, *marks) + pool)


if __name__ == "__main__":
    OUT.mkdir(parents=True, exist_ok=True)
    notices = ["Liang hyphenation patterns compiled for AO3 Reader. Original data from hyph-utf8.",
               "Turkish and Russian patterns and exceptions are compiled without edits. LPPL 1.2 or later.",
               "Original package: https://ctan.org/pkg/ruhyphen"]
    for tag, checksum in FILES.items():
        name = f"hyph-{tag}.tex"
        source_dir = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parent / "hyphenation-sources"
        data = (source_dir / name).read_bytes()
        if hashlib.sha256(data).hexdigest() != checksum:
            raise ValueError(f"Expected original {BASE}{name} with SHA-256 {checksum}")
        raw = data.decode("utf-8")
        notices.extend([BASE + name, checksum, raw.split("\\patterns{")[0].strip()])
        (OUT / (tag[:2] + ".dat")).write_bytes(compile_patterns(raw))
    (OUT / "NOTICE.txt").write_text("\n\n".join(notices) + "\n", encoding="utf-8")
