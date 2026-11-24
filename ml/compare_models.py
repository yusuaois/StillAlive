"""Compares logistic regression and a one-hidden-layer MLP on the v1 features with and without candidate features,
selected by subject-grouped CV on the UCI HAR train split; writes `ml/reports/model_comparison.md`.

Usage:
    ml/.venv/Scripts/python ml/compare_models.py
"""
from __future__ import annotations

import datetime as dt
import itertools
import sys
import time
import warnings
from pathlib import Path

import numpy as np
from joblib import Parallel, delayed
from sklearn.exceptions import ConvergenceWarning
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import accuracy_score, confusion_matrix, f1_score, precision_recall_fscore_support
from sklearn.model_selection import GroupKFold
from sklearn.neural_network import MLPClassifier
from sklearn.pipeline import make_pipeline
from sklearn.preprocessing import StandardScaler

sys.path.insert(0, str(Path(__file__).resolve().parent))

from stillalive_ml.candidate_features import extended  # noqa: E402
from stillalive_ml.features import extract_batch  # noqa: E402
from stillalive_ml.model import POSTURE_BY_CLASS, class_indices  # noqa: E402
from stillalive_ml.smoothing import SmootherConfig, smooth_by_subject  # noqa: E402
from stillalive_ml.uci import CLASSES, DEFAULT_ROOT, REPO_ROOT, load_split  # noqa: E402

REPORT = REPO_ROOT / "ml" / "reports" / "model_comparison.md"
POSTURES = ["SEDENTARY", "STANDING", "ACTIVE"]
SIT = CLASSES.index("SITTING")


def lr(c):
    return make_pipeline(StandardScaler(), LogisticRegression(C=c, max_iter=20_000))


def mlp(hidden, alpha):
    return make_pipeline(StandardScaler(), MLPClassifier(
        hidden_layer_sizes=(hidden,), activation="relu", alpha=alpha, solver="adam", learning_rate_init=1e-3,
        max_iter=800, tol=1e-6, n_iter_no_change=30, random_state=0))


FAMILIES = {
    "LR": (lr, [{"c": c} for c in (1.0, 10.0, 100.0, 300.0, 1000.0)]),
    "MLP": (mlp, [{"hidden": h, "alpha": a} for h, a in itertools.product((16, 32, 64), (1e-3, 1e-2, 1e-1, 1.0))]),
}


def _fold_score(make, params, x, y, train_idx, val_idx):
    warnings.filterwarnings("ignore", category=ConvergenceWarning)
    model = make(**params).fit(x[train_idx], y[train_idx])
    return f1_score(y[val_idx], model.predict(x[val_idx]), average="macro")


def select(family, x, y, groups):
    make, grid = FAMILIES[family]
    folds = list(GroupKFold(n_splits=5).split(x, y, groups))
    jobs = [(i, tr, va) for i in range(len(grid)) for tr, va in folds]
    scores = Parallel(n_jobs=-1)(delayed(_fold_score)(make, grid[i], x, y, tr, va) for i, tr, va in jobs)
    per_config = np.array(scores).reshape(len(grid), len(folds)).mean(axis=1)
    best = int(np.argmax(per_config))
    return grid[best], float(per_config[best]), dict(zip(map(str, grid), per_config.round(4)))


def posture_of(classes):
    return np.array([POSTURE_BY_CLASS[c] for c in classes])


def steady_mask(true_posture, subjects, settle=3):
    """False for the first `settle` windows (about 4 s) after each true posture change of a subject."""
    mask = np.ones(len(true_posture), dtype=bool)
    for s in np.unique(subjects):
        idx = np.flatnonzero(subjects == s)
        last_change = -10**9
        for n, i in enumerate(idx):
            if n > 0 and true_posture[i] != true_posture[idx[n - 1]]:
                last_change = n
            mask[i] = n - last_change >= settle
    return mask


