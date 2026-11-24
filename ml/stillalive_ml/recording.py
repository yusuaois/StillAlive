"""Reader for the app's recording-mode files (formats 1–3: CSV plus JSON sidecar) and windowing into labelled windows.

Format 2 adds label transitions and protocol segments, format 3 the context columns; step conditions become `cond_*`.
"""
from __future__ import annotations

import json
from dataclasses import dataclass
from pathlib import Path

import numpy as np
import pandas as pd

from .uci import CLASSES, HOP, WINDOW

COLUMNS_V1 = [
    "timestamp", "acc_x", "acc_y", "acc_z", "gyro_x", "gyro_y", "gyro_z",
    "step_counter", "screen_on", "label_activity", "label_phone_location",
]
COLUMNS_V2 = COLUMNS_V1 + ["label_transition", "segment"]
CONTEXT_COLUMNS = ["screen_unlocked", "screen_on_ms", "charging", "media_active", "proximity_cm", "light_lux",
                   "vendor_pocket", "hw_stationary"]
COLUMNS = COLUMNS_V2 + CONTEXT_COLUMNS
ACTIVITY_LABELS = set(CLASSES)
LOCATION_LABELS = {"POCKET", "DESK", "HAND"}
SEGMENT_STATUSES = {"COMPLETED", "SKIPPED", "ABORTED", "STOPPED"}
USABLE_STATUSES = ("COMPLETED", "STOPPED")
FRAME_MS = 20
MAX_STEP_MS = 30


class RecordingFormatError(ValueError):
    pass


def load_recording(path: str | Path) -> pd.DataFrame:
    """Reads and validates a recording (formats 1–3); older formats get `label_transition = 0` and empty context columns.
    Adds `step_id`, `segment_status` and `cond_<key>` columns from the sidecar, stored in `df.attrs["metadata"]`."""
    path = Path(path)
    header = path.open(encoding="utf-8").readline().strip().split(",")
    if header not in (COLUMNS, COLUMNS_V2, COLUMNS_V1):
        raise RecordingFormatError(f"{path.name}: header {header} is not format 3 {COLUMNS}, 2 or 1")
    df = pd.read_csv(
        path,
        dtype={
            "timestamp": "int64",
            "acc_x": "float64", "acc_y": "float64", "acc_z": "float64",
            "gyro_x": "float64", "gyro_y": "float64", "gyro_z": "float64",
            "step_counter": "Int64", "screen_on": "int8",
            "label_activity": "string", "label_phone_location": "string",
            "label_transition": "int8", "segment": "Int64",
            "screen_unlocked": "Int8", "screen_on_ms": "Int64", "charging": "Int8", "media_active": "Int8",
            "proximity_cm": "float64", "light_lux": "float64", "vendor_pocket": "float64", "hw_stationary": "Int8",
        },
        keep_default_na=False,
        na_values={c: [""] for c in COLUMNS},
    )
    if header == COLUMNS_V1:
        df["label_transition"] = np.zeros(len(df), dtype=np.int8)
        df["segment"] = pd.array([pd.NA] * len(df), dtype="Int64")
    if header != COLUMNS:
        for c in CONTEXT_COLUMNS:
            df[c] = pd.array([pd.NA] * len(df), dtype="Float64")
    if df[["acc_x", "acc_y", "acc_z"]].isna().any().any():
        raise RecordingFormatError(f"{path.name}: acceleration must never be empty")
    if not df["screen_on"].isin([0, 1]).all():
        raise RecordingFormatError(f"{path.name}: screen_on must be 0 or 1")
    if not df["label_transition"].isin([0, 1]).all():
        raise RecordingFormatError(f"{path.name}: label_transition must be 0 or 1")
    unknown_activity = set(df["label_activity"].dropna()) - ACTIVITY_LABELS
    unknown_location = set(df["label_phone_location"].dropna()) - LOCATION_LABELS
    if unknown_activity or unknown_location:
        raise RecordingFormatError(f"{path.name}: unknown labels {sorted(unknown_activity | unknown_location)}")
    if not df["timestamp"].is_monotonic_increasing or df["timestamp"].duplicated().any():
        raise RecordingFormatError(f"{path.name}: timestamps must be strictly increasing")

    sidecar = path.with_suffix(".json")
    metadata = json.loads(sidecar.read_text(encoding="utf-8")) if sidecar.exists() else None
    df.attrs["metadata"] = metadata
    df.attrs["name"] = path.stem
    segments = segment_table(metadata)
    if not segments.empty:
        unknown = set(df["segment"].dropna()) - set(segments.index)
        if unknown:
            raise RecordingFormatError(f"{path.name}: segments {sorted(unknown)} are not in the sidecar")
    df["step_id"] = df["segment"].map(segments["stepId"]).astype("string") if not segments.empty else pd.array([pd.NA] * len(df), dtype="string")
    df["segment_status"] = df["segment"].map(segments["status"]).astype("string") if not segments.empty else pd.array([pd.NA] * len(df), dtype="string")
    for key, values in condition_table(segments).items():
        df[f"cond_{key}"] = df["segment"].map(values).astype("string")
    return df


