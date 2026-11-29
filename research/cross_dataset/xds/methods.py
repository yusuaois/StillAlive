"""The compared methods (PLAN.md section 3): the shipped recognizers run through the app's Python reference, the
personal calibration, the exploratory reference-direction variant, and the comparison classifiers."""
from __future__ import annotations

import json
from dataclasses import dataclass

import numpy as np
from joblib import Parallel, delayed
from sklearn.ensemble import HistGradientBoostingClassifier
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import f1_score
from sklearn.model_selection import GroupKFold
from sklearn.preprocessing import StandardScaler

from . import paths
from .data import Windows, public_context

paths.use_reference_implementation()
from stillalive_ml import calibration as cal  # noqa: E402
from stillalive_ml import features as f1  # noqa: E402
from stillalive_ml import features_v2 as f2  # noqa: E402
from stillalive_ml.model import POSTURE_BY_CLASS, predict_proba_like_kotlin  # noqa: E402
from stillalive_ml.recognizer_v2 import (MOTION_CLASSES, Recognizer, RecognizerConfig, motion_probabilities,  # noqa: E402
                                         sigmoid, smoother_priors)
from stillalive_ml.smoothing import smooth  # noqa: E402
from stillalive_ml.uci import CLASSES  # noqa: E402

INCL = f2.FEATURE_NAMES["full"].index("incl_long")
DYN = f2.FEATURE_NAMES["full"].index("dyn_mag_mean")
GRAV = [f1.FEATURE_NAMES["full"].index(n) for n in ("grav_x", "grav_y", "grav_z")]
MOTION_OF = {"WALKING": "WALKING", "WALKING_UPSTAIRS": "WALKING_UPSTAIRS", "WALKING_DOWNSTAIRS": "WALKING_DOWNSTAIRS",
             "SITTING": "STILL", "STANDING": "STILL", "LYING": "STILL"}
TRAINABLE = set(CLASSES)                     # RUNNING is never a training class
DIRECT_C = (0.01, 0.1, 1.0, 10.0, 100.0)
TWO_STAGE_C = (0.1, 1.0, 10.0, 100.0)        # as ml/train_v2.py
FEW_PEOPLE_C = {"direct": 1.0, "two_stage": 10.0}
GB_PARAMS = dict(max_iter=200, learning_rate=0.1, max_leaf_nodes=31, early_stopping=False, random_state=0)


def load_shipped(name: str) -> dict:
    return json.loads((paths.MODELS / f"{name}.json").read_text(encoding="utf-8"))


# ---------------------------------------------------------------------------------------------------- recognizer v2

def recognize(w: Windows, idx_runs: list[np.ndarray], model: dict, threshold, *, proximity: str = "near",
              incl: np.ndarray | None = None, acc_only: bool = False, smoother: bool = True) -> np.ndarray:
    """Runs recognizer v2 over whole runs in order (reset per run) and returns the posture of every window ('' for
    windows not run). `threshold` is a number or {person: number}; `incl` replaces `incl_long` (reference variant);
    proximity: 'near' (external data, in the pocket), 'unknown', or 'recorded' (own recordings)."""
    out = np.full(len(w), "", dtype=object)
    persons = w.meta["person"].to_numpy()
    starts = w.meta["start_ms"].to_numpy()
    x_all = w.f2[:, :19] if acc_only else w.f2
    cfg = RecognizerConfig()
    for idx in idx_runs:
        thr = threshold[persons[idx[0]]] if isinstance(threshold, dict) else threshold
        rec = Recognizer(model, cfg, thr)
        for i in idx:
            x = x_all[i]
            if incl is not None:
                x = x.copy()
                x[INCL] = incl[i]
            if not smoother:
                pm = motion_probabilities(model, x, not acc_only)
                p_sit = sigmoid(cfg.sit_slope * (thr - x[INCL]))
                p = np.array([pm[0], pm[1], pm[2], pm[3] * p_sit, pm[3] * (1 - p_sit), 0.0])
                out[i] = POSTURE_BY_CLASS[CLASSES[int(np.argmax(p))]]
                continue
            if proximity == "recorded":
                ctx = w.contexts[i]
            elif proximity == "near":
                ctx = public_context()
            else:
                from stillalive_ml.recognizer_v2 import Context
                ctx = Context()
            out[i] = rec.update(int(starts[i]), x, not acc_only, ctx).posture
    return out