def metrics(y_true, proba, subjects, priors):
    pred = np.asarray(CLASSES)[proba.argmax(axis=1)]
    p, r, f, _ = precision_recall_fscore_support(y_true, pred, labels=["SITTING"], zero_division=0)
    true_posture = posture_of(y_true)
    smoothed_class, smoothed_posture = smooth_by_subject(proba, subjects, priors, SmootherConfig())
    steady = steady_mask(true_posture, subjects)
    sitting = y_true == "SITTING"
    standing = y_true == "STANDING"
    raw_posture = posture_of(pred)

    def sit_stand(posture):
        return {
            "sit_as_stand": int(np.sum(posture[sitting] == "STANDING")),
            "stand_as_sed": int(np.sum(posture[standing] == "SEDENTARY")),
            "sit_ok": float(np.mean(posture[sitting] == "SEDENTARY")),
            "stand_ok": float(np.mean(posture[standing] == "STANDING")),
        }

    return {
        "accuracy": accuracy_score(y_true, pred),
        "macroF1": f1_score(y_true, pred, average="macro"),
        "sit_p": float(p[0]), "sit_r": float(r[0]), "sit_f1": float(f[0]),
        "sit_f1_smoothed": float(f1_score(y_true, smoothed_class, labels=["SITTING"], average=None)[0]),
        "posture_raw": accuracy_score(true_posture, raw_posture),
        "posture_smoothed": float(np.mean(smoothed_posture == true_posture)),
        "posture_raw_steady": float(np.mean(raw_posture[steady] == true_posture[steady])),
        "posture_smoothed_steady": float(np.mean(smoothed_posture[steady] == true_posture[steady])),
        "unknown_smoothed": float(np.mean(smoothed_posture == "UNKNOWN")),
        "raw": sit_stand(raw_posture),
        "smoothed": sit_stand(smoothed_posture),
        "smoothed_cm": confusion_matrix(true_posture, smoothed_posture, labels=POSTURES + ["UNKNOWN"])[:3].tolist(),
    }


def pct(x):
    return f"{100 * x:.1f} %"


def main():
    t0 = time.time()
    warnings.filterwarnings("ignore", category=ConvergenceWarning)
    train, test = load_split("train", DEFAULT_ROOT), load_split("test", DEFAULT_ROOT)
    y_train, y_test = train.activities, test.activities
    y_train_idx = class_indices(y_train)
    priors = np.array([np.mean(y_train == c) for c in CLASSES])

    base_train, base_test = extract_batch(train.acc, train.gyro), extract_batch(test.acc, test.gyro)
    ext_train, added = extended(base_train, train.acc, train.gyro)
    ext_test, _ = extended(base_test, test.acc, test.gyro)
    feature_sets = {"v1 (45)": (base_train, base_test), f"v1 + candidates ({ext_train.shape[1]})": (ext_train, ext_test)}
    print(f"features ready ({time.time() - t0:.0f} s); {len(added)} candidate features")

    rows = []
    for (set_name, (xtr, xte)), family in itertools.product(feature_sets.items(), FAMILIES):
        params, cv, all_scores = select(family, xtr, y_train_idx, train.subjects)
        make, _ = FAMILIES[family]
        model = make(**params).fit(xtr, y_train_idx)
        m = metrics(y_test, model.predict_proba(xte), test.subjects, priors)
        rows.append({"family": family, "features": set_name, "params": params, "cv": cv, **m})
        print(f"{family:>3} {set_name:<24} {params} cvF1={cv:.4f} acc={pct(m['accuracy'])} "
              f"sitF1={m['sit_f1']:.3f} posture raw/smoothed={pct(m['posture_raw'])}/{pct(m['posture_smoothed'])} "
              f"({time.time() - t0:.0f} s)", flush=True)

    x561 = np.loadtxt(DEFAULT_ROOT / "train" / "X_train.txt"), np.loadtxt(DEFAULT_ROOT / "test" / "X_test.txt")
    baseline = LogisticRegression(max_iter=3000).fit(x561[0], y_train_idx)
    ref = metrics(y_test, baseline.predict_proba(x561[1]), test.subjects, priors)
    print(f"baseline 561: acc={pct(ref['accuracy'])} sitF1={ref['sit_f1']:.3f} "
          f"posture raw/smoothed={pct(ref['posture_raw'])}/{pct(ref['posture_smoothed'])}")

    ablation = ablate_uci_groups(x561, y_train_idx, class_indices(y_test))
    write_report(rows, ref, added, ablation)
    print(f"wrote {REPORT.relative_to(REPO_ROOT)} ({time.time() - t0:.0f} s)")


def _group_of(name: str) -> str:
    if name.startswith("angle("):
        return "angle(…)"
    for prefix in ("tGravityAccMag", "tGravityAcc", "tBodyAccJerkMag", "tBodyAccJerk", "tBodyAccMag", "tBodyAcc",
                   "tBodyGyroJerkMag", "tBodyGyroJerk", "tBodyGyroMag", "tBodyGyro", "fBodyAccJerk", "fBodyAccMag",
                   "fBodyAcc", "fBodyBodyAccJerkMag", "fBodyBodyGyroJerkMag", "fBodyBodyGyroMag", "fBodyGyro"):
        if name.startswith(prefix):
            return prefix
    return "other"


