"""Trains the v2 motion model on UCI HAR plus own pocket/hand windows, evaluates the recognizer leave-one-person-out
and writes `app/src/main/assets/models/activity_v2.json` and `ml/reports/activity_v2.md`.

Usage:
    ml/.venv/Scripts/python ml/train_v2.py
"""
from __future__ import annotations

import argparse
import datetime as dt
import json
import sys
from pathlib import Path

import numpy as np
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import f1_score
from sklearn.model_selection import GroupKFold
from sklearn.preprocessing import StandardScaler

sys.path.insert(0, str(Path(__file__).resolve().parent))

from stillalive_ml import calibration as cal  # noqa: E402
from stillalive_ml import features_v2 as f2  # noqa: E402
from stillalive_ml import own  # noqa: E402
from stillalive_ml.recognizer_v2 import (MOTION_CLASSES, Recognizer, RecognizerConfig, motion_probabilities,  # noqa: E402
                                         smoother_priors)
from stillalive_ml.uci import REPO_ROOT, dataset_available, load_split  # noqa: E402

MODEL_ID = "activity_v2"
MODEL_FORMAT = "stillalive.motion/1"
MODEL_OUT = REPO_ROOT / "app" / "src" / "main" / "assets" / "models" / f"{MODEL_ID}.json"
V1_MODEL = REPO_ROOT / "app" / "src" / "main" / "assets" / "models" / "activity_v1.json"
REPORT = REPO_ROOT / "ml" / "reports" / "activity_v2.md"
OWN_DIR = REPO_ROOT / "data" / "raw" / "own"
C_GRID = (0.1, 1.0, 10.0, 100.0)
OWN_WEIGHT = 1.0
MOTION_OF = {"WALKING": "WALKING", "WALKING_UPSTAIRS": "WALKING_UPSTAIRS", "WALKING_DOWNSTAIRS": "WALKING_DOWNSTAIRS",
             "SITTING": "STILL", "STANDING": "STILL", "LYING": "STILL"}
POSTURE_OF = {"WALKING": "ACTIVE", "WALKING_UPSTAIRS": "ACTIVE", "WALKING_DOWNSTAIRS": "ACTIVE",
              "SITTING": "SEDENTARY", "LYING": "SEDENTARY", "STANDING": "STANDING"}
CALIBRATION_STEPS = {"STAND": "stand", "SIT": "sit_office", "WALK": "walk"}


def pct(v) -> str:
    return "–" if v is None or (isinstance(v, float) and np.isnan(v)) else f"{100 * v:.1f} %"


class TrainingSet:
    def __init__(self):
        self.x = {"full": [], "acc_only": []}
        self.y, self.groups, self.weights = [], [], []

    def add(self, features: np.ndarray, has_gyro: bool, labels, group: str, weight: float):
        variant = "full" if has_gyro else "acc_only"
        names = f2.FEATURE_NAMES[variant]
        full_idx = [names.index(n) for n in f2.MOTION_FEATURES["full"]] if has_gyro else None
        acc_idx = [names.index(n) for n in f2.MOTION_FEATURES["acc_only"]]
        n = len(labels)
        if n == 0:
            return
        self.x["acc_only"].append(features[:, acc_idx])
        self.x["full"].append(features[:, full_idx] if has_gyro else np.full((n, len(f2.MOTION_FEATURES["full"])), np.nan))
        self.y += [MOTION_CLASSES.index(MOTION_OF[a]) for a in labels]
        self.groups += [group] * n
        self.weights += [weight] * n

    def arrays(self, variant: str):
        x = np.vstack(self.x[variant])
        y, g, w = np.asarray(self.y), np.asarray(self.groups), np.asarray(self.weights)
        ok = ~np.isnan(x).any(axis=1)
        return x[ok], y[ok], g[ok], w[ok]


def uci_features():
    out = []
    for split in ("train", "test"):
        s = load_split(split)
        out.append((s, f2.extract_batch(s.acc, s.gyro)))
    return out