def recognize_v1(w: Windows, idx_runs: list[np.ndarray], model: dict) -> np.ndarray:
    """Model v1 (spec v1, logistic regression) and the smoother over each run."""
    out = np.full(len(w), "", dtype=object)
    priors = np.asarray(model["classPriors"])
    for idx in idx_runs:
        proba = predict_proba_like_kotlin(model["variants"]["full"], w.f1[idx])
        _, postures, _ = smooth(proba, priors)
        out[idx] = postures
    return out


# ---------------------------------------------------------------------------------------------------- calibration

@dataclass
class Calibration:
    ok: bool
    threshold: float
    result: dict
    reference: np.ndarray | None = None


def _walking_flags(model: dict, x: np.ndarray) -> np.ndarray:
    return np.array([int(np.argmax(motion_probabilities(model, row, True))) != MOTION_CLASSES.index("STILL") for row in x])


def calibrate_person(w: Windows, person: str, model: dict) -> Calibration:
    """The app's calibration on the person's calibration windows (PLAN.md 2.3); threshold 0.5 if it fails."""
    m = w.meta
    sel = {k: np.flatnonzero((m["person"] == person).to_numpy() & (m["calib"] == k).to_numpy()) for k in ("STAND", "SIT", "WALK")}
    walk = w.f2[sel["WALK"]]
    res = cal.calibrate(w.f2[sel["STAND"], INCL], w.f2[sel["SIT"], INCL], walk[:, DYN], _walking_flags(model, walk))
    return Calibration(res["ok"], res["sitThreshold"] if res["ok"] else 0.5, res)


def reference_inclination(w: Windows, person: str, model: dict) -> tuple[Calibration, np.ndarray]:
    """Exploratory variant (PLAN.md section 7): c = |u · r| with r the mean standing gravity direction of the
    calibration; threshold from the same calibration rule. Returns the calibration and c for all of the person's
    windows (NaN elsewhere)."""
    m = w.meta
    mine = (m["person"] == person).to_numpy()
    sel = {k: np.flatnonzero(mine & (m["calib"] == k).to_numpy()) for k in ("STAND", "SIT", "WALK")}
    u = w.f1[:, GRAV]
    c = np.full(len(w), np.nan)
    if len(sel["STAND"]) == 0:
        return Calibration(False, 0.5, {"ok": False, "reason": "too_few_windows"}), c
    r = u[sel["STAND"]].mean(axis=0)
    r = r / np.linalg.norm(r)
    c[mine] = np.abs(u[mine] @ r)
    walk = w.f2[sel["WALK"]]
    res = cal.calibrate(c[sel["STAND"]], c[sel["SIT"]], walk[:, DYN], _walking_flags(model, walk))
    return Calibration(res["ok"], res["sitThreshold"] if res["ok"] else 0.5, res, r), c


# ---------------------------------------------------------------------------------------------------- training

def _groupkfold_c(x, y, groups, grid, make, n_splits=5) -> float:
    """C with the best mean macro F1 in grouped k-fold cross-validation (people as groups)."""
    splits = list(GroupKFold(n_splits=n_splits).split(x, y, groups))

    def fold(c, tr, va):
        sc = StandardScaler().fit(x[tr])
        model = make(c).fit(sc.transform(x[tr]), y[tr])
        return f1_score(y[va], model.predict(sc.transform(x[va])), average="macro")

    jobs = [(c, tr, va) for c in grid for tr, va in splits]
    scores = Parallel(n_jobs=-1)(delayed(fold)(c, tr, va) for c, tr, va in jobs)
    per_c = np.asarray(scores).reshape(len(grid), len(splits)).mean(axis=1)
    return float(grid[int(np.argmax(per_c))])


def fit_two_stage(x2: np.ndarray, labels: np.ndarray, groups: np.ndarray) -> dict:
    """The v2 motion model recipe of `train_v2.make_model` (variant `full`): z-score + logistic regression over the
    orientation-free features, C by 5-fold grouped cross-validation, smoother priors from the class frequencies."""
    names = f2.FEATURE_NAMES["full"]
    cols = [names.index(n) for n in f2.MOTION_FEATURES["full"]]
    x = x2[:, cols]
    y = np.array([MOTION_CLASSES.index(MOTION_OF[a]) for a in labels])
    n_groups = len(np.unique(groups))
    c = FEW_PEOPLE_C["two_stage"] if n_groups < 5 else _groupkfold_c(
        x, y, groups, TWO_STAGE_C, lambda c: LogisticRegression(C=c, max_iter=10_000))
    scaler = StandardScaler().fit(x)
    lr = LogisticRegression(C=c, max_iter=10_000).fit(scaler.transform(x), y)
    if list(lr.classes_) != list(range(len(MOTION_CLASSES))):
        raise AssertionError(f"class order {lr.classes_}")
    priors = np.bincount(y, minlength=len(MOTION_CLASSES)) / len(y)
    return {"motionClasses": MOTION_CLASSES, "motionPriors": priors.tolist(), "smootherPriors": smoother_priors(priors),
            "variants": {"full": {"featureNames": f2.MOTION_FEATURES["full"], "mean": scaler.mean_.tolist(),
                                  "scale": scaler.scale_.tolist(), "coef": lr.coef_.tolist(),
                                  "intercept": lr.intercept_.tolist(), "regularizationC": c}},
            "recognizer": RecognizerConfig().to_json()}


