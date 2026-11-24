"""Personal calibration for activity recognition v2, the Python reference of the app's `Calibration`.

Stand, sit and walk (30 s, 30 s, 40 s, phone in the front trouser pocket); windows in the first `SETTLE_MS` are skipped.
"""
from __future__ import annotations

import numpy as np

STEPS_MS = {"STAND": 30_000, "SIT": 30_000, "WALK": 40_000}
SETTLE_MS = 5_000
MIN_WINDOWS = 8
MIN_SEPARATION = 0.3
MIN_THRESHOLD = 0.2
MAX_THRESHOLD = 0.8
MIN_WALKING_SHARE = 0.6


def calibrate(stand_incl, sit_incl, walk_dyn, walk_is_walking) -> dict:
    """Sitting threshold = midpoint of the standing and sitting median inclination |cos|, clamped; walking intensity =
    median `dyn_mag_mean` (m/s²) of windows recognised as walking. Inputs are per-window values of each step.
    Returns {"ok": True, "sitThreshold", "walkingIntensity", ...} or {"ok": False, "reason": ...}."""
    stand, sit = np.asarray(stand_incl, float), np.asarray(sit_incl, float)
    walk, walking = np.asarray(walk_dyn, float), np.asarray(walk_is_walking, bool)
    if min(len(stand), len(sit), len(walk)) < MIN_WINDOWS:
        return {"ok": False, "reason": "too_few_windows"}
    s, t = float(np.median(stand)), float(np.median(sit))
    if s - t < MIN_SEPARATION:
        return {"ok": False, "reason": "no_separation", "standIncl": s, "sitIncl": t}
    share = float(walking.mean())
    if share < MIN_WALKING_SHARE:
        return {"ok": False, "reason": "no_walking", "walkingShare": share}
    threshold = float(np.clip((s + t) / 2, MIN_THRESHOLD, MAX_THRESHOLD))
    return {"ok": True, "sitThreshold": threshold, "walkingIntensity": float(np.median(walk[walking])),
            "standIncl": s, "sitIncl": t, "walkingShare": share}