def _fit_group(name, idx, x561, y_train, y_test):
    warnings.filterwarnings("ignore", category=ConvergenceWarning)
    model = LogisticRegression(max_iter=3000).fit(x561[0][:, idx], y_train)
    pred = model.predict(x561[1][:, idx])
    return name, len(idx), accuracy_score(y_test, pred), f1_score(y_test, pred, labels=[SIT], average=None)[0]


def ablate_uci_groups(x561, y_train, y_test):
    """Fits LR (C=1) on groups of the 561 UCI features; returns (group, size, accuracy, sitting F1) by sitting F1."""
    names = [line.split()[1] for line in (DEFAULT_ROOT / "features.txt").read_text().splitlines()]
    groups: dict[str, list[int]] = {}
    for i, n in enumerate(names):
        groups.setdefault(_group_of(n), []).append(i)
    jobs = list(groups.items()) + [
        ("all 561", list(range(len(names)))),
        ("all except tGravityAcc* and angle(…)",
         [i for i, n in enumerate(names) if not n.startswith("tGravityAcc") and not n.startswith("angle(")]),
        ("tGravityAcc + angle(…)", groups["tGravityAcc"] + groups["angle(…)"]),
        ("time domain only (t…)", [i for i, n in enumerate(names) if n.startswith("t")]),
        ("frequency domain only (f…)", [i for i, n in enumerate(names) if n.startswith("f")]),
    ]
    results = Parallel(n_jobs=-1)(delayed(_fit_group)(n, i, x561, y_train, y_test) for n, i in jobs)
    return sorted(results, key=lambda r: -r[3])


def write_report(rows, ref, added, ablation):
    def line(name, params, cv, m):
        return (f"| {name} | {params} | {cv} | {pct(m['accuracy'])} | {m['macroF1']:.3f} | {pct(m['sit_p'])} | "
                f"{pct(m['sit_r'])} | **{m['sit_f1']:.3f}** → {m['sit_f1_smoothed']:.3f} | "
                f"{pct(m['posture_raw'])} → {pct(m['posture_smoothed'])} | "
                f"{pct(m['posture_raw_steady'])} → {pct(m['posture_smoothed_steady'])} |")

    def sit_stand_line(name, m):
        r, s = m["raw"], m["smoothed"]
        return (f"| {name} | {r['sit_as_stand']} → {s['sit_as_stand']} | {r['stand_as_sed']} → {s['stand_as_sed']} | "
                f"{pct(r['sit_ok'])} → {pct(s['sit_ok'])} | {pct(r['stand_ok'])} → {pct(s['stand_ok'])} | "
                f"{pct(m['unknown_smoothed'])} |")

    table = [line("Baseline: 561 UCI features, LR C=1 (not reproducible on the device)", "–", "–", ref)]
    table += [line(f"{r['family']} · {r['features']}", ", ".join(f"{k}={v:g}" for k, v in r["params"].items()),
                   f"{r['cv']:.4f}", r) for r in rows]
    sit_stand = [sit_stand_line("Baseline 561 features", ref)]
    sit_stand += [sit_stand_line(f"{r['family']} · {r['features']}", r) for r in rows]
    ablation_rows = [f"| {n} | {k} | {pct(a)} | {f:.3f} |" for n, k, a, f in ablation]
    text = f"""# Activity model v1 — model comparison

Generated by `ml/compare_models.py` on {dt.date.today().isoformat()}. Compared: a one-hidden-layer MLP and
features aimed at sitting vs. standing; reported: sitting F1 and the posture-level sitting/standing confusion after
smoothing.

- **Selection:** every hyper-parameter (LR: C ∈ {{1, 10, 100, 300, 1000}}; MLP: hidden units ∈ {{16, 32, 64}} ×
  L2 alpha ∈ {{0.001, 0.01, 0.1, 1}}) is chosen by 5-fold subject-grouped cross-validation on the **train split only**
  (macro F1, column "CV"). The test split (9 unseen subjects, 2 947 windows) is used for reporting only.
- **Candidate features** ({len(added)}): gravity angle to each axis; per-axis acceleration percentiles 10/25/50/75/90;
  per-axis band powers + log power; gyroscope inter-axis correlations; gyroscope-magnitude band powers + log power.
- **Smoothing:** the app's posture smoother (`ml/stillalive_ml/smoothing.py`: HMM, stay 0.9 per hop, switch at
  ≥ 0.6 for 2 windows, UNKNOWN below 0.5), causal, run over each test subject's windows in recording order.

## Window level and posture level

"Posture" = SEDENTARY / STANDING / ACTIVE / UNKNOWN. "a → b" = raw → after smoothing. "Steady" excludes the first
3 windows (≈ 4 s) after each true posture change, i.e. it separates the smoother's transition lag from its noise
suppression. Precision and recall are raw (per window).

| Model | Hyper-parameters | CV macro F1 | Accuracy | Macro F1 | SITTING precision | SITTING recall | SITTING F1 (raw → smoothed) | Posture, all windows | Posture, steady |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
{chr(10).join(table)}

## Sitting ↔ standing on the posture level (raw → smoothed)

Test windows: 491 sitting, 532 standing.

| Model | Sitting windows shown as STANDING | Standing windows shown as SEDENTARY | Sitting → SEDENTARY | Standing → STANDING | UNKNOWN (smoothed) |
| --- | ---: | ---: | ---: | ---: | ---: |
{chr(10).join(sit_stand)}

## Where does the baseline's sitting F1 come from?

Logistic regression (C = 1) on groups of the 561 precomputed UCI features, same train/test split.

| Feature group | Features | Accuracy | SITTING F1 |
| --- | ---: | ---: | ---: |
{chr(10).join(ablation_rows)}

{CONCLUSION}
"""
    REPORT.write_text(text, encoding="utf-8")


