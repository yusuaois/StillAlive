"""Writes `ml/reports/cross_dataset.md` and its figures from `results/` (and `out/predictions.pkl`), as produced by
`run.py`. Every number in the report comes from those files.

Usage: ml/.venv/Scripts/python research/cross_dataset/report.py
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402
import numpy as np  # noqa: E402
import pandas as pd  # noqa: E402
from scipy import stats as sps  # noqa: E402

sys.path.insert(0, str(Path(__file__).resolve().parent))
from xds import paths  # noqa: E402

DATASETS = ("MotionSense", "RealWorld")
LABEL = {
    "v1": "v1 (UCI waist model)",
    "v2": "v2, threshold 0.5",
    "v2_uci": "v2, motion model from UCI only",
    "v2_cal": "v2 + personal calibration",
    "ref_cal": "reference direction (exploratory)",
    "in_lr": "in-dataset logistic regression",
    "in_gb": "in-dataset boosting",
}
MAIN = ["v1", "v2", "v2_uci", "v2_cal", "ref_cal", "in_lr", "in_gb"]
METRIC_LABEL = {
    "posture_acc": "posture accuracy", "balanced_acc": "balanced posture accuracy", "sitstand_f1": "sit/stand F1",
    "sit_f1": "sitting F1", "stand_f1": "standing F1", "sit_recall": "sitting recall", "stand_recall": "standing recall",
    "walk_recall": "walking recall", "stairs_recall": "stairs recall", "run_active": "running/jogging as active",
}
COLORS = {"MotionSense": "#257de0", "RealWorld": "#f47230", "Own": "#00b894"}
MARKERS = {"MotionSense": "o", "RealWorld": "s", "Own": "D"}
TEXT, MUTED, GRID = "#191919", "#666666", "#e7e7e7"
OWN_TROUSERS = {"P1": "jeans", "P2": "sweatpants"}  # recording metadata, as in ml/reports/activity_v2.md


def pct(v, digits=1) -> str:
    return "–" if v is None or (isinstance(v, float) and np.isnan(v)) else f"{100 * v:.{digits}f} %"


def pts(v) -> str:
    return "–" if v is None or np.isnan(v) else f"{100 * v:+.1f}"


def ci(s: dict) -> str:
    if s is None or np.isnan(s.get("mean", np.nan)):
        return "–"
    if s.get("ci_method") == "point" or s["ci_low"] == s["ci_high"]:
        return pct(s["mean"])
    return f"{pct(s['mean'])} [{100 * s['ci_low']:.1f}, {100 * s['ci_high']:.1f}]"


def p_fmt(p: float) -> str:
    return "< 0.001" if p < 0.001 else f"{p:.3f}"


class Data:
    def __init__(self):
        self.summary = json.loads((paths.RESULTS_DIR / "summary.json").read_text(encoding="utf-8"))
        self.pp = pd.read_csv(paths.RESULTS_DIR / "per_person.csv")
        self.S = self.summary["summaries"]

    def s(self, dataset, method, metric="posture_acc"):
        return self.S.get(dataset, {}).get(method, {}).get(metric)

    def person(self, dataset, method, metric="posture_acc") -> pd.Series:
        g = self.pp[(self.pp["dataset"] == dataset) & (self.pp["method"] == method)]
        return g.set_index("person")[metric]


# ---------------------------------------------------------------------------------------------------- figures

def style(ax):
    ax.spines[["top", "right"]].set_visible(False)
    ax.spines[["left", "bottom"]].set_color("#c2c2c2")
    ax.tick_params(colors=MUTED, labelsize=8)
    ax.yaxis.grid(True, color=GRID, lw=0.8)
    ax.set_axisbelow(True)


def fig_per_person(d: Data, path: Path):
    methods = ["v1", "v2", "v2_cal", "in_gb"]
    names = ["v1", "v2\n(0.5)", "v2 +\ncalibration", "in-dataset\nboosting"]
    fig, axes = plt.subplots(1, 2, figsize=(8, 3.6), dpi=150, sharey=True)
    for ax, ds in zip(axes, DATASETS):
        g = d.pp[(d.pp["dataset"] == ds) & d.pp["method"].isin(methods)].pivot(index="person", columns="method", values="posture_acc")[methods]
        x = np.arange(len(methods))
        for _, row in g.iterrows():
            ax.plot(x, 100 * row.to_numpy(), color="#c2c2c2", lw=0.7, zorder=1)
        jitter = np.linspace(-0.08, 0.08, len(g))
        for k, m in enumerate(methods):
            ax.scatter(np.full(len(g), x[k]) + jitter, 100 * g[m].to_numpy(), s=16, color=COLORS[ds], marker=MARKERS[ds],
                       edgecolor="white", linewidth=0.6, zorder=2)
            s = d.s(ds, m)
            ax.errorbar(x[k] + 0.22, 100 * s["mean"], yerr=[[100 * (s["mean"] - s["ci_low"])], [100 * (s["ci_high"] - s["mean"])]],
                        fmt="_", color=TEXT, markersize=10, lw=1.4, capsize=0, zorder=3)
            ax.text(x[k] + 0.3, 100 * s["mean"], f"{100 * s['mean']:.1f}", fontsize=7, color=TEXT, va="center")
        ax.set_xticks(x, names, fontsize=8, color=TEXT)
        ax.set_title(f"{ds} ({len(g)} people)", fontsize=9, color=TEXT, loc="left")
        ax.set_xlim(-0.4, len(methods) - 0.3)
        style(ax)
    axes[0].set_ylabel("posture accuracy per person (%)", fontsize=8, color=MUTED)
    axes[0].set_ylim(min(40, axes[0].get_ylim()[0]), 101)
    fig.suptitle("Posture accuracy per person; black bar = mean with 95 % bootstrap interval", fontsize=9, color=TEXT, x=0.01, ha="left")
    fig.tight_layout()
    fig.savefig(path, bbox_inches="tight")
    plt.close(fig)


def fig_thigh_angle(d: Data, path: Path):
    o = pd.DataFrame(d.summary["oracle"])
    fig, ax = plt.subplots(figsize=(5.2, 4.2), dpi=150)
    for ds in ("MotionSense", "RealWorld", "Own"):
        g = o[o["dataset"] == ds]
        ax.scatter(g["sit_median"], g["stand_median"], s=28, color=COLORS[ds], marker=MARKERS[ds], edgecolor="white",
                   linewidth=0.6, label=f"{ds} ({len(g)})", zorder=3)
    ax.axvline(0.5, color=MUTED, lw=0.8, ls="--")
    ax.axhline(0.5, color=MUTED, lw=0.8, ls="--")
    ax.text(0.51, 0.02, "threshold 0.5", fontsize=7, color=MUTED, transform=ax.get_xaxis_transform())
    offsets = {"MS07": (-16, 6), "RW01": (5, -11), "MS08": (-8, -12), "MS04": (-8, -12)}
    for _, r in o.iterrows():
        if r["stand_median"] < 0.6 or r["sit_median"] > 0.45:
            ax.annotate(r["person"], (r["sit_median"], r["stand_median"]), fontsize=7, color=TEXT,
                        xytext=offsets.get(r["person"], (4, -10)), textcoords="offset points")
    ax.set_xlim(0, 1)
    ax.set_ylim(0, 1.1)                       # headroom for labels above the points at |cos| ≈ 1
    ax.set_yticks(np.arange(0, 1.01, 0.2))
    ax.set_xlabel("median |cos| of the long axis while sitting", fontsize=8, color=MUTED)
    ax.set_ylabel("median |cos| while standing", fontsize=8, color=MUTED)
    ax.set_title("Thigh angle per person (scored windows)", fontsize=9, color=TEXT, loc="left")
    style(ax)
    ax.xaxis.grid(True, color=GRID, lw=0.8)
    ax.legend(frameon=False, fontsize=8, loc="lower right")
    fig.tight_layout()
    fig.savefig(path, bbox_inches="tight")
    plt.close(fig)


def fig_thresholds(d: Data, path: Path):
    thresholds = [round(0.30 + 0.05 * k, 2) for k in range(9)]
    fig, ax = plt.subplots(figsize=(5.6, 3.6), dpi=150)
    for ds in ("MotionSense", "RealWorld", "Own"):
        if ds == "Own":
            y = [d.person(ds, f"v2_t{t:.2f}").mean() for t in thresholds]
            lo = [d.person(ds, f"v2_t{t:.2f}").min() for t in thresholds]
        else:
            y = [d.s(ds, f"v2_t{t:.2f}")["mean"] for t in thresholds]
            lo = [d.s(ds, f"v2_t{t:.2f}")["min"] for t in thresholds]
        ax.plot(thresholds, 100 * np.array(y), color=COLORS[ds], marker=MARKERS[ds], lw=2, ms=5, label=f"{ds}: mean")
        ax.plot(thresholds, 100 * np.array(lo), color=COLORS[ds], lw=1, ls=":", label=f"{ds}: worst person")
    ax.axvline(0.5, color=MUTED, lw=0.8, ls="--")
    ax.set_xlabel("threshold on |cos| of the long axis", fontsize=8, color=MUTED)
    ax.set_ylabel("posture accuracy (%)", fontsize=8, color=MUTED)
    ax.set_title("Sensitivity to the fixed threshold (v2)", fontsize=9, color=TEXT, loc="left")
    style(ax)
    ax.set_ylim(45, 101)                      # room for the legend below the worst-person lines
    ax.legend(frameon=False, fontsize=7, ncol=2, loc="lower right")
    fig.tight_layout()
    fig.savefig(path, bbox_inches="tight")
    plt.close(fig)


def fig_matrix(d: Data, path: Path, rows: list, cols: list):
    fig, axes = plt.subplots(1, 2, figsize=(8, 3.2), dpi=150)
    cmap = matplotlib.colors.LinearSegmentedColormap.from_list("blue", ["#cce3fd", "#6aabf1", "#1b64be", "#0e3d7e"])
    for ax, design, title in zip(axes, ("direct", "two_stage"), ("Direct classifier (45 features)", "Two-stage (v2 design)")):
        m = np.array([[matrix_value(d, design, s, t) for t in cols] for s in rows])
        ax.imshow(100 * m, cmap=cmap, vmin=50, vmax=100, aspect="auto")
        for i in range(len(rows)):
            for j in range(len(cols)):
                v = m[i, j]
                ax.text(j, i, "–" if np.isnan(v) else f"{100 * v:.1f}", ha="center", va="center", fontsize=8,
                        color="white" if v > 0.8 else TEXT)
        ax.set_xticks(range(len(cols)), [f"test: {c}" for c in cols], fontsize=7, color=TEXT)
        ax.set_yticks(range(len(rows)), [f"train: {r}" for r in rows], fontsize=7, color=TEXT)
        ax.set_title(title, fontsize=9, color=TEXT, loc="left")
        for s in ax.spines.values():
            s.set_visible(False)
        ax.tick_params(length=0)
    fig.suptitle("Mean posture accuracy (%); same dataset = leave one person out", fontsize=9, color=TEXT, x=0.01, ha="left")
    fig.tight_layout()
    fig.savefig(path, bbox_inches="tight")
    plt.close(fig)


STILL_BLOCK_WINDOWS = 10      # post-hoc (see PLAN.md, Deviations): ≥ 10 consecutive windows, about 14 s
STILL_BLOCK_GYRO = 0.5        # rad/s; median over scored windows: standing 0.18, walking 1.9 (RealWorld)


def still_blocks() -> pd.DataFrame:
    """Post-hoc descriptive check: v2 errors in moving recordings (walking, stairs, running) that form blocks of at
    least STILL_BLOCK_WINDOWS consecutive non-active windows with a median gyroscope magnitude below STILL_BLOCK_GYRO,
    i.e. stretches in which the person did not move although the recording is labelled as moving."""
    import pickle
    from xds import data
    from xds.methods import f2 as spec2
    with (paths.OUT_DIR / "predictions.pkl").open("rb") as f:
        P = pickle.load(f)
    gyro_col = spec2.FEATURE_NAMES["full"].index("gyro_mag_mean")
    rows = []
    for ds, cache in (("MotionSense", "motionsense"), ("RealWorld", "realworld"), ("Own", "own")):
        w = data.cached(cache, None)
        m = w.meta
        pred = P["preds"][ds]["v2"]
        moving = m["activity"].isin(["WALKING", "WALKING_UPSTAIRS", "WALKING_DOWNSTAIRS", "RUNNING"]).to_numpy()
        scored = m["scored"].to_numpy()
        for p in w.persons():
            for act in ("WALKING", "WALKING_UPSTAIRS", "WALKING_DOWNSTAIRS", "RUNNING"):
                sel = np.flatnonzero(scored & moving & (m["person"] == p).to_numpy() & (m["activity"] == act).to_numpy())
                if len(sel) == 0:
                    continue
                err = pred[sel] != "ACTIVE"
                runs = m["run"].to_numpy()[sel]
                blocks, start = [], None
                for k in range(len(sel) + 1):
                    boundary = k == len(sel) or not err[k] or (start is not None and runs[k] != runs[start]) or (
                        k > 0 and sel[k] != sel[k - 1] + 1)
                    if start is not None and boundary:
                        blocks.append((start, k))
                        start = None
                    if k < len(sel) and err[k] and start is None:
                        start = k
                still = [(a, b) for a, b in blocks if b - a >= STILL_BLOCK_WINDOWS
                         and np.median(w.f2[sel[a:b], gyro_col]) < STILL_BLOCK_GYRO]
                longest = max(still, key=lambda ab: ab[1] - ab[0]) if still else None
                n_long = 0 if longest is None else longest[1] - longest[0]
                rows.append({"dataset": ds, "person": p, "activity": act, "windows": len(sel), "errors": int(err.sum()),
                             "in_still_blocks": int(sum(b - a for a, b in still)), "longest_windows": int(n_long),
                             # a block of n windows (hop 1.28 s, length 2.56 s) spans (n − 1) · 1.28 + 2.56 s
                             "longest_min": ((n_long - 1) * 1.28 + 2.56) / 60 if n_long else 0.0,
                             "longest_incl": float(np.median(w.f2[sel[longest[0]:longest[1]], spec2.FEATURE_NAMES["full"].index("incl_long")]))
                             if longest else float("nan")})
    return pd.DataFrame(rows)


SOURCES = ("UCI", "MotionSense", "RealWorld", "Own", "others")
TARGETS = ("MotionSense", "RealWorld", "Own")


def gap(t: dict) -> str:
    """Gap of the second method over the first (a − b is negative): '2.9 [1.0, 6.6]'."""
    return f"{-100 * t['mean_diff']:.1f} [{-100 * t['ci_high']:.1f}, {-100 * t['ci_low']:.1f}]"


def key_numbers(d: Data) -> dict:
    prim = d.summary["tests"]["primary"]
    ex = d.summary["tests"]["exploratory"]
    off = {des: [matrix_value(d, des, s, t) for s in SOURCES for t in TARGETS if s != t] for des in ("direct", "two_stage")}
    diag = {des: [matrix_value(d, des, t, t) for t in DATASETS] for des in ("direct", "two_stage")}
    gb, lr = prim["MotionSense: v2 vs in_gb"], ex["RealWorld: v2 vs in_lr [posture_acc]"]
    return {
        "direct_diag": f"{pct(diag['direct'][0])} and {pct(diag['direct'][1])}",
        "direct_off": f"{pct(min(off['direct']))}–{pct(max(off['direct']))}",
        "two_diag": f"{pct(diag['two_stage'][0])} and {pct(diag['two_stage'][1])}",
        "two_off": f"{pct(min(off['two_stage']))}–{pct(max(off['two_stage']))}",
        "gb_gap_ms": gap(gb), "gb_better_ms": gb["n_worse"], "gb_p_ms": p_fmt(gb["p"]), "gb_holm_ms": p_fmt(gb["p_holm"]),
        "lr_gap_rw": gap(lr), "lr_p_rw": p_fmt(lr["p"]),
        "off": off, "diag": diag,
    }


def refcal_largest_drop(d: Data) -> dict:
    """The person whose posture accuracy falls most from calibrated v2 to the reference-direction variant."""
    best = None
    for ds in DATASETS:
        diff = (d.person(ds, "ref_cal") - d.person(ds, "v2_cal")).dropna()
        p = diff.idxmin()
        if best is None or diff[p] < best["diff"]:
            best = {"person": p, "diff": float(diff[p]), "v2_cal": float(d.person(ds, "v2_cal")[p]),
                    "ref_cal": float(d.person(ds, "ref_cal")[p])}
    return best


def still_noise() -> dict:
    """Median gyroscope magnitude over scored sitting windows per dataset (the sensor's noise floor when still)."""
    from xds import data
    from xds.methods import f2 as spec2
    col = spec2.FEATURE_NAMES["full"].index("gyro_mag_mean")
    out = {}
    for ds, cache in (("MotionSense", "motionsense"), ("RealWorld", "realworld")):
        w = data.cached(cache, None)
        sel = w.meta["scored"].to_numpy() & (w.meta["activity"] == "SITTING").to_numpy()
        out[ds] = float(np.median(w.f2[sel, col]))
    return out


def further_observations(d: Data, sb: pd.DataFrame) -> dict:
    ex = d.summary["tests"]["exploratory"]
    cal = d.summary["calibration"]["MotionSense"]
    desc = pd.DataFrame(d.summary["descriptors"]).set_index(["dataset", "person"])
    u_rw, s_rw = ex["RealWorld: v2_uci vs v2 [posture_acc]"], ex["RealWorld: v2_uci vs v2 [stairs_recall]"]
    noise = still_noise()
    lines = [
        f"**The UCI-only motion model is better on RealWorld** (exploratory): posture accuracy {pts(u_rw['mean_diff'])} "
        f"[{100 * u_rw['ci_low']:+.1f}, {100 * u_rw['ci_high']:+.1f}] points, stairs recall {pts(s_rw['mean_diff'])} "
        f"[{100 * s_rw['ci_low']:+.1f}, {100 * s_rw['ci_high']:+.1f}] points ({s_rw['n_better']} better, {s_rw['n_worse']} "
        f"worse, uncorrected p {p_fmt(s_rw['p'])}). The shipped motion model adds the pocket windows of only two people "
        "to UCI HAR; they may overfit it to those two people.",
        f"**The off-body rule depends on the device's noise level.** With the proximity reading set to unknown, posture "
        f"accuracy falls from {pct(d.s('MotionSense', 'v2')['mean'])} to {pct(d.s('MotionSense', 'v2_prox_unknown')['mean'])} "
        f"on MotionSense and stays at {pct(d.s('RealWorld', 'v2_prox_unknown')['mean'])} on RealWorld. The iPhone's "
        f"processed gyroscope signal is very quiet when still (median {noise['MotionSense']:.3f} rad/s while sitting, "
        f"RealWorld {noise['RealWorld']:.3f} rad/s), so the noise-floor test of the off-body rule fires in the pocket.",
    ]
    for p in ("MS18", "MS04"):
        lines.append(f"**{p}: the sitting angle differs between trials.** Calibration (trial sit_13) measured "
                     f"|cos| {cal[p]['v2']['sitIncl']:.2f} while sitting, the scored sitting windows have "
                     f"{desc.loc[('MotionSense', p), 'sit_incl']:.2f}; a one-time calibration cannot follow such changes.")
    run = sb[(sb["dataset"] == "RealWorld") & (sb["activity"] == "RUNNING")]
    lines.append(f"**Running/jogging** is not one of the app's classes: {run['in_still_blocks'].sum()} of "
                 f"{run['errors'].sum()} RealWorld running errors lie in still stretches (pauses inside the running "
                 "recordings).")
    up = sb[(sb["dataset"] == "RealWorld") & (sb["activity"] == "WALKING_UPSTAIRS")].sort_values("longest_windows").iloc[-1]
    label_noise = (f"{up['person']}'s climbing-up recording contains a still stretch of {up['longest_min']:.1f} min "
                   f"({up['longest_windows']} windows) with the thigh near horizontal (median |cos| {up['longest_incl']:.2f}), "
                   f"i.e. the person sat; running recordings contain pauses ({run['in_still_blocks'].sum()} windows). "
                   "These windows count as errors in every score.")
    return {"lines": lines, "label_noise": label_noise}


def matrix_value(d: Data, design, source, target) -> float:
    if target == "Own":
        v = d.person("Own", f"{design}:{source}")
        return float(v.mean()) if len(v) else float("nan")
    s = d.s(target, f"{design}:{source}")
    return s["mean"] if s else float("nan")


# ---------------------------------------------------------------------------------------------------- report

def own_cells(d: Data, method: str, metric="posture_acc") -> list[str]:
    v = d.person("Own", method, metric)
    return [pct(v.get(p)) for p in ("P1", "P2")]


def write(d: Data):
    S = d.summary
    W = S["windows"]
    L = []
    add = L.append
    add("# Cross-dataset validation of the pocket posture recognizer")
    add("")
    add(f"Generated by `research/cross_dataset/report.py` from `research/cross_dataset/results/` (run of {S['generated']}). "
        "The analysis follows the pre-registered plan [`research/cross_dataset/PLAN.md`](../../research/cross_dataset/PLAN.md); "
        "deviations are listed there. Recognizer and models: [`docs/activity-recognition.md`](../../docs/activity-recognition.md).")
    add("")
    add("## Data")
    add("")
    add("| Dataset | People | Phone, placement | Scored windows | sitting / standing / lying / walking / stairs / running |")
    add("| --- | ---: | --- | ---: | --- |")
    info = {"MotionSense": "iPhone 6s, front trouser pocket", "RealWorld": "Galaxy S4, trouser pocket (thigh)",
            "Own": "OnePlus 15 / Xiaomi, front trouser pocket"}
    for ds in ("MotionSense", "RealWorld", "Own"):
        c = W[ds]["scored_by_class"]
        stairs = c.get("WALKING_UPSTAIRS", 0) + c.get("WALKING_DOWNSTAIRS", 0)
        add(f"| {ds} | {W[ds]['people']} | {info[ds]} | {W[ds]['scored']} | {c.get('SITTING', 0)} / {c.get('STANDING', 0)} / "
            f"{c.get('LYING', 0)} / {c.get('WALKING', 0)} / {stairs} / {c.get('RUNNING', 0)} |")
    add("")
    add("Windows of 2.56 s with 50 % overlap. Scored windows exclude the edges of every recording and the calibration "
        "windows (the same windows for every method). Own recordings: pocket windows of the pocket protocol, as in "
        "[`activity_v2.md`](activity_v2.md). Running/jogging windows enter only the robustness row.")
    add("")

    # key numbers
    prim = S["tests"]["primary"]
    k = key_numbers(d)
    add("## Key numbers")
    add("")
    add(f"- **Zero-shot (v2, threshold 0.5):** posture accuracy {ci(d.s('MotionSense', 'v2'))} on MotionSense and "
        f"{ci(d.s('RealWorld', 'v2'))} on RealWorld (v1: {pct(d.s('MotionSense', 'v1')['mean'])} and "
        f"{pct(d.s('RealWorld', 'v1')['mean'])}; Holm-corrected p {p_fmt(prim['MotionSense: v2 vs v1']['p_holm'])} and "
        f"{p_fmt(prim['RealWorld: v2 vs v1']['p_holm'])}). People at ≥ 95 %: {pct(d.s('MotionSense', 'v2')['share_ge_95'], 0)} "
        f"and {pct(d.s('RealWorld', 'v2')['share_ge_95'], 0)}.")
    add(f"- **Direct classifier vs two-stage design:** within MotionSense and RealWorld, the direct classifier trained on "
        f"the dataset itself is best ({k['direct_diag']}); trained on another dataset it drops to {k['direct_off']}. The "
        f"two-stage design is slightly lower within a dataset ({k['two_diag']}) and stays at {k['two_off']} in every "
        "cross-dataset combination.")
    add(f"- **Gap to the in-dataset references:** on MotionSense, boosting trained on the other people of the dataset is "
        f"{k['gb_gap_ms']} points higher than v2 ({k['gb_better_ms']} of 24 people better; uncorrected p "
        f"{k['gb_p_ms']}, Holm-corrected p {k['gb_holm_ms']}, i.e. not significant after correction). On RealWorld, "
        f"in-dataset logistic regression reaches {pct(d.s('RealWorld', 'in_lr')['mean'])}, {k['lr_gap_rw']} points above v2 "
        f"(exploratory comparison, uncorrected p {k['lr_p_rw']}); in-dataset boosting reaches "
        f"{pct(d.s('RealWorld', 'in_gb')['mean'])}, so it is a reference, not an upper bound.")
    add(f"- **Personal calibration:** {ci(d.s('MotionSense', 'v2_cal'))} and {ci(d.s('RealWorld', 'v2_cal'))} "
        f"(difference {pts(prim['MotionSense: v2_cal vs v2']['mean_diff'])} and {pts(prim['RealWorld: v2_cal vs v2']['mean_diff'])} "
        f"points; Holm-corrected p {p_fmt(prim['MotionSense: v2_cal vs v2']['p_holm'])} and "
        f"{p_fmt(prim['RealWorld: v2_cal vs v2']['p_holm'])}). The interval of the MotionSense difference excludes 0, "
        "but intervals are not corrected for multiple comparisons, and the corrected test is not significant.")
    rc = S["tests"]["exploratory"]["pooled: ref_cal vs v2_cal [posture_acc]"]
    drop = refcal_largest_drop(d)
    add(f"- **Exploratory only** (no recommendation to change the app): a higher fixed threshold did better on these data "
        f"(0.70: {pct(d.s('MotionSense', 'v2_t0.70')['mean'])} on MotionSense, {pct(d.s('RealWorld', 'v2_t0.70')['mean'])} "
        f"on RealWorld). The reference-direction variant ({pct(d.s('MotionSense', 'ref_cal')['mean'])} / "
        f"{pct(d.s('RealWorld', 'ref_cal')['mean'])}) has a higher mean on these data, but compared with the calibrated "
        f"recognizer, which uses the same calibration windows, it is not distinguishable (pooled "
        f"{pts(rc['mean_diff'])} [{100 * rc['ci_low']:+.1f}, {100 * rc['ci_high']:+.1f}] points, {rc['n_better']} people "
        f"better, {rc['n_worse']} worse, {rc['n_equal']} equal; uncorrected p {p_fmt(rc['p'])}) and makes some people "
        f"worse (largest drop {drop['person']}: {pct(drop['v2_cal'])} → {pct(drop['ref_cal'])}). Both were examined on "
        "the test data and need independent validation.")
    add(f"- **Own recordings** (leave one person out): v2 {' / '.join(own_cells(d, 'v2'))}, as in "
        "[`activity_v2.md`](activity_v2.md).")
    add("")

    # main table
    add("## Posture accuracy")
    add("")
    add("Mean over people with a 95 % bootstrap interval (BCa, 10 000 resamples of people); worst person; share of "
        "people at 95 % or more. Own recordings: P1 / P2 (leave one person out).")
    add("")
    add("| Method | MotionSense | worst | ≥ 95 % | RealWorld | worst | ≥ 95 % | P1 | P2 |")
    add("| --- | --- | ---: | ---: | --- | ---: | ---: | ---: | ---: |")
    for m in MAIN:
        cells = []
        for ds in DATASETS:
            s = d.s(ds, m)
            cells += [ci(s), pct(s["min"]) if s else "–", pct(s["share_ge_95"], 0) if s else "–"]
        add(f"| {LABEL[m]} | " + " | ".join(cells) + " | " + " | ".join(own_cells(d, m)) + " |")
    add("")
    pooled = S["summaries"]["pooled_external"]
    add("Both external datasets pooled (39 people, bootstrap stratified by dataset): " + "; ".join(
        f"{LABEL[m]} {pct(pooled[m]['posture_acc']['mean'])} [{100 * pooled[m]['posture_acc']['ci_low']:.1f}, "
        f"{100 * pooled[m]['posture_acc']['ci_high']:.1f}]" for m in ("v1", "v2", "v2_cal", "in_gb") if m in pooled) + ".")
    add("")
    add("![Posture accuracy per person](cross_dataset_per_person.png)")
    add("")

    # primary tests
    add("## Pre-registered comparisons")
    add("")
    add("Posture accuracy, paired by person, two-sided Wilcoxon signed-rank test (zero differences split), Holm "
        "correction over the six tests. Difference in percentage points with a 95 % BCa interval; better / worse / "
        "equal = number of people; r = matched-pairs rank-biserial correlation. The intervals are not corrected for "
        "multiple comparisons: an interval that excludes 0 (MotionSense, calibration) can go with a corrected test that "
        "is not significant.")
    add("")
    add("| Comparison | Difference | better / worse / equal | p | p (Holm) | r |")
    add("| --- | --- | ---: | ---: | ---: | ---: |")
    for k, t in S["tests"]["primary"].items():
        add(f"| {k} | {pts(t['mean_diff'])} [{100 * t['ci_low']:+.1f}, {100 * t['ci_high']:+.1f}] | "
            f"{t['n_better']} / {t['n_worse']} / {t['n_equal']} | {p_fmt(t['p'])} | {p_fmt(t['p_holm'])} | {t['rank_biserial']:+.2f} |")
    add("")

    # other metrics
    add("## Other metrics")
    add("")
    for ds in DATASETS:
        add(f"**{ds}** (mean over people [95 % interval])")
        add("")
        cols = ["v1", "v2", "v2_cal", "ref_cal", "in_gb"]
        add("| Metric | " + " | ".join(LABEL[c] for c in cols) + " |")
        add("| --- |" + " --- |" * len(cols))
        for metric in ("balanced_acc", "sitstand_f1", "sit_recall", "stand_recall", "walk_recall", "stairs_recall", "run_active"):
            add(f"| {METRIC_LABEL[metric]} | " + " | ".join(ci(d.s(ds, c, metric)) for c in cols) + " |")
        add("")
    add("**Own recordings** (P1 / P2)")
    add("")
    cols = ["v1", "v2", "v2_cal", "ref_cal"]
    add("| Metric | " + " | ".join(LABEL[c] for c in cols) + " |")
    add("| --- |" + " --- |" * len(cols))
    for metric in ("posture_acc", "balanced_acc", "sitstand_f1", "sit_recall", "stand_recall", "walk_recall", "stairs_recall"):
        add(f"| {METRIC_LABEL[metric]} | " + " | ".join(" / ".join(own_cells(d, c, metric)) for c in cols) + " |")
    add("")

    # exploratory tests (selected)
    ex = S["tests"]["exploratory"]
    add("Exploratory comparisons (uncorrected p and intervals; not part of the corrected family):")
    add("")
    add("| Comparison | Difference | better / worse / equal | p |")
    add("| --- | --- | ---: | ---: |")
    for k, t in ex.items():
        if "[posture_acc]" in k or "[sitstand_f1]" in k or "[stand_recall]" in k or "[walk_recall]" in k or "[stairs_recall]" in k:
            add(f"| {k} | {pts(t['mean_diff'])} [{100 * t['ci_low']:+.1f}, {100 * t['ci_high']:+.1f}] | "
                f"{t['n_better']} / {t['n_worse']} / {t['n_equal']} | {p_fmt(t['p'])} |")
    add("")

    # calibration
    add("## Personal calibration")
    add("")
    add("| Dataset | Calibrations succeeded | Personal thresholds (min – median – max) | Failures |")
    add("| --- | ---: | --- | --- |")
    for ds in ("MotionSense", "RealWorld", "Own"):
        c = S["calibration"][ds]
        res = [v["v2"] for v in c.values()]
        ok = [r for r in res if r["ok"]]
        thr = [r["sitThreshold"] for r in ok]
        fails = {}
        for p, v in c.items():
            if not v["v2"]["ok"]:
                fails.setdefault(v["v2"]["reason"], []).append(p)
        add(f"| {ds} | {len(ok)} / {len(res)} | " + (f"{min(thr):.2f} – {np.median(thr):.2f} – {max(thr):.2f}" if thr else "–") +
            " | " + ("; ".join(f"{k}: {', '.join(v)}" for k, v in fails.items()) or "none") + " |")
    add("")
    for ds in DATASETS:
        a, b = d.person(ds, "v2_cal"), d.person(ds, "v2")
        diff = (a - b).dropna()
        up = diff[diff > 0.01].sort_values(ascending=False)
        down = diff[diff < -0.01].sort_values()
        add(f"- **{ds}:** calibration changed posture accuracy by more than 1 point for {len(up) + len(down)} of "
            f"{len(diff)} people: better " + (", ".join(f"{p} {pts(v)}" for p, v in up.items()) or "none") +
            "; worse " + (", ".join(f"{p} {pts(v)}" for p, v in down.items()) or "none") + ".")
    add("")

    # matrix
    rows = ["UCI", "MotionSense", "RealWorld", "Own", "others"]
    cols = ["MotionSense", "RealWorld", "Own"]
    add("## Cross-dataset training and testing")
    add("")
    add("Mean posture accuracy over the people of the test set (own: mean of P1 and P2). A training set equal to the "
        "test set means leave one person out; *others* = all other datasets together. Direct = logistic regression on "
        "the 45 spec-v1 features (including the per-axis gravity direction) straight to the six classes; two-stage = "
        "the v2 motion model trained on the source + threshold 0.5.")
    add("")
    for design, title in (("direct", "Direct classifier"), ("two_stage", "Two-stage (v2 design)")):
        add(f"**{title}**")
        add("")
        add("| Training set | " + " | ".join(f"test: {c}" for c in cols) + " |")
        add("| --- |" + " ---: |" * len(cols))
        for r in rows:
            add(f"| {r} | " + " | ".join(pct(matrix_value(d, design, r, c)) for c in cols) + " |")
        add("")
    add("![Cross-dataset matrix](cross_dataset_matrix.png)")
    add("")
    add("**Global threshold learned from one dataset** (logistic regression of sitting vs standing on the long-axis "
        "|cos| over all its people), applied with the v2 motion model to the others:")
    add("")
    add("| Learned from | Threshold | " + " | ".join(f"test: {c}" for c in cols) + " |")
    add("| --- | ---: |" + " ---: |" * len(cols))
    for s, thr in S["global_thresholds"].items():
        cells = []
        for c in cols:
            if c == s:
                cells.append("(in-sample)")
            elif c == "Own":
                v = d.person("Own", f"thr:{s}->{c}")
                cells.append(pct(v.mean()) if len(v) else "–")
            else:
                cells.append(pct(d.s(c, f"thr:{s}->{c}")["mean"]))
        add(f"| {s} | {thr:.2f} | " + " | ".join(cells) + " |")
    add("")

    # sensitivity
    add("## Sensitivity")
    add("")
    add("**Threshold** (v2; posture accuracy mean / worst person; sit/stand F1 mean):")
    add("")
    add("| Threshold | angle from vertical | MotionSense | RealWorld | P1 / P2 |")
    add("| ---: | ---: | --- | --- | --- |")
    for k in range(9):
        t = round(0.30 + 0.05 * k, 2)
        m = f"v2_t{t:.2f}"
        cells = []
        for ds in DATASETS:
            s, f = d.s(ds, m), d.s(ds, m, "sitstand_f1")
            cells.append(f"{pct(s['mean'])} / {pct(s['min'])}; F1 {pct(f['mean'])}")
        add(f"| {t:.2f} | {np.degrees(np.arccos(t)):.0f}° | " + " | ".join(cells) + " | " + " / ".join(own_cells(d, m)) + " |")
    add("")
    add("![Threshold sensitivity](cross_dataset_thresholds.png)")
    add("")
    o = pd.DataFrame(S["oracle"])
    add("**Optimal threshold per person** (oracle: uses the person's own labels; window-level rule on the scored "
        "sitting and standing windows):")
    add("")
    add("| Dataset | People | best balanced sit/stand accuracy (median, min) | optimum contains 0.5 | contains the calibrated threshold | Spearman ρ (optimum midpoint vs calibrated) |")
    add("| --- | ---: | --- | ---: | ---: | --- |")
    for ds in ("MotionSense", "RealWorld", "Own"):
        g = o[o["dataset"] == ds]
        okc = g[g["cal_ok"]]
        rho = sps.spearmanr(okc["mid"], okc["cal_threshold"]) if len(okc) >= 5 else None
        add(f"| {ds} | {len(g)} | {pct(g['best_bal_acc'].median())}, {pct(g['best_bal_acc'].min())} | "
            f"{int(g['contains_05'].sum())} / {len(g)} | {int(g['contains_cal'].sum())} / {len(okc)} | "
            + (f"{rho.statistic:+.2f} (p {p_fmt(rho.pvalue)})" if rho is not None else "–") + " |")
    add("")
    excl = o[~o["contains_05"]].sort_values("acc_at_05")
    add("People whose optimal interval does not contain 0.5: " + (", ".join(
        f"{r.person} ({r.lo:.2f}–{r.hi:.2f}; sit {r.sit_median:.2f}, stand {r.stand_median:.2f})" for r in excl.itertuples()) or "none") + ".")
    add("")
    add("![Thigh angle per person](cross_dataset_thigh_angle.png)")
    add("")
    add("**Other settings** (posture accuracy, mean):")
    add("")
    add("| Setting | MotionSense | RealWorld | P1 / P2 |")
    add("| --- | --- | --- | --- |")
    for m, label in (("v2", "v2 as evaluated (proximity near, smoother, gyroscope)"), ("v2_prox_unknown", "proximity unknown (off-body detection active)"),
                     ("v2_no_smoother", "no smoother"), ("v2_acc_only", "no gyroscope (`acc_only`)")):
        own = " / ".join(own_cells(d, m)) if m != "v2_prox_unknown" else "– (recorded context)"
        add(f"| {label} | {ci(d.s('MotionSense', m))} | {ci(d.s('RealWorld', m))} | {own} |")
    add("")

    # failure analysis
    add("## Failure analysis")
    add("")
    desc = pd.DataFrame(S["descriptors"])
    trousers = pd.read_csv(paths.STUDY / "annotations" / "realworld_trousers.csv").fillna("").set_index("person")["trousers"].to_dict()
    trousers.update(OWN_TROUSERS)
    lines = []
    for ds in ("MotionSense", "RealWorld", "Own"):
        acc = d.person(ds, "v2")
        cal_acc, ref_acc = d.person(ds, "v2_cal"), d.person(ds, "ref_cal")
        chosen = sorted(set(acc[acc < 0.90].index) | set(acc.nsmallest(3).index), key=lambda p: acc[p])
        for p in chosen:
            r = desc[(desc["dataset"] == ds) & (desc["person"] == p)].iloc[0]
            c = S["calibration"][ds][p]["v2"]
            errs = sorted(((k, v) for k, v in r["errors_by_class"].items() if v), key=lambda kv: -kv[1])[:2]
            lines.append(f"| {ds} | {p} | {pct(acc[p])} | {pct(cal_acc[p])} | {pct(ref_acc[p])} | {r['stand_incl']:.2f} | "
                         f"{r['sit_incl']:.2f} | {r['top']} | {r['screen_sitting']} | {trousers.get(p) or '–'} | "
                         + ", ".join(f"{k.lower().replace('walking_', '')} {v}" for k, v in errs)
                         + f" | {r['errors_first3']} / {r['errors']} | "
                         + (f"{c['sitThreshold']:.2f}" if c["ok"] else c["reason"]) + " |")
    add("People with v2 posture accuracy below 90 % and the three lowest of each dataset. Long-axis |cos| = median "
        "over scored standing / sitting windows; top = phone top up or down while standing; screen = screen up or down "
        "while sitting (gravity in the device frame); trousers = from the RealWorld thigh photos (noted before any "
        "result was computed; none for MotionSense) or the own recording metadata; errors = largest error classes; "
        "first 3 = errors in the first three windows of a recording / all errors.")
    add("")
    add("| Dataset | Person | v2 | v2 + cal. | ref. dir. | stand \\|cos\\| | sit \\|cos\\| | top | screen | trousers | errors | first 3 | calibration |")
    add("| --- | --- | ---: | ---: | ---: | ---: | ---: | --- | --- | --- | --- | ---: | --- |")
    L.extend(lines)
    add("")
    sb = still_blocks()
    add("**Still stretches inside moving recordings** (post-hoc descriptive check, added after the results were seen; "
        "PLAN.md, Deviations). v2 errors in walking, stairs and running recordings that lie in blocks of at least "
        f"{STILL_BLOCK_WINDOWS} consecutive non-active windows (≈ 14 s) with a median gyroscope magnitude below "
        f"{STILL_BLOCK_GYRO} rad/s: the person did not move although the recording is labelled as moving. These "
        "windows stay errors in every score above.")
    add("")
    add("| Dataset | Activity | Windows | v2 errors | of which in still stretches | People with the most |")
    add("| --- | --- | ---: | ---: | ---: | --- |")
    for (ds, act), g in sb.groupby(["dataset", "activity"], sort=False):
        top = g[g["in_still_blocks"] > 0].sort_values("in_still_blocks", ascending=False).head(3)
        add(f"| {ds} | {act} | {g['windows'].sum()} | {g['errors'].sum()} | {g['in_still_blocks'].sum()} | "
            + (", ".join(f"{r.person} {r.in_still_blocks}" for r in top.itertuples()) or "–") + " |")
    add("")

    # confusion
    add("## Confusion (all scored windows, v2 vs v2 + calibration)")
    add("")
    for ds in ("MotionSense", "RealWorld", "Own"):
        for m in ("v2", "v2_cal"):
            conf = S["confusion"][ds][m]
            add(f"**{ds}, {LABEL[m]}**")
            add("")
            add("| true \\ predicted | SEDENTARY | STANDING | ACTIVE | UNKNOWN |")
            add("| --- | ---: | ---: | ---: | ---: |")
            for a, row in conf.items():
                add(f"| {a} | {row['SEDENTARY']} | {row['STANDING']} | {row['ACTIVE']} | {row['UNKNOWN']} |")
            add("")

    obs = further_observations(d, sb)
    add("## Further observations")
    add("")
    for line in obs["lines"]:
        add(f"- {line}")
    add("")

    add("## Limits")
    add("")
    add("- **Scripted recordings.** Both external datasets were recorded by script: one activity per recording, no "
        "transitions inside the scored windows, the phone stays in the pocket. So were the own recordings. Free-living "
        "data, for example a thigh-worn dataset such as HARTH, were not used.")
    add("- **Calibration in RealWorld is optimistic.** Its calibration windows come from the same recordings as the "
        "test windows (the phone was not re-pocketed in between); in MotionSense they come from separate trials.")
    add(f"- **Label noise in RealWorld.** {obs['label_noise']}")
    add("- **Uncorrected intervals.** Only the six pre-registered tests are corrected (Holm); the confidence intervals "
        "and all other comparisons are not.")
    add("- **Exploratory findings stay exploratory.** The higher thresholds and the reference-direction variant were "
        "examined on the test data; the reference direction is not distinguishable from calibrated v2. They motivate "
        "future work, not a change of the app's defaults.")
    add("- **Timing.** MotionSense has no timestamps and RealWorld only delivery times; both were treated as uniformly "
        "sampled (PLAN.md 2.1). MotionSense provides Core Motion's sensor-fused gravity and user acceleration, not the "
        "raw accelerometer that the app reads.")
    add("- **No proximity sensor in the external data.** The recognizer was told that the phone is in the pocket, its "
        "design condition; placement detection was not tested there.")
    add("- **Own recordings:** two people, one pocket recording each; values per person only.")
    add("")
    paths.REPORT.write_text("\n".join(L) + "\n", encoding="utf-8")


# ---------------------------------------------------------------------------------------------------- LaTeX

LATEX_DIR = paths.REPO / "docs" / "report" / "generated"
TEX_METHOD = {"v1": "v1", "v2": "v2", "v2_uci": "v2 (UCI-only motion model)", "v2_cal": "v2 + calibration",
              "ref_cal": "reference direction$^\\dagger$", "in_lr": "in-dataset LR", "in_gb": "in-dataset boosting"}


def tex_pct(v, digits=1) -> str:
    return "--" if v is None or (isinstance(v, float) and np.isnan(v)) else f"{100 * v:.{digits}f}"


def tex_p(p: float) -> str:
    return "$<$0.001" if p < 0.001 else f"{p:.3f}"


def tex_ci(s: dict) -> str:
    if s.get("ci_method") == "point" or s["ci_low"] == s["ci_high"]:
        return ""
    return f"[{100 * s['ci_low']:.1f}, {100 * s['ci_high']:.1f}]"


def tex_minus(s: str) -> str:
    """A typographic minus for LaTeX text mode."""
    return s.replace("-", "$-$")


def tex_diff(t: dict, sign: int = 1) -> tuple[str, str]:
    lo, hi = sorted((sign * 100 * t["ci_low"], sign * 100 * t["ci_high"]))
    if sign < 0:   # a gap reported as a positive number, e.g. "2.9 [1.0, 6.6]"
        return f"{sign * 100 * t['mean_diff']:.1f}", f"[{lo:.1f}, {hi:.1f}]"
    return tex_minus(f"{100 * t['mean_diff']:+.1f}"), tex_minus(f"[{lo:+.1f}, {hi:+.1f}]")


def write_latex(d: Data, sb: pd.DataFrame) -> None:
    """Numbers (`\\R{key}`) and tables for docs/report/main.tex, all from the results files."""
    S, R = d.summary, {}
    for dk, ds in (("ms", "MotionSense"), ("rw", "RealWorld")):
        R[f"{dk}.people"] = str(S["windows"][ds]["people"])
        R[f"{dk}.windows"] = f"{S['windows'][ds]['scored']:,}".replace(",", "\\,")
        for m in [*MAIN, "v2_t0.70", "v2_prox_unknown", "v2_no_smoother", "v2_acc_only"]:
            s = d.s(ds, m)
            R[f"{dk}.{m}.pa"] = tex_pct(s["mean"]) + "\\,\\%"
            R[f"{dk}.{m}.ci"] = tex_ci(s)
            R[f"{dk}.{m}.worst"] = tex_pct(s["min"]) + "\\,\\%"
            R[f"{dk}.{m}.share"] = tex_pct(s["share_ge_95"], 0) + "\\,\\%"
            for metric in ("sitstand_f1", "stand_recall", "sit_recall", "walk_recall", "stairs_recall", "run_active", "balanced_acc"):
                R[f"{dk}.{m}.{metric}"] = tex_pct(d.s(ds, m, metric)["mean"]) + "\\,\\%"
    R["own.windows"] = str(S["windows"]["Own"]["scored"])
    for m in ("v1", "v2", "v2_uci", "v2_cal", "ref_cal"):
        for p in ("P1", "P2"):
            R[f"{p.lower()}.{m}.pa"] = tex_pct(d.person("Own", m).get(p)) + "\\,\\%"
    for m, v in S["summaries"]["pooled_external"].items():
        R[f"pool.{m}.pa"] = tex_pct(v["posture_acc"]["mean"]) + "\\,\\%"
        R[f"pool.{m}.ci"] = f"[{100 * v['posture_acc']['ci_low']:.1f}, {100 * v['posture_acc']['ci_high']:.1f}]"
    for name, t in S["tests"]["primary"].items():
        ds, pair = name.split(": ")
        key = f"t.{'ms' if ds == 'MotionSense' else 'rw'}.{pair.replace(' vs ', '-')}"
        R[f"{key}.diff"], R[f"{key}.ci"] = tex_diff(t)
        R[f"{key}.bwe"] = f"{t['n_better']}/{t['n_worse']}/{t['n_equal']}"
        R[f"{key}.p"], R[f"{key}.holm"] = tex_p(t["p"]), tex_p(t["p_holm"])
    ex = S["tests"]["exploratory"]
    gb = S["tests"]["primary"]["MotionSense: v2 vs in_gb"]
    R["x.ms.gb.gap"], R["x.ms.gb.gapci"] = tex_diff(gb, -1)
    R["x.ms.gb.better"] = str(gb["n_worse"])
    lr = ex["RealWorld: v2 vs in_lr [posture_acc]"]
    R["x.rw.lr.gap"], R["x.rw.lr.gapci"] = tex_diff(lr, -1)
    R["x.rw.lr.p"] = tex_p(lr["p"])
    for metric, short in (("posture_acc", "pa"), ("stairs_recall", "stairs")):
        t = ex[f"RealWorld: v2_uci vs v2 [{metric}]"]
        R[f"x.rw.uci.{short}"], R[f"x.rw.uci.{short}.ci"] = tex_diff(t)
        R[f"x.rw.uci.{short}.p"] = tex_p(t["p"])
        R[f"x.rw.uci.{short}.bw"] = f"{t['n_better']}/{t['n_worse']}"
    t = ex["pooled: ref_cal vs v2 [posture_acc]"]
    R["x.pool.ref.diff"], R["x.pool.ref.ci"] = tex_diff(t)
    R["x.pool.ref.p"] = tex_p(t["p"])
    # the registered exploratory contrast: reference direction vs calibrated v2 (same calibration windows)
    for key, name in (("pool", "pooled"), ("ms", "MotionSense"), ("rw", "RealWorld")):
        t = ex[f"{name}: ref_cal vs v2_cal [posture_acc]"]
        R[f"x.{key}.refcal.diff"], R[f"x.{key}.refcal.ci"] = tex_diff(t)
        R[f"x.{key}.refcal.p"] = tex_p(t["p"])
        R[f"x.{key}.refcal.bwe"] = f"{t['n_better']}/{t['n_worse']}/{t['n_equal']}"
        R[f"x.{key}.refcal.better"], R[f"x.{key}.refcal.worse"] = str(t["n_better"]), str(t["n_worse"])
    drop = refcal_largest_drop(d)
    R["x.refcal.drop.person"] = drop["person"]
    R["x.refcal.drop.cal"], R["x.refcal.drop.ref"] = tex_pct(drop["v2_cal"]) + "\\,\\%", tex_pct(drop["ref_cal"]) + "\\,\\%"
    k = key_numbers(d)
    R["mx.direct.diag.ms"], R["mx.direct.diag.rw"] = (tex_pct(v) + "\\,\\%" for v in k["diag"]["direct"])
    R["mx.two.diag.ms"], R["mx.two.diag.rw"] = (tex_pct(v) + "\\,\\%" for v in k["diag"]["two_stage"])
    R["mx.direct.offmin"], R["mx.direct.offmax"] = tex_pct(min(k["off"]["direct"])), tex_pct(max(k["off"]["direct"])) + "\\,\\%"
    R["mx.two.offmin"], R["mx.two.offmax"] = tex_pct(min(k["off"]["two_stage"])), tex_pct(max(k["off"]["two_stage"])) + "\\,\\%"
    for des, dk in (("direct", "direct"), ("two_stage", "two")):
        for s in SOURCES:
            for t_ in TARGETS:
                R[f"mx.{dk}.{s}.{t_}"] = tex_pct(matrix_value(d, des, s, t_)) + "\\,\\%"
    for s, thr in S["global_thresholds"].items():
        R[f"gt.{s}"] = f"{thr:.2f}"
        for t_ in TARGETS:
            if t_ != s:
                v = d.person("Own", f"thr:{s}->{t_}").mean() if t_ == "Own" else d.s(t_, f"thr:{s}->{t_}")["mean"]
                R[f"gt.{s}.{t_}"] = tex_pct(v) + "\\,\\%"
    for dk, ds in (("ms", "MotionSense"), ("rw", "RealWorld"), ("own", "Own")):
        res = [v["v2"] for v in S["calibration"][ds].values()]
        thr = sorted(r["sitThreshold"] for r in res if r["ok"])
        R[f"cal.{dk}.ok"] = f"{len(thr)}/{len(res)}"
        R[f"cal.{dk}.thr"] = f"{thr[0]:.2f}--{thr[-1]:.2f} (median {np.median(thr):.2f})"
        o = pd.DataFrame(S["oracle"])
        g = o[o["dataset"] == ds]
        okc = g[g["cal_ok"]]
        R[f"or.{dk}.c05"] = f"{int(g['contains_05'].sum())}/{len(g)}"
        R[f"or.{dk}.ccal"] = f"{int(g['contains_cal'].sum())}/{len(okc)}"
        R[f"or.{dk}.bestmin"] = tex_pct(g["best_bal_acc"].min()) + "\\,\\%"
        if len(okc) >= 5:
            rho = sps.spearmanr(okc["mid"], okc["cal_threshold"])
            R[f"or.{dk}.rho"], R[f"or.{dk}.rhop"] = f"{rho.statistic:+.2f}", tex_p(rho.pvalue)
    for ds in DATASETS:
        diff = (d.person(ds, "v2_cal") - d.person(ds, "v2")).dropna()
        dk = "ms" if ds == "MotionSense" else "rw"
        R[f"cal.{dk}.changed"] = str(int((diff.abs() > 0.01).sum()))
        R[f"cal.{dk}.better"] = str(int((diff > 0.01).sum()))
        R[f"cal.{dk}.best"] = f"{diff.idxmax()} ({100 * diff.max():+.1f})"
    desc = pd.DataFrame(S["descriptors"]).set_index(["dataset", "person"])
    calms = S["calibration"]["MotionSense"]
    for p in ("MS04", "MS18"):
        R[f"f.{p}.calsit"] = f"{calms[p]['v2']['sitIncl']:.2f}"
        R[f"f.{p}.sit"] = f"{desc.loc[('MotionSense', p), 'sit_incl']:.2f}"
    R["f.RW15.stand"] = f"{desc.loc[('RealWorld', 'RW15'), 'stand_incl']:.2f}"
    R["f.RW15.sit"] = f"{desc.loc[('RealWorld', 'RW15'), 'sit_incl']:.2f}"
    R["f.RW10.lying"] = str(desc.loc[("RealWorld", "RW10"), "errors_by_class"].get("LYING", 0))
    for p in ("RW15", "RW10", "MS04", "MS07", "MS18", "MS08"):
        ds = "MotionSense" if p.startswith("MS") else "RealWorld"
        for m in ("v2", "v2_cal", "ref_cal"):
            R[f"f.{p}.{m}"] = tex_pct(d.person(ds, m)[p]) + "\\,\\%"
    up = sb[(sb["dataset"] == "RealWorld") & (sb["activity"] == "WALKING_UPSTAIRS")].sort_values("longest_windows").iloc[-1]
    R["f.still.person"], R["f.still.min"], R["f.still.incl"] = up["person"], f"{up['longest_min']:.1f}", f"{up['longest_incl']:.2f}"
    run = sb[(sb["dataset"] == "RealWorld") & (sb["activity"] == "RUNNING")]
    R["f.run.still"], R["f.run.err"] = str(int(run["in_still_blocks"].sum())), str(int(run["errors"].sum()))
    noise = still_noise()
    R["noise.ms"], R["noise.rw"] = f"{noise['MotionSense']:.3f}", f"{noise['RealWorld']:.3f}"
    v2 = json.loads((paths.MODELS / "activity_v2.json").read_text(encoding="utf-8"))
    R["v2.uciwin"] = f"{v2['training']['uciWindows']:,}".replace(",", "\\,")
    R["v2.ownwin"] = f"{v2['training']['ownWindows']:,}".replace(",", "\\,")
    R["v2.C"] = f"{v2['variants']['full']['regularizationC']:g}"
    R["v2.nfeat"] = str(len(v2["variants"]["full"]["featureNames"]))
    R["people.total"] = str(sum(S["windows"][ds]["people"] for ds in ("MotionSense", "RealWorld", "Own")))
    R["runtime.min"] = f"{float((paths.OUT_DIR / 'run.log').read_text(encoding='utf-8').strip().splitlines()[-1].split(']')[0].strip('[ s')) / 60:.0f}" \
        if (paths.OUT_DIR / "run.log").exists() else "--"

    LATEX_DIR.mkdir(parents=True, exist_ok=True)
    lines = ["% Generated by research/cross_dataset/report.py from research/cross_dataset/results/. Do not edit."]
    for key, value in R.items():
        lines.append(f"\\expandafter\\def\\csname r@{key}\\endcsname{{{value}}}")
    (LATEX_DIR / "numbers.tex").write_text("\n".join(lines) + "\n", encoding="utf-8")

    # table: posture accuracy
    rows = []
    for m in MAIN:
        cells = []
        for ds in DATASETS:
            s = d.s(ds, m)
            cells += [f"{tex_pct(s['mean'])} {tex_ci(s)}".strip(), tex_pct(s["min"]), tex_pct(s["share_ge_95"], 0)]
        own = [tex_pct(d.person("Own", m).get(p)) if m not in ("in_lr", "in_gb") else "--" for p in ("P1", "P2")]
        rows.append(f"{TEX_METHOD[m]} & " + " & ".join(cells + own) + " \\\\")
    (LATEX_DIR / "tab_posture.tex").write_text("\n".join(rows) + "\n", encoding="utf-8")

    # table: primary tests
    rows = []
    for name, t in S["tests"]["primary"].items():
        ds, pair = name.split(": ")
        a, b = pair.split(" vs ")
        label = {"v2": "v2", "v1": "v1", "v2_cal": "v2 + calibration", "in_gb": "in-dataset boosting"}
        diff, ci_ = tex_diff(t)
        rows.append(f"{ds} & {label[a]} vs {label[b]} & {diff} {ci_} & {t['n_better']}/{t['n_worse']}/{t['n_equal']} & "
                    f"{tex_p(t['p'])} & {tex_p(t['p_holm'])} & {tex_minus(format(t['rank_biserial'], '+.2f'))} \\\\")
    (LATEX_DIR / "tab_tests.tex").write_text("\n".join(rows) + "\n", encoding="utf-8")

    # table: other metrics (means)
    rows = []
    for metric in ("balanced_acc", "sitstand_f1", "sit_recall", "stand_recall", "walk_recall", "stairs_recall", "run_active"):
        cells = [tex_pct(d.s(ds, m, metric)["mean"]) for ds in DATASETS for m in ("v1", "v2", "v2_cal", "in_gb")]
        rows.append(f"{METRIC_LABEL[metric]} & " + " & ".join(cells) + " \\\\")
    (LATEX_DIR / "tab_metrics.tex").write_text("\n".join(rows) + "\n", encoding="utf-8")

    # table: failures
    trousers = pd.read_csv(paths.STUDY / "annotations" / "realworld_trousers.csv").fillna("").set_index("person")["trousers"].to_dict()
    trousers.update(OWN_TROUSERS)
    rows = []
    for ds in DATASETS:
        acc = d.person(ds, "v2")
        for p in sorted(set(acc[acc < 0.90].index), key=lambda q: acc[q]):
            r = desc.loc[(ds, p)]
            errs = sorted(((k_, v) for k_, v in r["errors_by_class"].items() if v), key=lambda kv: -kv[1])[0]
            name = {"SITTING": "sitting", "STANDING": "standing", "LYING": "lying", "WALKING_UPSTAIRS": "stairs up",
                    "WALKING_DOWNSTAIRS": "stairs down", "WALKING": "walking"}[errs[0]]
            rows.append(f"{p} & {tex_pct(acc[p])} & {tex_pct(d.person(ds, 'v2_cal')[p])} & {tex_pct(d.person(ds, 'ref_cal')[p])} & "
                        f"{r['stand_incl']:.2f} & {r['sit_incl']:.2f} & {trousers.get(p) or '--'} & {name} ({errs[1]}) \\\\")
    (LATEX_DIR / "tab_failures.tex").write_text("\n".join(rows) + "\n", encoding="utf-8")


def main() -> int:
    d = Data()
    fig_per_person(d, paths.FIGURES / "cross_dataset_per_person.png")
    fig_thigh_angle(d, paths.FIGURES / "cross_dataset_thigh_angle.png")
    fig_thresholds(d, paths.FIGURES / "cross_dataset_thresholds.png")
    fig_matrix(d, paths.FIGURES / "cross_dataset_matrix.png", ["UCI", "MotionSense", "RealWorld", "Own", "others"],
               ["MotionSense", "RealWorld", "Own"])
    write(d)
    write_latex(d, still_blocks())
    print("wrote", paths.REPORT, "and", LATEX_DIR)
    return 0


if __name__ == "__main__":
    sys.exit(main())
