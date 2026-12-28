"""Rebuild KK vocal grains using NumPy and FFmpeg with libflite (CMU SLT).

No game recordings or model files are required. The order matches BabbleBank.index.
Run with: python tools/make_kay_voice.py
"""

from pathlib import Path
import subprocess

import numpy as np

ROOT = Path(__file__).resolve().parents[1]
# Five vowel targets per onset, ordered a, e, i, o, u. These are sound cues for
# the English synthesizer. They are never exposed as words to a user.
ROWS = (
    "ah eh ee oh ooh",
    "ma meh me mow moo",
    "nah neh knee no new",
    "la leh lee low loo",
    "bah beh bee bow boo",
    "dah deh dee dough do",
    "cah keh key coo koo",
    "ha heh he ho who",
    "sha sheh she show shoe",
    "jah jeh gee joe jew",
    "yah yeah yee yo you",
    "wah weh we wo woo",
)


def equalize(x, rate, frequencies, gains_db):
    frequency = np.fft.rfftfreq(len(x), 1 / rate)
    response = 10 ** (np.interp(frequency, frequencies, gains_db) / 20)
    return np.fft.irfft(np.fft.rfft(x) * response, n=len(x))


def raise_pitch(x, factor):
    """Pitch-synchronous overlap-add, keeping vowel resonances and noisy onsets."""
    fundamental = equalize(x, 16000, [70, 135, 210, 310], [-25, 0, 0, -40])
    mid = fundamental[1:-1]
    peaks = np.flatnonzero((mid >= fundamental[:-2]) & (mid > fundamental[2:]) &
                           (mid > .055 * fundamental.max())) + 1
    if len(peaks) < 6:
        return x
    peaks = peaks[np.r_[True, np.diff(peaks) > 60]]
    if len(peaks) < 6:
        return x
    y = np.zeros_like(x)
    weights = np.zeros_like(x)
    position = float(peaks[0])
    while position < peaks[-1]:
        k = abs(peaks - position).argmin()
        center = peaks[k]
        local = peaks[max(0, k - 2):k + 3]
        radius = int(np.clip(np.median(np.diff(local)), 68, 110))
        dest = int(position)
        d = np.arange(-min(dest, center, radius), min(len(x) - dest, len(x) - center, radius))
        window = .5 + .5 * np.cos(np.pi * d / radius)
        y[dest + d] += x[center + d] * window
        weights[dest + d] += window
        position += radius / factor
    return (y + x * np.maximum(1 - weights, 0)) / np.maximum(weights, 1)


def balance_vowel(x):
    """Keep long closed vowels such as /i/ from turning into a whistle at high pitch."""
    freq = np.fft.rfftfreq(len(x), 1 / 22050)
    power = abs(np.fft.rfft(x * np.hanning(len(x)))) ** 2
    peak = freq[power.argmax()]
    concentration = power[abs(freq - peak) < 100].sum() / power.sum()
    if not (400 <= peak < 720 and concentration > .63):
        return x
    # Keep the original articulation and breath. Taper only a dominant fundamental,
    # matching RMS so these vowels don't disappear between open-mouth sounds.
    gain = np.clip(np.sqrt((1 - concentration) * 1.18 / concentration), .21, 1)
    response = np.interp(freq, [250, peak * .76, peak * 1.25, peak * 1.72, 1800, 3000, 6000, 8000],
                         [.24, gain, gain, 1, .96, .80, .50, .05])
    y = np.fft.irfft(np.fft.rfft(x) * response, n=len(x))
    return y * np.sqrt(np.mean(x ** 2) / np.mean(y ** 2))


def grain(cue: str, cache: Path | None) -> bytes:
    # Optionally use the raw 16 kHz mono cues from the previous bank.
    if cache:
        raw = (cache / (cue + ".raw")).read_bytes()
    else:
        raw = subprocess.check_output([
            "ffmpeg", "-loglevel", "error", "-f", "lavfi", "-i",
            f"flite=text={cue}:voice=slt", "-ar", "16000", "-f", "s16le", "-"
        ])
    samples = np.frombuffer(raw, "<i2").astype(float) / 32768
    rms = np.sqrt(np.convolve(samples * samples, np.ones(160) / 160, "same"))
    start, end = np.flatnonzero(rms > .045 * rms.max())[[0, -1]]
    vowel = np.argmax(rms > .4 * rms.max())
    start = max(0, start - 35, vowel - 800)
    end = min(end + 160, len(samples), start + 5400)
    # Split the transposition so the vocal tract doesn't shrink as far as the pitch rises.
    shift = 1.35
    x = raise_pitch(samples[start:end], shift)
    ratio = 2.84 / shift
    y = np.interp(np.arange(0, len(x), 16000 * ratio / 22050), np.arange(len(x)), x)
    y = equalize(y, 22050, [0, 280, 450, 620, 890, 1100, 1650, 2100, 2600, 3400, 5700, 7900],
                 [-60, -12, -9, -8, 2.8, 3, 1.5, -1.6, -2, 1.5, 5, -48])
    y = y[:round(22050 * .14)]
    y *= np.interp(np.arange(len(y)), [0, 50, len(y) - 360, len(y) - 1], [0, 1, 1, 0])
    y = np.tanh(.16 * y / np.sqrt(np.mean(y ** 2)))
    rms = np.sqrt(np.convolve(y * y, np.ones(126) / 126, "same"))
    start, end = np.flatnonzero(rms > .21 * rms.max())[[0, -1]]
    y = y[max(0, start - 90):end + 1]
    if cue == "knee":
        # The isolated nasal has an audible double attack. Keep the second vowel.
        y = y[round(22050 * .05):]
    assert 480 <= len(y) <= 3200, (cue, len(y))
    y = balance_vowel(y)
    assert np.max(abs(y)) <= 1, cue
    y *= np.interp(np.arange(len(y)), [0, 46, len(y) - 120, len(y) - 1], [0, 1, 1, 0])
    return np.rint(np.sign(y) * np.sqrt(abs(y)) * 127).astype(np.int8).tobytes()


if __name__ == "__main__":
    import argparse
    import struct

    parser = argparse.ArgumentParser()
    parser.add_argument("--raw-dir", type=Path, help="Reuse the 0.28 raw cue directory")
    args = parser.parse_args()
    grains = [grain(cue, args.raw_dir) for row in ROWS for cue in row.split()]
    # KAY2, sixty little-endian lengths, then signed square-root PCM at 22050 Hz.
    header = struct.pack("<4s60H", b"KAY2", *(len(g) for g in grains))
    (ROOT / "app/src/main/assets/data/kay.sound").write_bytes(header + b"".join(grains))
