"""Exports v1 golden vectors for the Kotlin parity test: 50 class-stratified UCI HAR test windows with their raw
input, expected features and the probabilities of both model variants. Run after `ml/train.py`.

Usage:
    ml/.venv/Scripts/python ml/export_golden.py
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))

from stillalive_ml.features import FEATURE_NAMES, FEATURE_SPEC_VERSION, extract  # noqa: E402
from stillalive_ml.model import predict_proba_like_kotlin  # noqa: E402
from stillalive_ml.uci import CLASSES, REPO_ROOT, load_split  # noqa: E402

MODEL_FILE = REPO_ROOT / "app" / "src" / "main" / "assets" / "models" / "activity_v1.json"
GOLDEN_OUT = REPO_ROOT / "core" / "ml" / "src" / "test" / "resources" / "golden.json"
CASES = 50
SEED = 20261121
TOLERANCE = {"relative": 1e-4, "absolute": 1e-6}


def select_windows(activities: np.ndarray) -> list[int]:
    """Window indices picked round-robin over the classes with a fixed seed (9, 9, 8, 8, 8, 8 windows)."""
    rng = np.random.default_rng(SEED)
    pools = {c: list(rng.permutation(np.flatnonzero(activities == c))) for c in CLASSES}
    chosen: list[int] = []
    while len(chosen) < CASES:
        for c in CLASSES:
            if len(chosen) < CASES:
                chosen.append(int(pools[c].pop()))
    return sorted(chosen)


def main() -> None:
    model = json.loads(MODEL_FILE.read_text(encoding="utf-8"))
    if model["featureSpecVersion"] != FEATURE_SPEC_VERSION:
        raise SystemExit("model and feature specification versions differ — retrain first")
    test = load_split("test")
    activities = test.activities
    n_acc = len(FEATURE_NAMES["acc_only"])

    cases = []
    for i in select_windows(activities):
        acc, gyro = test.acc[i], test.gyro[i]
        features = extract(acc, gyro)
        if not np.array_equal(features[:n_acc], extract(acc)):
            raise AssertionError("acc_only features must equal the first 38 full features")
        cases.append({
            "id": f"test-{i:05d}",
            "subject": int(test.subjects[i]),
            "label": str(activities[i]),
            "acc": acc.tolist(),
            "gyro": gyro.tolist(),
            "features": features.tolist(),
            "probabilities": {
                "full": predict_proba_like_kotlin(model["variants"]["full"], features[None, :])[0].tolist(),
                "acc_only": predict_proba_like_kotlin(model["variants"]["acc_only"], features[None, :n_acc])[0].tolist(),
            },
        })

    golden = {
        "format": "stillalive.golden/1",
        "featureSpecVersion": FEATURE_SPEC_VERSION,
        "modelId": model["modelId"],
        "classes": CLASSES,
        "featureNames": FEATURE_NAMES["full"],
        "tolerance": TOLERANCE,
        "units": {"acc": "m/s2", "gyro": "rad/s"},
        "cases": cases,
    }
    GOLDEN_OUT.parent.mkdir(parents=True, exist_ok=True)
    GOLDEN_OUT.write_text(json.dumps(golden) + "\n", encoding="utf-8")
    per_class = {c: sum(1 for k in cases if k["label"] == c) for c in CLASSES}
    print(f"wrote {GOLDEN_OUT.relative_to(REPO_ROOT)}: {len(cases)} cases {per_class}, "
          f"{GOLDEN_OUT.stat().st_size / 1e3:.0f} kB")


if __name__ == "__main__":
    main()
