#!/usr/bin/env python3
"""Builds the word-association index used for 联想 (prediction after committing a word).

    gen_predict.py <rime-ice dir> <out> [<grammar .gram>]

Two sources, the first one's continuations first:

- the grammar model (librime-octagram's .gram, 八股文): it holds how often character sequences
  occur in running text, so "今天" + "晚上", "我们" + "一起" — what is written next, not only
  the rest of a longer word. Every n-gram in it is split after its first 1-3 characters; the
  rest becomes a continuation of that start when it is a dictionary word, ranked by the
  n-gram's score. Starts are kept when they are single characters or dictionary words.
- rime-ice's dictionaries: whenever a dictionary word W starts with another dictionary word P
  (or a single character), W[len(P):] becomes a continuation of P, weighted by W's frequency.

On the sentences in scripts/eval, the word that came next was the first suggestion 1.5% → 4.7%
of the time and among the first five 5.2% → 11.0% with the grammar model's continuations.

The output is sorted by key so the app can binary-search it in place:

    key<TAB>cont1 cont2 cont3 ...
"""
import os
from octagram_ngrams import gram_ngrams, gram_decode
import sys
from collections import defaultdict

src, out = sys.argv[1], sys.argv[2]
gram = sys.argv[3] if len(sys.argv) > 3 else None
files = ["8105", "base", "ext", "tencent"]
weights = {}
for name in files:
    path = os.path.join(src, "cn_dicts", name + ".dict.yaml")
    body = False
    with open(path, encoding="utf-8") as f:
        for line in f:
            if not body:
                body = line.startswith("...")
                continue
            if not line.strip() or line.startswith("#"):
                continue
            parts = line.rstrip("\n").split("\t")
            if len(parts) < 3:
                continue
            word = parts[0]
            try:
                w = int(parts[2])
            except ValueError:
                continue
            if w > weights.get(word, -1):
                weights[word] = w

MAX_PER_KEY = 8
MAX_KEY_LEN = 4
# a key's continuations: the grammar model's best this many first, then the dictionary's, then
# the rest of the grammar model's, at most MAX_TOTAL_PER_KEY in all
GRAM_FIRST = 6
MAX_TOTAL_PER_KEY = 10
# n-gram scores are log-probabilities × 10000. A continuation is never less likely than the longer
# ones it starts ("我们" + "一" ≥ "我们" + "一起"), so one that is at most this far above a longer
# one gives way to it, and longer ones get this bonus (per extra character, up to two): words
# save more typing than single characters do
GRAM_EXTENDS = 7000
GRAM_LENGTH_BONUS = 4000
# a start of two or more characters needs to be a dictionary word at least this common
MIN_KEY_WEIGHT = 100


def gram_continuations(path):
    """start → {continuation: score} from the model's n-grams ("$" marks the end of a sentence)."""
    found = defaultdict(dict)
    for kb, v in gram_ngrams(path).items():
        s = gram_decode(kb)
        if s is None:
            continue
        if s.endswith("$"):
            s = s[:-1]
        if "$" in s or len(s) < 2:
            continue
        for k in range(1, min(len(s), MAX_KEY_LEN)):
            start, rest = s[:k], s[k:]
            if len(rest) > 4 or rest not in weights:
                continue
            if k > 1 and weights.get(start, 0) < MIN_KEY_WEIGHT:
                continue
            d = found[start]
            if v > d.get(rest, -1):
                d[rest] = v
    return found


def gram_ranked(conts):
    """A key's continuations from the grammar model, best first (see GRAM_EXTENDS)."""
    items = sorted(conts.items(), key=lambda kv: -kv[1])[:60]
    kept = []
    for c, v in items:
        if any(len(e) > len(c) and e.startswith(c) and ve >= v - GRAM_EXTENDS for e, ve in items):
            continue
        kept.append((c, v + GRAM_LENGTH_BONUS * min(len(c) - 1, 2)))
    return [c for c, _ in sorted(kept, key=lambda kv: -kv[1])]


assoc = defaultdict(dict)
for word, w in weights.items():
    n = len(word)
    if n < 2 or n > 8 or w <= 0:
        continue
    for k in range(1, min(n, MAX_KEY_LEN + 1)):
        prefix, rest = word[:k], word[k:]
        if k > 1 and prefix not in weights:
            continue
        # prefer continuations that are words of their own
        score = w * (3 if rest in weights else 1)
        if score > assoc[prefix].get(rest, 0):
            assoc[prefix][rest] = score

grammar = gram_continuations(gram) if gram else {}

os.makedirs(os.path.dirname(out) or ".", exist_ok=True)
keys = sorted(set(assoc) | set(grammar), key=lambda s: s.encode("utf-8"))
with open(out, "w", encoding="utf-8", newline="\n") as f:
    for key in keys:
        ranked = gram_ranked(grammar[key]) if key in grammar else []
        conts = ranked[:GRAM_FIRST]
        for c, _ in sorted(assoc.get(key, {}).items(), key=lambda kv: -kv[1])[:MAX_PER_KEY]:
            if c not in conts:
                conts.append(c)
        conts += [c for c in ranked[GRAM_FIRST:] if c not in conts]
        f.write(key + "\t" + " ".join(conts[:MAX_TOTAL_PER_KEY]) + "\n")
print(f"{len(keys)} keys ({len(grammar)} from the grammar model) from {len(weights)} words -> {out}")

# The 6500 most frequent characters (about the first two levels of 通用规范汉字表) count as common;
# anything else gets 生僻字注音 when enabled.
chars = sorted(((w, c) for c, w in weights.items() if len(c) == 1), reverse=True)
with open(os.path.join(os.path.dirname(out), "common_chars.txt"), "w", encoding="utf-8") as f:
    f.write("".join(c for _, c in chars[:6500]))
