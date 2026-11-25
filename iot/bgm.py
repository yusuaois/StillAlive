"""Pure logic of the company dashboard: the export message format, simulated colleagues and the department aggregates
with a minimum group size and optional differential privacy. No I/O.
"""
from __future__ import annotations

import hashlib
import math
import random
from dataclasses import dataclass, field
from datetime import date, datetime, time, timedelta
from zoneinfo import ZoneInfo

#: Summed per bucket; durations in minutes.
SUM_KEYS = ["steps", "walkingMin", "sedentaryMin", "intakeMl", "rounds", "roundsResponded"]
#: Value of the local day up to the end of the bucket.
DAY_KEYS = ["goalCompletion"]
KEYS = SUM_KEYS + DAY_KEYS
SCHEMA = 1


def telemetry(buckets: list[tuple[int, dict]], bucket_min: int) -> list[dict]:
    """`[{"ts": <bucket start>, "values": {"bucketMin": 15, ...}}]` — the payload of v1/devices/me/telemetry."""
    return [{"ts": ts, "values": {"bucketMin": bucket_min, **values}} for ts, values in buckets]


def attributes(department: str, bucket_min: int, client: str) -> dict:
    return {"department": department, "bucketMin": bucket_min, "schema": SCHEMA, "realm": "LIVE", "client": client}


DAY_KINDS = ("lazy", "normal", "good")
# Steps per day: range of a single day (*_STEPS) and of a person's usual day (*_STEPS_MEAN).
WEEKDAY_STEPS = (6_000, 12_000)
WEEKEND_STEPS = (4_000, 12_000)
WEEKDAY_STEPS_MEAN = (7_000, 10_500)
WEEKEND_STEPS_MEAN = (5_000, 9_000)


def _rng(*parts) -> random.Random:
    digest = hashlib.sha256("|".join(map(str, parts)).encode()).digest()
    return random.Random(int.from_bytes(digest[:8], "big"))


