"""Loads the raw UCI HAR inertial signals in SI units: `total_acc_*` from g to m/s², `body_gyro_*` already in rad/s.

The waist-mounted phone used the Android device frame, so no axes are remapped; UCI "LAYING" becomes "LYING".
"""
from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path

import numpy as np

STANDARD_GRAVITY = 9.80665  # m/s² per g
SAMPLE_RATE_HZ = 50
WINDOW = 128
HOP = 64

REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_ROOT = REPO_ROOT / "data" / "raw" / "uci-har"

ACTIVITY_BY_UCI_LABEL = {
    1: "WALKING",
    2: "WALKING_UPSTAIRS",
    3: "WALKING_DOWNSTAIRS",
    4: "SITTING",
    5: "STANDING",
    6: "LYING",
}
CLASSES = [ACTIVITY_BY_UCI_LABEL[k] for k in sorted(ACTIVITY_BY_UCI_LABEL)]


@dataclass(frozen=True)
class UciSplit:
    """Windows of one split. acc: (N, 128, 3) m/s^2, gyro: (N, 128, 3) rad/s, labels/subjects: (N,)."""

    name: str
    acc: np.ndarray
    gyro: np.ndarray
    labels: np.ndarray
    subjects: np.ndarray

    @property
    def activities(self) -> np.ndarray:
        return np.array([ACTIVITY_BY_UCI_LABEL[int(k)] for k in self.labels])

    def __len__(self) -> int:
        return len(self.labels)


def dataset_available(root: Path = DEFAULT_ROOT) -> bool:
    return (root / "test" / "Inertial Signals" / "total_acc_x_test.txt").exists()


def load_split(split: str, root: Path = DEFAULT_ROOT) -> UciSplit:
    if split not in ("train", "test"):
        raise ValueError(f"split must be 'train' or 'test', not {split!r}")
    base = root / split / "Inertial Signals"
    acc = np.stack([np.loadtxt(base / f"total_acc_{a}_{split}.txt") for a in "xyz"], axis=-1) * STANDARD_GRAVITY
    gyro = np.stack([np.loadtxt(base / f"body_gyro_{a}_{split}.txt") for a in "xyz"], axis=-1)
    labels = np.loadtxt(root / split / f"y_{split}.txt", dtype=int)
    subjects = np.loadtxt(root / split / f"subject_{split}.txt", dtype=int)
    if not (acc.shape == gyro.shape == (len(labels), WINDOW, 3) and len(subjects) == len(labels)):
        raise ValueError(f"unexpected shapes in {split}: acc {acc.shape}, gyro {gyro.shape}, labels {labels.shape}")
    return UciSplit(split, acc, gyro, labels, subjects)
