"""Candidate features for separating sitting from standing, compared in `ml/compare_models.py`.

Not part of the feature specification. Vectorised over windows: acc/gyro have shape (N, 128, 3).
"""
from __future__ import annotations

import numpy as np

from .features import BANDS, HANN, SAMPLE_RATE_HZ

PERCENTILES = (10, 25, 50, 75, 90)


def _band_features(signal: np.ndarray) -> np.ndarray:
    """(N, 128) -> (N, 6): five relative band powers plus log total power, defined as in feature spec v1."""
    centred = signal - signal.mean(axis=1, keepdims=True)
    power = np.abs(np.fft.rfft(HANN * centred, axis=1)) ** 2
    total = power[:, 1:].sum(axis=1)
    safe = np.where(total < 1e-12, 1.0, total)
    bands = np.stack([power[:, a:b + 1].sum(axis=1) / safe for a, b in BANDS], axis=1)
    bands[total < 1e-12] = 0.0
    return np.hstack([bands, np.log1p(total)[:, None]])


def _correlations(x: np.ndarray) -> np.ndarray:
    """(N, 128, 3) -> (N, 3) Pearson xy, xz, yz (0 when a std < 1e-9)."""
    c = x - x.mean(axis=1, keepdims=True)
    std = np.sqrt((c ** 2).mean(axis=1))
    out = []
    for i, j in ((0, 1), (0, 2), (1, 2)):
        denom = std[:, i] * std[:, j]
        cov = (c[:, :, i] * c[:, :, j]).mean(axis=1)
        out.append(np.where(denom < 1e-9, 0.0, cov / np.where(denom < 1e-9, 1.0, denom)))
    return np.stack(out, axis=1)


def acc_candidates(acc: np.ndarray) -> tuple[np.ndarray, list[str]]:
    g = acc.mean(axis=1)
    unit = g / np.linalg.norm(g, axis=1, keepdims=True)
    angles = np.arccos(np.clip(unit, -1.0, 1.0))
    quantiles = np.percentile(acc, PERCENTILES, axis=1)
    quantiles = quantiles.transpose(1, 2, 0).reshape(len(acc), -1)
    bands = np.hstack([_band_features(acc[:, :, a]) for a in range(3)])
    names = ([f"grav_angle_{a}" for a in "xyz"]
             + [f"acc_{a}_p{q}" for a in "xyz" for q in PERCENTILES]
             + [f"acc_{a}_{b}" for a in "xyz" for b in ("band1", "band2", "band3", "band4", "band5", "log_power")])
    return np.hstack([angles, quantiles, bands]), names


def gyro_candidates(gyro: np.ndarray) -> tuple[np.ndarray, list[str]]:
    w = np.linalg.norm(gyro, axis=2)
    names = ["gyro_corr_xy", "gyro_corr_xz", "gyro_corr_yz"] + [
        f"gyro_mag_{b}" for b in ("band1", "band2", "band3", "band4", "band5", "log_power")]
    return np.hstack([_correlations(gyro), _band_features(w)]), names


def extended(base_full: np.ndarray, acc: np.ndarray, gyro: np.ndarray | None):
    """Appends the candidates to the v1 features; returns (features, added_names). gyro=None adds acc candidates only."""
    acc_part, acc_names = acc_candidates(acc)
    if gyro is None:
        return np.hstack([base_full, acc_part]), acc_names
    gyro_part, gyro_names = gyro_candidates(gyro)
    return np.hstack([base_full, acc_part, gyro_part]), acc_names + gyro_names


assert SAMPLE_RATE_HZ == 50.0
