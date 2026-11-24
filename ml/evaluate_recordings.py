"""Evaluates activity model v1 on the own recordings in `data/raw/own` and writes `ml/reports/pocket_eval_v1.md`;
`--fixture` uses synthetic recordings and writes `build/pocket_eval_fixture.md` instead.

Usage:
    ml/.venv/Scripts/python ml/evaluate_recordings.py [--fixture] [--data DIR] [--report FILE]
"""
from __future__ import annotations

import argparse
import json
import sys
import tempfile
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path

import numpy as np
import pandas as pd
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import confusion_matrix, f1_score, roc_auc_score
from sklearn.pipeline import make_pipeline
from sklearn.preprocessing import StandardScaler

sys.path.insert(0, str(Path(__file__).resolve().parent))

from stillalive_ml import features as feat  # noqa: E402
from stillalive_ml.fixtures import fixture_set  # noqa: E402
from stillalive_ml.model import POSTURE_BY_CLASS, predict_proba_like_kotlin  # noqa: E402
from stillalive_ml.recording import find_recordings, load_recording, segment_table, to_windows, usable_mask  # noqa: E402
from stillalive_ml.smoothing import smooth  # noqa: E402
from stillalive_ml.steps import detect as detect_steps  # noqa: E402
from stillalive_ml.uci import CLASSES, dataset_available, load_split  # noqa: E402

REPO_ROOT = Path(__file__).resolve().parents[1]
MODEL_FILE = REPO_ROOT / "app" / "src" / "main" / "assets" / "models" / "activity_v1.json"
DATA_DIR = REPO_ROOT / "data" / "raw" / "own"
REPORT = REPO_ROOT / "ml" / "reports" / "pocket_eval_v1.md"
FIXTURE_REPORT = REPO_ROOT / "build" / "pocket_eval_fixture.md"
POSTURES = ["SEDENTARY", "STANDING", "ACTIVE", "UNKNOWN"]
SHIFT_FEATURES = ["grav_x", "grav_y", "grav_z", "pitch", "roll", "acc_mag_std", "dyn_mag_mean", "dyn_sma",
                  "jerk_mag_mean", "fft_dom_freq", "fft_log_power", "gyro_mag_mean"]
FS = 50.0


@dataclass
class Session:
    name: str
    df: pd.DataFrame
    meta: dict


def load_sessions(paths: list[Path]) -> list[Session]:
    sessions = []
    for p in paths:
        df = load_recording(p)
        sidecar = df.attrs.get("metadata") or {}
        sessions.append(Session(p.stem, df, sidecar))
    return sessions


CONTEXT_AGG = {
    "media_active": "mean", "screen_unlocked": "mean", "screen_on_ms": "max", "charging": "mean",
    "proximity_cm": "median", "light_lux": "median", "vendor_pocket": "median", "hw_stationary": "mean",
}


def window_context(df: pd.DataFrame, starts: np.ndarray) -> list[dict]:
    """Context signals aggregated over each window (`CONTEXT_AGG`) and step conditions at its middle; NaN/None if absent."""
    index = pd.Index(df["timestamp"].to_numpy()).get_indexer(starts)
    cond_cols = [c for c in df.columns if c.startswith("cond_")]
    values = {c: pd.to_numeric(df[c], errors="coerce").to_numpy(dtype=float) for c in CONTEXT_AGG}
    out = []
    for i in index:
        row = {}
        for c, agg in CONTEXT_AGG.items():
            v = values[c][i:i + feat.WINDOW]
            v = v[~np.isnan(v)]
            row[c] = float(getattr(np, agg)(v)) if len(v) else np.nan
        middle = i + feat.WINDOW // 2
        for c in cond_cols:
            val = df[c].iloc[middle]
            row[c] = None if pd.isna(val) else str(val)
        out.append(row)
    return out


def window_table(sessions: list[Session], model: dict) -> tuple[pd.DataFrame, np.ndarray]:
    """One row per window with labels, metadata, raw and smoothed predictions; plus the feature matrix (full or acc)."""
    priors = np.asarray(model["classPriors"])
    rows, feats = [], []
    for s in sessions:
        w = to_windows(s.df)
        if len(w) == 0:
            continue
        variant = "full" if w.gyro is not None else "acc_only"
        x = feat.extract_batch(w.acc, w.gyro)
        proba = predict_proba_like_kotlin(model["variants"][variant], x)
        raw = np.asarray(CLASSES)[proba.argmax(axis=1)]
        smoothed_cls, smoothed_post, _ = smooth(proba, priors)
        md = (s.meta.get("metadata") or {})
        orientation = f"{md.get('screenFacing') or '?'}_{md.get('phoneTop') or '?'}"
        ctx = window_context(s.df, w.start)
        timeout = s.meta.get("screenOffTimeoutMs")
        for i in range(len(w)):
            rows.append({
                **ctx[i], "screen_off_timeout_ms": timeout,
                "session": s.name, "subject": md.get("subject") or "?", "orientation": orientation,
                "phone": (s.meta.get("device") or {}).get("model") or "?",
                "pocket": md.get("pocketSide") or "?", "trousers": md.get("trousers") or "?", "variant": variant,
                "start": int(w.start[i]), "activity": w.activity[i], "location": w.location[i], "step_id": w.step_id[i],
                "raw": raw[i], "raw_posture": POSTURE_BY_CLASS[raw[i]],
                "smooth": smoothed_cls[i], "smooth_posture": smoothed_post[i],
            })
        full = np.full((len(w), len(feat.FEATURE_NAMES["full"])), np.nan)
        full[:, :x.shape[1]] = x
        feats.append(full)
    table = pd.DataFrame(rows)
    return table, (np.vstack(feats) if feats else np.empty((0, len(feat.FEATURE_NAMES["full"]))))


