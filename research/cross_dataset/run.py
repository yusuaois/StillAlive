"""Runs every experiment of PLAN.md and writes `results/per_person.csv`, `results/summary.json` and the per-window
predictions (`out/predictions.pkl`). Then `report.py` writes the report.

Usage (from the repository root; own recordings and UCI HAR are found through the environment or the options):

    STILLALIVE_OWN_DIR=<own recordings> STILLALIVE_UCI_DIR=<UCI HAR> ml/.venv/Scripts/python research/cross_dataset/run.py
"""
from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import pickle
import sys
import time
from pathlib import Path
from types import SimpleNamespace

import numpy as np
import pandas as pd

sys.path.insert(0, str(Path(__file__).resolve().parent))
from xds import data, methods, paths, stats  # noqa: E402
from xds.metrics import METRICS, confusion, person_metrics  # noqa: E402

paths.use_reference_implementation()
import train_v2  # noqa: E402

EXTERNAL = ("MotionSense", "RealWorld")
THRESHOLDS = tuple(round(0.30 + 0.05 * k, 2) for k in range(9))
PRIMARY = [("v2", "v1"), ("v2_cal", "v2"), ("v2", "in_gb")]
T0 = time.time()


def log(*msg) -> None:
    line = f"[{time.time() - T0:7.1f} s] " + " ".join(str(m) for m in msg)
    print(line, flush=True)
    with (paths.OUT_DIR / "run.log").open("a", encoding="utf-8") as f:
        f.write(line + "\n")


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def to_json(o):
    if isinstance(o, np.bool_):
        return bool(o)
    if isinstance(o, np.integer):
        return int(o)
    if isinstance(o, np.floating):
        return float(o)
    if isinstance(o, np.ndarray):
        return o.tolist()
    raise TypeError(type(o))


# ---------------------------------------------------------------------------------------------------- helpers

def uci_for_train_v2(uci: data.Windows) -> list:
    """UCI windows in the structure `train_v2.build_training` expects: [(split, spec-v2 features)]."""
    out = []
    for split in ("train", "test"):
        m = (uci.meta["split"] == split).to_numpy()
        subjects = np.array([int(p[3:]) for p in uci.meta.loc[m, "person"]])
        out.append((SimpleNamespace(name=split, activities=uci.meta.loc[m, "activity"].to_numpy(), subjects=subjects),
                    uci.f2[m]))
    return out


def scored_runs(w: data.Windows, persons=None) -> list[np.ndarray]:
    mask = w.meta["scored"].to_numpy()
    if persons is not None:
        mask = mask & w.meta["person"].isin(persons).to_numpy()
    return w.runs(mask)


def stack(ws: list[data.Windows], kind: str, exclude: set[str] = frozenset()):
    """Training arrays over several datasets: features, labels, groups (people)."""
    xs, ys, gs = [], [], []
    for w in ws:
        rows = methods.training_rows(w)
        keep = ~np.isin(w.meta["person"].to_numpy()[rows], list(exclude))
        rows = rows[keep]
        x = w.f2 if kind == "two_stage" else methods.direct_features(w, "lr")
        xs.append(x[rows])
        ys.append(w.meta["activity"].to_numpy()[rows])
        gs.append(w.meta["person"].to_numpy()[rows])
    return np.vstack(xs), np.concatenate(ys), np.concatenate(gs)


def proximity_of(w: data.Windows) -> str:
    return "recorded" if w.dataset == "Own" else "near"


# ---------------------------------------------------------------------------------------------------- experiments

