"""Own recordings as the v2 recognizer sees them: every window in recording order with spec-v2 features and context.

The context of a window comes from the frames of its last hop; short gyroscope gaps can be filled by interpolation.
"""
from __future__ import annotations

from dataclasses import dataclass, field
from pathlib import Path

import numpy as np
import pandas as pd

from . import features_v2 as f2
from .recording import find_recordings, load_recording, segment_table, to_windows
from .recognizer_v2 import Context

NEAR_BELOW_CM = 1.0
HOP = 64
MAX_GYRO_GAP = 25


@dataclass
class OwnSession:
    name: str
    subject: str
    phone: str
    df: pd.DataFrame = field(repr=False)
    meta: dict = field(repr=False)
    has_gyro: bool
    start: np.ndarray = field(repr=False)        # window start, epoch ms
    run: np.ndarray = field(repr=False)
    features: np.ndarray = field(repr=False)
    activity: np.ndarray = field(repr=False)
    location: np.ndarray = field(repr=False)
    step_id: np.ndarray = field(repr=False)
    scenario: np.ndarray = field(repr=False)
    person: np.ndarray = field(repr=False)
    contexts: list = field(repr=False)

    def __len__(self) -> int:
        return len(self.start)


def _fill_gyro(df: pd.DataFrame) -> pd.DataFrame:
    cols = ["gyro_x", "gyro_y", "gyro_z"]
    if not df[cols].isna().any().any():
        return df
    out = df.copy()
    out[cols] = out[cols].interpolate(limit=MAX_GYRO_GAP, limit_area="inside")
    return out


def _contexts(df: pd.DataFrame, starts: np.ndarray) -> list[Context]:
    index = pd.Index(df["timestamp"].to_numpy()).get_indexer(starts)
    prox = pd.to_numeric(df["proximity_cm"], errors="coerce").to_numpy(dtype=float)
    on = df["screen_on"].to_numpy(dtype=float)
    unlocked = pd.to_numeric(df["screen_unlocked"], errors="coerce").to_numpy(dtype=float)
    media = pd.to_numeric(df["media_active"], errors="coerce").to_numpy(dtype=float)
    out = []
    for i in index:
        a, b = i + HOP, i + 2 * HOP
        p = prox[a:b]
        p = p[~np.isnan(p)]
        near = None if len(p) == 0 else bool((p < NEAR_BELOW_CM).any())
        last = b - 1
        u = unlocked[a - 1:b]
        m = media[a - 1:b]
        screen = "UNLOCKED" if unlocked[last] == 1 else ("ON" if on[last] == 1 else "OFF")
        if np.isnan(unlocked[last]):
            screen = "ON" if on[last] == 1 else "OFF"
        out.append(Context(
            proximity_near=near,
            screen=screen,
            media_playing=None if np.isnan(media[last]) else bool(media[last] == 1),
            unlocked_event=bool(np.any((np.nan_to_num(u[1:]) == 1) & (np.nan_to_num(u[:-1]) == 0))),
            media_start_event=bool(np.any((np.nan_to_num(m[1:]) == 1) & (np.nan_to_num(m[:-1]) == 0))),
        ))
    return out


def load_session(path: Path, fill_gyro_gaps: bool = True) -> OwnSession:
    df = load_recording(path)
    meta = df.attrs.get("metadata") or {}
    if fill_gyro_gaps:
        df = _fill_gyro(df)
    w = to_windows(df)
    has_gyro = w.gyro is not None
    x = f2.extract_batch(w.acc, w.gyro)
    ts = df["timestamp"].to_numpy()
    breaks = np.flatnonzero(np.diff(ts) > 30) + 1
    run_of_frame = np.zeros(len(df), dtype=int)
    for k, b in enumerate(breaks, start=1):
        run_of_frame[b:] = k
    frame = pd.Index(ts).get_indexer(w.start)
    segs = segment_table(meta)

    def cond(key):
        col = f"cond_{key}"
        if col not in df:
            return np.full(len(w), None, dtype=object)
        v = df[col].iloc[frame + 64].to_numpy(dtype=object)
        return np.array([None if pd.isna(e) else str(e) for e in v], dtype=object)

    md = meta.get("metadata") or {}
    return OwnSession(
        name=path.stem, subject=str(md.get("subject") or "?"), phone=str((meta.get("device") or {}).get("model") or "?"),
        df=df, meta=meta, has_gyro=has_gyro, start=w.start, run=run_of_frame[frame], features=x,
        activity=w.activity, location=w.location, step_id=w.step_id, scenario=cond("scenario"), person=cond("person"),
        contexts=_contexts(df, w.start),
    )


def load_all(root: Path, fill_gyro_gaps: bool = True) -> list[OwnSession]:
    return [load_session(p, fill_gyro_gaps) for p in find_recordings(root)]


def segments(session: OwnSession) -> pd.DataFrame:
    return segment_table(session.meta)