def pct(x) -> str:
    return "–" if x is None or (isinstance(x, float) and np.isnan(x)) else f"{100 * x:.1f} %"


def scores(t: pd.DataFrame, pred: str) -> dict:
    """Accuracy, sitting F1, posture accuracy (UNKNOWN counts as wrong) for labelled windows of t."""
    if t.empty:
        return {"n": 0, "acc": np.nan, "sit_f1": np.nan, "posture": np.nan}
    truth = t["activity"].to_numpy()
    p = t[pred].to_numpy()
    posture_pred = t["smooth_posture" if pred == "smooth" else "raw_posture"].to_numpy()
    posture_true = np.array([POSTURE_BY_CLASS[a] for a in truth])
    sit = f1_score(truth == "SITTING", p == "SITTING", zero_division=0) if (truth == "SITTING").any() else np.nan
    return {"n": len(t), "acc": float(np.mean(truth == p)), "sit_f1": float(sit), "posture": float(np.mean(posture_true == posture_pred))}


def score_table(t: pd.DataFrame, by: str | None, title: str) -> list[str]:
    lines = [f"| {title} | windows | accuracy (raw) | accuracy (smoothed) | sitting F1 (raw) | sitting F1 (smoothed) | posture acc. (smoothed) |",
             "| --- | ---: | ---: | ---: | ---: | ---: | ---: |"]
    groups = [("all", t)] if by is None else [(str(k), g) for k, g in t.groupby(by, dropna=False)]
    for key, g in groups:
        r, s = scores(g, "raw"), scores(g, "smooth")
        lines.append(f"| {key} | {r['n']} | {pct(r['acc'])} | {pct(s['acc'])} | {pct(r['sit_f1'])} | {pct(s['sit_f1'])} | {pct(s['posture'])} |")
    return lines


def per_class(t: pd.DataFrame, pred: str) -> list[str]:
    lines = ["| class | windows | precision | recall | F1 |", "| --- | ---: | ---: | ---: | ---: |"]
    truth, p = t["activity"].to_numpy(), t[pred].to_numpy()
    for c in CLASSES:
        n = int((truth == c).sum())
        tp = int(((truth == c) & (p == c)).sum())
        prec = tp / max(1, int((p == c).sum())) if (p == c).any() else np.nan
        rec = tp / n if n else np.nan
        f1 = 2 * prec * rec / (prec + rec) if n and not np.isnan(prec) and prec + rec > 0 else (0.0 if n else np.nan)
        lines.append(f"| {c} | {n} | {pct(prec)} | {pct(rec)} | {pct(f1)} |")
    return lines


def confusion(t: pd.DataFrame, pred: str) -> list[str]:
    labels = [c for c in CLASSES if (t["activity"] == c).any() or (t[pred] == c).any()]
    if not labels:
        return ["(no labelled windows)"]
    cm = confusion_matrix(t["activity"], t[pred], labels=labels)
    short = {c: c.replace("WALKING_", "").replace("WALKING", "WALK")[:6] for c in labels}
    lines = ["| true \\ predicted | " + " | ".join(short[c] for c in labels) + " |", "| --- |" + " ---: |" * len(labels)]
    for c, row in zip(labels, cm):
        lines.append(f"| {c} | " + " | ".join(str(v) for v in row) + " |")
    return lines


DESK_SIGNALS = [
    ("acc_mag_std", "motion std (mm/s²)", lambda v: f"{1000 * v:.1f}"),
    ("jerk_mag_mean", "jerk (m/s³)", lambda v: f"{v:.2f}"),
    ("fft_band5", "share 6–25 Hz", lambda v: f"{v:.2f}"),
    ("media_active", "media playing", pct),
    ("screen_on", "screen on", pct),
    ("screen_unlocked", "unlocked", pct),
    ("over_timeout", "on longer than the screen timeout", pct),
    ("proximity_near", "proximity near", pct),
    ("light_lux", "light (lux)", lambda v: f"{v:.0f}"),
    ("hw_stationary", "stationary detector", pct),
]


def desk_table(t: pd.DataFrame, x: np.ndarray) -> pd.DataFrame:
    """Labelled desk windows with the person's presence, the scenario and the candidate signals."""
    names = feat.FEATURE_NAMES["full"]
    m = (t["location"] == "DESK").to_numpy() & t["activity"].notna().to_numpy()
    d = t[m].copy()
    for f in ("acc_mag_std", "jerk_mag_mean", "fft_band5"):
        d[f] = x[m][:, names.index(f)]
    person = d["cond_person"] if "cond_person" in d else pd.Series([None] * len(d), index=d.index)
    d["present"] = np.where(person.notna(), person == "PRESENT", d["activity"] == "SITTING")
    d["scenario"] = d["cond_scenario"] if "cond_scenario" in d else np.where(d["present"], "present", "away")
    d["scenario"] = d["scenario"].where(d["scenario"].notna(), np.where(d["present"], "other, present", "other, away"))
    d["screen_on"] = (d["screen_on_ms"] > 0).astype(float).where(d["screen_on_ms"].notna())
    timeout = pd.to_numeric(d["screen_off_timeout_ms"], errors="coerce")
    d["over_timeout"] = (d["screen_on_ms"] > timeout).astype(float).where(d["screen_on_ms"].notna() & timeout.notna())
    d["proximity_near"] = (d["proximity_cm"] < 1.0).astype(float).where(d["proximity_cm"].notna())
    return d


