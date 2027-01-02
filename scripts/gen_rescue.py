#!/usr/bin/env python3
"""Build a read-only whole-pinyin index. See RescueIndex for the on-device reader."""
import re
import struct
import sys
from pathlib import Path


def code(py):
    key = 0
    for ch in py:
        key = (key << 5) | (ord(ch) - 96)
    return key


def bucket(key):
    return ((key * 0x9E3779B97F4A7C15) >> 48) & 65535


def build_pairs(src, target):
    # Use the full syllable boundary, e.g. xi an is not xian.
    pairs = {}
    with (src / 'base.dict.yaml').open(encoding='utf-8') as f:
        for line in f:
            parts = line.rstrip().split('\t')
            if len(parts) != 3:
                continue
            word, reading, weight = parts
            if (not re.fullmatch('[\u3400-\u9fff]{2}', word) or
                    not re.fullmatch('[a-z]{1,6} [a-z]{1,6}', reading)
                    or not weight.isdigit() or int(weight) < 800):
                continue
            pairs.setdefault(reading, []).append((int(weight), word))
    with target.open('wb') as f:
        for reading in sorted(pairs, key=lambda key: tuple(map(code, key.split()))):
            # Two 30-bit keys, followed by up to 12 words ordered by frequency.
            a, b = reading.split()
            words = sorted(pairs[reading], reverse=True)[:12]
            f.write(struct.pack('>QB', code(a) << 30 | code(b), len(words)))
            for _, word in words:
                f.write(word.encode('utf-16be'))


def build(src, target):
    build_pairs(src, target.with_name('pairs.kki'))
    entries = {}
    for name in ('base', 'ext', '8105'):
        with (src / (name + '.dict.yaml')).open(encoding='utf-8') as f:
            for line in f:
                parts = line.rstrip().split('\t')
                if len(parts) != 3 or line.startswith('#'):
                    continue
                word, reading, weight = parts
                syllables = reading.split()
                py = ''.join(syllables)
                if not re.fullmatch('[a-z]{3,11}', py) or len(syllables) != len(word):
                    continue
                key = code(py)
                # A complete one-character reading protects the spelling, but cannot
                # win against an entire word as a recovery candidate.
                if name == '8105':
                    entries.setdefault(key, (0, '', 0))
                    continue
                if not weight.isdigit() or not re.fullmatch('[\u3400-\u9fff]{2,5}', word):
                    continue
                freq = min(2147483647, int(weight))
                if key in entries and (freq, word) <= entries[key][:2]:
                    continue
                mask = 0
                end = 0
                for syl in syllables[:-1]:
                    end += len(syl)
                    mask |= 1 << end
                entries[key] = (freq, word, mask)
    keys = sorted(entries, key=bucket)
    start = [0] * 65537
    records, pool = bytearray(), bytearray()
    for key in keys:
        freq, word, mask = entries[key]
        start[bucket(key) + 1] += 1
        # Misses touch only 12-byte records. The pool holds a score, the
        # character count and 10 possible syllable boundaries, then BMP Han.
        records.extend(struct.pack('<QI', key, len(pool)))
        pool.extend(struct.pack('<IH', freq, mask | (len(word) << 12)))
        pool.extend(word.encode('utf-16le'))
    for i in range(1, len(start)):
        start[i] += start[i-1]
    with target.open('wb') as f:
        f.write(b'KKR2')
        f.write(struct.pack('<65537I', *start))
        f.write(records)
        f.write(pool)
    print(f'{len(keys)} readings, {target.stat().st_size} bytes')


if __name__ == '__main__':
    build(Path(sys.argv[1]), Path(sys.argv[2]))
