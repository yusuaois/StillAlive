"""Tests of the department aggregates and the simulated colleagues."""
from datetime import date, datetime, time
from zoneinfo import ZoneInfo

import pytest

import bgm

ZONE = ZoneInfo("Europe/Berlin")
DAY_START, DAY_END = bgm.day_bounds(date(2026, 11, 24), ZONE)
H = 3_600_000


def person(steps: float, sedentary: float, rounds: int = 2, answered: int = 1, goal: float = 0.5, ts: int = DAY_START + 9 * H):
    return [(ts, {"steps": steps, "walkingMin": 10.0, "sedentaryMin": sedentary, "intakeMl": 250, "rounds": rounds,
                  "roundsResponded": answered, "goalCompletion": goal})]


def test_fewer_than_k_participants_reveal_nothing():
    devices = {f"S{i}": person(1000 * i, 30) for i in range(4)}
    result = bgm.aggregate(devices, DAY_START, DAY_END, "day", k=5)
    assert result == {"dParticipants": 0, "dLocked": 1}


def test_means_per_participant_and_pooled_rates():
    devices = {f"S{i}": person(1000 * (i + 1), 60 * (i + 1), goal=0.2 * (i + 1)) for i in range(5)}
    result = bgm.aggregate(devices, DAY_START, DAY_END, "day", k=5)
    assert result["dParticipants"] == 5 and result["dLocked"] == 0
    assert result["dStepsPP"] == 3000.0
    assert result["dSedentaryMinPP"] == 180.0
    assert result["dResponseRate"] == 0.5
    assert result["dGoalCompletion"] == 0.6
    assert result["dGoalReachedShare"] == 0.2


def test_only_devices_that_reported_in_the_period_count():
    devices = {f"S{i}": person(1000, 30) for i in range(5)}
    devices["late"] = person(1000, 30, ts=DAY_END + H)
    hour = bgm.aggregate(devices, DAY_START + 9 * H, DAY_START + 10 * H, "hour", k=5)
    assert hour["hParticipants"] == 5
    assert bgm.aggregate(devices, DAY_START + 10 * H, DAY_START + 11 * H, "hour", k=5)["hLocked"] == 1


def test_differential_privacy_adds_reproducible_noise():
    devices = {f"S{i}": person(5000, 300) for i in range(8)}
    exact = bgm.aggregate(devices, DAY_START, DAY_END, "day", k=5)
    noisy = bgm.aggregate(devices, DAY_START, DAY_END, "day", k=5, epsilon=1.0, noise_key="Office")
    again = bgm.aggregate(devices, DAY_START, DAY_END, "day", k=5, epsilon=1.0, noise_key="Office")
    assert noisy == again
    assert noisy["dStepsPP"] != exact["dStepsPP"]
    # Laplace scale = bound / (n * epsilon) = 40000 / 8 = 5000 steps
    assert abs(noisy["dStepsPP"] - exact["dStepsPP"]) < 5 * 5000


def test_simulated_colleague_is_deterministic_and_uses_the_app_format():
    a = bgm.Employee("S01", 42, ZONE)
    b = bgm.Employee("S01", 42, ZONE)
    buckets = a.buckets(DAY_START, DAY_END, 15)
    assert buckets == b.buckets(DAY_START, DAY_END, 15)
    assert len(buckets) == 96
    assert all(set(v) == set(bgm.KEYS) for _, v in buckets)
    total_walk = sum(v["walkingMin"] for _, v in buckets)
    total_sit = sum(v["sedentaryMin"] for _, v in buckets)
    assert 30 <= total_walk <= 400
    assert 200 <= total_sit <= 900
    goals = [v["goalCompletion"] for _, v in buckets]
    assert goals == sorted(goals)
    message = bgm.telemetry(buckets[:2], 15)
    assert message[0]["ts"] == DAY_START and message[0]["values"]["bucketMin"] == 15


@pytest.mark.parametrize("bucket", [1, 5, 15, 60])
def test_bucket_sums_do_not_depend_on_the_bucket_length(bucket):
    e = bgm.Employee("S07", 7, ZONE)
    walk = sum(v["walkingMin"] for _, v in e.buckets(DAY_START, DAY_END, bucket))
    assert walk == sum(v["walkingMin"] for _, v in e.buckets(DAY_START, DAY_END, 15))


def test_message_keys_match_the_data_contract():
    assert bgm.KEYS == ["steps", "walkingMin", "sedentaryMin", "intakeMl", "rounds", "roundsResponded", "goalCompletion"]


def test_simulated_steps_are_plausible_and_sitting_is_unchanged():
    from datetime import timedelta
    zone = ZoneInfo("Europe/Berlin")
    means = []
    for i in range(1, 23):
        e = bgm.Employee(f"S{i:02d}", 2026, zone)
        per_day = []
        for k in range(28):
            d = date(2026, 11, 2) + timedelta(days=k)
            start = int(datetime.combine(d, time(0), zone).timestamp() * 1000)
            steps = sum(v["steps"] for _, v in e.buckets(start, start + 86_400_000, 60))
            lo, hi = bgm.WEEKEND_STEPS if d.weekday() >= 5 else bgm.WEEKDAY_STEPS
            assert lo * 0.9 <= steps <= hi * 1.1, (e.code, d, steps)
            per_day.append(steps)
        means.append(sum(per_day) / len(per_day))
    assert max(means) - min(means) > 1500
    e = bgm.Employee("S01", 2026, zone)
    d = date(2026, 11, 7)
    raw = list(e.day(d))
    sitting = raw.count("sit")
    minutes = ["walk"] * 300 + ["sit"] * 100 + ["stand"] * 50
    bgm.Employee._fit_walking(minutes, 120, bgm._rng(1))
    assert minutes.count("walk") == 120 and minutes.count("sit") == 100
    assert sitting == e.day(d).count("sit")
