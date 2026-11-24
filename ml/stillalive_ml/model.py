"""Activity model v1: z-score standardisation plus multinomial logistic regression.

The app reproduces it exactly as softmax(W z + b).
"""
from __future__ import annotations

from dataclasses import dataclass, field

import numpy as np
from joblib import Parallel, delayed
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import accuracy_score, confusion_matrix, f1_score, precision_recall_fscore_support
from sklearn.model_selection import GroupKFold
from sklearn.pipeline import make_pipeline
from sklearn.preprocessing import StandardScaler

from .features import FEATURE_NAMES, FEATURE_SPEC_VERSION
from .uci import CLASSES

MODEL_FORMAT = "stillalive.logreg/1"
C_GRID = (1.0, 10.0, 100.0, 300.0, 1000.0)

POSTURE_BY_CLASS = {
    "WALKING": "ACTIVE", "WALKING_UPSTAIRS": "ACTIVE", "WALKING_DOWNSTAIRS": "ACTIVE",
    "SITTING": "SEDENTARY", "LYING": "SEDENTARY", "STANDING": "STANDING",
}


def make_model(c: float):
    return make_pipeline(StandardScaler(), LogisticRegression(C=c, max_iter=10_000))


@dataclass
class VariantResult:
    variant: str
    c: float
    cv_scores: dict[float, float]
    pipeline: object
    test_pred: np.ndarray = field(repr=False)
    test_proba: np.ndarray = field(repr=False)


def _fold_f1(c: float, x, y, train_idx, val_idx) -> float:
    model = make_model(c).fit(x[train_idx], y[train_idx])
    return f1_score(y[val_idx], model.predict(x[val_idx]), average="macro")


def select_c(x: np.ndarray, y: np.ndarray, groups: np.ndarray, folds: int = 5) -> tuple[float, dict[float, float]]:
    """Subject-grouped cross-validation on the train split; returns the C with the best macro F1 and all scores.
    Uses the same joblib code path as `ml/compare_models.py`, so both select the same C."""
    splits = list(GroupKFold(n_splits=folds).split(x, y, groups))
    jobs = [(c, tr, va) for c in C_GRID for tr, va in splits]
    results = Parallel(n_jobs=-1)(delayed(_fold_f1)(c, x, y, tr, va) for c, tr, va in jobs)
    per_c = np.array(results).reshape(len(C_GRID), len(splits)).mean(axis=1)
    scores = {c: float(s) for c, s in zip(C_GRID, per_c)}
    best = max(scores, key=scores.get)
    return best, scores


def class_indices(names: np.ndarray) -> np.ndarray:
    """Class names -> indices in `CLASSES` order, so scikit-learn's `classes_` is not sorted alphabetically."""
    lookup = {name: i for i, name in enumerate(CLASSES)}
    return np.array([lookup[n] for n in names])


def train_variant(variant: str, x_train, y_train_names, groups, x_test) -> VariantResult:
    y_train = class_indices(y_train_names)
    c, scores = select_c(x_train, y_train, groups)
    pipeline = make_model(c).fit(x_train, y_train)
    predicted = np.asarray(CLASSES)[pipeline.predict(x_test)]
    return VariantResult(variant, c, scores, pipeline, predicted, pipeline.predict_proba(x_test))


def evaluate(y_true: np.ndarray, y_pred: np.ndarray) -> dict:
    """Accuracy, macro F1, per-class metrics, confusion matrix and posture-level accuracy on class names."""
    precision, recall, f1, support = precision_recall_fscore_support(y_true, y_pred, labels=CLASSES, zero_division=0)
    cm = confusion_matrix(y_true, y_pred, labels=CLASSES)
    errors = int(cm.sum() - np.trace(cm))
    i_sit, i_stand = CLASSES.index("SITTING"), CLASSES.index("STANDING")
    sit_stand = int(cm[i_sit, i_stand] + cm[i_stand, i_sit])
    to_posture = np.vectorize(POSTURE_BY_CLASS.get)
    return {
        "accuracy": float(accuracy_score(y_true, y_pred)),
        "macroF1": float(f1_score(y_true, y_pred, labels=CLASSES, average="macro")),
        "perClass": {
            name: {"precision": float(p), "recall": float(r), "f1": float(f), "support": int(s)}
            for name, p, r, f, s in zip(CLASSES, precision, recall, f1, support)
        },
        "confusion": cm.tolist(),
        "errors": errors,
        "sitStandConfusions": sit_stand,
        "postureAccuracy": float(accuracy_score(to_posture(y_true), to_posture(y_pred))),
    }


def export_variant(result: VariantResult) -> dict:
    scaler = result.pipeline.named_steps["standardscaler"]
    lr = result.pipeline.named_steps["logisticregression"]
    if [int(k) for k in lr.classes_] != list(range(len(CLASSES))):
        raise AssertionError(f"unexpected class order {list(lr.classes_)}")
    return {
        "featureNames": FEATURE_NAMES[result.variant],
        "mean": scaler.mean_.tolist(),
        "scale": scaler.scale_.tolist(),
        "coef": lr.coef_.tolist(),
        "intercept": lr.intercept_.tolist(),
        "regularizationC": result.c,
    }


def predict_proba_like_kotlin(variant_json: dict, x: np.ndarray) -> np.ndarray:
    """Reference of the app's inference: softmax(coef . ((x - mean) / scale) + intercept)."""
    z = (x - np.asarray(variant_json["mean"])) / np.asarray(variant_json["scale"])
    logits = z @ np.asarray(variant_json["coef"]).T + np.asarray(variant_json["intercept"])
    logits -= logits.max(axis=-1, keepdims=True)
    e = np.exp(logits)
    return e / e.sum(axis=-1, keepdims=True)


def model_json(model_id: str, results: dict[str, VariantResult], class_priors: np.ndarray,
               evaluation: dict, training: dict) -> dict:
    return {
        "format": MODEL_FORMAT,
        "modelId": model_id,
        "featureSpecVersion": FEATURE_SPEC_VERSION,
        "classes": CLASSES,
        "classPriors": [float(p) for p in class_priors],
        "variants": {name: export_variant(result) for name, result in results.items()},
        "training": training,
        "evaluation": evaluation,
    }