def desk_section(t: pd.DataFrame, x: np.ndarray, sessions: list[Session]) -> list[str]:
    d = desk_table(t, x)
    if d.empty:
        return ["No labelled windows with the phone on the desk."]
    order = ["typing", "still", "phone_use", "video", "away"]
    scenarios = sorted(d["scenario"].unique(), key=lambda k: order.index(k) if k in order else len(order))
    lines = ["What the app (model v1 + smoother) makes of the time with the phone on the desk. While the person sits at "
             "the desk, SEDENTARY is **correct**; the error is SEDENTARY while the person is **away**.", "",
             "| scenario | person | windows | SEDENTARY | STANDING | ACTIVE | UNKNOWN | verdict |",
             "| --- | --- | ---: | ---: | ---: | ---: | ---: | --- |"]
    for sc in scenarios:
        for present, g in d[d["scenario"] == sc].groupby("present"):
            share = g["smooth_posture"].value_counts(normalize=True)
            sed = share.get("SEDENTARY", 0.0)
            verdict = f"correct {pct(sed)}" if present else f"**error {pct(sed)}**"
            lines.append(f"| {sc} | {'present' if present else 'away'} | {len(g)} | {pct(sed)} | {pct(share.get('STANDING', 0.0))} | "
                         f"{pct(share.get('ACTIVE', 0.0))} | {pct(share.get('UNKNOWN', 0.0))} | {verdict} |")
    away = d[~d["present"]]
    lines += ["", f"Away from the phone ({len(away)} windows) the app counts **{pct((away['smooth_posture'] == 'SEDENTARY').mean() if len(away) else np.nan)}** "
              "as sedentary — this is the error that off-body detection (\"phone put down\") has to remove.", ""]

    lines += ["### Signals per scenario (median or share of windows)", "",
              "| scenario | person | " + " | ".join(label for _, label, _ in DESK_SIGNALS) + " |",
              "| --- | --- |" + " ---: |" * len(DESK_SIGNALS)]
    for sc in scenarios:
        for present, g in d[d["scenario"] == sc].groupby("present"):
            cells = []
            for col, _, fmt in DESK_SIGNALS:
                v = g[col].dropna()
                agg = v.median() if col in ("acc_mag_std", "jerk_mag_mean", "fft_band5", "light_lux") else v.mean()
                cells.append("–" if v.empty else fmt(agg))
            lines.append(f"| {sc} | {'present' if present else 'away'} | " + " | ".join(cells) + " |")

    lines +=["", "### Which signals tell \"present\" from \"away\"", "",
              "AUC of each signal alone over the labelled desk windows (0.5 = no information, 1.0 = perfect; the direction "
              "says which side means *present*):", "", "| signal | AUC | present when | windows |", "| --- | ---: | --- | ---: |"]
    y = d["present"].to_numpy(dtype=bool)
    usable = []
    if y.any() and (~y).any():
        for col, label, _ in DESK_SIGNALS:
            v = d[col].to_numpy(dtype=float)
            ok = ~np.isnan(v)
            if ok.sum() < 4 or len(np.unique(y[ok])) < 2 or len(np.unique(v[ok])) < 2:
                lines.append(f"| {label} | – | – | {int(ok.sum())} |")
                continue
            auc = roc_auc_score(y[ok], v[ok])
            lines.append(f"| {label} | {max(auc, 1 - auc):.2f} | {'higher' if auc >= 0.5 else 'lower'} | {int(ok.sum())} |")
            usable.append(col)
        groups = d["session"].to_numpy()
        if usable and len(np.unique(groups)) >= 2:
            xs = d[usable].to_numpy(dtype=float)
            xs = np.where(np.isnan(xs), np.nanmedian(xs, axis=0), xs)
            pred = np.zeros(len(y), dtype=bool)
            for g in np.unique(groups):
                tr, te = groups != g, groups == g
                if len(np.unique(y[tr])) < 2:
                    pred[te] = y[tr][0] if tr.any() else True
                    continue
                clf = make_pipeline(StandardScaler(), LogisticRegression(max_iter=5000, class_weight="balanced")).fit(xs[tr], y[tr])
                pred[te] = clf.predict(xs[te])
            bal = 0.5 * ((pred[y] == 1).mean() + (pred[~y] == 0).mean())
            lines += ["", f"All {len(usable)} signals together (logistic regression, leave-one-session-out, "
                      f"{len(np.unique(groups))} sessions): balanced accuracy **{pct(bal)}**, away recognised in "
                      f"{pct((pred[~y] == 0).mean())}, present kept in {pct((pred[y] == 1).mean())}."]
    else:
        lines.append("| – | – | needs desk windows with the person present and away | – |")

    lines +=["", "### Handling before a desk step", "",
              "Motion in the 20 s before each desk step starts (lead-in: putting the phone down, starting a video, getting up):", "",
              "| scenario | steps | median motion std before (mm/s²) | median motion std during (mm/s²) |", "| --- | ---: | ---: | ---: |"]
    rows = []
    for sess in sessions:
        segs = segment_table(sess.meta)
        if segs.empty:
            continue
        acc = sess.df[["acc_x", "acc_y", "acc_z"]].to_numpy()
        mag = np.linalg.norm(acc, axis=1)
        ts = sess.df["timestamp"].to_numpy()
        for _, seg in segs.iterrows():
            if seg.get("location") != "DESK" or seg.get("status") not in ("COMPLETED", "STOPPED") or seg.get("end") is None:
                continue
            cond = seg.get("conditions") if isinstance(seg.get("conditions"), dict) else {}
            before = mag[(ts >= seg["start"] - 20_000) & (ts < seg["start"])]
            during = mag[(ts >= seg["start"] + 5_000) & (ts < seg["end"] - 5_000)]
            if len(before) > 50 and len(during) > 50:
                rows.append((cond.get("scenario", "–"), float(np.std(before)), float(np.std(during))))
    if rows:
        frame = pd.DataFrame(rows, columns=["scenario", "before", "during"])
        for sc, g in frame.groupby("scenario"):
            lines.append(f"| {sc} | {len(g)} | {1000 * g['before'].median():.0f} | {1000 * g['during'].median():.1f} |")
    else:
        lines.append("| – | 0 | – | – |")
    lines += ["", "A put-down shows as a burst of motion followed by stillness; whether the person is still nearby has to "
              "come from what happens next (micro-vibration of the desk, screen and media, proximity) — or from the "
              "last movement of the person before (walking up to the desk vs. sitting down)."]
    return lines


