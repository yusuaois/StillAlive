"""Synthetic guided recordings in the app's recording format, for testing the evaluation pipeline without real data.

Crude physics, never used for training: the numbers in a fixture report are meaningless by construction.
"""
from __future__ import annotations

import json
from pathlib import Path

import numpy as np

from .recording import COLUMNS

G = 9.80665
FRAME_MS = 20
REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_PROTOCOL = REPO_ROOT / "app" / "src" / "main" / "assets" / "protocols" / "pocket_default.json"
DESK_PROTOCOL = REPO_ROOT / "app" / "src" / "main" / "assets" / "protocols" / "desk_scenarios.json"

WALKING = {"WALKING", "WALKING_UPSTAIRS", "WALKING_DOWNSTAIRS"}


def _gravity(activity: str | None, location: str, facing: str, top: str) -> np.ndarray:
    """Unit gravity direction in the device frame (x right, y up along the screen, z out of the screen)."""
    sy = 1.0 if top == "UP" else -1.0
    sz = 1.0 if facing == "OUTWARD" else -1.0
    if location == "DESK":
        return np.array([0.0, 0.0, 1.0])
    if location == "HAND":
        return np.array([0.05, 0.65, 0.75]) / np.linalg.norm([0.05, 0.65, 0.75])
    if activity in ("SITTING",):
        v = np.array([0.1, 0.25 * sy, 0.95 * sz])
    elif activity == "LYING":
        v = np.array([0.9, 0.1 * sy, 0.4 * sz])
    else:
        v = np.array([0.05, 0.97 * sy, 0.2 * sz])
    return v / np.linalg.norm(v)


def _signal(rng, n: int, activity: str | None, location: str, facing: str, top: str, walking: bool,
            conditions: dict | None = None):
    t = np.arange(n) * FRAME_MS / 1000.0
    conditions = conditions or {}
    g = _gravity(activity, location, facing, top) * G
    if conditions.get("phonePose") == "UPRIGHT":
        g = np.array([0.0, 0.9, 0.44]) / np.linalg.norm([0.0, 0.9, 0.44]) * G
    still = location == "DESK"
    acc = np.tile(g, (n, 1)) + rng.normal(0, 0.006 if still else 0.04, (n, 3))
    gyro = rng.normal(0, 0.002 if still else 0.01, (n, 3))
    if location == "DESK":
        if conditions.get("deskActivity") == "TYPING":
            bursts = (np.sin(2 * np.pi * 0.7 * t) > 0.2).astype(float)
            acc += (0.05 * bursts * np.sin(2 * np.pi * 7.0 * t))[:, None] * np.array([0.3, 0.3, 1.0])
        if conditions.get("deskActivity") == "PHONE_USE":
            taps = (rng.random(n) < 0.02).astype(float)
            acc += np.convolve(taps, np.hanning(9), "same")[:, None] * np.array([0.05, 0.05, 0.4])
    if location != "DESK" or activity is None:
        sway = 0.15 if location == "HAND" else 0.05
        acc += sway * np.sin(2 * np.pi * 0.3 * t)[:, None] * rng.normal(1, 0.1, 3)
    if walking and location != "DESK":
        cadence = 1.8 if activity in (None, "WALKING") else 1.5
        amp = 3.0 if activity in ("WALKING_UPSTAIRS", "WALKING_DOWNSTAIRS") else 2.2
        phase = 2 * np.pi * (cadence / 2) * t  # stride = two steps
        acc += np.stack([0.6 * amp * np.sin(phase), amp * np.abs(np.sin(phase)) - amp * 0.64, 0.4 * amp * np.cos(phase)], axis=1)
        gyro += np.stack([1.2 * np.sin(phase + 0.3), 0.4 * np.cos(phase), 0.8 * np.sin(phase)], axis=1)
    return acc, gyro