@dataclass
class Employee:
    """A simulated colleague: a fixed routine and a lazy, normal or good day, all derived from the seed."""

    code: str
    seed: int
    zone: ZoneInfo
    goal_ml: int = 2000
    _cache: dict = field(default_factory=dict, repr=False)

    def __post_init__(self):
        r = _rng(self.seed, self.code, "profile")
        self.wake = r.randint(6 * 60 + 15, 7 * 60 + 45)            # minute of day
        self.bed = r.randint(22 * 60 + 15, 23 * 60 + 30)
        self.office_start = r.randint(8 * 60, 9 * 60)
        self.office_hours = r.uniform(7.5, 9.0)
        self.commute_walk = r.randint(6, 18)
        self.cadence = r.randint(98, 116)
        self.activity = r.uniform(0.7, 1.35)
        self.weekday_steps = r.uniform(*WEEKDAY_STEPS_MEAN)
        self.weekend_steps = r.uniform(*WEEKEND_STEPS_MEAN)

    def step_target(self, d: date) -> int:
        """The day's steps: the person's usual weekday or weekend count × the kind of day × ± 15 %, within the range."""
        r = _rng(self.seed, self.code, d.isoformat(), "target")
        weekend = d.weekday() >= 5
        usual = self.weekend_steps if weekend else self.weekday_steps
        lo, hi = WEEKEND_STEPS if weekend else WEEKDAY_STEPS
        steps = usual * {"lazy": 0.75, "normal": 1.0, "good": 1.2}[self.day_kind(d)] * r.uniform(0.85, 1.15)
        return int(min(hi, max(lo, steps)))

    def day_kind(self, d: date) -> str:
        p = _rng(self.seed, self.code, d.isoformat(), "kind").random()
        return "lazy" if p < 0.25 else "good" if p > 0.7 else "normal"

    def day(self, d: date) -> list[str]:
        """Activity of every minute of the local day: sleep, sit, stand or walk."""
        if d in self._cache:
            return self._cache[d]
        r = _rng(self.seed, self.code, d.isoformat(), "day")
        kind = self.day_kind(d)
        minutes = ["sleep"] * 1440
        weekend = d.weekday() >= 5
        t = self.wake + (40 if weekend else 0)
        end = self.bed

        def put(activity: str, n: int):
            nonlocal t
            for m in range(t, min(t + n, end)):
                minutes[m] = activity
            t = min(t + n, end)

        sit_scale = {"lazy": 1.35, "normal": 1.0, "good": 0.75}[kind]
        if weekend:
            while t < end:
                put("stand", r.randint(5, 20))
                put("walk", int(r.randint(10, 45) * self.activity))
                put("sit", int(r.randint(20, 70) * sit_scale))
        else:
            put("stand", r.randint(10, 20))
            put("sit", r.randint(15, 30))
            put("walk", self.commute_walk)
            t = max(t, self.office_start)
            office_end = self.office_start + int(self.office_hours * 60)
            lunch = self.office_start + r.randint(200, 260)
            while t < office_end:
                if lunch <= t < lunch + 45:
                    put("walk", int(r.randint(8, 20) * self.activity))
                    put("sit", r.randint(20, 30))
                    lunch = -1000
                    continue
                put("sit", int(r.randint(30, 90) * sit_scale))
                put("walk" if r.random() < 0.6 * self.activity else "stand", r.randint(2, 6))
            put("walk", self.commute_walk)
            while t < end:
                put("stand", r.randint(5, 15))
                put("walk", int(r.randint(0, 30) * self.activity * (1.3 if kind == "good" else 1)))
                put("sit", int(r.randint(30, 90) * sit_scale))
        self._fit_walking(minutes, self.step_target(d) / self.cadence, r)
        self._cache[d] = minutes
        return minutes

    @staticmethod
    def _fit_walking(minutes: list[str], budget: float, r: random.Random) -> None:
        """Shortens every walk in proportion (the rest becomes standing) or turns standing blocks into walks
        until the day has [budget] walking minutes; sitting is not touched."""
        blocks, i = [], 0
        while i < len(minutes):
            j = i
            while j < len(minutes) and minutes[j] == minutes[i]:
                j += 1
            blocks.append((minutes[i], i, j))
            i = j
        walking = sum(b - a for kind, a, b in blocks if kind == "walk")
        target = int(round(budget))
        if walking > target:
            keep = target / walking
            for kind, a, b in blocks:
                if kind == "walk":
                    n = int(round((b - a) * keep))
                    for m in range(a + n, b):
                        minutes[m] = "stand"
        elif walking < target:
            missing = target - walking
            stands = [(a, b) for kind, a, b in blocks if kind == "stand"]
            r.shuffle(stands)
            for a, b in stands:
                if missing <= 0:
                    break
                n = min(b - a, missing)
                for m in range(a, a + n):
                    minutes[m] = "walk"
                missing -= n

    def drinks(self, d: date) -> list[tuple[int, int]]:
        """(minute of day, ml) of the day's drinks."""
        r = _rng(self.seed, self.code, d.isoformat(), "drinks")
        kind = self.day_kind(d)
        skip = {"lazy": 0.45, "normal": 0.2, "good": 0.05}[kind]
        plan = [(self.wake + 15, 250), (self.wake + 200, 200), (12 * 60 + 40, 400), (15 * 60, 250), (17 * 60, 200), (19 * 60, 330), (21 * 60, 200)]
        if kind == "good":
            plan += [(10 * 60 + 30, 250), (14 * 60, 250)]
        return [(m + r.randint(-20, 20), ml) for m, ml in plan if r.random() > skip]

    def rounds(self, d: date) -> list[tuple[int, int, bool]]:
        """Drink-reminder rounds: (start minute, end minute, answered within 30 min)."""
        r = _rng(self.seed, self.code, d.isoformat(), "rounds")
        answered = {"lazy": 0.2, "normal": 0.5, "good": 0.75}[self.day_kind(d)]
        result, m = [], max(self.wake + 60, 8 * 60)
        while m < min(self.bed - 30, 21 * 60):
            m += r.randint(55, 110)
            ok = r.random() < answered
            result.append((m, m + (r.randint(2, 25) if ok else 30), ok))
        return result

    def buckets(self, start_ms: int, end_ms: int, bucket_min: int) -> list[tuple[int, dict]]:
        """Every bucket that starts in [start, end), in the app's message format."""
        size = bucket_min * 60_000
        out = []
        ts = start_ms - start_ms % size
        while ts + size <= end_ms:
            out.append((ts, self._bucket(ts, size)))
            ts += size
        return out

    def _bucket(self, ts: int, size: int) -> dict:
        local = datetime.fromtimestamp(ts / 1000, self.zone)
        d = local.date()
        day_start = int(datetime.combine(d, time(0), self.zone).timestamp() * 1000)
        m0 = (ts - day_start) // 60_000
        m1 = m0 + size // 60_000
        minutes = self.day(d)[m0:m1]
        walking = minutes.count("walk")
        r = _rng(self.seed, self.code, ts, "steps")
        steps = int(walking * self.cadence * r.uniform(0.9, 1.1) + minutes.count("stand") * r.uniform(0, 4))
        drinks = self.drinks(d)
        rounds = self.rounds(d)
        intake_so_far = sum(ml for m, ml in drinks if m < m1)
        return {
            "steps": steps,
            "walkingMin": float(walking),
            "sedentaryMin": float(minutes.count("sit")),
            "intakeMl": sum(ml for m, ml in drinks if m0 <= m < m1),
            "rounds": sum(1 for s, _, _ in rounds if m0 <= s < m1),
            "roundsResponded": sum(1 for _, e, ok in rounds if ok and m0 <= e < m1),
            "goalCompletion": round(intake_so_far / self.goal_ml, 3),
        }


