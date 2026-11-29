"""Loading the datasets into one window format (PLAN.md section 2).

Every dataset becomes a `Windows` object: one row of metadata per 2.56 s window in run order, the 45 spec-v1 features
and the 23 spec-v2 features computed by the app's Python reference (`ml/stillalive_ml`), and for the own recordings
the recorded context. External runs are uniformly sampled at 50 Hz before windowing.
"""
from __future__ import annotations

import pickle
import re
from dataclasses import dataclass, field
from pathlib import Path

import numpy as np
import pandas as pd
from joblib import Parallel, delayed

from . import paths

paths.use_reference_implementation()
from stillalive_ml import features as f1  # noqa: E402
from stillalive_ml import features_v2 as f2  # noqa: E402
from stillalive_ml.recognizer_v2 import Context  # noqa: E402

WINDOW, HOP, FRAME_MS = 128, 64, 20
WINDOW_MS = WINDOW * FRAME_MS
G = 9.80665

MS_CLASSES = {"dws": "WALKING_DOWNSTAIRS", "ups": "WALKING_UPSTAIRS", "wlk": "WALKING", "sit": "SITTING",
              "std": "STANDING", "jog": "RUNNING"}
MS_TRIM_MS = 2_000
MS_CALIBRATION = {"std_14": "STAND", "sit_13": "SIT", "wlk_15": "WALK"}

RW_CLASSES = {"climbingdown": "WALKING_DOWNSTAIRS", "climbingup": "WALKING_UPSTAIRS", "walking": "WALKING",
              "sitting": "SITTING", "standing": "STANDING", "lying": "LYING", "running": "RUNNING"}
RW_TRIM_START_MS, RW_TRIM_END_MS = 45_000, 30_000
RW_CALIBRATION = {"standing": "STAND", "sitting": "SIT", "walking": "WALK"}

SETTLE_MS = 5_000
CALIBRATION_MS = {"STAND": 30_000, "SIT": 30_000, "WALK": 40_000}


@dataclass
class Run:
    """One continuous recording at 50 Hz: acceleration incl. gravity (m/s², Android device frame), gyro (rad/s)."""
    person: str
    run: str
    activity: str
    acc: np.ndarray = field(repr=False)
    gyro: np.ndarray = field(repr=False)
    t0_ms: int = 0
    info: dict = field(default_factory=dict)


@dataclass
class Windows:
    """Windows of one dataset in run order. `meta` columns: person, run, start_ms, activity ('' = unlabelled),
    location, scored, calib ('' / STAND / SIT / WALK) and dataset-specific information."""
    dataset: str
    meta: pd.DataFrame
    f1: np.ndarray = field(repr=False)        # (N, 45) spec v1, `full`
    f2: np.ndarray = field(repr=False)        # (N, 23) spec v2, `full`; `acc_only` = the first 19 columns
    contexts: list | None = field(default=None, repr=False)

    def __len__(self) -> int:
        return len(self.meta)

    def persons(self) -> list[str]:
        return sorted(self.meta["person"].unique())

    def runs(self, mask: np.ndarray | None = None) -> list[np.ndarray]:
        """Window indices of every run (in order), restricted to runs that contain a window of `mask`."""
        runs = self.meta["run"].to_numpy()
        keep = set(runs[mask]) if mask is not None else None
        out, seen = [], {}
        for i, r in enumerate(runs):
            if keep is not None and r not in keep:
                continue
            seen.setdefault(r, []).append(i)
        for r, idx in seen.items():
            out.append(np.asarray(idx))
        return out

    def subset(self, mask: np.ndarray) -> "Windows":
        idx = np.flatnonzero(mask)
        return Windows(self.dataset, self.meta.iloc[idx].reset_index(drop=True), self.f1[idx], self.f2[idx],
                       None if self.contexts is None else [self.contexts[i] for i in idx])


# ---------------------------------------------------------------------------------------------------- features