@dataclass
class Direct:
    """A direct classifier over the six v1 classes, followed by the v1 smoother."""
    kind: str
    scaler: StandardScaler | None
    model: object
    classes: np.ndarray        # indices into CLASSES that the model knows
    priors: np.ndarray         # six-class smoother priors
    c: float | None = None

    def proba6(self, x: np.ndarray) -> np.ndarray:
        z = self.scaler.transform(x) if self.scaler is not None else x
        p = self.model.predict_proba(z)
        out = np.zeros((len(x), len(CLASSES)))
        out[:, self.classes] = p
        return out


def direct_features(w: Windows, kind: str) -> np.ndarray:
    if kind == "lr":
        return w.f1
    names = f2.FEATURE_NAMES["full"]
    return np.hstack([w.f1, w.f2[:, [names.index("incl_long"), names.index("grav_align")]]])


def fit_direct(x: np.ndarray, labels: np.ndarray, groups: np.ndarray, kind: str) -> Direct:
    """`lr`: z-score + logistic regression, C by 5-fold grouped CV (fixed 1 with fewer than 5 people);
    `gb`: histogram gradient boosting with fixed parameters."""
    y = np.array([CLASSES.index(a) for a in labels])
    present = np.unique(y)
    counts = np.bincount(y, minlength=len(CLASSES)).astype(float)
    priors = np.maximum(counts / counts.sum(), 1e-3)
    priors = priors / priors.sum()
    if kind == "lr":
        n_groups = len(np.unique(groups))
        c = FEW_PEOPLE_C["direct"] if n_groups < 5 else _groupkfold_c(
            x, y, groups, DIRECT_C, lambda c: LogisticRegression(C=c, max_iter=10_000))
        scaler = StandardScaler().fit(x)
        model = LogisticRegression(C=c, max_iter=10_000).fit(scaler.transform(x), y)
        return Direct("lr", scaler, model, present, priors, c)
    model = HistGradientBoostingClassifier(**GB_PARAMS).fit(x, y)
    return Direct("gb", None, model, present, priors)


def recognize_direct(w: Windows, idx_runs: list[np.ndarray], clf: Direct, x: np.ndarray) -> np.ndarray:
    out = np.full(len(w), "", dtype=object)
    for idx in idx_runs:
        _, postures, _ = smooth(clf.proba6(x[idx]), clf.priors)
        out[idx] = postures
    return out


def training_rows(w: Windows, persons: set[str] | None = None) -> np.ndarray:
    """Training windows of a dataset (PLAN.md 3.1): external = scored region incl. calibration windows; own = labelled
    pocket and hand windows; UCI = all; RUNNING never."""
    m = w.meta
    act = m["activity"].to_numpy()
    if w.dataset == "Own":
        ok = m["labelled"].to_numpy() & m["location"].isin(["POCKET", "HAND"]).to_numpy()
    elif w.dataset == "UCI":
        ok = np.ones(len(m), bool)
    else:
        ok = m["region"].to_numpy(dtype=bool, copy=True)
    ok = ok & np.isin(act, list(TRAINABLE))
    if persons is not None:
        ok = ok & m["person"].isin(persons).to_numpy()
    return np.flatnonzero(ok)


def global_threshold(w: Windows) -> float:
    """Decision boundary of an (almost) unregularised logistic regression of sitting vs standing on incl_long over
    all sitting and standing training windows of a dataset."""
    rows = training_rows(w)
    act = w.meta["activity"].to_numpy()[rows]
    keep = np.isin(act, ["SITTING", "STANDING"])
    x = w.f2[rows[keep], INCL][:, None]
    y = (act[keep] == "SITTING").astype(int)
    lr = LogisticRegression(C=1e6, max_iter=10_000).fit(x, y)
    return float(-lr.intercept_[0] / lr.coef_[0, 0])
