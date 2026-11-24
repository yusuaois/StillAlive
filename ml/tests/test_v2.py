"""Tests of activity recognition v2: feature spec v2, the recognizer against its golden decision sequence, calibration."""
from __future__ import annotations

import json
import sys
from pathlib import Path

import numpy as np
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from stillalive_ml import calibration as cal  # noqa: E402
from stillalive_ml import features as v1  # noqa: E402
from stillalive_ml import features_v2 as f2  # noqa: E402
from stillalive_ml.recognizer_v2 import Context, Recognizer, RecognizerConfig  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
GOLDEN = ROOT / "core" / "ml" / "src" / "test" / "resources" / "golden_v2.json"
MODEL = ROOT / "app" / "src" / "main" / "assets" / "models" / "activity_v2.json"
G = 9.80665


def window(g, noise=0.01, seed=1):
    rng = np.random.default_rng(seed)
    g = np.asarray(g, float) / np.linalg.norm(g)
    return np.tile(g * G, (128, 1)) + rng.normal(0, noise, (128, 3)), rng.normal(0, 0.002, (128, 3))


def test_v2_features_are_v1_values_plus_the_geometry():
    acc, gyro = window([0.1, 0.25, 0.95])
    x, base = f2.extract(acc, gyro), v1.extract(acc, gyro)
    names = v1.FEATURE_NAMES["full"]
    for n in f2.MOTION_ACC + f2.MOTION_GYRO:
        assert x[f2.index(n)] == base[names.index(n)]
    g = acc.mean(axis=0)
    assert x[f2.index("incl_long")] == pytest.approx(abs(g[1]) / np.linalg.norm(g))
    assert x[f2.index("grav_align")] == pytest.approx(np.abs(g).max() / np.linalg.norm(g))
    assert np.array_equal(f2.extract(acc), x[:19])


def test_incl_long_ignores_how_the_phone_is_turned():
    up, _ = window([0.05, 0.97, 0.2])
    down, _ = window([-0.05, -0.97, -0.2])
    rolled, _ = window([0.2, 0.97, 0.05])
    a, b, c = (f2.extract(w)[f2.index("incl_long", "acc_only")] for w in (up, down, rolled))
    assert a == pytest.approx(b, abs=1e-3) and a == pytest.approx(c, abs=1e-3) and a > 0.95


@pytest.mark.skipif(not GOLDEN.exists() or not MODEL.exists(), reason="golden file or model missing")
def test_recognizer_reproduces_the_golden_sequence():
    model = json.loads(MODEL.read_text(encoding="utf-8"))
    golden = json.loads(GOLDEN.read_text(encoding="utf-8"))
    seq = golden["sequence"]
    rec = Recognizer(model, RecognizerConfig.from_json(model["recognizer"], presumed_cap_ms=seq["presumedCapMs"]))
    for w in seq["windows"]:
        c = w["context"]
        d = rec.update(w["start"], np.asarray(w["features"]), seq["withGyro"],
                       Context(c["proximityNear"], c["screen"], c["mediaPlaying"], c["unlockedEvent"], c["mediaStartEvent"]))
        e = w["expected"]
        assert (d.placement, d.activity, d.posture, d.off_body_since) == (e["placement"], e["activityClass"], e["posture"], e["offBodySince"])


def test_off_body_after_sitting_is_presumed_sitting_and_the_cap_ends_it():
    model = json.loads(MODEL.read_text(encoding="utf-8"))
    rec = Recognizer(model, RecognizerConfig.from_json(model["recognizer"], presumed_cap_ms=20_000))
    t = 0
    sit, gs = window([0.1, 0.25, 0.95])
    for _ in range(20):
        d = rec.update(t, f2.extract(sit, gs), True, Context(proximity_near=True))
        t += 1280
    assert d.posture == "SEDENTARY"
    flat, gf = window([0, 0, 1], noise=0.004)
    gf = gf * 0.3
    out = []
    for _ in range(30):
        out.append(rec.update(t, f2.extract(flat, gf), True, Context(proximity_near=False)))
        t += 1280
    assert "PRESUMED_SITTING" in [d.activity for d in out]
    assert out[-1].activity == "OFF_BODY"
    assert out[-1].off_body_since == next(d.off_body_since for d in out if d.off_body_since)


def test_calibration_threshold_and_failures():
    ok = cal.calibrate([0.97] * 10, [0.2] * 10, [2.7] * 10, [True] * 10)
    assert ok["ok"] and ok["sitThreshold"] == pytest.approx(0.585)
    assert cal.calibrate([0.97] * 10, [0.2] * 5, [2.7] * 10, [True] * 10)["reason"] == "too_few_windows"
    assert cal.calibrate([0.97] * 10, [0.8] * 10, [2.7] * 10, [True] * 10)["reason"] == "no_separation"
    assert cal.calibrate([0.97] * 10, [0.2] * 10, [2.7] * 10, [True] * 5 + [False] * 5)["reason"] == "no_walking"