CONCLUSION = """## Conclusion

- **Neither the MLP nor the candidate features close the gap.** In cross-validation both look slightly better than
  the linear model (macro F1 ≈ 0.90 vs 0.89), but on the unseen test subjects they are *worse* for sitting (F1
  0.825–0.844 vs 0.864) and for the posture. Logistic regression on the 45 v1 features stays the on-device model.
- **Where the baseline's advantage comes from (ablation).** Inside the 561 baseline, the orientation features alone
  (`tGravityAcc` + `angle(…)`) reach a sitting F1 of only ≈ 0.74, and the motion features alone (everything except
  `tGravityAcc` and `angle(…)`) ≈ 0.85 — about our level. Only the *combination* reaches 0.92, and the time-domain
  part alone (265 features: per-axis mean, std, MAD, min, max, energy, IQR, entropy, autoregression coefficients and
  correlations of body acceleration, gravity, jerk and gyroscope, computed on UCI's 0.3 Hz body/gravity separation of
  the continuous recording) already gives 0.917. With the phone fixed at the **waist** the torso is upright in both
  postures, so sitting and standing differ only in a subtle combination of tilt and postural micro-motion; adding
  orientation detail to our compact set (gravity angles, quantiles, band powers) is not enough.
- **Why we accept the gap now:** (1) a UCI-style v2 with a few hundred time-domain features, a Butterworth
  body/gravity separation and AR coefficients could probably approach 0.92 *on UCI*, but it would be tuned to one
  waist mounting and one lab protocol — in a trouser pocket the thigh angle (horizontal vs. vertical) is a much
  stronger cue, which the v1 orientation features already capture; (2) porting and golden-testing several hundred
  features is a large effort for an unknown benefit on our target placement; (3) UCI's signal processing (noise
  filtering, separation on the continuous recording) differs from live Android data, a domain gap that hits any
  UCI-trained model on a real phone. Decision: keep v1, measure on our own pocket recordings, improve through
  calibration and personalisation; revisit a richer feature set only if the pocket data call for it.
- **Smoothing.** Over all windows the smoother costs a little (the UCI test sequences switch activity about twelve
  times per subject within minutes, and the hysteresis adds lag), but in steady phases it helps: posture accuracy
  95.7 % → 97.0 % for LR v1, mainly by halving standing → sedentary errors (34 → 16). Sitting → standing errors
  (90 → 94) are systematic per subject and are not fixed by smoothing — this is the personalisation problem.
  Smoother parameters are tuned on the replay scenarios (minute-long activities).
- **Target.** On the UCI test subjects the on-device model must reach a posture accuracy
  ≥ 95 % and a SITTING F1 ≥ 0.85 (raw, per window; the 561-feature baseline's 0.925 is a reference only). LR v1 meets
  it (95.5 %, 0.864); the model is not tuned further for UCI. The next step is the evaluation on own pocket recordings (`pocket_eval_v1.md`).
"""


if __name__ == "__main__":
    main()
