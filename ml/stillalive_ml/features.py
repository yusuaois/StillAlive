"""Feature specification v1: 128 frames at 50 Hz of acceleration in m/s² (with gravity) and optional gyro in rad/s
give 45 features (`full`) or the first 38 (`acc_only`); population std, linear percentiles, Hann-windowed spectrum.
The Kotlin `FeatureExtractor` mirrors this file and is checked against golden vectors (relative error <= 1e-4)."""
from __future__ import annotations

import numpy as np

FEATURE_SPEC_VERSION = 1
SAMPLE_RATE_HZ = 50.0
WINDOW = 128

EPS_STD = 1e-9
EPS_POWER = 1e-12
#: Inclusive rfft bin ranges of the five relative band powers (about 0.4-0.8, 1.2-2.0, 2.3-3.1, 3.5-5.9, 6.3-25 Hz).
BANDS = ((1, 2), (3, 5), (6, 8), (9, 15), (16, 64))
HANN = np.hanning(WINDOW)

ACC_FEATURES = [
    "acc_mag_mean", "acc_mag_std", "acc_mag_min", "acc_mag_max",
    "acc_mag_p10", "acc_mag_p25", "acc_mag_p50", "acc_mag_p75", "acc_mag_p90", "acc_mag_iqr",
    "grav_x", "grav_y", "grav_z", "pitch", "roll", "grav_mag",
    "dyn_mag_mean", "dyn_mag_std", "dyn_mag_max", "dyn_x_std", "dyn_y_std", "dyn_z_std", "dyn_sma",
    "jerk_mag_mean", "jerk_mag_std",
    "corr_xy", "corr_xz", "corr_yz",
    "fft_dom_freq", "fft_dom_ratio", "fft_band1", "fft_band2", "fft_band3", "fft_band4", "fft_band5",
    "fft_entropy", "fft_log_power", "mag_cross_rate",
]
GYRO_FEATURES = [
    "gyro_mag_mean", "gyro_mag_std", "gyro_mag_max", "gyro_mag_p90",
    "gyro_x_std", "gyro_y_std", "gyro_z_std",
]
FEATURE_NAMES = {"full": ACC_FEATURES + GYRO_FEATURES, "acc_only": list(ACC_FEATURES)}
assert len(ACC_FEATURES) == 38 and len(GYRO_FEATURES) == 7


def _std(x: np.ndarray) -> float:
    return float(np.std(x))


def _correlation(a: np.ndarray, b: np.ndarray) -> float:
    sa, sb = _std(a), _std(b)
    if sa < EPS_STD or sb < EPS_STD:
        return 0.0
    return float(np.mean((a - a.mean()) * (b - b.mean())) / (sa * sb))


def _acc_features(acc: np.ndarray) -> list[float]:
    m = np.linalg.norm(acc, axis=1)
    p10, p25, p50, p75, p90 = np.percentile(m, [10, 25, 50, 75, 90])
    features = [float(m.mean()), _std(m), float(m.min()), float(m.max()),
                float(p10), float(p25), float(p50), float(p75), float(p90), float(p75 - p25)]

    g = acc.mean(axis=0)
    g_norm = float(np.linalg.norm(g))
    unit = g / g_norm if g_norm >= EPS_STD else np.zeros(3)
    pitch = float(np.arctan2(-g[0], np.sqrt(g[1] ** 2 + g[2] ** 2)))
    roll = float(np.arctan2(g[1], g[2]))
    features += [float(unit[0]), float(unit[1]), float(unit[2]), pitch, roll, g_norm]

    d = acc - g
    dm = np.linalg.norm(d, axis=1)
    features += [float(dm.mean()), _std(dm), float(dm.max()),
                 _std(d[:, 0]), _std(d[:, 1]), _std(d[:, 2]),
                 float(np.mean(np.abs(d[:, 0]) + np.abs(d[:, 1]) + np.abs(d[:, 2])))]

    jerk = np.diff(m) * SAMPLE_RATE_HZ
    features += [float(np.mean(np.abs(jerk))), _std(jerk)]

    features += [_correlation(acc[:, 0], acc[:, 1]), _correlation(acc[:, 0], acc[:, 2]),
                 _correlation(acc[:, 1], acc[:, 2])]

    centred = m - m.mean()
    power = np.abs(np.fft.rfft(HANN * centred)) ** 2
    total = float(power[1:].sum())
    if total < EPS_POWER:
        features += [0.0] * 8
    else:
        k_dom = int(np.argmax(power[1:])) + 1
        bands = [float(power[a:b + 1].sum() / total) for a, b in BANDS]
        p = power[1:] / total
        nz = p[p > 0]
        entropy = float(-(nz * np.log(nz)).sum() / np.log(len(p)))
        features += [k_dom * SAMPLE_RATE_HZ / WINDOW, float(power[k_dom] / total)] + bands + [entropy]
    features.append(float(np.log1p(total)))

    negative = centred < 0
    crossings = int(np.count_nonzero(negative[1:] != negative[:-1]))
    features.append(crossings / (WINDOW / SAMPLE_RATE_HZ))
    return features


def _gyro_features(gyro: np.ndarray) -> list[float]:
    w = np.linalg.norm(gyro, axis=1)
    return [float(w.mean()), _std(w), float(w.max()), float(np.percentile(w, 90)),
            _std(gyro[:, 0]), _std(gyro[:, 1]), _std(gyro[:, 2])]


def extract(acc: np.ndarray, gyro: np.ndarray | None = None) -> np.ndarray:
    """Features of one window: 45 values with gyro (`full`), 38 without (`acc_only`)."""
    acc = np.asarray(acc, dtype=np.float64)
    if acc.shape != (WINDOW, 3):
        raise ValueError(f"acc must have shape ({WINDOW}, 3), got {acc.shape}")
    values = _acc_features(acc)
    if gyro is not None:
        gyro = np.asarray(gyro, dtype=np.float64)
        if gyro.shape != (WINDOW, 3):
            raise ValueError(f"gyro must have shape ({WINDOW}, 3), got {gyro.shape}")
        values += _gyro_features(gyro)
    return np.asarray(values, dtype=np.float64)


def extract_batch(acc: np.ndarray, gyro: np.ndarray | None = None) -> np.ndarray:
    """(N, 128, 3) windows -> (N, F) features."""
    if gyro is None:
        return np.stack([extract(a) for a in acc])
    return np.stack([extract(a, g) for a, g in zip(acc, gyro)])