def desk_by_session(t: pd.DataFrame, x: np.ndarray) -> list[str]:
    """The motion signals within one session (one phone, one desk): the two phones have different noise floors."""
    d = desk_table(t, x)
    if d.empty or d["present"].all() or not d["present"].any():
        return []
    lines = ["", "### Within one session (one phone, one desk)", "",
             "The two phones differ in their noise floor, so the motion signals are also compared within each desk "
             "recording (AUC present vs away; medians in mm/s² and m/s³):", "",
             "| session | phone | motion std AUC | jerk AUC | motion std typing / still / away | jerk typing / still / away |",
             "| --- | --- | ---: | ---: | --- | --- |"]
    for sess, g in d.groupby("session"):
        y = g["present"].to_numpy(dtype=bool)
        if y.all() or not y.any():
            continue
        cells = []
        for col in ("acc_mag_std", "jerk_mag_mean"):
            auc = roc_auc_score(y, g[col].to_numpy(dtype=float))
            cells.append(f"{max(auc, 1 - auc):.2f} ({'present' if auc >= 0.5 else 'away'} higher)")
        med = lambda col, sc, k=1.0: f"{k * g.loc[g['scenario'] == sc, col].median():.1f}" if (g["scenario"] == sc).any() else "–"  # noqa: E731
        phone = g["phone"].iloc[0] if "phone" in g else "?"
        lines.append(f"| {sess} | {phone} | {cells[0]} | {cells[1]} | {med('acc_mag_std', 'typing', 1000)} / {med('acc_mag_std', 'still', 1000)} / "
                     f"{med('acc_mag_std', 'away', 1000)} | {med('jerk_mag_mean', 'typing')} / {med('jerk_mag_mean', 'still')} / {med('jerk_mag_mean', 'away')} |")
    return lines


def uci_reference(model: dict) -> dict:
    ev = model.get("evaluation", {})
    def pick(key, variant="full"):
        v = ev.get(key, {})
        return v.get(variant) if isinstance(v, dict) else v
    sit = (ev.get("perClassF1", {}).get("full") or {}).get("SITTING") if isinstance(ev.get("perClassF1", {}).get("full"), dict) else None
    return {"accuracy": pick("accuracy"), "posture": pick("postureAccuracy"), "sit_f1": sit}


def feature_shift(t: pd.DataFrame, x: np.ndarray, model: dict) -> list[str]:
    """Standardised mean difference of pocket features against the UCI training data (mean/scale of model v1) and,
    if the UCI data are available, against the UCI test windows of the same class."""
    names = feat.FEATURE_NAMES["full"]
    var = model["variants"]["full"]
    mean, scale = np.asarray(var["mean"]), np.asarray(var["scale"])
    pocket = t["location"].isin(["POCKET"]).to_numpy() & t["activity"].notna().to_numpy()
    lines = ["Standardised mean difference (pocket − UCI) / UCI standard deviation, per class; |d| > 1 is a large shift.", ""]
    uci_by_class = None
    if dataset_available():
        test = load_split("test")
        ux = feat.extract_batch(test.acc, test.gyro)
        uci_by_class = {c: ux[test.activities == c] for c in CLASSES}
        lines.append("Reference: UCI HAR test windows of the same class (waist).")
    else:
        lines.append("Reference: UCI training mean and scale stored in model v1 (all classes together); UCI raw data not found.")
    idx = [names.index(f) for f in SHIFT_FEATURES]
    lines += ["", "| class | windows | " + " | ".join(SHIFT_FEATURES) + " |", "| --- | ---: |" + " ---: |" * len(idx)]
    for c in CLASSES:
        m = pocket & (t["activity"].to_numpy() == c)
        if not m.any():
            continue
        px = x[m][:, idx]
        if uci_by_class is not None:
            ref = uci_by_class[c][:, idx]
            d = (np.nanmean(px, axis=0) - ref.mean(axis=0)) / np.where(ref.std(axis=0) > 1e-9, ref.std(axis=0), 1.0)
        else:
            d = (np.nanmean(px, axis=0) - mean[idx]) / scale[idx]
        lines.append(f"| {c} | {int(m.sum())} | " + " | ".join("–" if np.isnan(v) else f"{v:+.1f}" for v in d) + " |")
    return lines