def condition_table(segments: pd.DataFrame) -> dict[str, pd.Series]:
    """Step conditions per segment: {key: Series(segment → value)} (empty if the protocol has none)."""
    if segments.empty or "conditions" not in segments:
        return {}
    keys = sorted({k for c in segments["conditions"] if isinstance(c, dict) for k in c})
    return {k: segments["conditions"].map(lambda c, k=k: c.get(k) if isinstance(c, dict) else None) for k in keys}


def segment_table(metadata: dict | None) -> pd.DataFrame:
    """The sidecar's protocol segments indexed by segment number (empty for free recordings); a segment without a
    status was cut off and counts as STOPPED."""
    rows = (metadata or {}).get("segments") or []
    if not rows:
        return pd.DataFrame(columns=["stepIndex", "stepId", "activity", "location", "start", "end", "status", "countSteps"])
    table = pd.DataFrame(rows).set_index("segment")
    table["status"] = table["status"].fillna("STOPPED")
    bad = set(table["status"]) - SEGMENT_STATUSES
    if bad:
        raise RecordingFormatError(f"unknown segment status {sorted(bad)}")
    return table


def usable_mask(df: pd.DataFrame, exclude_transition: bool = True, statuses: tuple[str, ...] = USABLE_STATUSES) -> np.ndarray:
    """Frames whose labels may be used: not in a transition; in a usable segment (or outside any protocol segment)."""
    ok = np.ones(len(df), dtype=bool)
    if exclude_transition:
        ok &= df["label_transition"].to_numpy() == 0
    status = df["segment_status"]
    in_segment = df["segment"].notna().to_numpy()
    ok &= ~in_segment | status.isin(list(statuses)).fillna(False).to_numpy(dtype=bool)
    return ok


@dataclass(frozen=True)
class RecordingWindows:
    """N windows: `start` in epoch ms, `acc` (N, 128, 3) in m/s², `gyro` in rad/s or None without a gyroscope;
    labels, segment and step id are None when the window has no single value."""
    start: np.ndarray
    acc: np.ndarray
    gyro: np.ndarray | None
    activity: np.ndarray
    location: np.ndarray
    segment: np.ndarray
    step_id: np.ndarray

    def __len__(self) -> int:
        return len(self.start)


def _window_label(values: pd.Series, policy: str):
    present = values.dropna()
    if policy == "pure":
        return present.iloc[0] if len(present) == len(values) and present.nunique() == 1 else None
    if policy == "majority":
        if present.empty:
            return None
        top = present.value_counts()
        return top.index[0] if top.iloc[0] * 2 > len(values) else None
    raise ValueError(f"unknown label policy {policy!r}")


def to_windows(df: pd.DataFrame, label_policy: str = "pure", exclude_transition: bool = True,
               statuses: tuple[str, ...] = USABLE_STATUSES) -> RecordingWindows:
    """Cuts continuous runs (no gap > `MAX_STEP_MS`) into 128-frame windows with hop 64, as in UCI HAR.
    `pure` labels a window only if all frames agree, `majority` if more than half do; unusable frames are unlabelled."""
    usable = usable_mask(df, exclude_transition, statuses)
    activity_col = df["label_activity"].where(usable)
    location_col = df["label_phone_location"].where(usable)
    segment_col = df["segment"].astype("object").where(df["segment"].notna(), None)
    step_col = df["step_id"].astype("object").where(df["step_id"].notna(), None)

    steps = np.diff(df["timestamp"].to_numpy())
    breaks = np.flatnonzero(steps > MAX_STEP_MS) + 1
    run_bounds = zip(np.r_[0, breaks], np.r_[breaks, len(df)])
    has_gyro = not df[["gyro_x", "gyro_y", "gyro_z"]].isna().any().any()
    acc_all = df[["acc_x", "acc_y", "acc_z"]].to_numpy()
    gyro_all = df[["gyro_x", "gyro_y", "gyro_z"]].to_numpy() if has_gyro else None
    ts = df["timestamp"].to_numpy()

    starts, acc, gyro, activity, location, segment, step_id = [], [], [], [], [], [], []
    for begin, end in run_bounds:
        for s in range(begin, end - WINDOW + 1, HOP):
            e = s + WINDOW
            starts.append(int(ts[s]))
            acc.append(acc_all[s:e])
            if has_gyro:
                gyro.append(gyro_all[s:e])
            activity.append(_window_label(activity_col.iloc[s:e], label_policy))
            location.append(_window_label(location_col.iloc[s:e], label_policy))
            segs = segment_col.iloc[s:e]
            seg = segs.iloc[0] if segs.notna().all() and segs.nunique() == 1 else None
            segment.append(None if seg is None else int(seg))
            step_id.append(step_col.iloc[s] if seg is not None else None)
    empty = np.empty((0, WINDOW, 3))
    return RecordingWindows(
        start=np.asarray(starts, dtype=np.int64),
        acc=np.asarray(acc) if acc else empty,
        gyro=(np.asarray(gyro) if gyro else empty) if has_gyro else None,
        activity=np.asarray(activity, dtype=object),
        location=np.asarray(location, dtype=object),
        segment=np.asarray(segment, dtype=object),
        step_id=np.asarray(step_id, dtype=object),
    )


def find_recordings(root: str | Path) -> list[Path]:
    """All `rec-*.csv` files below `root`, sorted by path."""
    return sorted(Path(root).rglob("rec-*.csv"))