def external_methods(w: data.Windows, v1: dict, v2: dict, m_uci: dict) -> tuple[dict, dict]:
    runs = scored_runs(w)
    P, cal = {}, {}
    log(w.dataset, "v1 / v2 / v2_uci")
    P["v1"] = methods.recognize_v1(w, runs, v1)
    P["v2"] = methods.recognize(w, runs, v2, 0.5)
    P["v2_uci"] = methods.recognize(w, runs, m_uci, 0.5)
    log(w.dataset, "calibration and reference variant")
    thr, ref_thr = {}, {}
    incl = w.f2[:, methods.INCL].copy()
    for p in w.persons():
        c = methods.calibrate_person(w, p, v2)
        r, cref = methods.reference_inclination(w, p, v2)
        thr[p] = c.threshold
        mine = (w.meta["person"] == p).to_numpy()
        if r.ok:
            incl[mine] = cref[mine]
            ref_thr[p] = r.threshold
        else:
            ref_thr[p] = 0.5
        cal[p] = {"v2": c.result, "ref": r.result}
    P["v2_cal"] = methods.recognize(w, runs, v2, thr)
    P["ref_cal"] = methods.recognize(w, runs, v2, ref_thr, incl=incl)
    log(w.dataset, "sensitivity")
    for t in THRESHOLDS:
        P[f"v2_t{t:.2f}"] = P["v2"] if t == 0.5 else methods.recognize(w, runs, v2, t)
    P["v2_prox_unknown"] = methods.recognize(w, runs, v2, 0.5, proximity="unknown")
    P["v2_no_smoother"] = methods.recognize(w, runs, v2, 0.5, smoother=False)
    P["v2_acc_only"] = methods.recognize(w, runs, v2, 0.5, acc_only=True)
    log(w.dataset, "in-dataset references (leave one person out)")
    for kind in ("lr", "gb"):
        out = np.full(len(w), "", dtype=object)
        xk = methods.direct_features(w, kind)
        for p in w.persons():
            rows = methods.training_rows(w)
            rows = rows[w.meta["person"].to_numpy()[rows] != p]
            assert p not in set(w.meta["person"].to_numpy()[rows])
            clf = methods.fit_direct(xk[rows], w.meta["activity"].to_numpy()[rows], w.meta["person"].to_numpy()[rows], kind)
            pred = methods.recognize_direct(w, scored_runs(w, [p]), clf, xk)
            mine = (w.meta["person"] == p).to_numpy()
            out[mine] = pred[mine]
        P[f"in_{kind}"] = out
        log(w.dataset, f"in_{kind} done")
    return P, cal


def own_methods(w: data.Windows, sessions: list, uci_tv2: list, v1: dict, own_dir: Path) -> tuple[dict, dict, dict]:
    """P1/P2: leave-one-person-out v2 models exactly as `ml/train_v2.py`."""
    import evaluate_recordings as ev
    from stillalive_ml.recording import find_recordings

    P = {k: np.full(len(w), "", dtype=object) for k in
         ["v1", "v2", "v2_uci", "v2_cal", "ref_cal", "v2_no_smoother", "v2_acc_only"] + [f"v2_t{t:.2f}" for t in THRESHOLDS]}
    cal, models = {}, {}
    files = {p.stem: p for p in find_recordings(own_dir)}
    subjects = sorted({s.subject for s in sessions})
    m_uci = train_v2.make_model(train_v2.build_training(uci_tv2, sessions, set()))
    for held in subjects:
        others = set(subjects) - {held}
        m_both = train_v2.make_model(train_v2.build_training(uci_tv2, sessions, others))
        models[held] = m_both
        runs = scored_runs(w, [held])
        mine = (w.meta["person"] == held).to_numpy()
        c = methods.calibrate_person(w, held, m_both)
        r, cref = methods.reference_inclination(w, held, m_both)
        incl = w.f2[:, methods.INCL].copy()
        if r.ok:
            incl[mine] = cref[mine]
        cal[held] = {"v2": c.result, "ref": r.result}
        runs_out = {
            "v2": methods.recognize(w, runs, m_both, 0.5, proximity="recorded"),
            "v2_uci": methods.recognize(w, runs, m_uci, 0.5, proximity="recorded"),
            "v2_cal": methods.recognize(w, runs, m_both, c.threshold, proximity="recorded"),
            "ref_cal": methods.recognize(w, runs, m_both, r.threshold if r.ok else 0.5, proximity="recorded", incl=incl),
            "v2_no_smoother": methods.recognize(w, runs, m_both, 0.5, smoother=False),
            "v2_acc_only": methods.recognize(w, runs, m_both, 0.5, proximity="recorded", acc_only=True),
        }
        for t in THRESHOLDS:
            runs_out[f"v2_t{t:.2f}"] = runs_out["v2"] if t == 0.5 else methods.recognize(w, runs, m_both, t, proximity="recorded")
        for k, v in runs_out.items():
            P[k][mine] = v[mine]
        # v1 as in train_v2.v1_postures: spec v1, smoother over the whole session
        for name in w.meta.loc[mine & w.meta["pocket_protocol"].to_numpy(), "session"].unique():
            t, _ = ev.window_table(ev.load_sessions([files[name]]), v1)
            by_start = dict(zip(t["start"].to_numpy(), t["smooth_posture"].to_numpy()))
            sel = mine & (w.meta["session"] == name).to_numpy()
            P["v1"][sel] = [by_start.get(int(s), "UNKNOWN") for s in w.meta.loc[sel, "start_ms"]]
    return P, cal, {"m_uci": m_uci, **models}


