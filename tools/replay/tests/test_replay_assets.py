"""Tests of the replay asset builder. Tests that need the raw dataset are skipped when data/raw is absent."""
from __future__ import annotations

import json

import numpy as np
import pytest

import build_replay_assets as replay
from stillalive_ml.uci import DEFAULT_ROOT, HOP, WINDOW, UciSplit, dataset_available, load_split

needs_data = pytest.mark.skipif(not dataset_available(), reason="UCI HAR raw data not present in data/raw")


def synthetic_split() -> UciSplit:
    """Two subjects; subject 1 has two contiguous windows, then a label change, subject 2 one window."""
    rng = np.random.default_rng(1)
    continuous = rng.normal(size=(WINDOW + HOP, 6))
    w0, w1 = continuous[:WINDOW], continuous[HOP:HOP + WINDOW]
    w2 = rng.normal(size=(WINDOW, 6))
    w3 = rng.normal(size=(WINDOW, 6))
    windows = np.stack([w0, w1, w2, w3])
    return UciSplit(
        name="synthetic",
        acc=windows[..., :3],
        gyro=windows[..., 3:],
        labels=np.array([4, 4, 5, 4]),
        subjects=np.array([1, 1, 1, 2]),
    )


def test_stitching_joins_only_verified_overlaps():
    segments = replay.stitch(synthetic_split())
    assert [(s.subject, s.label, s.windows, s.frames) for s in segments] == [
        (1, 4, 2, WINDOW + HOP),
        (1, 5, 1, WINDOW),
        (2, 4, 1, WINDOW),
    ]


def test_windows_with_matching_labels_but_different_samples_are_not_joined():
    split = synthetic_split()
    labels = split.labels.copy()
    labels[2] = 4
    segments = replay.stitch(UciSplit(split.name, split.acc, split.gyro, labels, split.subjects))
    assert [s.windows for s in segments] == [2, 1, 1]


def test_rewindow_inverts_stitching_on_synthetic_data():
    split = synthetic_split()
    signals = replay.window_signals(split)
    for seg in replay.stitch(split):
        assert np.array_equal(replay.rewindow(seg), signals[seg.first_window:seg.first_window + seg.windows])


def test_quantization_error_is_at_most_half_an_lsb():
    limits = np.array([20.0] * 3 + [5.0] * 3)
    signal = np.random.default_rng(2).uniform(-1, 1, size=(1000, 6)) * limits
    restored = replay.quantize(signal).astype(float) * replay.SCALES
    assert np.all(np.abs(restored - signal) <= replay.SCALES / 2 + 1e-12)


def test_values_outside_the_int16_range_are_rejected():
    signal = np.zeros((10, 6))
    signal[3, 4] = 9.0  # gyro beyond +-8.19 rad/s
    with pytest.raises(ValueError):
        replay.quantize(signal)


@needs_data
def test_uci_test_split_round_trip_reproduces_every_original_window():
    split = load_split("test", DEFAULT_ROOT)
    segments = replay.stitch(split)
    signals = replay.window_signals(split)
    assert sum(s.windows for s in segments) == len(split) == 2947
    assert len(segments) == 257
    for seg in segments:
        assert np.array_equal(replay.rewindow(seg), signals[seg.first_window:seg.first_window + seg.windows])


@needs_data
def test_overlapping_windows_never_change_label():
    split = load_split("test", DEFAULT_ROOT)
    signals = replay.window_signals(split)
    for i in range(1, len(split)):
        same_subject = split.subjects[i] == split.subjects[i - 1]
        overlaps = np.array_equal(signals[i - 1, HOP:], signals[i, :WINDOW - HOP])
        if same_subject and overlaps:
            assert split.labels[i] == split.labels[i - 1]


def test_committed_assets_match_the_contract():
    index_file = replay.DEFAULT_OUT / "index.json"
    if not index_file.exists():
        pytest.skip("replay assets not built yet")
    index = json.loads(index_file.read_text(encoding="utf-8"))
    assert index["format"] == "stillalive.replay/1"
    assert index["sampleRateHz"] == 50
    assert [c["name"] for c in index["channels"]] == replay.CHANNELS
    samples = (replay.DEFAULT_OUT / index["file"]).stat().st_size
    assert samples == index["frames"] * 6 * 2
    assert samples < 5_000_000
    offset = 0
    for seg in index["segments"]:
        assert seg["offset"] == offset and seg["length"] >= WINDOW
        offset += seg["length"]
    assert offset == index["frames"]
