"""Summaries over people and paired tests (PLAN.md sections 4–5)."""
from __future__ import annotations

import warnings

import numpy as np
from scipy import stats

SEED = 20261129
N_BOOT = 10_000


def mean_ci(values, seed: int = SEED) -> tuple[float, float, float, str]:
    """Mean with a 95 % BCa bootstrap interval over people; percentile if BCa is undefined; a point if all equal."""
    x = np.asarray([v for v in values if not np.isnan(v)], dtype=float)
    if len(x) == 0:
        return float("nan"), float("nan"), float("nan"), "none"
    m = float(x.mean())
    if len(x) < 3 or np.ptp(x) == 0:
        return m, m, m, "point"
    for method in ("BCa", "percentile"):
        with warnings.catch_warnings():
            warnings.simplefilter("ignore")
            r = stats.bootstrap((x,), np.mean, n_resamples=N_BOOT, method=method, confidence_level=0.95,
                                random_state=np.random.default_rng(seed))
        lo, hi = float(r.confidence_interval.low), float(r.confidence_interval.high)
        if np.isfinite(lo) and np.isfinite(hi):
            return m, lo, hi, method
    return m, float("nan"), float("nan"), "none"


def stratified_ci(groups: list, seed: int = SEED) -> tuple[float, float, float]:
    """Mean over all people of several datasets; percentile interval of a bootstrap that resamples people within
    each dataset."""
    arrays = [np.asarray([v for v in g if not np.isnan(v)], dtype=float) for g in groups]
    allx = np.concatenate(arrays)
    rng = np.random.default_rng(seed)
    boots = np.empty(N_BOOT)
    for b in range(N_BOOT):
        boots[b] = np.concatenate([rng.choice(a, size=len(a), replace=True) for a in arrays]).mean()
    lo, hi = np.percentile(boots, [2.5, 97.5])
    return float(allx.mean()), float(lo), float(hi)


def summary(values) -> dict:
    x = np.asarray([v for v in values if not np.isnan(v)], dtype=float)
    m, lo, hi, method = mean_ci(x)
    return {"n": int(len(x)), "mean": m, "ci_low": lo, "ci_high": hi, "ci_method": method,
            "median": float(np.median(x)) if len(x) else float("nan"), "min": float(x.min()) if len(x) else float("nan"),
            "share_ge_95": float(np.mean(x >= 0.95)) if len(x) else float("nan")}


def rank_biserial(d: np.ndarray) -> float:
    """Matched-pairs rank-biserial correlation, zero differences split evenly between both sides."""
    d = np.asarray(d, dtype=float)
    if len(d) == 0 or np.all(d == 0):
        return 0.0
    ranks = stats.rankdata(np.abs(d))
    pos = ranks[d > 0].sum() + ranks[d == 0].sum() / 2
    neg = ranks[d < 0].sum() + ranks[d == 0].sum() / 2
    return float((pos - neg) / (pos + neg))


def paired_test(a, b) -> dict:
    """a − b paired by person: Wilcoxon signed-rank (two-sided, zsplit), mean difference with BCa interval, rank-biserial."""
    a, b = np.asarray(a, dtype=float), np.asarray(b, dtype=float)
    ok = ~(np.isnan(a) | np.isnan(b))
    d = a[ok] - b[ok]
    m, lo, hi, method = mean_ci(d)
    if len(d) == 0 or np.all(d == 0):
        p, w = 1.0, float("nan")
    else:
        with warnings.catch_warnings():
            warnings.simplefilter("ignore")
            r = stats.wilcoxon(a[ok], b[ok], zero_method="zsplit", alternative="two-sided")
        p, w = float(r.pvalue), float(r.statistic)
    return {"n": int(len(d)), "mean_diff": m, "ci_low": lo, "ci_high": hi, "ci_method": method,
            "n_better": int(np.sum(d > 0)), "n_worse": int(np.sum(d < 0)), "n_equal": int(np.sum(d == 0)),
            "W": w, "p": p, "rank_biserial": rank_biserial(d)}


def holm(pvalues: dict, alpha: float = 0.05) -> dict:
    """Holm–Bonferroni adjusted p-values and rejections for a family {name: p}."""
    names = sorted(pvalues, key=pvalues.get)
    m = len(names)
    adjusted, running = {}, 0.0
    for k, name in enumerate(names):
        running = max(running, min(1.0, (m - k) * pvalues[name]))
        adjusted[name] = running
    return {name: {"p": pvalues[name], "p_holm": adjusted[name], "reject": adjusted[name] < alpha} for name in pvalues}