def matrix(ds: dict, own_models: dict, preds: dict) -> tuple[dict, dict]:
    """Cross-dataset matrix (PLAN.md 3.1): {design: {source: {target: predictions}}} and the global thresholds. The
    direct design within an external dataset is the `in_lr` recipe, so those cells reuse its predictions."""
    sources = ["UCI", "MotionSense", "RealWorld", "Own", "others"]
    targets = ["MotionSense", "RealWorld", "Own"]
    out = {d: {s: {} for s in sources} for d in ("direct", "two_stage")}
    for design in ("direct", "two_stage"):
        for source in sources:
            for target in targets:
                tw = ds[target]
                if design == "direct" and source == target and target in EXTERNAL:
                    out[design][source][target] = preds[target]["in_lr"]
                    log("matrix", design, source, "->", target, "(= in_lr)")
                    continue
                pred = np.full(len(tw), "", dtype=object)
                if source == target:      # leave one person out within the dataset
                    groups = [[p] for p in tw.persons()]
                    train_sets = lambda p: ([tw], set(p))  # noqa: E731
                else:
                    groups = [tw.persons()]
                    names = [n for n in ("UCI", "MotionSense", "RealWorld", "Own") if n != target] if source == "others" else [source]
                    train_sets = lambda p, names=names: ([ds[n] for n in names], set())  # noqa: E731
                for held in groups:
                    sets, excl = train_sets(held)
                    x, y, g = stack(sets, design, excl)
                    assert not set(held) & set(g), "training and test people overlap"
                    runs = scored_runs(tw, held)
                    if design == "direct":
                        clf = methods.fit_direct(x, y, g, "lr")
                        p = methods.recognize_direct(tw, runs, clf, methods.direct_features(tw, "lr"))
                    else:
                        model = methods.fit_two_stage(x, y, g)
                        p = methods.recognize(tw, runs, model, 0.5, proximity=proximity_of(tw))
                    sel = tw.meta["person"].isin(held).to_numpy()
                    pred[sel] = p[sel]
                out[design][source][target] = pred
                log("matrix", design, source, "->", target)
    thresholds = {s: methods.global_threshold(ds[s]) for s in ("MotionSense", "RealWorld", "Own")}
    applied = {}
    for s, thr in thresholds.items():
        for target in targets:
            tw = ds[target]
            if target == "Own":
                pred = np.full(len(tw), "", dtype=object)
                for p in tw.persons():
                    q = methods.recognize(tw, scored_runs(tw, [p]), own_models[p], thr, proximity="recorded")
                    sel = (tw.meta["person"] == p).to_numpy()
                    pred[sel] = q[sel]
            else:
                pred = methods.recognize(tw, scored_runs(tw), methods.load_shipped("activity_v2"), thr)
            applied[f"{s}->{target}"] = pred
    return out, {"thresholds": thresholds, "applied": applied}