_GRAV = [f1.ACC_FEATURES.index(n) for n in ("grav_x", "grav_y", "grav_z")]


def v2_from_v1(x1: np.ndarray) -> np.ndarray:
    """Spec-v2 features from spec-v1 features (`full`), exactly as `features_v2.extract` builds them."""
    acc = x1[:, :len(f1.ACC_FEATURES)]
    gyro = x1[:, len(f1.ACC_FEATURES):]
    unit = acc[:, _GRAV]
    geometry = np.stack([np.abs(unit[:, 1]), np.max(np.abs(unit), axis=1)], axis=1)
    return np.hstack([acc[:, f2._V1_ACC_INDEX], geometry, gyro[:, f2._V1_GYRO_INDEX]])


def _features(acc_w: np.ndarray, gyro_w: np.ndarray) -> np.ndarray:
    return f1.extract_batch(acc_w, gyro_w)


def window_starts(n: int) -> np.ndarray:
    return np.arange(0, n - WINDOW + 1, HOP)


def windows_of_runs(dataset: str, runs: list[Run], trim_start_ms: int, trim_end_ms: int, calibration: dict,
                    n_jobs: int = -1) -> Windows:
    """Cuts every run into windows, computes the features in parallel, marks scored and calibration windows."""
    def one(run: Run):
        s = window_starts(len(run.acc))
        if len(s) == 0:
            return None
        idx = s[:, None] + np.arange(WINDOW)[None, :]
        return _features(run.acc[idx], run.gyro[idx])

    feats = Parallel(n_jobs=n_jobs)(delayed(one)(r) for r in runs)
    rows, blocks = [], []
    for run, x in zip(runs, feats):
        if x is None:
            continue
        s = window_starts(len(run.acc))
        rel = s * FRAME_MS
        duration = len(run.acc) * FRAME_MS
        region = (rel >= trim_start_ms) & (rel + WINDOW_MS <= duration - trim_end_ms)
        step = calibration.get(run.info.get("calibration_key", ""), "")
        calib = np.full(len(s), "", dtype=object)
        if step:
            a = trim_start_ms + SETTLE_MS
            calib[(rel >= a) & (rel + WINDOW_MS <= a + CALIBRATION_MS[step]) & region] = step
        scored = region & (calib == "")
        for i in range(len(s)):
            rows.append({"person": run.person, "run": f"{run.person}/{run.run}", "start_ms": int(run.t0_ms + rel[i]),
                         "rel_ms": int(rel[i]), "activity": run.activity, "location": "POCKET",
                         "region": bool(region[i]), "scored": bool(scored[i]), "calib": calib[i], **run.info})
        blocks.append(x)
    x1 = np.vstack(blocks)
    return Windows(dataset, pd.DataFrame(rows), x1, v2_from_v1(x1))


# ---------------------------------------------------------------------------------------------------- MotionSense

def load_motionsense_runs(root: Path) -> list[Run]:
    """One run per trial file. Android-convention acceleration a = −g0 · (gravity + userAcceleration)."""
    runs = []
    base = root / "motionsense" / "A_DeviceMotion_data"
    for trial_dir in sorted(base.iterdir(), key=lambda p: (p.name.split("_")[0], int(p.name.split("_")[1]))):
        code = trial_dir.name.split("_")[0]
        for f in sorted(trial_dir.glob("sub_*.csv"), key=lambda p: int(p.stem.split("_")[1])):
            sub = int(f.stem.split("_")[1])
            d = pd.read_csv(f)
            grav = d[["gravity.x", "gravity.y", "gravity.z"]].to_numpy(float)
            user = d[["userAcceleration.x", "userAcceleration.y", "userAcceleration.z"]].to_numpy(float)
            gyro = d[["rotationRate.x", "rotationRate.y", "rotationRate.z"]].to_numpy(float)
            runs.append(Run(f"MS{sub:02d}", trial_dir.name, MS_CLASSES[code], -G * (grav + user), gyro,
                            info={"trial": trial_dir.name, "calibration_key": trial_dir.name}))
    return runs


