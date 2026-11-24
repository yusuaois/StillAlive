from __future__ import annotations

import sys
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import evaluate_recordings as ev  # noqa: E402
from stillalive_ml.fixtures import fixture_set  # noqa: E402
from stillalive_ml.recording import load_recording, to_windows  # noqa: E402


def test_fixture_looks_like_a_guided_recording(tmp_path):
    paths = fixture_set(tmp_path, time_scale=0.1)
    df = load_recording(paths[0])
    meta = df.attrs["metadata"]
    assert meta["format"] == "stillalive.recording/3" and meta["metadata"]["subject"] == "P1"
    assert df["proximity_cm"].notna().all() and df["screen_on_ms"].notna().all()
    assert np.all(np.diff(df["timestamp"].to_numpy()) == 20)
    assert df["label_transition"].sum() > 0
    assert set(df["segment_status"].dropna()) == {"COMPLETED"}
    w = to_windows(df)
    assert {"SITTING", "STANDING", "WALKING", "LYING"} <= set(a for a in w.activity if a)
    assert {"POCKET", "DESK", "HAND"} <= set(loc for loc in w.location if loc)


def test_the_report_is_generated_from_the_fixture(tmp_path):
    paths = fixture_set(tmp_path / "data", time_scale=0.1)
    report = tmp_path / "report.md"
    table = ev.evaluate(paths, report, "test fixture")
    text = report.read_text(encoding="utf-8")
    for section in ("## Data", "## By phone location", "## By orientation in the pocket", "## By person",
                    "## Confusion matrix (pocket, raw windows)", "## Phone on the desk", "## Comparison with UCI HAR",
                    "### Feature distribution shift", "## Gravity from a stateful low-pass filter", "## Step counting"):
        assert section in text, section
    assert "walk_100" in text and "hand_walk_100" in text
    for item in ("| typing | present", "| video | present", "| away | away", "**error", "### Which signals tell",
                 "media playing", "proximity near", "### Handling before a desk step"):
        assert item in text, item
    assert table["raw"].notna().all() and table["smooth_posture"].notna().all()
    assert set(table["subject"]) == {"P1", "P2"}
    assert {"typing", "still", "phone_use", "video", "away"} <= set(table["cond_scenario"].dropna())


def test_low_pass_filters_settle_on_gravity():
    x = np.tile([0.0, 9.8, 0.0], (500, 1)) + np.sin(np.arange(500) / 2)[:, None]
    for f in (ev.butter_lowpass, ev.ema_lowpass):
        y = f(x)
        assert abs(y[-50:, 1].mean() - 9.8) < 0.2
