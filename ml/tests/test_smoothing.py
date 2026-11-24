from __future__ import annotations

import numpy as np

from stillalive_ml.smoothing import SmootherConfig, smooth
from stillalive_ml.uci import CLASSES

PRIORS = np.full(len(CLASSES), 1 / len(CLASSES))
SIT, STAND, WALK = CLASSES.index("SITTING"), CLASSES.index("STANDING"), CLASSES.index("WALKING")


def onehot(index: int, confidence: float = 0.9) -> np.ndarray:
    p = np.full(len(CLASSES), (1 - confidence) / (len(CLASSES) - 1))
    p[index] = confidence
    return p


def test_a_single_window_flicker_is_suppressed():
    seq = np.array([onehot(SIT)] * 5 + [onehot(STAND)] + [onehot(SIT)] * 5)
    classes, postures, _ = smooth(seq, PRIORS)
    assert set(classes) == {"SITTING"}
    assert "STANDING" not in set(postures)
    assert np.count_nonzero(postures == "UNKNOWN") <= 1


def test_a_lasting_change_switches_after_the_hold_period():
    seq = np.array([onehot(SIT)] * 5 + [onehot(WALK, 0.95)] * 6)
    classes, postures, _ = smooth(seq, PRIORS)
    assert list(classes[:5]) == ["SITTING"] * 5
    first_walk = list(classes).index("WALKING")
    assert 6 <= first_walk <= 8
    assert list(postures[first_walk:]) == ["ACTIVE"] * (len(seq) - first_walk)


def test_ambiguous_evidence_yields_unknown_posture():
    flat = np.full(len(CLASSES), 1 / len(CLASSES))
    _, postures, confidence = smooth(np.array([flat] * 4), PRIORS, SmootherConfig(unknown_below=0.5))
    assert set(postures) == {"UNKNOWN"}
    assert np.all(confidence < 0.5)


def test_priors_scale_the_evidence():
    priors = PRIORS.copy()
    priors[STAND] = 0.5
    priors /= priors.sum()
    p = np.full(len(CLASSES), 0.1)
    p[SIT], p[STAND] = 0.3, 0.3
    p /= p.sum()
    classes, _, _ = smooth(np.array([p] * 3), priors)
    assert classes[-1] == "SITTING"