def load_motionsense(root: Path) -> Windows:
    return windows_of_runs("MotionSense", load_motionsense_runs(root), MS_TRIM_MS, MS_TRIM_MS, MS_CALIBRATION)


# ---------------------------------------------------------------------------------------------------- RealWorld

def _read_rw(path: Path) -> tuple[np.ndarray, np.ndarray]:
    d = pd.read_csv(path)
    return d["attr_time"].to_numpy(np.int64), d[["attr_x", "attr_y", "attr_z"]].to_numpy(float)


def uniform_times(t: np.ndarray) -> np.ndarray:
    """Sample times spread evenly between the first and last delivery timestamp (the files deliver samples in bursts;
    the sample count per second is constant)."""
    return np.linspace(float(t[0]), float(t[-1]), len(t))


def resample(ta: np.ndarray, a: np.ndarray, tg: np.ndarray, g: np.ndarray) -> tuple[int, np.ndarray, np.ndarray]:
    """Both streams onto a common grid of epoch multiples of 20 ms over their overlap (linear interpolation)."""
    start = int(np.ceil(max(ta[0], tg[0]) / FRAME_MS) * FRAME_MS)
    end = int(np.floor(min(ta[-1], tg[-1]) / FRAME_MS) * FRAME_MS)
    grid = np.arange(start, end + 1, FRAME_MS, dtype=float)
    acc = np.stack([np.interp(grid, ta, a[:, k]) for k in range(3)], axis=1)
    gyro = np.stack([np.interp(grid, tg, g[:, k]) for k in range(3)], axis=1)
    return start, acc, gyro


def pair_parts(acc_parts: list, gyro_parts: list) -> list[tuple[int, int]]:
    """Pairs accelerometer and gyroscope parts by the largest time overlap (file order is not reliable)."""
    pairs = []
    for i, (ta, _) in enumerate(acc_parts):
        overlaps = [min(ta[-1], tg[-1]) - max(ta[0], tg[0]) for tg, _ in gyro_parts]
        j = int(np.argmax(overlaps))
        if overlaps[j] <= 0:
            raise ValueError("no overlapping gyroscope part")
        pairs.append((i, j))
    if len({j for _, j in pairs}) != len(pairs):
        raise ValueError("a gyroscope part was paired twice")
    return pairs


def load_realworld_runs(root: Path) -> list[Run]:
    runs = []
    base = root / "realworld" / "thigh"
    for n in range(1, 16):
        d = base / f"proband{n}"
        for act in RW_CLASSES:
            pattern = re.compile(rf"(acc|gyr)_{act}(?:_(\d))?_thigh\.csv")
            files = {"acc": [], "gyr": []}
            for f in sorted(d.iterdir()):
                m = pattern.fullmatch(f.name)
                if m:
                    files[m.group(1)].append((int(m.group(2) or 0), f))
            acc_parts = [_read_rw(f) for _, f in sorted(files["acc"])]
            gyro_parts = [_read_rw(f) for _, f in sorted(files["gyr"])]
            acc_parts = [(uniform_times(t), x) for t, x in acc_parts]
            gyro_parts = [(uniform_times(t), x) for t, x in gyro_parts]
            pairs = pair_parts(acc_parts, gyro_parts)
            for k, (i, j) in enumerate(sorted(pairs, key=lambda p: acc_parts[p[0]][0][0])):
                start, acc, gyro = resample(*acc_parts[i], *gyro_parts[j])
                name = act if len(pairs) == 1 else f"{act}_{k + 1}"
                runs.append(Run(f"RW{n:02d}", name, RW_CLASSES[act], acc, gyro, start,
                                info={"trial": name, "calibration_key": act if len(pairs) == 1 else ""}))
    return runs


def load_realworld(root: Path) -> Windows:
    return windows_of_runs("RealWorld", load_realworld_runs(root), RW_TRIM_START_MS, RW_TRIM_END_MS, RW_CALIBRATION)