def butter_lowpass(x: np.ndarray, fc: float = 0.3, fs: float = FS) -> np.ndarray:
    """Causal 2nd-order Butterworth low-pass (bilinear transform, RBJ biquad, Q = 1/√2), per column."""
    w0 = 2 * np.pi * fc / fs
    alpha = np.sin(w0) / (2 * (1 / np.sqrt(2)))
    cos = np.cos(w0)
    b = np.array([(1 - cos) / 2, 1 - cos, (1 - cos) / 2])
    a = np.array([1 + alpha, -2 * cos, 1 - alpha])
    b, a = b / a[0], a / a[0]
    y = np.zeros_like(x)
    x1 = x2 = y1 = y2 = x[0]
    for i in range(len(x)):
        y[i] = b[0] * x[i] + b[1] * x1 + b[2] * x2 - a[1] * y1 - a[2] * y2
        x2, x1, y2, y1 = x1, x[i], y1, y[i]
    return y


def ema_lowpass(x: np.ndarray, tau: float = 0.5, fs: float = FS) -> np.ndarray:
    k = 1 - np.exp(-1 / (tau * fs))
    y = np.empty_like(x)
    y[0] = x[0]
    for i in range(1, len(x)):
        y[i] = y[i - 1] + k * (x[i] - y[i - 1])
    return y


def stateful_gravity_features(sessions: list[Session], filt) -> pd.DataFrame:
    """Gravity from a stateful filter on each continuous run, sampled at the window end: unit vector, pitch, roll."""
    out = []
    for s in sessions:
        df = s.df
        acc = df[["acc_x", "acc_y", "acc_z"]].to_numpy()
        ts = df["timestamp"].to_numpy()
        breaks = np.flatnonzero(np.diff(ts) > 30) + 1
        g = np.empty_like(acc)
        for b, e in zip(np.r_[0, breaks], np.r_[breaks, len(df)]):
            g[b:e] = filt(acc[b:e])
        w = to_windows(df)
        index = pd.Index(ts)
        ends = index.get_indexer(w.start + (feat.WINDOW - 1) * 20)
        gv = g[ends]
        unit = gv / np.linalg.norm(gv, axis=1, keepdims=True)
        out.append(pd.DataFrame({
            "session": s.name, "start": w.start, "fg_x": unit[:, 0], "fg_y": unit[:, 1], "fg_z": unit[:, 2],
            "f_pitch": np.arctan2(-gv[:, 0], np.hypot(gv[:, 1], gv[:, 2])), "f_roll": np.arctan2(gv[:, 1], gv[:, 2]),
        }))
    return pd.concat(out, ignore_index=True) if out else pd.DataFrame()


def stateful_gravity_section(sessions: list[Session], t: pd.DataFrame, x: np.ndarray) -> list[str]:
    names = feat.FEATURE_NAMES["full"]
    mask = (t["location"] == "POCKET").to_numpy() & t["activity"].isin(["SITTING", "STANDING"]).to_numpy()
    group_key = "subject" if t.loc[mask, "subject"].nunique() >= 2 else "session"
    groups = t.loc[mask, group_key].to_numpy()
    if len(np.unique(groups)) < 2:
        return ["Needs at least two sessions with pocket sitting and standing — not enough data yet."]
    y = (t.loc[mask, "activity"] == "SITTING").to_numpy()
    v1_grav = x[mask][:, [names.index(f) for f in ["grav_x", "grav_y", "grav_z", "pitch", "roll"]]]
    v1_all = x[mask][:, :len(feat.ACC_FEATURES)]
    keyed = t.loc[mask, ["session", "start"]].reset_index(drop=True)
    variants = {"v1 window-mean gravity (5)": v1_grav, "v1 all acc features (38)": v1_all}
    for label, filt in [("Butterworth 0.3 Hz", butter_lowpass), ("EMA τ = 0.5 s", ema_lowpass)]:
        f = keyed.merge(stateful_gravity_features(sessions, filt), on=["session", "start"], how="left")[["fg_x", "fg_y", "fg_z", "f_pitch", "f_roll"]].to_numpy()
        variants[f"stateful gravity, {label} (5)"] = f
        variants[f"v1 acc + stateful gravity {label} (43)"] = np.hstack([v1_all, f])
    lines = [f"Sitting vs standing, pocket windows only, logistic regression trained and tested leave-one-{group_key}-out "
             f"({len(np.unique(groups))} groups, {int(mask.sum())} windows). Sitting F1 per held-out {group_key}:", "",
             "| features | mean sitting F1 | " + " | ".join(str(g) for g in np.unique(groups)) + " |",
             "| --- | ---: |" + " ---: |" * len(np.unique(groups))]
    for label, xv in variants.items():
        f1s = []
        for g in np.unique(groups):
            train, test = groups != g, groups == g
            if len(np.unique(y[train])) < 2 or not y[test].any():
                f1s.append(np.nan)
                continue
            clf = make_pipeline(StandardScaler(), LogisticRegression(max_iter=5000)).fit(np.nan_to_num(xv[train]), y[train])
            f1s.append(f1_score(y[test], clf.predict(np.nan_to_num(xv[test])), zero_division=0))
        lines.append(f"| {label} | {pct(np.nanmean(f1s) if not all(np.isnan(f1s)) else np.nan)} | " + " | ".join(pct(v) for v in f1s) + " |")
    lines += ["", "Decision rule: adopt spec v2 only if sitting F1 improves by ≥ 0.03 consistently across "
              "people and sessions without more than ~2 s extra latency."]
    return lines


