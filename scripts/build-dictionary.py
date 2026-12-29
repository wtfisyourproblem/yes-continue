#!/usr/bin/env python3
"""Build the bundled English dictionary from koreader-dicts v1.5.0 (data only).
Usage: python3 scripts/build-dictionary.py /path/to/en-zh.zip
See THIRD_PARTY_NOTICES.md and app/src/main/assets/dictionary/ for attribution.
No network, third-party packages, or dictionary downloads during Gradle builds.
"""
import argparse
import gzip
import hashlib
import html
import json
from pathlib import Path
import re
import shutil
import sqlite3
import struct
import tempfile
import zipfile

VERSION = 'v1.5.0'
ZIP_SHA256 = '910d8fc3bf054f7a36f5db134f0624619711e5b414ebf7de45a3c0e04e98232c'
DEST = Path(__file__).resolve().parents[1] / 'app/src/main/assets/dictionary'
# This release uses a small fixed HTML vocabulary. Fail on an unexpected layout
# instead of silently dropping a definition, label or usage example.
IPA = re.compile(r'<div style="color:#666666">([^<]+)</div>')
GROUP = re.compile(r'<div><i>([^<]+)</i> (.*?)</div>', re.S)
EXAMPLE = re.compile(r'<i style="color:#666666">([^<]*)</i>')
SENSE = re.compile(
    r'<span style="color:#666666">[0-9]+\.</span> '
    r'(?:<i style="color:#666666">([^<]*)</i> )?'
    r'(?:<b>([^<]*)</b> ?)?'
    r'(?:<span(?: style="color:#666666")?>(?:&mdash; )?([^<]*)</span>)?'
)


def parse_entry(body):
    pronunciation = IPA.match(body)
    offset = pronunciation.end() if pronunciation else 0
    senses = []
    while offset < len(body):
        match = GROUP.match(body, offset)
        if not match:
            raise ValueError(body[offset:offset + 160])
        offset = match.end()
        part, block = match.groups()
        current = None
        for segment in block.split('<br/>'):
            example = EXAMPLE.fullmatch(segment)
            if example and current is not None:
                current.setdefault('examples', []).append(html.unescape(example[1]))
                continue
            sense = SENSE.fullmatch(segment)
            if not sense or not (sense[2] or sense[3]):
                raise ValueError(segment[:160])
            current = {'pos': part}
            for key, value in zip(('usage', 'zh', 'en'), sense.groups()):
                if value:
                    current[key] = html.unescape(value).strip()
            senses.append(current)
    if not senses:
        raise ValueError('Empty dictionary entry')
    return html.unescape(pronunciation[1]) if pronunciation else None, senses


def index_records(raw, fields):
    values = struct.Struct('>' + 'I' * fields)
    offset = 0
    while offset < len(raw):
        end = raw.index(0, offset)
        term = raw[offset:end].decode()
        yield (term, *values.unpack_from(raw, end + 1))
        offset = end + 1 + values.size


def lookup_key(term):
    return term.translate(str.maketrans("’‘‐‑", "''--"))


def build_database(db, source):
    def read(ext):
        return source.read('en-zh/en-zh.' + ext)

    metadata = dict(line.split('=', 1) for line in read('ifo').decode().splitlines() if '=' in line)
    idx = read('idx')
    if (metadata['version'] != '2.4.2' or metadata['sametypesequence'] != 'h'
            or int(metadata['idxfilesize']) != len(idx)):
        raise ValueError('Unsupported StarDict metadata')
    raw = gzip.decompress(read('dict.dz'))
    db.executescript("""
        PRAGMA user_version=1;
        CREATE TABLE entries(id INTEGER PRIMARY KEY, word TEXT NOT NULL, ipa TEXT, senses TEXT NOT NULL);
        CREATE TABLE lookup_keys(
            key TEXT NOT NULL, entry_id INTEGER NOT NULL REFERENCES entries(id),
            alias INTEGER NOT NULL, PRIMARY KEY(key, entry_id, alias)
        ) WITHOUT ROWID;
        CREATE TABLE metadata(version TEXT NOT NULL, source_sha256 TEXT NOT NULL);
    """)
    db.execute('INSERT INTO metadata VALUES (?, ?)', (VERSION, ZIP_SHA256))
    count = translations = senses_count = alias_count = 0
    for number, (word, start, size) in enumerate(index_records(idx, 2)):
        if not word or not size or start + size > len(raw):
            raise ValueError(f'Invalid .idx row {number}')
        ipa, senses = parse_entry(raw[start:start + size].decode())
        translations += any(s.get('zh') for s in senses)
        senses_count += len(senses)
        data = json.dumps(senses, ensure_ascii=False, separators=(',', ':'))
        db.execute('INSERT INTO entries VALUES (?,?,?,?)', (number, word, ipa, data))
        db.execute('INSERT INTO lookup_keys VALUES (?,?,0)', (lookup_key(word), number))
        count += 1
    for term, number in index_records(read('syn'), 1):
        if not term or number >= count:
            raise ValueError(f'Invalid .syn reference {number}')
        db.execute('INSERT OR IGNORE INTO lookup_keys VALUES (?,?,1)', (lookup_key(term), number))
        alias_count += 1
    if count != int(metadata['wordcount']) or alias_count != int(metadata['synwordcount']):
        raise ValueError('Incorrect index count')
    print(f'{count} entries, {translations} translated, {count - translations} English only, '
          f'{senses_count} senses, {alias_count} aliases')
    if (count, translations) != (170953, 95925):
        raise ValueError('Unexpected coverage for v1.5.0')
    db.commit()
    db.execute('VACUUM')
    if db.execute('PRAGMA integrity_check').fetchone()[0] != 'ok':
        raise ValueError('SQLite integrity check failed')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('archive', type=Path)
    args = parser.parse_args()
    if hashlib.sha256(args.archive.read_bytes()).hexdigest() != ZIP_SHA256:
        parser.error('Expected the official v1.5.0 en-zh.zip')
    DEST.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=DEST) as folder, zipfile.ZipFile(args.archive) as source:
        path = Path(folder) / 'en-zh.sqlite'
        db = sqlite3.connect(path)
        try:
            build_database(db, source)
        finally:
            db.close()
        compressed = Path(folder) / 'en-zh.bin'
        with path.open('rb') as data, compressed.open('wb') as output:
            with gzip.GzipFile(filename='', fileobj=output, mode='wb', mtime=0, compresslevel=6) as gz:
                shutil.copyfileobj(data, gz)
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        print(f'{path.stat().st_size} bytes, packed {compressed.stat().st_size}, SHA-256 {digest}')
        compressed.replace(DEST / compressed.name)
        (DEST / 'en-zh.sha256').write_text(digest + '\n', encoding='ascii')
        for filename in ('LICENSE', 'ATTRIBUTION'):
            (DEST / (filename + '.txt')).write_bytes(source.read('en-zh/' + filename))


if __name__ == '__main__':
    main()