# ---------------------------------------------------------------------------------------------------- own recordings

def own_sessions(own_dir: Path) -> list:
    from stillalive_ml import own
    sessions = own.load_all(own_dir)
    if not sessions:
        raise SystemExit(f"no own recordings in {own_dir}")
    return sessions


def load_own(own_dir: Path) -> Windows:
    """All own sessions (pocket and desk protocols) as windows with recorded context; scored = labelled pocket windows
    of the pocket protocol outside the calibration windows, as in `ml/train_v2.py`."""
    from stillalive_ml.recording import to_windows
    import train_v2

    sessions = own_sessions(own_dir)
    rows, x1s, x2s, contexts = [], [], [], []
    for s in sessions:
        if not s.has_gyro:
            raise SystemExit(f"{s.name}: no gyroscope")
        w = to_windows(s.df)
        if not np.array_equal(w.start, s.start):
            raise AssertionError(f"{s.name}: windows differ from the session's")
        x1 = f1.extract_batch(w.acc, w.gyro)
        if not np.allclose(v2_from_v1(x1), s.features, rtol=1e-9, atol=1e-12):
            raise AssertionError(f"{s.name}: spec-v2 features differ")
        labelled = train_v2.own_labelled(s)
        pocket_protocol = bool((s.location == "POCKET").any())
        calib = np.full(len(s), "", dtype=object)
        if pocket_protocol:
            for step, name in train_v2.CALIBRATION_STEPS.items():
                calib[train_v2.step_windows(s, name, CALIBRATION_MS[step])] = step
        scored = labelled & (s.location.astype(str) == "POCKET") & (calib == "") & pocket_protocol
        for i in range(len(s)):
            rows.append({"person": s.subject, "run": f"{s.subject}/{s.name}/{s.run[i]}", "start_ms": int(s.start[i]),
                         "rel_ms": int(s.start[i] - s.start[0]), "activity": s.activity[i] or "",
                         "location": str(s.location[i]), "scored": bool(scored[i]), "calib": calib[i],
                         "trial": s.name, "session": s.name, "labelled": bool(labelled[i]),
                         "pocket_protocol": pocket_protocol})
        x1s.append(x1)
        x2s.append(s.features)
        contexts += s.contexts
    meta = pd.DataFrame(rows)
    return Windows("Own", meta, np.vstack(x1s), np.vstack(x2s), contexts)


# ---------------------------------------------------------------------------------------------------- UCI HAR

def load_uci(uci_dir: Path) -> Windows:
    """All 10 299 UCI HAR windows (waist), for training only."""
    from stillalive_ml.uci import load_split
    metas, x1s = [], []
    for split in ("train", "test"):
        s = load_split(split, root=uci_dir)
        x1s.append(f1.extract_batch(s.acc, s.gyro))
        metas.append(pd.DataFrame({"person": [f"UCI{k:02d}" for k in s.subjects], "run": [f"UCI{k:02d}" for k in s.subjects],
                                   "start_ms": 0, "rel_ms": 0, "activity": s.activities, "location": "WAIST",
                                   "scored": False, "calib": "", "split": split}))
    x1 = np.vstack(x1s)
    return Windows("UCI", pd.concat(metas, ignore_index=True), x1, v2_from_v1(x1))


# ---------------------------------------------------------------------------------------------------- cache

CACHE_VERSION = 2  # raise whenever the window format or the preprocessing changes


def cached(name: str, build, refresh: bool = False):
    path = paths.OUT_DIR / "cache" / f"{name}_v{CACHE_VERSION}.pkl"
    if path.exists() and not refresh:
        with path.open("rb") as f:
            return pickle.load(f)
    obj = build()
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("wb") as f:
        pickle.dump(obj, f, protocol=pickle.HIGHEST_PROTOCOL)
    return obj


def public_context() -> Context:
    """The phone is in a pocket (design condition); no screen or media events."""
    return Context(proximity_near=True)
