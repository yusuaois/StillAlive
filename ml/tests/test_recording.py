from __future__ import annotations

import json

import numpy as np
import pandas as pd
import pytest

from stillalive_ml.recording import COLUMNS, COLUMNS_V1, COLUMNS_V2, CONTEXT_COLUMNS, RecordingFormatError, load_recording, to_windows

T0 = 1795248000000


def write_csv(path, rows: int = 300, gap_at: int | None = None, gyro: bool = True, label_switch: int = 150):
    lines = [",".join(COLUMNS_V1)]
    t = T0
    for i in range(rows):
        if gap_at is not None and i == gap_at:
            t += 5_000
        g = "0.00120,-0.00210,0.00005" if gyro else ",,"
        activity = "SITTING" if i < label_switch else "STANDING"
        lines.append(f"{t},0.1234,9.7120,0.4210,{g},{10234 + i // 50},1,{activity},POCKET")
        t += 20
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return path


def test_reads_a_valid_recording_with_sidecar(tmp_path):
    csv = write_csv(tmp_path / "rec-1.csv")
    (tmp_path / "rec-1.json").write_text(json.dumps({"format": "stillalive.recording/1"}), encoding="utf-8")
    df = load_recording(csv)
    assert list(df.columns)[:len(COLUMNS)] == COLUMNS and len(df) == 300
    assert (df["label_transition"] == 0).all() and df["segment"].isna().all()
    assert df.attrs["metadata"]["format"] == "stillalive.recording/1"
    assert df["step_counter"].dtype.name == "Int64"


