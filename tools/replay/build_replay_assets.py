"""Builds the app's replay assets from the UCI HAR test split, so the replay only shows people unseen in training.
Windows of the same subject and label whose 64-sample overlap is verified identical are stitched into segments,
written as `samples.bin` (int16 little-endian, 6 interleaved channels, per-channel scale) plus `index.json`.

Usage:
    python tools/replay/build_replay_assets.py [--data <dir>] [--out <dir>]
"""
from __future__ import annotations

import argparse
import json
import sys
from dataclasses import dataclass
from pathlib import Path

import numpy as np

REPO_ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO_ROOT / "ml"))

from stillalive_ml.uci import (  # noqa: E402
    ACTIVITY_BY_UCI_LABEL,
    DEFAULT_ROOT,
    HOP,
    SAMPLE_RATE_HZ,
    WINDOW,
    UciSplit,
    load_split,
)

DEFAULT_OUT = REPO_ROOT / "app" / "src" / "main" / "assets" / "replay"
FORMAT = "stillalive.replay/1"
CHANNELS = ["acc_x", "acc_y", "acc_z", "gyro_x", "gyro_y", "gyro_z"]
UNITS = ["m/s2"] * 3 + ["rad/s"] * 3
#: Physical value per LSB. acc: +-32.767 m/s^2, gyro: +-8.19 rad/s (test split: |acc| <= 20.7, |gyro| <= 3.5).
SCALES = np.array([0.001] * 3 + [0.00025] * 3)


@dataclass(frozen=True)
class Segment:
    subject: int
    label: int
    first_window: int
    windows: int
    signal: np.ndarray  # (frames, 6) physical units, float64

    @property
    def activity(self) -> str:
        return ACTIVITY_BY_UCI_LABEL[self.label]

    @property
    def frames(self) -> int:
        return len(self.signal)


def window_signals(split: UciSplit) -> np.ndarray:
    """Returns the windows as (N, 128, 6): acc in m/s^2 followed by gyro in rad/s."""
    return np.concatenate([split.acc, split.gyro], axis=-1)


def continues(signals: np.ndarray, split: UciSplit, i: int) -> bool:
    """True if window i continues window i-1: same subject, same label, and an identical 64-sample overlap."""
    return (
        split.subjects[i] == split.subjects[i - 1]
        and split.labels[i] == split.labels[i - 1]
        and np.array_equal(signals[i - 1, HOP:], signals[i, :WINDOW - HOP])
    )


def stitch(split: UciSplit) -> list[Segment]:
    signals = window_signals(split)
    segments: list[Segment] = []
    start = 0
    for i in range(1, len(split) + 1):
        if i < len(split) and continues(signals, split, i):
            continue
        parts = [signals[start]] + [signals[k, WINDOW - HOP:] for k in range(start + 1, i)]
        segments.append(
            Segment(
                subject=int(split.subjects[start]),
                label=int(split.labels[start]),
                first_window=start,
                windows=i - start,
                signal=np.concatenate(parts, axis=0),
            )
        )
        start = i
    return segments


def rewindow(segment: Segment) -> np.ndarray:
    """Cuts a stitched segment back into its 128-sample windows with hop 64: (windows, 128, 6)."""
    starts = range(0, segment.frames - WINDOW + 1, HOP)
    return np.stack([segment.signal[s:s + WINDOW] for s in starts])


def quantize(signal: np.ndarray) -> np.ndarray:
    raw = np.rint(signal / SCALES)
    if np.abs(raw).max() > np.iinfo(np.int16).max:
        raise ValueError("signal exceeds the int16 range of the chosen scales")
    return raw.astype("<i2")


def build(root: Path, out_dir: Path) -> dict:
    split = load_split("test", root)
    segments = stitch(split)

    signals = window_signals(split)
    for seg in segments:
        original = signals[seg.first_window:seg.first_window + seg.windows]
        if not np.array_equal(rewindow(seg), original):
            raise AssertionError(f"round trip failed for segment starting at window {seg.first_window}")
    if sum(seg.windows for seg in segments) != len(split):
        raise AssertionError("segments do not cover all windows")

    out_dir.mkdir(parents=True, exist_ok=True)
    entries = []
    offset = 0
    with open(out_dir / "samples.bin", "wb") as f:
        for index, seg in enumerate(segments):
            f.write(quantize(seg.signal).tobytes())
            entries.append({
                "id": index,
                "subject": seg.subject,
                "activity": seg.activity,
                "offset": offset,
                "length": seg.frames,
                "firstWindow": seg.first_window,
                "windows": seg.windows,
            })
            offset += seg.frames

    index = {
        "format": FORMAT,
        "source": "UCI HAR Dataset v1.0, test split (9 subjects), stitched from 50%-overlap windows",
        "license": "UCI HAR Dataset (Reyes-Ortiz et al., 2013, doi:10.24432/C54S4K), CC BY 4.0",
        "sampleRateHz": SAMPLE_RATE_HZ,
        "encoding": "int16le-interleaved",
        "file": "samples.bin",
        "frames": offset,
        "channels": [{"name": n, "unit": u, "scale": float(s)} for n, u, s in zip(CHANNELS, UNITS, SCALES)],
        "segments": entries,
    }
    (out_dir / "index.json").write_text(json.dumps(index, indent=1) + "\n", encoding="utf-8")
    return index


def summary(index: dict) -> str:
    rate = index["sampleRateHz"]
    lines = [f"{len(index['segments'])} segments, {index['frames']} frames ({index['frames'] / rate / 3600:.2f} h)"]
    by_activity: dict[str, list[int]] = {}
    for seg in index["segments"]:
        by_activity.setdefault(seg["activity"], []).append(seg["length"])
    for activity, lengths in sorted(by_activity.items()):
        seconds = np.array(lengths) / rate
        lines.append(
            f"  {activity:<19} {len(lengths):3d} segments, {seconds.sum() / 60:5.1f} min, "
            f"{seconds.min():4.1f}-{seconds.max():4.1f} s each"
        )
    subjects = sorted({seg["subject"] for seg in index["segments"]})
    lines.append(f"  subjects: {subjects}")
    return "\n".join(lines)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--data", type=Path, default=DEFAULT_ROOT, help="UCI HAR root (default: data/raw/uci-har)")
    parser.add_argument("--out", type=Path, default=DEFAULT_OUT, help="output directory (default: app assets)")
    args = parser.parse_args()
    index = build(args.data, args.out)
    size = (args.out / "samples.bin").stat().st_size + (args.out / "index.json").stat().st_size
    print(summary(index))
    print(f"wrote {args.out} ({size / 1e6:.2f} MB)")


if __name__ == "__main__":
    main()
