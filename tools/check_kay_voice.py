"""Check KK's actual BabbleTest output. Run after testDebugUnitTest, with NumPy installed.

An optional baseline is a previous build/screens directory. The report measures one
specific fault (a whistle-like narrow peak). It cannot predict subjective preference.
"""

import argparse
from pathlib import Path
import wave

import numpy as np


def stats(path):
    with wave.open(str(path), "rb") as wav:
        if (wav.getframerate(), wav.getnchannels(), wav.getsampwidth()) != (22050, 1, 2):
            raise ValueError(f"{path}: expected mono 22.05 kHz signed 16-bit samples")
        pcm = np.frombuffer(wav.readframes(wav.getnframes()), "<i2").astype(float) / 32768
    if not 1024 <= len(pcm) <= 22050 * 6:
        raise ValueError(f"{path}: unexpected duration")
    windows = np.lib.stride_tricks.sliding_window_view(pcm, 1024)[::220]
    active = windows[np.sqrt((windows ** 2).mean(axis=1)) > .03]
    if not len(active):
        raise ValueError(f"{path}: no audible speech")
    power = np.abs(np.fft.rfft(active * np.hanning(1024))) ** 2
    ratios = [row[max(0, row.argmax() - 2):row.argmax() + 3].sum() / row.sum() for row in power]
    return len(pcm) / 22050, float(abs(pcm).max()), float(np.median(ratios) * 100)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("screens", nargs="?", type=Path, default=Path("app/build/screens"))
    parser.add_argument("--baseline", type=Path)
    args = parser.parse_args()
    pairs = sorted(args.screens.glob("*-a.wav"))
    if not pairs:
        raise SystemExit("Run BabbleTest.aSample first.")
    files = [args.screens / "babble.wav"]
    for first in pairs:
        files += [first, first.with_name(first.name.removesuffix("-a.wav") + "-b.wav")]
    prominent = []
    ratios = []
    print("sample             seconds   peak   main band    previous")
    for path in files:
        seconds, peak, ratio = stats(path)
        baseline = args.baseline / path.name if args.baseline else None
        previous = f"{stats(baseline)[2]:8.1f}%" if baseline and baseline.exists() else ""
        print(f"{path.stem:18} {seconds:6.2f} {peak:7.3f} {ratio:8.1f}%   {previous}")
        if peak >= .98:
            raise SystemExit(f"{path}: insufficient headroom")
        if ratio > 70:
            prominent.append(path.name)
        if path.name != "babble.wav":
            ratios.append(ratio)
    print(f"{len(pairs)} pairs, median of line medians {np.median(ratios):.1f}%")
    if prominent:
        print("Listen first (narrow spectral peak):", ", ".join(prominent))


if __name__ == "__main__":
    main()