def synthetic_recording(out_dir: str | Path, name: str, subject: str = "P1", facing: str = "THIGH", top: str = "UP",
                        pocket: str = "LEFT", protocol_path: Path = DEFAULT_PROTOCOL, time_scale: float = 0.25,
                        seed: int = 0, t0: int = 1_795_000_000_000) -> Path:
    """Writes `<name>.csv` and `<name>.json` like a guided recording of the app; step durations are multiplied by
    `time_scale` (minimum 10 s; step-count segments keep their length). Returns the CSV path."""
    rng = np.random.default_rng(seed)
    protocol = json.loads(Path(protocol_path).read_text(encoding="utf-8"))
    transition_ms = protocol.get("transitionSeconds", 3) * 1000
    rows = []
    segments, label_changes = [], []
    t = t0
    counter, counted, pending, last_report = 50_000, 0, 0, t0
    seg_no = 0
    screen_on_since = None
    for index, step in enumerate(protocol["steps"]):
        activity, location = step.get("activity"), step["location"]
        count = step.get("countSteps")
        prep = int(step.get("prepareSeconds", 0) * time_scale * 1000)
        seconds = step["seconds"] if count else max(10, step["seconds"] * time_scale)
        run = int(seconds * 1000)
        phases = []
        if prep > 0:
            phases.append((prep, None, None, None, False))
        seg_no += 1
        walking = activity in WALKING or count is not None
        phases.append((run, activity, location, seg_no, walking))
        cond = step.get("conditions", {})
        segments.append({"segment": seg_no, "stepIndex": index, "stepId": step["id"], "activity": activity, "location": location,
                         "plannedSeconds": step["seconds"], "start": t + prep, "end": t + prep + run, "status": "COMPLETED",
                         "pausedMs": 0, "countSteps": count, "conditions": cond})
        for duration, act, loc, seg, walk in phases:
            n = duration // FRAME_MS
            if seg is not None:
                label_changes.append({"at": t, "activity": act, "location": loc, "segment": seg})
            elif not label_changes or label_changes[-1]["segment"] is not None:
                label_changes.append({"at": t, "activity": None, "location": None, "segment": None})
            walk_frames = int(count / 1.8 * 1000 / FRAME_MS) if count else (n if walk else 0)
            phase_cond = cond if seg is not None else {}
            acc, gyro = _signal(rng, n, act, loc or "POCKET", facing, top, walking=False, conditions=phase_cond)
            if walk_frames and loc != "DESK":
                wa, wg = _signal(rng, min(n, walk_frames), act, loc or "POCKET", facing, top, walking=True)
                acc[:len(wa)], gyro[:len(wg)] = wa, wg
            screen = phase_cond.get("screen", "ON" if loc == "HAND" else "OFF")
            on = screen in ("ON", "VIDEO")
            if on and screen_on_since is None:
                screen_on_since = t
            if not on:
                screen_on_since = None
            ctx_static = (
                "1" if on else "0",
                "0",
                "1" if screen == "VIDEO" else "0",
                "0.0" if (loc or "POCKET") == "POCKET" else "5.0",
                "0.0" if (loc or "POCKET") == "POCKET" else "180.0",
                "1.0" if (loc or "POCKET") == "POCKET" else "0.0",
                "1" if loc == "DESK" and phase_cond.get("deskActivity") in ("NONE", None) else "0",
            )
            for i in range(n):
                ts = t + i * FRAME_MS
                # step every 556 ms (1.8 steps/s); the counter starts after 12 steps and reports every 2 s
                if i < walk_frames and (i * FRAME_MS) % 556 < FRAME_MS:
                    counted += 1
                    if counted > 12:
                        pending += 1
                elif i >= walk_frames:
                    counted = 0
                if pending and ts - last_report >= 2_000:
                    counter += pending
                    pending, last_report = 0, ts
                on_ms = str(ts - screen_on_since) if screen_on_since is not None else "0"
                rows.append((ts, acc[i], gyro[i], counter, act, loc, seg, on_ms, ctx_static))
            t += n * FRAME_MS
    label_changes.append({"at": t, "activity": None, "location": None, "segment": None})
    change_times = np.array([c["at"] for c in label_changes])

    csv = Path(out_dir) / f"{name}.csv"
    csv.parent.mkdir(parents=True, exist_ok=True)
    with csv.open("w", encoding="utf-8", newline="\n") as f:
        f.write(",".join(COLUMNS) + "\n")
        for ts, a, g, c, act, loc, seg, on_ms, ctx in rows:
            transition = int(np.any((ts >= change_times - transition_ms) & (ts < change_times + transition_ms)))
            unlocked, charging, media, prox, lux, pocket_v, stationary = ctx
            f.write(f"{ts},{a[0]:.4f},{a[1]:.4f},{a[2]:.4f},{g[0]:.5f},{g[1]:.5f},{g[2]:.5f},{c},{unlocked},"
                    f"{act or ''},{loc or ''},{transition},{seg if seg is not None else ''},"
                    f"{unlocked},{on_ms},{charging},{media},{prox},{lux},{pocket_v},{stationary}\n")
    sidecar = {
        "format": "stillalive.recording/3", "appVersion": "fixture", "device": {"manufacturer": "Synthetic", "model": "fixture", "sdk": 0},
        "sensors": {}, "zone": "Europe/Berlin", "startedAt": t0, "endedAt": t, "rows": len(rows), "columns": COLUMNS,
        "mode": "PROTOCOL", "transitionMs": transition_ms,
        "metadata": {"subject": subject, "pocketSide": pocket, "screenFacing": facing, "phoneTop": top,
                     "trousers": "fixture", "chair": "fixture", "notes": "synthetic fixture, not real data"},
        "protocol": protocol, "segments": segments, "labelChanges": label_changes, "protocolCompleted": True,
        "screenOffTimeoutMs": 30000, "contextSources": {c: "synthetic" for c in COLUMNS[13:]},
    }
    csv.with_suffix(".json").write_text(json.dumps(sidecar, indent=2), encoding="utf-8")
    return csv


def fixture_set(out_dir: str | Path, time_scale: float = 0.25) -> list[Path]:
    """Two subjects with different pocket orientations plus one desk session each; enough for a leave-one-out split."""
    return [
        synthetic_recording(out_dir, "rec-fixture-p1", "P1", "THIGH", "UP", "LEFT", time_scale=time_scale, seed=1),
        synthetic_recording(out_dir, "rec-fixture-p2", "P2", "OUTWARD", "DOWN", "RIGHT", time_scale=time_scale, seed=2,
                            t0=1_795_100_000_000),
        synthetic_recording(out_dir, "rec-fixture-p1-desk", "P1", protocol_path=DESK_PROTOCOL, time_scale=time_scale,
                            seed=3, t0=1_795_200_000_000),
        synthetic_recording(out_dir, "rec-fixture-p2-desk", "P2", protocol_path=DESK_PROTOCOL, time_scale=time_scale,
                            seed=4, t0=1_795_300_000_000),
    ]