def own_labelled(session: own.OwnSession):
    """Labelled windows with the phone on the body (pocket or hand)."""
    m = np.array([a is not None for a in session.activity]) & np.isin(session.location.astype(str), ["POCKET", "HAND"])
    return m


def build_training(uci, sessions, subjects: set[str], uci_splits=("train", "test")) -> TrainingSet:
    ts = TrainingSet()
    for split, x in uci:
        if split.name in uci_splits:
            ts.add(x, True, list(split.activities), "uci", 1.0)
            ts.groups[-len(split.activities):] = [f"uci{s}" for s in split.subjects]
    for s in sessions:
        if s.subject in subjects:
            m = own_labelled(s)
            ts.add(s.features[m], s.has_gyro, list(s.activity[m]), s.subject, OWN_WEIGHT)
    return ts


def fit_variant(ts: TrainingSet, variant: str, c: float | None = None):
    x, y, g, w = ts.arrays(variant)
    if c is None:
        c = select_c(x, y, g, w)
    scaler = StandardScaler().fit(x)
    lr = LogisticRegression(C=c, max_iter=10_000).fit(scaler.transform(x), y, sample_weight=w)
    if list(lr.classes_) != list(range(len(MOTION_CLASSES))):
        raise AssertionError(f"class order {lr.classes_}")
    return {"featureNames": f2.MOTION_FEATURES[variant], "mean": scaler.mean_.tolist(), "scale": scaler.scale_.tolist(),
            "coef": lr.coef_.tolist(), "intercept": lr.intercept_.tolist(), "regularizationC": c}, np.bincount(y, weights=w) / w.sum()


def select_c(x, y, g, w) -> float:
    """C with the best macro F1 in 5-fold CV grouped by person (UCI and own subjects)."""
    folds = list(GroupKFold(n_splits=5).split(x, y, g))
    scores = {}
    for c in C_GRID:
        f = []
        for tr, va in folds:
            sc = StandardScaler().fit(x[tr])
            lr = LogisticRegression(C=c, max_iter=10_000).fit(sc.transform(x[tr]), y[tr], sample_weight=w[tr])
            f.append(f1_score(y[va], lr.predict(sc.transform(x[va])), average="macro"))
        scores[c] = float(np.mean(f))
    return max(scores, key=scores.get)


def make_model(ts: TrainingSet, c: dict | None = None) -> dict:
    variants, priors = {}, None
    for v in ("full", "acc_only"):
        variants[v], p = fit_variant(ts, v, None if c is None else c[v])
        if v == "full":
            priors = p
    return {"format": MODEL_FORMAT, "modelId": MODEL_ID, "featureSpecVersion": f2.FEATURE_SPEC_VERSION,
            "motionClasses": MOTION_CLASSES, "motionPriors": [float(v) for v in priors],
            "smootherPriors": smoother_priors(priors), "variants": variants,
            "recognizer": RecognizerConfig().to_json()}


def run(model: dict, session: own.OwnSession, threshold: float | None = None, config: RecognizerConfig = RecognizerConfig()):
    """Runs the recognizer over a session in order, reset at every continuous run as in the app."""
    rec = Recognizer(model, config, threshold)
    out, last_run = [], None
    for i in range(len(session)):
        if session.run[i] != last_run:
            rec.reset()
            last_run = session.run[i]
        out.append(rec.update(int(session.start[i]), session.features[i], session.has_gyro, session.contexts[i]))
    return out


def step_windows(session: own.OwnSession, step: str, length_ms: int) -> np.ndarray:
    """Indices of the windows inside [start + settle, start + settle + length) of the first usable segment of a step."""
    segs = own.segments(session)
    seg = segs[(segs["stepId"] == step) & segs["status"].isin(["COMPLETED", "STOPPED"])]
    if seg.empty:
        return np.array([], dtype=int)
    a = int(seg.iloc[0]["start"]) + cal.SETTLE_MS
    b = a + length_ms
    return np.flatnonzero((session.start >= a) & (session.start + 2560 <= b))