INVARIANT = ["acc_mag_std", "acc_mag_iqr", "dyn_mag_mean", "dyn_mag_std", "dyn_mag_max", "jerk_mag_mean", "jerk_mag_std",
             "fft_dom_freq", "fft_dom_ratio", "fft_band1", "fft_band2", "fft_band3", "fft_band4", "fft_band5", "fft_entropy",
             "fft_log_power", "mag_cross_rate", "gyro_mag_mean", "gyro_mag_std", "gyro_mag_max", "gyro_mag_p90"]


def inclination(x: np.ndarray, axis: str = "grav_y") -> np.ndarray:
    """|cos| of the angle between one device axis and the vertical (window-mean gravity) — in a front trouser pocket the
    long axis (y) follows the thigh: about 1 standing, about 0 sitting, whichever way round the phone is."""
    names = feat.FEATURE_NAMES["full"]
    g = x[:, [names.index(a) for a in ("grav_x", "grav_y", "grav_z")]]
    return np.abs(x[:, names.index(axis)]) / np.maximum(np.linalg.norm(g, axis=1), 1e-9)


def _loso(xv: np.ndarray, y: np.ndarray, groups: np.ndarray, metric) -> list[float]:
    out = []
    for g in np.unique(groups):
        train, test = groups != g, groups == g
        if len(np.unique(y[train])) < 2:
            out.append(np.nan)
            continue
        clf = make_pipeline(StandardScaler(), LogisticRegression(max_iter=5000)).fit(np.nan_to_num(xv[train]), y[train])
        out.append(metric(y[test], clf.predict(np.nan_to_num(xv[test]))))
    return out


def invariant_section(t: pd.DataFrame, x: np.ndarray) -> list[str]:
    names = feat.FEATURE_NAMES["full"]
    pocket = (t["location"] == "POCKET").to_numpy() & t["activity"].notna().to_numpy()
    subjects = np.unique(t.loc[pocket, "subject"])
    if len(subjects) < 2:
        return ["Needs pocket recordings of at least two people."]
    sit_f1 = lambda a, b: f1_score(a, b, zero_division=0)  # noqa: E731
    lines = ["Quick experiment: features that do not depend on how the phone sits in the pocket. Every "
             "model is trained on one person and tested on the other (leave-one-subject-out); P1 wore the phone top "
             "down, P2 top up and, in sweatpants, turned by 90° about its long axis on the sofa and in the sit–stand "
             "series. Nothing here replaces model v1 in the app.", "",
             "### Sitting vs standing", "",
             "| features | " + " | ".join(f"sitting F1, {s} held out" for s in subjects) + " |",
             "| --- |" + " ---: |" * len(subjects)]
    m = pocket & t["activity"].isin(["SITTING", "STANDING"]).to_numpy()
    y = (t.loc[m, "activity"] == "SITTING").to_numpy()
    groups = t.loc[m, "subject"].to_numpy()
    v1 = [sit_f1(y[groups == s], (t.loc[m, "smooth_posture"] == "SEDENTARY").to_numpy()[groups == s]) for s in subjects]
    lines.append("| model v1 in the app (smoothed; SEDENTARY = sitting) | " + " | ".join(pct(v) for v in v1) + " |")
    grav5 = x[m][:, [names.index(f) for f in ["grav_x", "grav_y", "grav_z", "pitch", "roll"]]]
    lines.append("| gravity direction, 5 features (logistic regression) | " + " | ".join(pct(v) for v in _loso(grav5, y, groups, sit_f1)) + " |")
    incl = inclination(x[m])
    lines.append("| inclination of the long axis, 1 feature (logistic regression) | " + " | ".join(pct(v) for v in _loso(incl[:, None], y, groups, sit_f1)) + " |")
    rule = incl < 0.5
    lines.append("| fixed rule: long axis more than 60° from vertical = sitting (no training) | "
                 + " | ".join(pct(sit_f1(y[groups == s], rule[groups == s])) for s in subjects) + " |")
    per = pd.DataFrame({"subject": groups, "sitting": y, "incl": incl})
    lines += ["", "Inclination |cos| of the long axis (median): " + "; ".join(
        f"{s} sitting {g[g.sitting].incl.median():.2f}, standing {g[~g.sitting].incl.median():.2f}" for s, g in per.groupby("subject")) + "."]
    if dataset_available():
        tr, te = load_split("train"), load_split("test")
        xtr, xte = feat.extract_batch(tr.acc, tr.gyro), feat.extract_batch(te.acc, te.gyro)
        mtr, mte = np.isin(tr.activities, ["SITTING", "STANDING"]), np.isin(te.activities, ["SITTING", "STANDING"])
        ytr, yte = tr.activities[mtr] == "SITTING", te.activities[mte] == "SITTING"
        cols = [names.index(f) for f in ["grav_x", "grav_y", "grav_z", "pitch", "roll"]]
        clf = make_pipeline(StandardScaler(), LogisticRegression(max_iter=5000)).fit(xtr[mtr][:, cols], ytr)
        best_axis = max(("grav_x", "grav_y", "grav_z"), key=lambda a: abs(np.median(inclination(xte[mte], a)[yte]) - np.median(inclination(xte[mte], a)[~yte])))
        it = inclination(xte[mte], best_axis)
        lines += ["", "For comparison, the waist (UCI HAR, train on 21 people, test on 9): gravity direction, 5 features: sitting F1 "
                  f"**{pct(f1_score(yte, clf.predict(xte[mte][:, cols])))}**; the most different axis ({best_axis}) has |cos| "
                  f"{np.median(it[yte]):.2f} sitting vs {np.median(it[~yte]):.2f} standing — at the waist the trunk stays upright in both, "
                  "in the pocket the thigh turns by about 90°."]

    lines += ["", "### Posture (what the app uses: SEDENTARY, STANDING, ACTIVE)", "",
              "| features | " + " | ".join(f"posture accuracy, {s} held out" for s in subjects) + " |",
              "| --- |" + " ---: |" * len(subjects)]
    post = t.loc[pocket, "activity"].map(POSTURE_BY_CLASS).to_numpy()
    g2 = t.loc[pocket, "subject"].to_numpy()
    acc = lambda a, b: float(np.mean(a == b))  # noqa: E731
    lines.append("| model v1 in the app (smoothed) | " + " | ".join(pct(acc(post[g2 == s], t.loc[pocket, "smooth_posture"].to_numpy()[g2 == s])) for s in subjects) + " |")
    inv = x[pocket][:, [names.index(f) for f in INVARIANT]]
    xi = np.hstack([inv, inclination(x[pocket])[:, None]])
    lines.append(f"| {len(INVARIANT)} orientation-free v1 features + inclination of the long axis (logistic regression) | "
                 + " | ".join(pct(v) for v in _loso(xi, post, g2, acc)) + " |")
    lines += ["", "Lying and sitting look the same in a front pocket (the thigh is horizontal in both); both are SEDENTARY, "
              "so the app does not need to tell them apart. Walking and the stairs differ in rhythm and intensity, which the "
              "magnitude features see in any orientation."]
    return lines


