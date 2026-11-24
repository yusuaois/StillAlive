"""Tests of the offline adaptive-timing evaluation: policy formula, simulated person, golden file."""
import json
import sys
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import adaptive_timing as at  # noqa: E402


def test_posterior_uses_the_shared_prior_of_the_way():
    succ = np.zeros((6, 2))
    tot = np.zeros((6, 2))
    assert at.posterior(succ, tot, 0, 0) == (3.0, 3.0)
    succ[5, 0], tot[5, 0] = 16, 20
    tot[0, 0] = 2
    shared = 17 / 24
    alpha, beta = at.posterior(succ, tot, 0, 0)
    assert alpha == 1 + 4 * shared
    assert beta == 1 + 4 * (1 - shared) + 2
    assert at.posterior(succ, tot, 0, 1) == (3.0, 3.0)


def test_expected_answer_rates_follow_the_assumptions():
    p = at.BASE
    assert p.expected(0, 0, 0) == 0.25
    assert p.expected(0, 0, 20) > 0.5
    assert p.expected(2, 1, 20) < p.expected(2, 1, 0)
    for a in range(3):
        for s in range(2):
            assert at.CHANGED.expected(a, s, 20) < at.CHANGED.expected(a, s, 0)
            assert at.INDIFFERENT.expected(a, s, 20) <= at.INDIFFERENT.expected(a, s, 0)


def test_simulated_answers_match_the_expected_rates():
    rng = np.random.default_rng(3)
    outcomes = [at.BASE.simulate(0, 0, 20, rng) for _ in range(40_000)]
    sent = [o for o in outcomes if o[0]]
    assert abs(sum(o[1] for o in sent) / len(sent) - at.BASE.expected(0, 0, 20)) < 0.01


def test_runs_are_reproducible_and_never_send_more_reminders():
    a = at.run("adaptive", lambda d: at.BASE, people=8, days=10, seed=5)
    b = at.run("adaptive", lambda d: at.BASE, people=8, days=10, seed=5)
    assert np.array_equal(a.answered, b.answered) and np.array_equal(a.sent, b.sent)
    now = at.run("now", lambda d: at.BASE, people=8, days=10, seed=5)
    assert now.sent.sum() == 8 * 10 * len(at.DUE)
    assert a.sent.sum() + a.avoided.sum() == now.sent.sum()
    assert a.sent.sum() <= now.sent.sum()


def test_the_golden_file_is_up_to_date():
    assert json.loads(at.GOLDEN.read_text(encoding="utf-8")) == json.loads(json.dumps(at.golden()))


def test_the_guard_trips_only_when_the_policy_is_clearly_worse_than_now():
    succ = np.zeros((6, 2))
    tot = np.zeros((6, 2))
    succ[0, 0], tot[0, 0] = 18, 20
    worse = [(0, False)] * 15 + [(0, True)] * 5
    assert at.guard_trips(at.SHIPPED, succ, tot, worse, at.GUARD)
    close = [(0, False)] * 4 + [(0, True)] * 16
    assert not at.guard_trips(at.SHIPPED, succ, tot, close, at.GUARD)


def test_the_guard_never_sends_more_reminders_and_pauses_only_the_adaptive_policy():
    changed = lambda d: at.BASE if d < 5 else at.CHANGED  # noqa: E731
    guarded = at.run("adaptive", changed, people=8, days=20, seed=5, guard=at.GUARD)
    now = at.run("now", changed, people=8, days=20, seed=5, guard=at.GUARD)
    assert guarded.sent.sum() + guarded.avoided.sum() == now.sent.sum()
    assert now.paused.sum() == 0
    again = at.run("adaptive", changed, people=8, days=20, seed=5, guard=at.GUARD)
    assert np.array_equal(guarded.answered, again.answered) and np.array_equal(guarded.paused, again.paused)