def calibration_of(model: dict, session: own.OwnSession):
    names = f2.FEATURE_NAMES["full" if session.has_gyro else "acc_only"]
    idx = {k: step_windows(session, step, cal.STEPS_MS[k]) for k, step in CALIBRATION_STEPS.items()}
    incl = session.features[:, names.index("incl_long")]
    dyn = session.features[:, names.index("dyn_mag_mean")]
    walking = np.array([int(np.argmax(motion_probabilities(model, session.features[i], session.has_gyro))) != 3 for i in idx["WALK"]])
    result = cal.calibrate(incl[idx["STAND"]], incl[idx["SIT"]], dyn[idx["WALK"]], walking)
    used = np.concatenate(list(idx.values()))
    return result, used


def scores(truth: np.ndarray, posture: np.ndarray) -> dict:
    """Posture accuracy, sitting F1, standing and active recall of predicted postures against activity labels."""
    t = np.array([POSTURE_OF[a] for a in truth])
    ss = np.isin(truth, ["SITTING", "STANDING"])
    sit_f1 = f1_score(truth[ss] == "SITTING", posture[ss] == "SEDENTARY", zero_division=0) if ss.any() else np.nan
    stand = truth == "STANDING"
    act = t == "ACTIVE"
    return {"n": len(truth), "posture": float(np.mean(t == posture)) if len(t) else np.nan, "sit_f1": float(sit_f1),
            "stand_recall": float(np.mean(posture[stand] == "STANDING")) if stand.any() else np.nan,
            "active_recall": float(np.mean(posture[act] == "ACTIVE")) if act.any() else np.nan}


def v1_postures(session: own.OwnSession, v1_model: dict) -> np.ndarray:
    """Smoothed postures of model v1 (spec v1, logistic regression, smoother) per window of the session."""
    import evaluate_recordings as ev  # noqa: PLC0415
    path = next(p for p in own.find_recordings(OWN_DIR) if p.stem == session.name)
    t, _ = ev.window_table(ev.load_sessions([path]), v1_model)
    by_start = dict(zip(t["start"].to_numpy(), t["smooth_posture"].to_numpy()))
    return np.array([by_start.get(int(s), "UNKNOWN") for s in session.start])


def evaluate(uci, sessions, v1_model) -> dict:
    subjects = sorted({s.subject for s in sessions})
    pocket_sessions = {p: [s for s in sessions if s.subject == p and (s.location == "POCKET").any()] for p in subjects}
    results = {}
    for held in subjects:
        others = set(subjects) - {held}
        m_uci = make_model(build_training(uci, sessions, set()))
        m_both = make_model(build_training(uci, sessions, others))
        for s in pocket_sessions[held]:
            calib, used = calibration_of(m_both, s)
            test = own_labelled(s)
            test[used] = False
            truth = s.activity[test]
            loc = s.location[test].astype(str)
            runs = {
                "v1 (app until now)": v1_postures(s, v1_model),
                "v2, motion model UCI only, threshold 0.5": np.array([d.posture for d in run(m_uci, s)]),
                "v2 before calibration (threshold 0.5)": np.array([d.posture for d in run(m_both, s)]),
            }
            if calib["ok"]:
                runs["v2 after calibration (personal threshold)"] = np.array([d.posture for d in run(m_both, s, calib["sitThreshold"])])
            decisions = run(m_both, s, calib["sitThreshold"] if calib["ok"] else None)
            results[held] = {
                "session": s.name, "phone": s.phone, "calibration": calib, "used": int(len(used)),
                "scores": {name: {where: scores(truth[loc == where], post[test][loc == where]) for where in ("POCKET", "HAND")}
                           for name, post in runs.items()},
                "placement": {where: float(np.mean(np.array([d.placement for d in decisions])[test][loc == where] == where))
                              for where in ("POCKET", "HAND")},
                "thresholds": {thr: scores(truth[loc == "POCKET"], np.array([d.posture for d in run(m_both, s, thr)])[test][loc == "POCKET"])
                               for thr in (0.3, 0.4, 0.5, 0.6, 0.7)},
                "confusion": confusion(truth[loc == "POCKET"], runs[list(runs)[-1]][test][loc == "POCKET"]),
                "confusion_v1": confusion(truth[loc == "POCKET"], runs["v1 (app until now)"][test][loc == "POCKET"]),
            }
    return results


