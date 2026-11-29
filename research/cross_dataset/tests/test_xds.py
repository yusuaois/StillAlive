"""Tests of the cross-dataset study code on synthetic data (no external dataset needed)."""
from __future__ import annotations

import numpy as np
import pandas as pd
import pytest

from xds import data, methods, stats
from xds.metrics import person_metrics

RNG = np.random.default_rng(0)


def _still(n: int, g_dir, noise=0.02) -> np.ndarray:
    g = np.asarray(g_dir, float)
    return 9.80665 * g / np.linalg.norm(g) + RNG.normal(0, noise, (n, 3))


def test_motionsense_conversion_to_android_convention(tmp_path):
    trial = tmp_path / "motionsense" / "A_DeviceMotion_data" / "std_6"
    trial.mkdir(parents=True)
    n = 300
    df = pd.DataFrame({"attitude.roll": 0.0, "attitude.pitch": 0.0, "attitude.yaw": 0.0,
                       "gravity.x": 0.0, "gravity.y": 1.0, "gravity.z": 0.0,          # top down (iOS: toward the earth)
                       "rotationRate.x": 0.1, "rotationRate.y": 0.0, "rotationRate.z": 0.0,
                       "userAcceleration.x": 0.0, "userAcceleration.y": 0.5, "userAcceleration.z": 0.0}, index=range(n))
    df.to_csv(trial / "sub_3.csv")
    [run] = data.load_motionsense_runs(tmp_path)
    assert run.person == "MS03" and run.activity == "STANDING"
    np.testing.assert_allclose(run.acc[0], [0.0, -1.5 * 9.80665, 0.0])   # Android: −g0 · (gravity + user)
    np.testing.assert_allclose(run.gyro[0], [0.1, 0.0, 0.0])


def test_uniform_times_undo_delivery_bursts():
    t = np.array([0, 20, 40, 1500, 1501, 1502, 1503, 1600])  # silence then a burst
    u = data.uniform_times(t)
    np.testing.assert_allclose(np.diff(u), 1600 / 7)


def test_resample_uses_the_overlap_on_a_20_ms_grid():
    ta = np.linspace(1005, 3005, 101)
    tg = np.linspace(1010, 2990, 100)
    a = np.stack([ta, ta, ta], 1)
    g = np.stack([tg, tg, tg], 1)
    start, acc, gyro = data.resample(ta, a, tg, g)
    assert start == 1020 and start % 20 == 0
    assert len(acc) == len(gyro) == (2980 - 1020) // 20 + 1
    np.testing.assert_allclose(acc[:, 0], np.arange(1020, 2981, 20))


def test_parts_are_paired_by_time_overlap_not_order():
    acc = [(np.array([0.0, 100.0]), None), (np.array([200.0, 300.0]), None)]
    gyro = [(np.array([201.0, 299.0]), None), (np.array([1.0, 99.0]), None)]
    assert data.pair_parts(acc, gyro) == [(0, 1), (1, 0)]


def test_v2_features_derived_from_v1_match_the_reference():
    from stillalive_ml import features as f1
    from stillalive_ml import features_v2 as f2
    acc = RNG.normal(0, 1, (5, 128, 3)) + np.array([0, 9.8, 0])
    gyro = RNG.normal(0, 0.3, (5, 128, 3))
    np.testing.assert_allclose(data.v2_from_v1(f1.extract_batch(acc, gyro)), f2.extract_batch(acc, gyro), rtol=0, atol=0)


def _run(person, name, activity, acc, key=""):
    return data.Run(person, name, activity, acc, RNG.normal(0, 0.01, acc.shape), 0, {"trial": name, "calibration_key": key})


def test_trim_and_calibration_windows_are_not_scored():
    n = 50 * 60
    w = data.windows_of_runs("X", [_run("A", "std_14", "STANDING", _still(n, [0, 1, 0]), "std_14")],
                             2000, 2000, {"std_14": "STAND"}, n_jobs=1)
    m = w.meta
    assert (m.loc[m.scored, "rel_ms"] >= 2000).all()
    assert (m.loc[m.scored, "rel_ms"] + 2560 <= n * 20 - 2000).all()
    calib = m[m.calib == "STAND"]
    assert len(calib) > 0 and not calib.scored.any() and calib.region.all()
    assert (calib.rel_ms >= 7000).all() and (calib.rel_ms + 2560 <= 37000).all()


def _person_windows(person, stand_dir, sit_dir, seconds=60):
    n = 50 * seconds
    runs = [_run(person, "std_14", "STANDING", _still(n, stand_dir), "std_14"),
            _run(person, "sit_13", "SITTING", _still(n, sit_dir), "sit_13"),
            _run(person, "wlk_15", "WALKING", _still(n, stand_dir, noise=3.0), "wlk_15")]
    return data.windows_of_runs("X", runs, 2000, 2000, data.MS_CALIBRATION, n_jobs=1)


