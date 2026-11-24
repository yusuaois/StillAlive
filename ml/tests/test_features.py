from __future__ import annotations

import numpy as np
import pytest

from stillalive_ml import features as F

G = 9.80665


def still_window(axis: int = 2, noise: float = 0.0, seed: int = 0) -> np.ndarray:
    acc = np.zeros((F.WINDOW, 3))
    acc[:, axis] = G
    if noise:
        acc += np.random.default_rng(seed).normal(scale=noise, size=acc.shape)
    return acc


def test_feature_counts_and_names():
    assert len(F.FEATURE_NAMES["full"]) == 45
    assert len(F.FEATURE_NAMES["acc_only"]) == 38
    assert F.FEATURE_NAMES["full"][:38] == F.FEATURE_NAMES["acc_only"]
    assert len(set(F.FEATURE_NAMES["full"])) == 45


def test_full_and_acc_only_share_the_acc_part():
    rng = np.random.default_rng(3)
    acc, gyro = rng.normal(size=(128, 3)) + [0, 0, G], rng.normal(scale=0.3, size=(128, 3))
    full, acc_only = F.extract(acc, gyro), F.extract(acc)
    assert full.shape == (45,) and acc_only.shape == (38,)
    np.testing.assert_array_equal(full[:38], acc_only)


def test_phone_lying_flat_and_still():
    f = dict(zip(F.FEATURE_NAMES["acc_only"], F.extract(still_window(axis=2))))
    assert f["acc_mag_mean"] == pytest.approx(G)
    assert f["acc_mag_std"] == pytest.approx(0.0, abs=1e-12)
    assert (f["grav_x"], f["grav_y"], f["grav_z"]) == pytest.approx((0.0, 0.0, 1.0))
    assert f["pitch"] == pytest.approx(0.0) and f["roll"] == pytest.approx(0.0)
    assert f["fft_dom_freq"] == 0.0 and f["fft_entropy"] == 0.0 and f["fft_log_power"] == pytest.approx(0.0)
    assert f["corr_xy"] == 0.0 and f["mag_cross_rate"] == 0.0


def test_orientation_features_follow_gravity():
    upright = dict(zip(F.FEATURE_NAMES["acc_only"], F.extract(still_window(axis=1))))
    assert upright["grav_y"] == pytest.approx(1.0)
    assert upright["roll"] == pytest.approx(np.pi / 2)
    pitched = dict(zip(F.FEATURE_NAMES["acc_only"], F.extract(still_window(axis=0))))
    assert pitched["pitch"] == pytest.approx(-np.pi / 2)


def test_dominant_frequency_of_a_periodic_signal():
    t = np.arange(F.WINDOW) / F.SAMPLE_RATE_HZ
    tone_hz = 5 * F.SAMPLE_RATE_HZ / F.WINDOW  # exactly rfft bin 5 (1.95 Hz)
    acc = still_window(axis=2)
    acc[:, 2] += 3.0 * np.sin(2 * np.pi * tone_hz * t)
    f = dict(zip(F.FEATURE_NAMES["acc_only"], F.extract(acc)))
    assert f["fft_dom_freq"] == pytest.approx(tone_hz)
    # the Hann window spreads a bin-centred tone over bins 4, 5, 6 with powers 1/4 : 1 : 1/4
    assert f["fft_band2"] == pytest.approx(1.25 / 1.5, abs=0.01)
    assert f["fft_band3"] == pytest.approx(0.25 / 1.5, abs=0.01)
    assert sum(f[f"fft_band{i}"] for i in range(1, 6)) == pytest.approx(1.0)
    assert f["mag_cross_rate"] == pytest.approx(2 * tone_hz, abs=0.5)


def test_extraction_is_deterministic_and_rejects_bad_shapes():
    acc = still_window(noise=0.2, seed=7)
    np.testing.assert_array_equal(F.extract(acc), F.extract(acc.copy()))
    with pytest.raises(ValueError):
        F.extract(acc[:100])
    with pytest.raises(ValueError):
        F.extract(acc, acc[:, :2])


def test_batch_matches_single_extraction():
    rng = np.random.default_rng(5)
    acc = rng.normal(size=(4, 128, 3)) + [0, G, 0]
    gyro = rng.normal(scale=0.1, size=(4, 128, 3))
    batch = F.extract_batch(acc, gyro)
    assert batch.shape == (4, 45)
    for i in range(4):
        np.testing.assert_array_equal(batch[i], F.extract(acc[i], gyro[i]))