def confusion(truth, posture) -> dict:
    rows = {}
    for a in ("SITTING", "LYING", "STANDING", "WALKING", "WALKING_UPSTAIRS", "WALKING_DOWNSTAIRS"):
        m = truth == a
        rows[a] = {p: int(np.sum(posture[m] == p)) for p in ("SEDENTARY", "STANDING", "ACTIVE", "UNKNOWN")}
    return rows


def uci_motion_check(uci, sessions) -> dict:
    """Motion model trained on UCI train plus own data, scored on the UCI test split (4 classes and moving vs still)."""
    m = make_model(build_training(uci, sessions, {s.subject for s in sessions}, uci_splits=("train",)))
    split, x = next((s, x) for s, x in uci if s.name == "test")
    names = f2.FEATURE_NAMES["full"]
    p = np.stack([motion_probabilities(m, row, True) for row in x])
    truth = np.array([MOTION_CLASSES.index(MOTION_OF[a]) for a in split.activities])
    pred = p.argmax(axis=1)
    del names
    return {"accuracy": float(np.mean(pred == truth)), "moving": float(np.mean((pred == 3) == (truth == 3))),
            "macroF1": float(f1_score(truth, pred, average="macro"))}


def write_report(model: dict, results: dict, uci_check: dict, sessions, path: Path) -> None:
    subjects = sorted(results)
    names = list(next(iter(results.values()))["scores"])
    lines = [
        "# Activity recognition v2 — evaluation",
        "",
        f"Generated by `ml/train_v2.py` on {dt.datetime.now(dt.timezone.utc):%Y-%m-%d %H:%M UTC}. Baseline and data: "
        "[`pocket_eval_v1.md`](pocket_eval_v1.md).",
        "",
        "## What v2 is",
        "",
        "- **Features (spec v2, `features_v2.py`):** 17 orientation-free acceleration features of v1 (magnitude statistics, "
        "jerk, spectrum of the magnitude), 4 gyroscope-magnitude features, the inclination of the phone's long axis "
        "(`incl_long`, thigh angle in a front pocket) and the axis alignment (`grav_align`, flat or on an edge).",
        "- **Where is the phone:** in the pocket while the proximity sensor reads near (left after 2 windows without); "
        "otherwise in the hand / elsewhere on the body, or off the body (`off_body.md`).",
        "- **Motion model:** z-score + logistic regression, walking / upstairs / downstairs / still, on the orientation-free "
        f"features, trained on the 30 UCI HAR people (waist) and our pocket and hand windows (weight {OWN_WEIGHT:g}).",
        "- **Sitting or standing:** in the pocket from the thigh angle — P(sitting) = σ(25 · (threshold − incl_long)), "
        "threshold 0.5 (60°) or the personal one of the calibration; outside the pocket the last pocket posture is held "
        "(standing stays standing, else sitting). Then the HMM smoother of v1.",
        "- **Replays stay on v1:** the replay data are UCI waist recordings, for which the thigh angle means nothing.",
        "",
        "## Evaluation design",
        "",
        "Two people (P1: OnePlus 15, jeans, top down; P2: Xiaomi, sweatpants, top up), one pocket protocol each (about "
        "40 min). **Leave-one-person-out:** the motion model of each column was trained without the held-out person; the "
        "person's whole recording runs through the recognizer in order (placement, smoother and all), and the labelled "
        "windows are scored (windows in transitions and aborted steps are not). **Calibration:** the first 30 s of the "
        "person's *stand* and *sit_office* steps and 40 s of *walk* (5 s settle time each) stand in for the 2-minute "
        "calibration protocol; these windows are left out of every score below, so that all rows are scored on the same "
        "windows. Posture accuracy counts UNKNOWN as wrong; sitting F1 is over the sitting and standing windows "
        "(predicted SEDENTARY = sitting), as in `pocket_eval_v1.md`.",
        "",
        "## Results in the pocket",
        "",
    ]
    for metric, label in (("posture", "posture accuracy"), ("sit_f1", "sitting F1"), ("stand_recall", "standing recall"),
                          ("active_recall", "walking and stairs recognised as ACTIVE")):
        lines += [f"**{label.capitalize()}**", "", "| model | " + " | ".join(f"{p} held out" for p in subjects) + " |",
                  "| --- |" + " ---: |" * len(subjects)]
        for name in names:
            cells = [pct(results[p]["scores"].get(name, {}).get("POCKET", {}).get(metric)) for p in subjects]
            lines.append(f"| {name} | " + " | ".join(cells) + " |")
        lines.append("")
    lines += ["Windows scored: " + "; ".join(f"{p}: {results[p]['scores'][names[0]]['POCKET']['n']} in the pocket, "
                                              f"{results[p]['scores'][names[0]]['HAND']['n']} in the hand, {results[p]['used']} used for the calibration"
                                              for p in subjects) + ".", ""]
    lines += ["## Calibration", "", "| person | standing incl. | sitting incl. | personal threshold | angle | walking recognised | walking intensity |",
              "| --- | ---: | ---: | ---: | ---: | ---: | ---: |"]
    for p in subjects:
        c = results[p]["calibration"]
        if c["ok"]:
            lines.append(f"| {p} | {c['standIncl']:.2f} | {c['sitIncl']:.2f} | {c['sitThreshold']:.2f} | "
                         f"{np.degrees(np.arccos(c['sitThreshold'])):.0f}° | {pct(c['walkingShare'])} | {c['walkingIntensity']:.2f} m/s² |")
        else:
            lines.append(f"| {p} | failed: {c['reason']} | | | | | |")
    lines += ["", "Sensitivity to the threshold (v2, posture accuracy / sitting F1 in the pocket):", "",
              "| threshold | angle | " + " | ".join(subjects) + " |", "| ---: | ---: |" + " --- |" * len(subjects)]
    for thr in (0.3, 0.4, 0.5, 0.6, 0.7):
        cells = [f"{pct(results[p]['thresholds'][thr]['posture'])} / {pct(results[p]['thresholds'][thr]['sit_f1'])}" for p in subjects]
        lines.append(f"| {thr:.1f} | {np.degrees(np.arccos(thr)):.0f}° | " + " | ".join(cells) + " |")
    lines += ["", "## In the hand", "",
              "With the phone in the hand the thigh angle is unknown; the posture held from the pocket decides. Labelled hand "
              "windows: sitting with the phone (`hand_sit`).", "",
              "| model | " + " | ".join(f"{p}: posture accuracy" for p in subjects) + " |", "| --- |" + " ---: |" * len(subjects)]
    for name in names:
        lines.append(f"| {name} | " + " | ".join(pct(results[p]["scores"].get(name, {}).get("HAND", {}).get("posture")) for p in subjects) + " |")
    lines += ["", "Placement recognised (share of the labelled windows): " + "; ".join(
        f"{p}: pocket {pct(results[p]['placement']['POCKET'])}, hand {pct(results[p]['placement']['HAND'])}" for p in subjects) + ".", ""]
    lines += ["## Confusion in the pocket (v2 after calibration vs v1)", ""]
    for p in subjects:
        for key, title in (("confusion", "v2"), ("confusion_v1", "v1")):
            lines += [f"**{p}, {title}**", "", "| true \\ predicted | SEDENTARY | STANDING | ACTIVE | UNKNOWN |", "| --- | ---: | ---: | ---: | ---: |"]
            for a, row in results[p][key].items():
                if sum(row.values()):
                    lines.append(f"| {a} | {row['SEDENTARY']} | {row['STANDING']} | {row['ACTIVE']} | {row['UNKNOWN']} |")
            lines.append("")
    lines += ["## The motion part at the waist (UCI HAR)", "",
              "The motion model, trained on the 21 UCI train people and our two people, on the 9 UCI test people: 4-class "
              f"accuracy {pct(uci_check['accuracy'])}, macro F1 {uci_check['macroF1']:.3f}, moving vs still "
              f"{pct(uci_check['moving'])}. Sitting vs standing at the waist is not v2's job: the replays keep model v1 "
              "(the thigh angle does not exist at the waist).", ""]
    tr = model["training"]
    lines += ["## The shipped model", "",
              f"`activity_v2.json`: trained on all {tr['uciWindows']} UCI HAR windows and {tr['ownWindows']} windows of P1 and P2 "
              f"(pocket and hand); C = {model['variants']['full']['regularizationC']:g} (`full`, {len(f2.MOTION_FEATURES['full'])} features) and "
              f"{model['variants']['acc_only']['regularizationC']:g} (`acc_only`, {len(f2.MOTION_FEATURES['acc_only'])}), chosen by 5-fold grouped "
              "cross-validation (people as groups). Recognizer parameters in the file's `recognizer` block.", "",
              "## Limits", "",
              "- **Two people, one recording each.** The numbers show the size of the effect (v1 does not work in a pocket, the "
              "thigh angle does), not a confidence interval. A credible before/after for personalisation would need more "
              "sessions per person (other trousers, orientations, days), which were not recorded.",
              "- The calibration windows come from the pocket protocol, not from the app's 2-minute calibration itself; the "
              "in-app protocol was not evaluated here.",
              "- The thigh angle assumes a **front trouser pocket**. A back pocket, a jacket or a bag do not have it; there "
              "the proximity sensor may read near too, and the posture then comes from the angle of whatever holds the phone.",
              "- Lying is not separated from sitting (both SEDENTARY, and a front pocket cannot tell them apart).",
              "- **Walking of P2** (Xiaomi, sweatpants): about one walking or stairs window in nine came out as STANDING (v1 "
              "missed fewer, but called walking \"stairs\"). Most of them are the first seconds of the walking step — the "
              "smoother switches only once one walking class is confident, and the motion model spreads a gait over walking "
              "and the two stairs classes — and pauses on the stairs that the step's label still calls stairs. Pooling the "
              "three walking classes before the smoother (a scratch experiment) gained 0.4 points for P2 and would lose the "
              "stairs; not shipped.",
              "- Walking intensity is measured and shown but does not change the model: both people's walking was recognised "
              "without it (see the calibration table).",
              ""]
    path.write_text("\n".join(lines), encoding="utf-8")


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description="Train and evaluate activity recognition v2")
    parser.add_argument("--no-write-model", action="store_true", help="evaluate only")
    args = parser.parse_args(argv)
    if not dataset_available():
        raise SystemExit("UCI HAR not found in data/raw/uci-har")
    sessions = own.load_all(OWN_DIR)
    if not sessions:
        raise SystemExit("no own recordings in data/raw/own")
    uci = uci_features()
    v1_model = json.loads(V1_MODEL.read_text(encoding="utf-8"))
    results = evaluate(uci, sessions, v1_model)
    uci_check = uci_motion_check(uci, sessions)
    ts = build_training(uci, sessions, {s.subject for s in sessions})
    model = make_model(ts)
    model["training"] = {
        "date": dt.date.today().isoformat(), "uciWindows": int(sum(len(s) for s, _ in uci)),
        "ownWindows": int(sum(own_labelled(s).sum() for s in sessions)), "ownWeight": OWN_WEIGHT,
        "people": sorted({s.subject for s in sessions}),
    }
    model["evaluation"] = {p: {k: v["POCKET"] for k, v in r["scores"].items()} for p, r in results.items()}
    if not args.no_write_model:
        MODEL_OUT.write_text(json.dumps(model, indent=1) + "\n", encoding="utf-8")
    write_report(model, results, uci_check, sessions, REPORT)
    for p, r in results.items():
        for name, sc in r["scores"].items():
            print(p, name, {k: round(v, 3) if isinstance(v, float) else v for k, v in sc["POCKET"].items()})
        print(p, "calibration", r["calibration"])
    print("UCI motion check", uci_check)
    print("wrote", REPORT, "" if args.no_write_model else MODEL_OUT)
    return 0


if __name__ == "__main__":
    sys.exit(main())
