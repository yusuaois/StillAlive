"""Per-person metrics (PLAN.md section 4). Truth = activity class per window, prediction = posture per window."""
from __future__ import annotations

import numpy as np

POSTURE_OF = {"WALKING": "ACTIVE", "WALKING_UPSTAIRS": "ACTIVE", "WALKING_DOWNSTAIRS": "ACTIVE",
              "SITTING": "SEDENTARY", "LYING": "SEDENTARY", "STANDING": "STANDING"}
POSTURES = ("SEDENTARY", "STANDING", "ACTIVE")
METRICS = ("posture_acc", "balanced_acc", "sit_f1", "stand_f1", "sitstand_f1", "sit_recall", "stand_recall",
           "walk_recall", "stairs_recall", "run_active")


def _f1(truth: np.ndarray, pred: np.ndarray) -> float:
    tp = np.sum(truth & pred)
    denom = np.sum(truth) + np.sum(pred)
    return float(2 * tp / denom) if denom else float("nan")


def _recall(pred: np.ndarray, mask: np.ndarray, target: str) -> float:
    return float(np.mean(pred[mask] == target)) if mask.any() else float("nan")


def person_metrics(activity: np.ndarray, posture: np.ndarray) -> dict:
    """All metrics for one person's scored windows. RUNNING windows count only for `run_active`."""
    activity = np.asarray(activity, dtype=object)
    posture = np.asarray(posture, dtype=object)
    if np.any(posture == ""):
        raise ValueError("a scored window has no prediction")
    run = activity == "RUNNING"
    a, p = activity[~run], posture[~run]
    truth = np.array([POSTURE_OF[x] for x in a], dtype=object)
    ss = np.isin(a, ["SITTING", "STANDING"])
    sit_f1 = _f1(a[ss] == "SITTING", p[ss] == "SEDENTARY") if ss.any() else float("nan")
    stand_f1 = _f1(a[ss] == "STANDING", p[ss] == "STANDING") if ss.any() else float("nan")
    recalls = [np.mean(p[truth == k] == k) for k in POSTURES if np.any(truth == k)]
    return {
        "n": int(len(a)), "n_run": int(run.sum()),
        "posture_acc": float(np.mean(truth == p)) if len(a) else float("nan"),
        "balanced_acc": float(np.mean(recalls)) if recalls else float("nan"),
        "sit_f1": sit_f1, "stand_f1": stand_f1,
        "sitstand_f1": float(np.mean([sit_f1, stand_f1])) if ss.any() else float("nan"),
        "sit_recall": _recall(p, a == "SITTING", "SEDENTARY"),
        "stand_recall": _recall(p, a == "STANDING", "STANDING"),
        "walk_recall": _recall(p, a == "WALKING", "ACTIVE"),
        "stairs_recall": _recall(p, np.isin(a, ["WALKING_UPSTAIRS", "WALKING_DOWNSTAIRS"]), "ACTIVE"),
        "run_active": _recall(posture, run, "ACTIVE"),
    }


def confusion(activity: np.ndarray, posture: np.ndarray) -> dict:
    """Counts of predicted postures (incl. UNKNOWN) per true class."""
    out = {}
    for a in ("SITTING", "LYING", "STANDING", "WALKING", "WALKING_UPSTAIRS", "WALKING_DOWNSTAIRS", "RUNNING"):
        m = activity == a
        if m.any():
            out[a] = {k: int(np.sum(posture[m] == k)) for k in (*POSTURES, "UNKNOWN")}
    return out