# ---------------------------------------------------------------------------------------------------- scoring

def per_person(w: data.Windows, preds: dict) -> pd.DataFrame:
    m = w.meta
    scored = m["scored"].to_numpy()
    rows = []
    for method, pred in preds.items():
        for p in w.persons():
            sel = scored & (m["person"] == p).to_numpy()
            if not sel.any():
                continue
            assert not np.any(m["calib"].to_numpy()[sel] != ""), "calibration windows must not be scored"
            rows.append({"dataset": w.dataset, "person": p, "method": method,
                         **person_metrics(m["activity"].to_numpy()[sel], pred[sel])})
    return pd.DataFrame(rows)


def oracle(w: data.Windows, cal: dict) -> pd.DataFrame:
    """Per-person optimal threshold interval of the window-level rule incl_long < t (uses test labels)."""
    grid = np.round(np.arange(0.01, 1.0, 0.01), 2)
    m = w.meta
    rows = []
    for p in w.persons():
        sel = m["scored"].to_numpy() & (m["person"] == p).to_numpy()
        act = m["activity"].to_numpy()[sel]
        incl = w.f2[sel, methods.INCL]
        sit, stand = incl[act == "SITTING"], incl[act == "STANDING"]
        if len(sit) == 0 or len(stand) == 0:
            continue
        bal = np.array([(np.mean(sit < t) + np.mean(stand >= t)) / 2 for t in grid])
        best = grid[bal >= bal.max() - 1e-12]
        c = cal.get(p, {}).get("v2", {})
        rows.append({"dataset": w.dataset, "person": p, "best_bal_acc": float(bal.max()), "lo": float(best.min()),
                     "hi": float(best.max()), "mid": float((best.min() + best.max()) / 2),
                     "contains_05": bool(best.min() <= 0.5 <= best.max()),
                     "cal_ok": bool(c.get("ok", False)), "cal_threshold": c.get("sitThreshold", np.nan),
                     "contains_cal": bool(c.get("ok", False) and best.min() <= c["sitThreshold"] <= best.max()),
                     "sit_median": float(np.median(sit)), "stand_median": float(np.median(stand)),
                     "acc_at_05": float(bal[np.argmin(np.abs(grid - 0.5))])})
    return pd.DataFrame(rows)


def descriptors(w: data.Windows, pred: np.ndarray) -> pd.DataFrame:
    """Failure-analysis descriptors per person (PLAN.md section 6)."""
    m = w.meta
    gy = w.f1[:, methods.GRAV[1]]
    gz = w.f1[:, methods.GRAV[2]]
    scored = m["scored"].to_numpy()
    act = m["activity"].to_numpy()
    rows = []
    run_pos = m.groupby("run").cumcount().to_numpy()
    for p in w.persons():
        mine = (m["person"] == p).to_numpy()
        st, si = scored & mine & (act == "STANDING"), scored & mine & (act == "SITTING")
        ok = scored & mine & (act != "RUNNING")
        truth = np.array([{"SITTING": "SEDENTARY", "LYING": "SEDENTARY", "STANDING": "STANDING"}.get(a, "ACTIVE") for a in act[ok]])
        err = truth != pred[ok]
        trials = m.loc[st, "trial"].to_numpy()
        tops = {t: float(np.median(gy[st & (m["trial"] == t).to_numpy()])) for t in np.unique(trials)}
        rows.append({
            "dataset": w.dataset, "person": p,
            "stand_incl": float(np.median(w.f2[st, methods.INCL])) if st.any() else np.nan,
            "sit_incl": float(np.median(w.f2[si, methods.INCL])) if si.any() else np.nan,
            "top": "up" if st.any() and np.median(gy[st]) > 0 else "down",
            "screen_sitting": "up" if si.any() and np.median(gz[si]) > 0 else "down",
            "standing_trials_top": {t: ("up" if v > 0 else "down") for t, v in tops.items()},
            "errors": int(err.sum()),
            "errors_first3": int(np.sum(err & (run_pos[ok] < 3))),
            "errors_by_class": {a: int(np.sum(err & (act[ok] == a))) for a in np.unique(act[ok])},
        })
    return pd.DataFrame(rows)