NOTICE = "Fewer than {k} participants – no data shown"

#: Clipping bounds of one person's contribution for the Laplace mechanism, per hour and per day (minutes, ml).
BOUNDS = {
    "hour": {"steps": 8000, "walkingMin": 60, "sedentaryMin": 60, "intakeMl": 1500},
    "day": {"steps": 40000, "walkingMin": 600, "sedentaryMin": 1000, "intakeMl": 5000, "goalCompletion": 2.0, "responseRate": 1.0},
}

PER_PERSON = {"steps": "StepsPP", "walkingMin": "WalkingMinPP", "sedentaryMin": "SedentaryMinPP", "intakeMl": "IntakeMlPP"}


def laplace(rng: random.Random, scale: float) -> float:
    u = rng.random() - 0.5
    return -scale * math.copysign(1, u) * math.log(1 - 2 * abs(u))


def aggregate(
    devices: dict[str, list[tuple[int, dict]]],
    start: int,
    end: int,
    period: str,
    k: int = 5,
    epsilon: float | None = None,
    noise_key: str = "",
) -> dict:
    """Per-participant department means for [start, end) from device code -> [(ts, values)]; only locked below [k] devices.
    The response rate averages the participants' own rates, the goal completion (day only) their last daily values.
    With [epsilon], contributions are clipped and each mean gets Laplace noise seeded by [noise_key] and the data."""
    prefix = "h" if period == "hour" else "d"
    per_device = {}
    for code, buckets in devices.items():
        inside = [(ts, v) for ts, v in buckets if start <= ts < end]
        if inside:
            per_device[code] = sorted(inside)
    n = len(per_device)
    if n < k:
        return {f"{prefix}Participants": 0, f"{prefix}Locked": 1}
    result: dict[str, float] = {f"{prefix}Participants": n, f"{prefix}Locked": 0}
    bounds = BOUNDS[period]
    rng = _rng("dp", noise_key, start, period, n, repr(sorted((c, len(b)) for c, b in per_device.items()))) if epsilon else None

    def mean(values: list[float], bound: float) -> float:
        clipped = [min(max(v, 0.0), bound) for v in values] if epsilon else values
        m = sum(clipped) / len(clipped)
        if epsilon:
            m = max(0.0, m + laplace(rng, bound / (len(clipped) * epsilon)))
        return m

    for key, suffix in PER_PERSON.items():
        sums = [sum(float(v.get(key, 0)) for _, v in b) for b in per_device.values()]
        result[prefix + suffix] = round(mean(sums, bounds[key]), 1)
    rates = []
    for b in per_device.values():
        rounds = sum(float(v.get("rounds", 0)) for _, v in b)
        if rounds > 0:
            rates.append(min(1.0, sum(float(v.get("roundsResponded", 0)) for _, v in b) / rounds))
    if len(rates) >= k:
        result[prefix + "ResponseRate"] = round(mean(rates, BOUNDS["day"]["responseRate"]), 3)
    if period == "day":
        last = [float(b[-1][1]["goalCompletion"]) for b in per_device.values() if "goalCompletion" in b[-1][1]]
        if len(last) >= k:
            result["dGoalCompletion"] = round(mean(last, bounds["goalCompletion"]), 3)
            result["dGoalReachedShare"] = round(sum(1 for g in last if g >= 1.0) / len(last), 3)
    return result


def day_bounds(d: date, zone: ZoneInfo) -> tuple[int, int]:
    start = datetime.combine(d, time(0), zone)
    end = datetime.combine(d + timedelta(days=1), time(0), zone)
    return int(start.timestamp() * 1000), int(end.timestamp() * 1000)
