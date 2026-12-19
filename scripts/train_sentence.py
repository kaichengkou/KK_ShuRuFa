#!/usr/bin/env python3
"""Train the optional offline Mandarin homophone scorer. No user text or remote service.

python scripts/train_sentence.py rime-data/rime-ice/cn_dicts rime-data/octagram/zh-hans-t-essay-bgw.gram
Training only: numpy, torch (CPU). The app consumes the checked-in quantized weights.
"""
import argparse
from collections import defaultdict
from itertools import chain
from pathlib import Path
import struct
import numpy as np
import torch
from torch import nn
from octagram_ngrams import gram_ngrams, gram_decode

ROOT = Path(__file__).resolve().parents[1]
WIDTH, HOMOPHONES = 32, 24


def dictionary(path):
    with path.open(encoding="utf-8") as f:
        for line in f:
            parts = line.rstrip().split("\t")
            if len(parts) == 3 and not line.startswith("#") and parts[2].isdecimal():
                yield parts[0], parts[1], int(parts[2])


def vocabulary(directory):
    # One primary reading per character for constructing contrast sets.
    # In the IME, Rime and the tone table decide actual readings.
    groups = defaultdict(list)
    seen = set()
    for c, syl, freq in sorted(dictionary(directory / "8105.dict.yaml"), key=lambda x: -x[2]):
        if c in seen or len(c) != 1 or not '\u4e00' <= c <= '\u9fff':
            continue
        seen.add(c)
        if len(groups[syl]) < HOMOPHONES and freq >= 150:
            groups[syl].append(c)
    chars = ["\0"] + list(chain.from_iterable(groups.values()))
    ids = {c: i for i, c in enumerate(chars)}
    alternatives = np.zeros((len(chars), HOMOPHONES), np.int32)
    labels = np.zeros(len(chars), np.int32)
    for group in groups.values():
        indices = [ids[c] for c in group]
        for label, i in enumerate(indices):
            alternatives[i, :len(indices)] = indices
            labels[i] = label
    return chars, ids, alternatives, labels


def ngrams(source):
    if source.suffix == ".tsv":
        with source.open(encoding="utf-8") as f:
            for line in f:
                word, score = line.split()
                yield word, int(score)
    else:
        for key, score in gram_ngrams(source).items():
            word = gram_decode(key)
            if word and all('\u4e00' <= c <= '\u9fff' for c in word):
                yield word, score


def examples(args, ids, alternatives):
    # Do not train on a whole evaluation sentence. Its constituent words can be known.
    excluded = {line.split("\t")[1] for line in
                (ROOT / "scripts/eval/sentences.tsv").read_text(encoding="utf-8").splitlines()
                if "\t" in line and not line.startswith("#")}
    weights = {}
    for text, _, freq in dictionary(args.directory / "base.dict.yaml"):
        if 2 <= len(text) <= 8 and freq >= 500:
            weights[text] = min(10, 1 + int(np.log2(freq / 500)))
    # Keep longer contexts even at lower counts. Temper the log frequencies
    # so frequent function words cannot overwhelm context-sensitive spellings.
    for text, value in ngrams(args.grammar):
        length = len(text)
        if value < (96000 if length == 2 else 88000 if length == 3 else 82000):
            continue
        weight = min(32, round(2 ** ((value - 76000) / 14000)))
        weights[text] = max(weights.get(text, 0), weight)
    for text, weight in weights.items():
        if text in excluded or any(c not in ids for c in text):
            continue
        row = [0, 0] + [ids[c] for c in text] + [0, 0]
        for i in range(2, len(row)-2):
            if alternatives[row[i], 1]:
                yield row[i-2], row[i-1], row[i+1], row[i+2], row[i], weight


class MaskedLM(nn.Module):
    """Conditional logits for a masked character, with two neighbours on each side."""
    def __init__(self, size):
        super().__init__()
        self.ctx = nn.Embedding(size * 4, WIDTH)
        self.out = nn.Embedding(size, WIDTH + 1)
        self.ctx.weight.data.normal_(0, .1)
        self.out.weight.data.normal_(0, .1)
        self.register_buffer("offset", torch.arange(4) * size)

    def forward(self, context, choices):
        hidden = self.ctx(context + self.offset).sum(dim=1).tanh()
        targets = self.out(choices)
        score = (targets[:, :, :-1] * hidden[:, None, :]).sum(-1) + targets[:, :, -1]
        return score.masked_fill(choices == 0, -1e4)

    def export(self, chars, groups, path):
        with path.open("wb") as f:
            f.write(struct.pack(">4sHH", b"KKM2", len(chars), WIDTH))
            f.write("".join(chars).encode("utf-16-be"))
            f.write(groups.numpy().astype(">u2").tobytes())
            for param in (self.ctx.weight, self.out.weight):
                w = param.detach().numpy()
                scale = float(np.max(np.abs(w))) / 127
                f.write(struct.pack(">f", scale))
                f.write(np.rint(w / scale).clip(-127, 127).astype(np.int8).tobytes())


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("directory", type=Path)
    p.add_argument("grammar", type=Path)
    p.add_argument("--output", type=Path, default=ROOT / "app/src/main/assets/data/sentence.kkm")
    p.add_argument("--epochs", type=int, default=6)
    args = p.parse_args()
    torch.manual_seed(20261219)
    torch.set_num_threads(4)
    chars, ids, alternatives, labels = vocabulary(args.directory)
    data = torch.from_numpy(np.fromiter(examples(args, ids, alternatives), dtype=(np.int32, 6)))
    print("characters", len(chars)-1, "examples", len(data), flush=True)
    alternatives, labels = torch.from_numpy(alternatives), torch.from_numpy(labels).long()
    model = MaskedLM(len(chars))
    optimizer = torch.optim.AdamW(model.parameters(), lr=.032)
    for epoch in range(args.epochs):
        if epoch == args.epochs - 2:
            optimizer.param_groups[0]["lr"] *= .3
        losses = []
        for indices in torch.randperm(len(data)).split(4096):
            batch = data[indices]
            centers = batch[:, 4]
            logits = model(batch[:, :4], alternatives[centers])
            loss = nn.functional.cross_entropy(logits, labels[centers], reduction="none")
            optimizer.zero_grad(set_to_none=True)
            (loss * batch[:, 5]).mean().backward()
            optimizer.step()
            losses.append(loss.detach().mean())
        print(epoch+1, float(torch.stack(losses).mean()), flush=True)
    model.export(chars, alternatives[:, 0], args.output)


if __name__ == "__main__":
    main()