def summarise(pp: pd.DataFrame) -> dict:
    out = {}
    for (d, method), g in pp.groupby(["dataset", "method"]):
        out.setdefault(d, {})[method] = {k: stats.summary(g[k].to_numpy()) for k in METRICS}
    pooled = {}
    ext = pp[pp["dataset"].isin(EXTERNAL)]
    for method, g in ext.groupby("method"):
        if set(g["dataset"]) == set(EXTERNAL):
            pooled[method] = {}
            for k in METRICS:
                parts = [g.loc[g["dataset"] == d, k].to_numpy() for d in EXTERNAL]
                mean, lo, hi = stats.stratified_ci(parts)
                pooled[method][k] = {"mean": mean, "ci_low": lo, "ci_high": hi, "n": int(sum(len(x) for x in parts))}
    out["pooled_external"] = pooled
    return out


def paired(pp: pd.DataFrame, d: str, a: str, b: str, metric: str) -> dict:
    g = pp[pp["dataset"] == d].pivot(index="person", columns="method", values=metric)
    return stats.paired_test(g[a].to_numpy(), g[b].to_numpy())


def tests(pp: pd.DataFrame) -> dict:
    primary = {f"{d}: {a} vs {b}": paired(pp, d, a, b, "posture_acc") for d in EXTERNAL for a, b in PRIMARY}
    holm = stats.holm({k: v["p"] for k, v in primary.items()})
    for k in primary:
        primary[k].update(holm[k])
    exploratory = {}
    pairs = PRIMARY + [("v2", "in_lr"), ("v2_uci", "v2"), ("ref_cal", "v2_cal"), ("ref_cal", "v2")]
    for d in EXTERNAL:
        for a, b in pairs:
            for metric in ("posture_acc", "balanced_acc", "sitstand_f1", "stand_recall", "sit_recall", "walk_recall", "stairs_recall"):
                if (a, b) in PRIMARY and metric == "posture_acc":
                    continue
                exploratory[f"{d}: {a} vs {b} [{metric}]"] = paired(pp, d, a, b, metric)
    ext = pp[pp["dataset"].isin(EXTERNAL)].copy()
    ext["person"] = ext["dataset"] + ":" + ext["person"]
    ext["dataset"] = "pooled"
    for a, b in pairs:
        exploratory[f"pooled: {a} vs {b} [posture_acc]"] = paired(ext, "pooled", a, b, "posture_acc")
    return {"primary": primary, "exploratory": exploratory}


# ---------------------------------------------------------------------------------------------------- main