def test_reference_direction_separates_a_phone_lying_across_the_thigh():
    # long axis horizontal in both postures (incl_long ≈ 0): standing gravity along x, sitting along z
    w = _person_windows("A", [1, 0, 0], [0, 0, 1])
    model = methods.load_shipped("activity_v2")
    assert np.median(w.f2[w.meta.activity == "STANDING", methods.INCL]) < 0.1
    calib, c = methods.reference_inclination(w, "A", model)
    stand = (w.meta.activity == "STANDING").to_numpy()
    sit = (w.meta.activity == "SITTING").to_numpy()
    assert np.median(c[stand]) > 0.95 and np.median(c[sit]) < 0.05
    assert calib.result.get("reason") in (None, "no_walking")  # noise is not a gait; separation itself is fine
    assert calib.result.get("standIncl", 1.0) - calib.result.get("sitIncl", 0.0) > 0.3


def test_calibration_fails_without_separation():
    w = _person_windows("A", [1, 0, 0], [0, 0, 1])
    calib = methods.calibrate_person(w, "A", methods.load_shipped("activity_v2"))
    assert not calib.ok and calib.threshold == 0.5


def test_person_metrics():
    act = np.array(["SITTING", "SITTING", "STANDING", "STANDING", "WALKING", "WALKING_UPSTAIRS", "LYING", "RUNNING"])
    post = np.array(["SEDENTARY", "STANDING", "STANDING", "UNKNOWN", "ACTIVE", "STANDING", "SEDENTARY", "ACTIVE"])
    m = person_metrics(act, post)
    assert m["n"] == 7 and m["n_run"] == 1
    assert m["posture_acc"] == pytest.approx(4 / 7)
    assert m["sit_recall"] == 0.5 and m["stand_recall"] == 0.5
    assert m["walk_recall"] == 1.0 and m["stairs_recall"] == 0.0 and m["run_active"] == 1.0
    assert m["sit_f1"] == pytest.approx(2 / 3)        # tp 1, 2 true sitting, 1 predicted sedentary
    assert m["stand_f1"] == pytest.approx(0.5)        # tp 1, 2 true standing, 2 predicted standing
    assert m["balanced_acc"] == pytest.approx(np.mean([2 / 3, 1 / 2, 1 / 2]))
    with pytest.raises(ValueError):
        person_metrics(act, np.array([""] * len(act)))


def test_statistics():
    assert stats.rank_biserial(np.array([1.0, 2.0, 3.0])) == 1.0
    assert stats.rank_biserial(np.array([-1.0, 0.0, 1.0])) == 0.0
    h = stats.holm({"a": 0.01, "b": 0.04, "c": 0.03})
    assert h["a"]["p_holm"] == pytest.approx(0.03) and h["c"]["p_holm"] == pytest.approx(0.06)
    assert h["b"]["p_holm"] == pytest.approx(0.06) and h["a"]["reject"] and not h["b"]["reject"]
    m, lo, hi, method = stats.mean_ci([1.0, 1.0, 1.0])
    assert (m, lo, hi, method) == (1.0, 1.0, 1.0, "point")
    t = stats.paired_test(np.linspace(0.6, 0.9, 12), np.linspace(0.5, 0.8, 12) - 0.01 * np.arange(12))
    assert t["n_better"] == 12 and t["p"] < 0.01 and t["ci_low"] > 0


def test_two_stage_recipe_matches_train_v2():
    import train_v2
    from stillalive_ml import features_v2 as f2
    n = 600
    x = RNG.normal(0, 1, (n, len(f2.FEATURE_NAMES["full"])))
    labels = np.array(["WALKING", "WALKING_UPSTAIRS", "WALKING_DOWNSTAIRS", "SITTING", "STANDING", "LYING"] * (n // 6))
    x[:, 0] += np.array([methods.MOTION_CLASSES.index(methods.MOTION_OF[a]) for a in labels])
    groups = np.repeat([f"g{k}" for k in range(6)], n // 6)
    ours = methods.fit_two_stage(x, labels, groups)
    ts = train_v2.TrainingSet()
    for g in np.unique(groups):
        m = groups == g
        ts.add(x[m], True, list(labels[m]), g, 1.0)
    theirs, _ = train_v2.fit_variant(ts, "full")
    for k in ("mean", "scale", "coef", "intercept", "regularizationC"):
        np.testing.assert_allclose(ours["variants"]["full"][k], theirs[k], rtol=1e-6, atol=1e-8)
