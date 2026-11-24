from __future__ import annotations

import numpy as np
import pytest

from stillalive_ml import steps


@pytest.fixture(scope="module")
def segments():
    return steps.load_replay_segments()


def test_walking_cadence_is_plausible_and_still_segments_have_no_steps(segments):
    report = steps.cadence_report(segments)
    assert 90 <= report["WALKING"]["perMinute"] <= 130
    for still in ("SITTING", "STANDING", "LYING"):
        assert report[still]["perMinute"] < 2


def test_single_bumps_do_not_count_but_a_rhythm_does():
    t = np.arange(500) * 0.02
    acc = np.tile([0.0, 9.81, 0.0], (500, 1))
    acc[100:105, 1] += 4.0
    assert steps.detect(acc) == []
    walk = np.tile([0.0, 9.81, 0.0], (500, 1))
    walk[:, 1] += 3.0 * np.sin(2 * np.pi * 1.8 * t)
    found = steps.detect(walk)
    assert 15 <= len(found) <= 19
    assert np.all(np.diff(found) >= steps.MIN_INTERVAL_MS)


def test_reset_forgets_the_run():
    det = steps.StepDetector()
    det.push(0, 0.0, 9.81, 0.0)
    det.pending = [1, 2, 3]
    det.reset()
    assert det.pending == [] and det.baseline is None
