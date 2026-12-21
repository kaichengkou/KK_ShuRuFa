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


def grain(cue: str) -> bytes:
    raw = subprocess.check_output([
        "ffmpeg", "-loglevel", "error", "-f", "lavfi", "-i",
        f"flite=text={cue}:voice=slt", "-ar", "16000", "-f", "s16le", "-"
    ])
    samples = np.frombuffer(raw, "<i2").astype(float) / 32768
    rms = np.sqrt(np.convolve(samples * samples, np.ones(160) / 160, "same"))
    onset = np.argmax(rms > .11 * rms.max())
    vowel = np.argmax(rms > .53 * rms.max())
    start = max(0, onset - 50, vowel - 720)
    segment = samples[start:start + 3552]
    # Retain lip closure. Roll off above 3 kHz before transposing.
    kernel = np.sinc(.39 * np.arange(-25, 26)) * np.hanning(51)
    segment = np.convolve(segment, kernel / kernel.sum(), "same")
    size = len(segment)
    segment *= np.interp(np.arange(size), [0, 90, size - 650, size - 1], [0, 1, 1, 0])
    segment = np.tanh(.155 * segment / np.sqrt(np.mean(segment ** 2)))
    # About 2.185x at 22050 Hz. The phone decodes with a signed square.
    y = np.interp(np.arange(2240) * size / 2240, np.arange(size), segment)
    return np.rint(np.sign(y) * np.sqrt(abs(y)) * 127).astype(np.int8).tobytes()


if __name__ == "__main__":
    packed = b"".join(grain(cue) for row in ROWS for cue in row.split())
    assert len(packed) == 60 * 2240
    (ROOT / "app/src/main/assets/data/kay.sound").write_bytes(packed)
