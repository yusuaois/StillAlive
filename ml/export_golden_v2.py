"""Exports v2 golden data for the Kotlin parity test: UCI HAR feature cases, a synthetic decision sequence of the
recognizer and calibration cases. Run after `ml/train_v2.py`.

Usage:
    ml/.venv/Scripts/python ml/export_golden_v2.py
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

import numpy as np
import pandas as pd

sys.path.insert(0, str(Path(__file__).resolve().parent))

from export_golden import select_windows  # noqa: E402
from stillalive_ml import calibration as cal  # noqa: E402
from stillalive_ml import features_v2 as f2  # noqa: E402
from stillalive_ml.own import _contexts  # noqa: E402
from stillalive_ml.recognizer_v2 import Recognizer, RecognizerConfig, motion_probabilities  # noqa: E402
from stillalive_ml.uci import REPO_ROOT, load_split  # noqa: E402

MODEL_FILE = REPO_ROOT / "app" / "src" / "main" / "assets" / "models" / "activity_v2.json"
GOLDEN_OUT = REPO_ROOT / "core" / "ml" / "src" / "test" / "resources" / "golden_v2.json"
TOLERANCE = {"relative": 1e-4, "absolute": 1e-6}
SEQUENCE_CAP_MS = 30_000
T0 = 1_800_000_000_000
G = 9.80665


def unit(v) -> np.ndarray:
    v = np.asarray(v, float)
    return v / np.linalg.norm(v)


#: (seconds, gravity direction, motion, proximity cm, screen on, unlocked, media)
SEGMENTS = [
    (40, unit([0.10, 0.25, 0.95]), "still", 0.0, 0, 0, 0),
    (30, unit([0.05, 0.97, 0.20]), "sway", 0.0, 0, 0, 0),
    (30, unit([0.05, 0.97, 0.20]), "walk", 0.0, 0, 0, 0),
    (40, unit([0.10, 0.25, 0.95]), "still", 0.0, 0, 0, 0),
    (20, unit([0.05, 0.65, 0.75]), "hand", 5.0, 1, 1, 0),
    (50, unit([0.0, 0.0, 1.0]), "desk", 5.0, 0, 0, 0),
    (8, unit([0.0, 0.0, 1.0]), "desk", 5.0, 1, 1, 0),
    (60, unit([0.0, 0.0, 1.0]), "desk", 5.0, 0, 0, 0),
    (3, unit([0.3, 0.6, 0.7]), "pickup", 5.0, 0, 0, 0),
    (20, unit([0.05, 0.97, 0.20]), "sway", 0.0, 0, 0, 0),
    (30, unit([0.05, 0.97, 0.20]), "walk", 0.0, 0, 0, 0),
    (3, unit([0.3, 0.6, 0.7]), "pickup", 5.0, 0, 0, 0),
    (40, unit([0.0, 1.0, 0.05]), "desk", 5.0, 0, 0, 0),
    (30, unit([0.0, 1.0, 0.05]), "desk", 5.0, 1, 1, 1),
]


def synthetic_frames(seed: int = 20261124) -> pd.DataFrame:
    """50 Hz frames of `SEGMENTS`: sitting, standing and walking in the pocket, use in the hand, desk with an unlock
    until the cap runs out, pick-up, walking, an upright put-down and a video start."""
    rng = np.random.default_rng(seed)
    acc, gyro, prox, on, unlocked, media = [], [], [], [], [], []
    for seconds, g, motion, p, s_on, s_unl, m in SEGMENTS:
        n = int(seconds * 50)
        t = np.arange(n) / 50.0
        base = np.tile(g * G, (n, 1))
        if motion == "still":
            a, w = rng.normal(0, 0.01, (n, 3)), rng.normal(0, 0.003, (n, 3))
        elif motion == "sway":
            a = rng.normal(0, 0.03, (n, 3)) + 0.04 * np.sin(2 * np.pi * 0.3 * t)[:, None]
            w = rng.normal(0, 0.02, (n, 3))
        elif motion == "walk":
            bounce = 3.0 * np.sin(2 * np.pi * 1.8 * t) + 1.2 * np.sin(2 * np.pi * 3.6 * t + 0.5)
            a = bounce[:, None] * g[None, :] + rng.normal(0, 0.4, (n, 3))
            w = 1.2 * np.sin(2 * np.pi * 0.9 * t)[:, None] * np.array([1.0, 0.3, 0.5]) + rng.normal(0, 0.1, (n, 3))
        elif motion == "hand":
            a, w = rng.normal(0, 0.08, (n, 3)), rng.normal(0, 0.04, (n, 3))
        elif motion == "desk":
            a, w = rng.normal(0, 0.005, (n, 3)), rng.normal(0, 0.0008, (n, 3))
        else:
            a, w = rng.normal(0, 2.0, (n, 3)), rng.normal(0, 1.5, (n, 3))
        acc.append(base + a)
        gyro.append(w)
        prox += [p] * n
        on += [s_on] * n
        unlocked += [s_unl] * n
        media += [m] * n
    acc, gyro = np.round(np.vstack(acc), 5), np.round(np.vstack(gyro), 5)
    n = len(acc)
    return pd.DataFrame({
        "timestamp": T0 + 20 * np.arange(n), "acc_x": acc[:, 0], "acc_y": acc[:, 1], "acc_z": acc[:, 2],
        "gyro_x": gyro[:, 0], "gyro_y": gyro[:, 1], "gyro_z": gyro[:, 2], "proximity_cm": prox,
        "screen_on": np.array(on, dtype=float), "screen_unlocked": np.array(unlocked, dtype=float), "media_active": np.array(media, dtype=float),
    })


def sequence(model: dict) -> dict:
    df = synthetic_frames()
    starts_idx = np.arange(0, len(df) - 128 + 1, 64)
    acc = df[["acc_x", "acc_y", "acc_z"]].to_numpy()
    gyro = df[["gyro_x", "gyro_y", "gyro_z"]].to_numpy()
    starts = df["timestamp"].to_numpy()[starts_idx]
    contexts = _contexts(df, starts)
    config = RecognizerConfig.from_json(model["recognizer"], presumed_cap_ms=SEQUENCE_CAP_MS)
    rec = Recognizer(model, config)
    windows = []
    for k, i in enumerate(starts_idx):
        x = f2.extract(acc[i:i + 128], gyro[i:i + 128])
        c = contexts[k]
        d = rec.update(int(starts[k]), x, True, c)
        windows.append({
            "start": int(starts[k]), "features": x.tolist(),
            "context": {"proximityNear": c.proximity_near, "screen": c.screen, "mediaPlaying": c.media_playing,
                        "unlockedEvent": c.unlocked_event, "mediaStartEvent": c.media_start_event},
            "expected": {"placement": d.placement, "activityClass": d.activity, "posture": d.posture,
                         "confidence": d.confidence, "offBodySince": d.off_body_since,
                         "pSit": None if np.isnan(d.p_sit) else d.p_sit},
        })
    seen = [w["expected"]["activityClass"] for w in windows]
    for must in ("SITTING", "STANDING", "WALKING", "PRESUMED_SITTING", "OFF_BODY"):
        if must not in seen:
            raise AssertionError(f"the synthetic sequence never reaches {must}: {sorted(set(seen))}")
    return {"presumedCapMs": SEQUENCE_CAP_MS, "withGyro": True, "windows": windows}


def calibration_cases() -> list[dict]:
    rng = np.random.default_rng(7)
    good = {"stand": (0.97 + rng.normal(0, 0.01, 12)).tolist(), "sit": (0.2 + rng.normal(0, 0.03, 12)).tolist(),
            "walkDyn": (2.7 + rng.normal(0, 0.3, 14)).tolist(), "walking": [True] * 12 + [False] * 2}
    cases = [("ok", good),
             ("too_few_windows", {**good, "sit": good["sit"][:5]}),
             ("no_separation", {**good, "sit": (0.8 + rng.normal(0, 0.02, 12)).tolist()}),
             ("no_walking", {**good, "walking": [True] * 4 + [False] * 10})]
    out = []
    for name, c in cases:
        out.append({"id": name, **c, "expected": cal.calibrate(c["stand"], c["sit"], c["walkDyn"], c["walking"])})
    return out


def main() -> None:
    model = json.loads(MODEL_FILE.read_text(encoding="utf-8"))
    if model["featureSpecVersion"] != f2.FEATURE_SPEC_VERSION:
        raise SystemExit("model and feature specification versions differ — retrain first")
    test = load_split("test")
    n_acc = len(f2.FEATURE_NAMES["acc_only"])
    cases = []
    for i in select_windows(test.activities):
        acc, gyro = test.acc[i], test.gyro[i]
        x = f2.extract(acc, gyro)
        if not np.array_equal(x[:n_acc], f2.extract(acc)):
            raise AssertionError("acc_only features must equal the first 19 full features")
        cases.append({
            "id": f"test-{i:05d}", "label": str(test.activities[i]), "acc": acc.tolist(), "gyro": gyro.tolist(),
            "features": x.tolist(),
            "motion": {"full": motion_probabilities(model, x, True).tolist(),
                       "acc_only": motion_probabilities(model, x[:n_acc], False).tolist()},
        })
    golden = {
        "format": "stillalive.golden/2", "featureSpecVersion": f2.FEATURE_SPEC_VERSION, "modelId": model["modelId"],
        "featureNames": f2.FEATURE_NAMES["full"], "motionClasses": model["motionClasses"], "tolerance": TOLERANCE,
        "units": {"acc": "m/s2", "gyro": "rad/s"}, "cases": cases, "sequence": sequence(model),
        "calibration": calibration_cases(),
    }
    GOLDEN_OUT.write_text(json.dumps(golden) + "\n", encoding="utf-8")
    seq = golden["sequence"]["windows"]
    counts = pd.Series([w["expected"]["activityClass"] for w in seq]).value_counts().to_dict()
    print(f"wrote {GOLDEN_OUT.relative_to(REPO_ROOT)}: {len(cases)} cases, sequence of {len(seq)} windows {counts}, "
          f"{GOLDEN_OUT.stat().st_size / 1e3:.0f} kB")


if __name__ == "__main__":
    main()
