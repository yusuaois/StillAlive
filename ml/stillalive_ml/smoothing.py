"""Reference of the app's `PostureSmoother`: an HMM forward filter with a sticky transition matrix and hysteresis.

A switch needs the new class >= `enter` for `hold` windows; below `unknown_below` the posture is UNKNOWN.
"""
from __future__ import annotations

from dataclasses import dataclass

import numpy as np

from .model import POSTURE_BY_CLASS
from .uci import CLASSES

UNKNOWN = "UNKNOWN"


@dataclass(frozen=True)
class SmootherConfig:
    stay: float = 0.9
    enter: float = 0.6
    hold: int = 2
    unknown_below: float = 0.5


def smooth(probabilities: np.ndarray, priors: np.ndarray, config: SmootherConfig = SmootherConfig()):
    """Causal smoothing of one (T, K) sequence of classifier posteriors; returns (classes, postures, confidence)."""
    k = probabilities.shape[1]
    transition = np.full((k, k), (1 - config.stay) / (k - 1))
    np.fill_diagonal(transition, config.stay)
    belief = np.full(k, 1.0 / k)
    state, pending, pending_count = None, None, 0
    classes, postures, confidence = [], [], []
    for p in probabilities:
        emission = p / priors
        belief = emission * (transition.T @ belief)
        belief /= belief.sum()
        best = int(np.argmax(belief))
        if state is None:
            state = best
        elif best != state and belief[best] >= config.enter:
            pending_count = pending_count + 1 if pending == best else 1
            pending = best
            if pending_count >= config.hold:
                state, pending, pending_count = best, None, 0
        else:
            pending, pending_count = None, 0
        name = CLASSES[state]
        classes.append(name)
        postures.append(UNKNOWN if belief.max() < config.unknown_below else POSTURE_BY_CLASS[name])
        confidence.append(float(belief[state]))
    return np.array(classes), np.array(postures), np.array(confidence)


def smooth_by_subject(probabilities: np.ndarray, subjects: np.ndarray, priors: np.ndarray,
                      config: SmootherConfig = SmootherConfig()):
    """Runs the smoother separately over each subject's windows in file order."""
    classes = np.empty(len(subjects), dtype=object)
    postures = np.empty(len(subjects), dtype=object)
    for s in np.unique(subjects):
        idx = np.flatnonzero(subjects == s)
        c, p, _ = smooth(probabilities[idx], priors, config)
        classes[idx], postures[idx] = c, p
    return classes.astype(str), postures.astype(str)