def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Cross-dataset validation (PLAN.md)")
    ap.add_argument("--external-dir", type=Path, default=paths.EXTERNAL_DIR)
    ap.add_argument("--own-dir", type=Path, default=paths.OWN_DIR)
    ap.add_argument("--uci-dir", type=Path, default=paths.UCI_DIR)
    ap.add_argument("--refresh", action="store_true", help="rebuild the window caches")
    args = ap.parse_args(argv)
    paths.OUT_DIR.mkdir(parents=True, exist_ok=True)
    paths.RESULTS_DIR.mkdir(parents=True, exist_ok=True)
    (paths.OUT_DIR / "run.log").write_text("", encoding="utf-8")

    log("loading windows")
    ds = {
        "MotionSense": data.cached("motionsense", lambda: data.load_motionsense(args.external_dir), args.refresh),
        "RealWorld": data.cached("realworld", lambda: data.load_realworld(args.external_dir), args.refresh),
        "Own": data.cached("own", lambda: data.load_own(args.own_dir), args.refresh),
        "UCI": data.cached("uci", lambda: data.load_uci(args.uci_dir), args.refresh),
    }
    for name, w in ds.items():
        log(name, len(w), "windows,", len(w.persons()), "people,", int(w.meta["scored"].sum()), "scored")
    v1, v2 = methods.load_shipped("activity_v1"), methods.load_shipped("activity_v2")
    shipped = {str(p.relative_to(paths.REPO)).replace("\\", "/"): sha256(p) for p in
               [paths.MODELS / "activity_v1.json", paths.MODELS / "activity_v2.json",
                *sorted((paths.REPO / "core" / "ml" / "src" / "test" / "resources").glob("golden*.json"))]}

    uci_tv2 = uci_for_train_v2(ds["UCI"])
    sessions = data.own_sessions(args.own_dir)
    log("own recordings (leave one person out)")
    preds, cals = {}, {}
    preds["Own"], cals["Own"], own_models = own_methods(ds["Own"], sessions, uci_tv2, v1, args.own_dir)
    del sessions
    m_uci = own_models["m_uci"]
    for name in EXTERNAL:
        preds[name], cals[name] = external_methods(ds[name], v1, v2, m_uci)

    log("cross-dataset matrix")
    mat, thr = matrix(ds, own_models, preds)

    log("scoring")
    pp = pd.concat([per_person(ds[d], preds[d]) for d in ("MotionSense", "RealWorld", "Own")], ignore_index=True)
    mat_pp = []
    for design, by_source in mat.items():
        for source, by_target in by_source.items():
            for target, pred in by_target.items():
                t = per_person(ds[target], {f"{design}:{source}": pred})
                mat_pp.append(t)
    mat_pp = pd.concat(mat_pp, ignore_index=True)
    thr_pp = pd.concat([per_person(ds[k.split("->")[1]], {f"thr:{k}": v}) for k, v in thr["applied"].items()], ignore_index=True)
    all_pp = pd.concat([pp, mat_pp, thr_pp], ignore_index=True)

    summary = {
        "generated": dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%d %H:%M UTC"),
        "shipped_files_sha256": shipped,
        "windows": {d: {"windows": len(ds[d]), "people": len(ds[d].persons()), "scored": int(ds[d].meta["scored"].sum()),
                        "scored_by_class": ds[d].meta.loc[ds[d].meta["scored"], "activity"].value_counts().to_dict()}
                    for d in ("MotionSense", "RealWorld", "Own")},
        "summaries": summarise(all_pp),
        "tests": tests(pp),
        "calibration": cals,
        "global_thresholds": thr["thresholds"],
        "oracle": pd.concat([oracle(ds[d], cals[d]) for d in ("MotionSense", "RealWorld", "Own")]).to_dict(orient="records"),
        "descriptors": pd.concat([descriptors(ds[d], preds[d]["v2"]) for d in ("MotionSense", "RealWorld", "Own")]).to_dict(orient="records"),
        "confusion": {d: {k: confusion(ds[d].meta.loc[ds[d].meta["scored"], "activity"].to_numpy(),
                                       preds[d][k][ds[d].meta["scored"].to_numpy()]) for k in ("v1", "v2", "v2_cal", "ref_cal", "in_gb") if k in preds[d]}
                      for d in ("MotionSense", "RealWorld", "Own")},
    }
    all_pp.to_csv(paths.RESULTS_DIR / "per_person.csv", index=False, float_format="%.6f")
    (paths.RESULTS_DIR / "summary.json").write_text(json.dumps(summary, indent=1, default=to_json) + "\n", encoding="utf-8")
    with (paths.OUT_DIR / "predictions.pkl").open("wb") as f:
        pickle.dump({"preds": preds, "matrix": mat, "thresholds": thr,
                     "meta": {d: ds[d].meta for d in ("MotionSense", "RealWorld", "Own")}}, f)
    log("wrote", paths.RESULTS_DIR / "per_person.csv", "and summary.json")
    return 0


if __name__ == "__main__":
    sys.exit(main())
