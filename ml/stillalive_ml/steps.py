"""Software step detection, the reference of the app's `StepDetector` for devices without a hardware step counter.

Also builds cadence statistics of the replay assets and writes the golden parity cases for the Kotlin port.
"""
from __future__ import annotations

import json
import math
from dataclasses import dataclass, field
from pathlib import Path

import numpy as np

FRAME_MS = 20
BASELINE_TAU_S = 1.0
SMOOTH_SAMPLES = 5
THRESHOLD = 1.0           # m/s^2 above the baseline
MIN_INTERVAL_MS = 300     # at most 200 steps/min
MAX_INTERVAL_MS = 1_200   # at least 50 steps/min within a run
CONFIRM_STEPS = 4

REPO_ROOT = Path(__file__).resolve().parents[2]
ASSETS = REPO_ROOT / "app" / "src" / "main" / "assets" / "replay"
GOLDEN = REPO_ROOT / "core" / "sensing" / "src" / "test" / "resources" / "steps_golden.json"


@dataclass
class StepDetector:
    """Streaming detector on 50 Hz acceleration in m/s²: |a| minus a 1 s EMA baseline, 5-sample mean, peak above
    `THRESHOLD`; steps count once `CONFIRM_STEPS` peaks keep the rhythm. `push(t_ms, ax, ay, az)` returns the step
    times (ms) confirmed by that frame."""

    alpha: float = field(default=1.0 - math.exp(-(FRAME_MS / 1000.0) / BASELINE_TAU_S))
    baseline: float | None = None
    window: list[float] = field(default_factory=list)
    prev2: float | None = None
    prev1: float | None = None
    prev1_t: int = 0
    last_candidate: int | None = None
    pending: list[int] = field(default_factory=list)
    confirmed: bool = False

    def reset(self) -> None:
        self.baseline = None
        self.window = []
        self.prev2 = None
        self.prev1 = None
        self.prev1_t = 0
        self.last_candidate = None
        self.pending = []
        self.confirmed = False

    def push(self, t: int, ax: float, ay: float, az: float) -> list[int]:
        m = math.sqrt(ax * ax + ay * ay + az * az)
        if self.baseline is None:
            self.baseline = m
        self.baseline = self.baseline + self.alpha * (m - self.baseline)
        d = m - self.baseline
        self.window.append(d)
        if len(self.window) > SMOOTH_SAMPLES:
            self.window.pop(0)
        s = sum(self.window) / len(self.window)
        steps: list[int] = []
        if self.prev2 is not None and self.prev1 is not None:
            if self.prev1 > self.prev2 and self.prev1 >= s and self.prev1 > THRESHOLD:
                steps = self._candidate(self.prev1_t)
        self.prev2 = self.prev1
        self.prev1 = s
        self.prev1_t = t
        return steps

    def _candidate(self, t: int) -> list[int]:
        last = self.last_candidate
        if last is not None and t - last < MIN_INTERVAL_MS:
            return []
        self.last_candidate = t
        if last is None or t - last > MAX_INTERVAL_MS:
            self.pending = [t]
            self.confirmed = False
            return []
        if self.confirmed:
            return [t]
        self.pending.append(t)
        if len(self.pending) >= CONFIRM_STEPS:
            self.confirmed = True
            out = self.pending
            self.pending = []
            return out
        return []


def detect(acc: np.ndarray, t0: int = 0) -> list[int]:
    """Step times (ms) for a continuous (N, 3) acceleration array at 50 Hz starting at `t0`."""
    det = StepDetector()
    out: list[int] = []
    for i, (ax, ay, az) in enumerate(acc):
        out += det.push(t0 + i * FRAME_MS, float(ax), float(ay), float(az))
    return out


def load_replay_segments(assets: Path = ASSETS) -> list[dict]:
    """The stitched UCI test segments the app replays: dicts with activity, subject and acc (m/s^2)."""
    index = json.loads((assets / "index.json").read_text(encoding="utf-8"))
    raw = np.fromfile(assets / "samples.bin", dtype="<i2").reshape(-1, 6)
    scale = np.array([c["scale"] for c in index["channels"]])
    data = raw * scale
    return [
        {"id": s["id"], "activity": s["activity"], "subject": s["subject"], "acc": data[s["offset"]:s["offset"] + s["length"], :3]}
        for s in index["segments"]
    ]


def cadence_report(segments: list[dict]) -> dict:
    """Steps per minute per activity over the replay segments (walking: whole segment; still: false steps)."""
    out: dict[str, dict] = {}
    for activity in sorted({s["activity"] for s in segments}):
        segs = [s for s in segments if s["activity"] == activity]
        steps = sum(len(detect(s["acc"])) for s in segs)
        minutes = sum(len(s["acc"]) for s in segs) * FRAME_MS / 60_000
        per_segment = [len(detect(s["acc"])) / (len(s["acc"]) * FRAME_MS / 60_000) for s in segs]
        out[activity] = {"segments": len(segs), "minutes": round(minutes, 2), "steps": steps,
                         "perMinute": round(steps / minutes, 1) if minutes else None,
                         "perSegmentP10": round(float(np.percentile(per_segment, 10)), 1),
                         "perSegmentP90": round(float(np.percentile(per_segment, 90)), 1)}
    return out


def export_step_golden(path: Path = GOLDEN, assets: Path = ASSETS) -> dict:
    """Parity cases for the Kotlin port: a few replay segments with their expected step frame indices."""
    segments = load_replay_segments(assets)
    chosen = []
    for activity, n in (("WALKING", 3), ("WALKING_UPSTAIRS", 1), ("WALKING_DOWNSTAIRS", 1), ("SITTING", 1), ("STANDING", 1), ("LYING", 1)):
        chosen += [s for s in segments if s["activity"] == activity][:n]
    cases = []
    for s in chosen:
        acc = np.round(s["acc"], 4)  # rounded as stored in the golden file, so both sides run on the same input
        steps = detect(acc)
        cases.append({"segment": s["id"], "activity": s["activity"], "acc": acc.tolist(),
                      "stepFrames": [t // FRAME_MS for t in steps]})
    golden = {"format": "stillalive.steps-golden/1",
              "parameters": {"baselineTauS": BASELINE_TAU_S, "smoothSamples": SMOOTH_SAMPLES, "threshold": THRESHOLD,
                             "minIntervalMs": MIN_INTERVAL_MS, "maxIntervalMs": MAX_INTERVAL_MS, "confirmSteps": CONFIRM_STEPS},
              "cases": cases}
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(golden), encoding="utf-8")
    return golden