def test_windows_follow_the_uci_layout_and_pure_labels(tmp_path):
    w = to_windows(load_recording(write_csv(tmp_path / "rec.csv", label_switch=128)))
    assert list((w.start - T0) // 20) == [0, 64, 128]
    assert w.acc.shape == (3, 128, 3) and w.gyro.shape == (3, 128, 3)
    assert list(w.activity) == ["SITTING", None, "STANDING"]
    assert set(w.location) == {"POCKET"}


def test_majority_policy_labels_mixed_windows(tmp_path):
    w = to_windows(load_recording(write_csv(tmp_path / "rec.csv", label_switch=100)), label_policy="majority")
    assert w.activity[1] == "STANDING"


def test_no_window_spans_a_gap(tmp_path):
    w = to_windows(load_recording(write_csv(tmp_path / "rec.csv", rows=400, gap_at=200)))
    assert len(w) == 4
    assert np.all(np.diff(w.start)[[0, 2]] == 64 * 20)


def test_missing_gyroscope_is_allowed(tmp_path):
    w = to_windows(load_recording(write_csv(tmp_path / "rec.csv", gyro=False)))
    assert w.gyro is None and w.acc.shape[0] == 3


def test_invalid_files_are_rejected(tmp_path):
    bad = tmp_path / "bad.csv"
    bad.write_text("timestamp,acc_x\n1,2\n", encoding="utf-8")
    with pytest.raises(RecordingFormatError):
        load_recording(bad)
    csv = write_csv(tmp_path / "rec.csv")
    csv.write_text(csv.read_text(encoding="utf-8").replace("STANDING", "JOGGING"), encoding="utf-8")
    with pytest.raises(RecordingFormatError):
        load_recording(csv)


def write_v2(path, segments, rows_per_segment=200, transition_rows=100):
    """Writes a format-2 recording of three segments (sit, stand, sit) and a sidecar with the given `segments`."""
    lines = [",".join(COLUMNS_V2)]
    t = T0
    labels = [("SITTING", 1), ("STANDING", 2), ("SITTING", 3)]
    for k, (activity, seg) in enumerate(labels):
        for i in range(rows_per_segment):
            boundary = k * rows_per_segment + i
            transition = 1 if any(abs(boundary - b) < transition_rows // 2 for b in (rows_per_segment, 2 * rows_per_segment)) else 0
            lines.append(f"{t},0.1,9.7,0.4,0.001,0.002,0.003,{100 + boundary // 50},0,{activity},POCKET,{transition},{seg}")
            t += 20
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    sidecar = {"format": "stillalive.recording/2", "mode": "PROTOCOL", "transitionMs": 3000,
               "metadata": {"subject": "P1", "pocketSide": "LEFT", "screenFacing": "THIGH", "phoneTop": "UP"},
               "segments": [{"segment": n, "stepIndex": n - 1, "stepId": sid, "activity": a, "location": "POCKET",
                             "plannedSeconds": 4, "start": 0, "end": 1, "status": st, "pausedMs": 0, "countSteps": None}
                            for n, sid, a, st in segments]}
    path.with_suffix(".json").write_text(json.dumps(sidecar), encoding="utf-8")
    return path


def test_format_2_reads_transitions_and_segments(tmp_path):
    csv = write_v2(tmp_path / "rec-2.csv", [(1, "sit", "SITTING", "COMPLETED"), (2, "stand", "STANDING", "ABORTED"),
                                            (3, "sit_2", "SITTING", "COMPLETED")])
    df = load_recording(csv)
    assert list(df.columns)[:len(COLUMNS)] == COLUMNS
    assert df[CONTEXT_COLUMNS].isna().all().all()
    assert df.attrs["metadata"]["metadata"]["subject"] == "P1"
    assert df.loc[df["segment"] == 2, "step_id"].iloc[0] == "stand"
    assert set(df.loc[df["segment"] == 2, "segment_status"]) == {"ABORTED"}
    assert df["label_transition"].sum() > 0


def test_windows_skip_transitions_and_unusable_segments(tmp_path):
    csv = write_v2(tmp_path / "rec-2.csv", [(1, "sit", "SITTING", "COMPLETED"), (2, "stand", "STANDING", "ABORTED"),
                                            (3, "sit_2", "SITTING", "COMPLETED")])
    w = to_windows(load_recording(csv))
    assert len(w) == 8
    labelled = [(int((s - T0) // 20), a, seg) for s, a, seg in zip(w.start, w.activity, w.segment)]
    assert all(a != "STANDING" for _, a, _ in labelled)
    assert labelled[0] == (0, "SITTING", 1)
    assert labelled[1][1] is None
    assert w.step_id[0] == "sit"
    assert w.segment[2] is None
    w_all = to_windows(load_recording(csv), exclude_transition=False, statuses=("COMPLETED", "STOPPED", "ABORTED", "SKIPPED"))
    assert "STANDING" in set(w_all.activity)


def test_unknown_segments_are_rejected(tmp_path):
    csv = write_v2(tmp_path / "rec-2.csv", [(1, "sit", "SITTING", "COMPLETED")])
    with pytest.raises(RecordingFormatError):
        load_recording(csv)


def test_format_3_reads_context_signals_and_conditions(tmp_path):
    lines = [",".join(COLUMNS)]
    t = T0
    for i in range(200):
        on_ms = "" if i == 0 else str(i * 20)
        lines.append(f"{t},0.1,0.2,9.8,0.001,0.002,0.003,100,1,SITTING,DESK,0,1,1,{on_ms},0,1,5.0,180.5,,1")
        t += 20
    csv = tmp_path / "rec-3.csv"
    csv.write_text("\n".join(lines) + "\n", encoding="utf-8")
    sidecar = {"format": "stillalive.recording/3", "mode": "PROTOCOL", "segments": [
        {"segment": 1, "stepIndex": 0, "stepId": "desk_video_flat", "activity": "SITTING", "location": "DESK", "plannedSeconds": 4,
         "start": 0, "end": 1, "status": "COMPLETED", "pausedMs": 0, "countSteps": None,
         "conditions": {"phonePose": "FLAT", "screen": "VIDEO", "person": "PRESENT", "scenario": "video"}}]}
    (tmp_path / "rec-3.json").write_text(json.dumps(sidecar), encoding="utf-8")
    df = load_recording(csv)
    assert list(df.columns)[:len(COLUMNS)] == COLUMNS
    assert df["media_active"].eq(1).all() and df["light_lux"].iloc[0] == 180.5
    assert df["vendor_pocket"].isna().all() and pd.isna(df["screen_on_ms"].iloc[0]) and df["screen_on_ms"].iloc[-1] == 199 * 20
    assert set(df["cond_scenario"]) == {"video"} and set(df["cond_screen"]) == {"VIDEO"}