def step_section(sessions: list[Session]) -> list[str]:
    lines = ["| recording | phone | step | location | counted by the person | hardware step counter | error | software detection | error |",
             "| --- | --- | --- | --- | ---: | ---: | ---: | ---: | ---: |"]
    latency_lines = []
    any_count = False
    intervals = []
    for s in sessions:
        segs = segment_table(s.meta)
        if segs.empty:
            continue
        df = s.df
        for seg_no, seg in segs.iterrows():
            rows = df[df["segment"] == seg_no]
            if rows.empty or rows["step_counter"].isna().all():
                continue
            sc = rows["step_counter"].dropna().astype("int64").to_numpy()
            ts = rows.loc[rows["step_counter"].notna(), "timestamp"].to_numpy()
            changes = np.flatnonzero(np.diff(sc) != 0) + 1
            count = seg.get("countSteps")
            count = None if count is None or pd.isna(count) else int(count)
            if count and seg["status"] in ("COMPLETED", "STOPPED"):
                any_count = True
                counted = int(sc[-1] - sc[0])
                err = counted - count
                software = len(detect_steps(rows[["acc_x", "acc_y", "acc_z"]].to_numpy()))
                serr = software - count
                phone = (s.meta.get("device") or {}).get("model", "?")
                lines.append(f"| {s.name} | {phone} | {seg['stepId']} | {seg['location']} | {count} | {counted} | {err:+d} ({100 * err / count:+.0f} %) | "
                             f"{software} | {serr:+d} ({100 * serr / count:+.0f} %) |")
            walking = (seg.get("activity") in ("WALKING", "WALKING_UPSTAIRS", "WALKING_DOWNSTAIRS") or count) and seg.get("location") != "DESK"
            if walking and seg["status"] in ("COMPLETED", "STOPPED"):
                first = (ts[changes[0]] - ts[0]) / 1000 if len(changes) else None
                latency_lines.append(f"| {s.name} | {seg['stepId']} | {first:.1f} s |" if first is not None else f"| {s.name} | {seg['stepId']} | no update |")
                intervals += list(np.diff(ts[changes]) / 1000)
    if not any_count:
        lines = ["No completed \"count 100 steps\" segments."]
    out = ["Hardware step counter (`TYPE_STEP_COUNTER`) and the app's software step detection (`ml/stillalive_ml/steps.py`, "
           "run on the segment's 50 Hz acceleration) over the segments in which the person counted 100 steps. The "
           "CSV holds the counter value as the app knew it when the frames arrived; the segment follows a walking segment, so "
           "counter updates delivered late can move a few steps across the boundary.", ""] + lines
    out += ["", "Time from the start of a walking segment to the first counter update the app received "
            "(includes the counter's start-up filter and the delivery delay):", "",
            "| recording | step | first update after |", "| --- | --- | ---: |"] + (latency_lines or ["| – | – | – |"])
    if intervals:
        out += ["", f"Update interval while walking: median {np.median(intervals):.1f} s, 90th percentile {np.percentile(intervals, 90):.1f} s."]
    return out


