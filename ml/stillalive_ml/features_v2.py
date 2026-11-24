"""Feature specification v2 for a phone in a trouser pocket (23 `full`, 19 `acc_only`): the orientation-free v1
features plus `incl_long` = |g_y| / |g| and `grav_align` = max(|g_i|) / |g|. The Kotlin `FeatureExtractorV2`
mirrors this file and is checked against golden vectors (relative error <= 1e-4)."""
from __future__ import annotations

import numpy as np

from . import features as v1

FEATURE_SPEC_VERSION = 2
WINDOW = v1.WINDOW
SAMPLE_RATE_HZ = v1.SAMPLE_RATE_HZ

MOTION_ACC = [
    "acc_mag_std", "acc_mag_iqr", "dyn_mag_mean", "dyn_mag_std", "dyn_mag_max", "jerk_mag_mean", "jerk_mag_std",
    "fft_dom_freq", "fft_dom_ratio", "fft_band1", "fft_band2", "fft_band3", "fft_band4", "fft_band5", "fft_entropy",
    "fft_log_power", "mag_cross_rate",
]
GEOMETRY = ["incl_long", "grav_align"]
MOTION_GYRO = ["gyro_mag_mean", "gyro_mag_std", "gyro_mag_max", "gyro_mag_p90"]

ACC_FEATURES = MOTION_ACC + GEOMETRY
FEATURE_NAMES = {"full": ACC_FEATURES + MOTION_GYRO, "acc_only": list(ACC_FEATURES)}
MOTION_FEATURES = {"full": MOTION_ACC + MOTION_GYRO, "acc_only": list(MOTION_ACC)}
assert len(ACC_FEATURES) == 19 and len(FEATURE_NAMES["full"]) == 23

_V1_ACC_INDEX = [v1.ACC_FEATURES.index(n) for n in MOTION_ACC]
_V1_GYRO_INDEX = [v1.GYRO_FEATURES.index(n) for n in MOTION_GYRO]
_GRAV = [v1.ACC_FEATURES.index(n) for n in ("grav_x", "grav_y", "grav_z")]


def extract(acc: np.ndarray, gyro: np.ndarray | None = None) -> np.ndarray:
    """Features of one window: 23 values with gyro (`full`), 19 without (`acc_only`)."""
    base = v1.extract(acc, gyro)
    acc_part = base[:len(v1.ACC_FEATURES)]
    unit = acc_part[_GRAV]  # g / |g| (unitless), or zeros when |g| < 1e-9
    values = list(acc_part[_V1_ACC_INDEX]) + [float(abs(unit[1])), float(np.max(np.abs(unit)))]
    if gyro is not None:
        values += list(base[len(v1.ACC_FEATURES):][_V1_GYRO_INDEX])
    return np.asarray(values, dtype=np.float64)


def extract_batch(acc: np.ndarray, gyro: np.ndarray | None = None) -> np.ndarray:
    """(N, 128, 3) windows -> (N, F) features."""
    if gyro is None:
        return np.stack([extract(a) for a in acc]) if len(acc) else np.empty((0, len(ACC_FEATURES)))
    return np.stack([extract(a, g) for a, g in zip(acc, gyro)]) if len(acc) else np.empty((0, len(FEATURE_NAMES["full"])))


def index(name: str, variant: str = "full") -> int:
    return FEATURE_NAMES[variant].index(name)