def write_report(path: Path, sessions: list[Session], t: pd.DataFrame, x: np.ndarray, model: dict, source: str) -> None:
    labelled = t[t["activity"].notna()]
    body = labelled[labelled["location"].isin(["POCKET", "HAND"])]
    pocket = labelled[labelled["location"] == "POCKET"]
    ref = uci_reference(model)
    minutes = {s.name: (s.df["timestamp"].iloc[-1] - s.df["timestamp"].iloc[0]) / 60000 for s in sessions}
    usable = {s.name: int(usable_mask(s.df).sum()) for s in sessions}
    lines = [
        "# Activity model v1 on our own recordings",
        "",
        f"Generated by `ml/evaluate_recordings.py` on {datetime.now(timezone.utc).strftime('%Y-%m-%d %H:%M UTC')} from {source}. "
        "Pipeline: the Python reference of the app (windows 128 / hop 64 → features v1 → logistic regression v1 → HMM smoother "
        "per recording). Labels only from frames outside transitions in COMPLETED/STOPPED segments; windows need one pure label.",
        "",
        "## Data",
        "",
        "| recording | person | orientation | pocket | trousers | minutes | usable frames | windows | labelled |",
        "| --- | --- | --- | --- | --- | ---: | ---: | ---: | ---: |",
    ]
    for s in sessions:
        md = s.meta.get("metadata") or {}
        tw = t[t["session"] == s.name]
        lines.append(f"| {s.name} | {md.get('subject', '?')} | {md.get('screenFacing', '?')}_{md.get('phoneTop', '?')} | {md.get('pocketSide', '?')} | "
                     f"{md.get('trousers') or '?'} | {minutes[s.name]:.1f} | {usable[s.name]} | {len(tw)} | {int(tw['activity'].notna().sum())} |")
    lines += ["", "## Overall (phone on the body: pocket and hand)", ""] + score_table(body, None, "set")
    lines += ["", "## By phone location", "", "The desk has its own section: there the phone cannot see the person.", ""] + score_table(body, "location", "location")
    lines += ["", "## By orientation in the pocket", ""] + score_table(pocket, "orientation", "orientation")
    lines += ["", "## By person", ""] + score_table(pocket, "subject", "person")
    lines += ["", "## By recording (session)", ""] + score_table(pocket, "session", "session")
    lines += ["", "## Per class (pocket, smoothed)", ""] + per_class(pocket, "smooth")
    lines += ["", "## Confusion matrix (pocket, raw windows)", ""] + confusion(pocket, "raw")
    lines += ["", "## Confusion matrix (pocket, smoothed)", ""] + confusion(pocket, "smooth")
    lines += ["", "## Phone on the desk", ""] + desk_section(t, x, sessions) + desk_by_session(t, x)
    p = scores(pocket, "raw")
    lines += ["", "## Comparison with UCI HAR (waist)", "",
              "| data | accuracy (raw windows) | sitting F1 | posture accuracy |", "| --- | ---: | ---: | ---: |",
              f"| UCI HAR test, 9 unseen people, waist (model v1 report) | {pct(ref['accuracy'])} | {pct(ref['sit_f1'])} | {pct(ref['posture'])} |",
              f"| our pocket recordings | {pct(p['acc'])} | {pct(p['sit_f1'])} | {pct(scores(pocket, 'smooth')['posture'])} (smoothed) |",
              "", "### Feature distribution shift", ""] + feature_shift(t, x, model)
    lines += ["", "## Orientation-free features (quick experiment)", ""] + invariant_section(t, x)
    lines += ["", "## Gravity from a stateful low-pass filter", ""] + stateful_gravity_section(sessions, t, x)
    lines += ["", "## Step counting", ""] + step_section(sessions)
    lines += ["", "## Notes", "",
              "- Splits: the model is the app's v1 (trained on UCI only); the quick experiments above hold out whole people or sessions.",
              "- Windows that straddle a label change, skipped and aborted segments are not counted; they stay in the files for later work.",
              ""]
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("\n".join(lines), encoding="utf-8")


def evaluate(paths: list[Path], report: Path, source: str) -> pd.DataFrame:
    model = json.loads(MODEL_FILE.read_text(encoding="utf-8"))
    sessions = load_sessions(paths)
    t, x = window_table(sessions, model)
    if t.empty:
        raise SystemExit("no windows in the recordings")
    write_report(report, sessions, t, x, model, source)
    return t


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Evaluate activity model v1 on our own recordings")
    parser.add_argument("--data", type=Path, default=DATA_DIR, help="directory with rec-*.csv (searched recursively)")
    parser.add_argument("--report", type=Path, default=None)
    parser.add_argument("--fixture", action="store_true", help="evaluate the synthetic fixture instead of real data")
    args = parser.parse_args(argv)
    if args.fixture:
        with tempfile.TemporaryDirectory() as tmp:
            paths = fixture_set(tmp)
            report = args.report or FIXTURE_REPORT
            t = evaluate(paths, report, "the **synthetic fixture** (`stillalive_ml/fixtures.py`) — the numbers mean nothing")
    else:
        paths = find_recordings(args.data)
        if not paths:
            raise SystemExit(f"no recordings below {args.data} — pull them with tools/device/pull_recordings.py, or use --fixture")
        report = args.report or REPORT
        t = evaluate(paths, report, f"{len(paths)} recording(s) below `{args.data.relative_to(REPO_ROOT) if args.data.is_relative_to(REPO_ROOT) else args.data}`")
    print(f"{len(t)} windows ({int(t['activity'].notna().sum())} labelled) → {report}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
