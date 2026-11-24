"""Offline evaluation of adaptive reminder timing on simulated people, written to ml/reports/adaptive_timing.md.
The policy mirrors the app's `AdaptiveTiming` (Thompson sampling per situation and way of sending, shared prior);
`--golden` also writes the golden posterior values for the Kotlin test.

Usage:
    ml/.venv/Scripts/python ml/adaptive_timing.py [--golden] [--people N]
"""
from __future__ import annotations

import argparse
import json
import math
from dataclasses import dataclass, field, replace
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[1]
REPORTS = ROOT / "ml" / "reports"
GOLDEN = ROOT / "feature" / "hydration" / "src" / "test" / "resources" / "adaptive_timing_golden.json"

ACTIVITIES = ["SITTING", "STANDING", "WALKING"]
SCREENS = ["OFF", "ON"]
PERIODS = ["MORNING", "MIDDAY", "AFTERNOON", "EVENING"]
ARMS = ["NOW", "WAIT"]
# same order as the Kotlin AdaptiveTiming.SITUATIONS: activity, then screen
SITUATIONS = [f"{a}_{s}" for a in ACTIVITIES for s in SCREENS]
PRIOR_WEIGHT = 4.0
HISTORY_DAYS = 28
MAX_WAIT = 20  # minutes, the default of the setting


def posterior(succ: np.ndarray, tot: np.ndarray, situation: int, arm: int) -> tuple[float, float]:
    """Beta(α, β) of [arm] in [situation]; succ/tot: answered and all rounds per (situation, arm)."""
    shared = (succ[:, arm].sum() + 1.0) / (tot[:, arm].sum() + 2.0)
    s, n = succ[situation, arm], tot[situation, arm]
    return 1.0 + PRIOR_WEIGHT * shared + s, 1.0 + PRIOR_WEIGHT * (1.0 - shared) + (n - s)


def posterior_two_level(succ: np.ndarray, tot: np.ndarray, situation: int, arm: int) -> tuple[float, float]:
    """Variant with the time of day: the other periods of the same activity and screen as an extra prior level."""
    overall = (succ[:, arm].sum() + 1.0) / (tot[:, arm].sum() + 2.0)
    g = situation // len(PERIODS) * len(PERIODS)
    s, n = succ[situation, arm], tot[situation, arm]
    ns = succ[g:g + len(PERIODS), arm].sum() - s
    nn = tot[g:g + len(PERIODS), arm].sum() - n
    shared = (ns + PRIOR_WEIGHT * overall) / (nn + PRIOR_WEIGHT)
    return 1.0 + PRIOR_WEIGHT * shared + s, 1.0 + PRIOR_WEIGHT * (1.0 - shared) + (n - s)


@dataclass(frozen=True)
class Variant:
    name: str
    waits: tuple            # minutes per way; 0 = now
    with_period: bool
    post: object

    def situations(self) -> int:
        return len(SITUATIONS) * (len(PERIODS) if self.with_period else 1)

    def index(self, activity: int, screen: int, period: int) -> int:
        base = activity * len(SCREENS) + screen
        return base * len(PERIODS) + period if self.with_period else base


SHIPPED = Variant("shipped: 2 ways × 6 situations", (0, MAX_WAIT), False, posterior)
WITH_PERIOD = Variant("time of day as context: 2 ways × 24 situations", (0, MAX_WAIT), True, posterior_two_level)
THREE_WAYS = Variant("three ways (now, ≤ 10, ≤ 20 min) × 6 situations", (0, 10, 20), False, posterior)


def thompson(variant: Variant, succ: np.ndarray, tot: np.ndarray, situation: int, rng: np.random.Generator) -> int:
    samples = [rng.beta(*variant.post(succ, tot, situation, a)) for a in range(len(variant.waits))]
    return int(np.argmax(samples))


@dataclass(frozen=True)
class Guard:
    """Fallback of `AdaptiveTiming.Guard`: after every `rounds` policy rounds answered more than `margin` below the
    "now" posterior mean of their situations, every reminder is sent at once for `pause_days` days."""
    rounds: int = 60
    margin: float = 0.10
    pause_days: int = 7


GUARD = Guard()


def guard_trips(variant: Variant, succ: np.ndarray, tot: np.ndarray, recent: list, guard: Guard) -> bool:
    """True if `recent` (situation, answered) rounds of the policy fall more than the margin below the "now" estimate
    from the history `succ`/`tot`."""
    now = [variant.post(succ, tot, s, 0) for s, _ in recent]
    expected_now = float(np.mean([a / (a + b) for a, b in now]))
    answered = float(np.mean([ok for _, ok in recent]))
    return answered < expected_now - guard.margin


@dataclass(frozen=True)
class Person:
    """A simulated person: answer probabilities by (activity, screen), rates of good moments and of drinks without a
    reminder (per minute), and the answer factor of a reminder sent at the deadline."""
    p_now: dict = field(default_factory=lambda: {
        (0, 0): 0.25, (0, 1): 0.60,
        (1, 0): 0.50, (1, 1): 0.60,
        (2, 0): 0.30, (2, 1): 0.45,
    })
    up_rate: tuple = (1 / 25, 1 / 15, 0.0)
    screen_rate: tuple = (1 / 30, 0.0)
    p_got_up: float = 0.70
    p_screen: float = 0.65
    deadline_factor: float = 0.85
    drink_rate: float = 1 / 150

    def expected(self, activity: int, screen: int, wait: int) -> float:
        """The answer probability of a reminder that is sent (a drink while waiting sends none)."""
        p_now = self.p_now[(activity, screen)]
        if wait == 0:
            return p_now
        lu, ls, r = self.up_rate[activity], self.screen_rate[screen], self.drink_rate
        lam = lu + ls
        total = lam + r
        p_any = 1 - math.exp(-total * wait)
        p_moment = lam / total * p_any
        p_drink = r / total * p_any
        p_none = math.exp(-total * wait)
        p_at_moment = (lu * self.p_got_up + ls * self.p_screen) / lam if lam > 0 else 0.0
        return (p_moment * p_at_moment + p_none * p_now * self.deadline_factor) / (1 - p_drink)

    def simulate(self, activity: int, screen: int, wait: int, rng: np.random.Generator) -> tuple[bool, bool]:
        """(sent, answered) of one reminder."""
        p_now = self.p_now[(activity, screen)]
        if wait == 0:
            return True, rng.random() < p_now
        lu, ls = self.up_rate[activity], self.screen_rate[screen]
        t_up = rng.exponential(1 / lu) if lu > 0 else math.inf
        t_screen = rng.exponential(1 / ls) if ls > 0 else math.inf
        t_drink = rng.exponential(1 / self.drink_rate)
        t_moment = min(t_up, t_screen)
        if t_drink < min(t_moment, wait):
            return False, False
        if t_moment < wait:
            p = self.p_got_up if t_up <= t_screen else self.p_screen
            return True, rng.random() < p
        return True, rng.random() < p_now * self.deadline_factor


BASE = Person()
CHANGED = replace(
    BASE, p_now={**BASE.p_now, (0, 0): 0.55, (2, 0): 0.50}, up_rate=(1 / 90, 1 / 40, 0.0), screen_rate=(1 / 90, 0.0),
    p_got_up=0.50, p_screen=0.50, deadline_factor=0.70,
)
INDIFFERENT = replace(BASE, p_now={key: 0.45 for key in BASE.p_now}, p_got_up=0.45, p_screen=0.45, deadline_factor=0.9)

DAY_FACTORS = (0.3, 1.0, 1.4)


def scaled(p: Person, k: float) -> Person:
    c = lambda x: min(0.95, x * k)  # noqa: E731
    return replace(p, p_now={key: c(v) for key, v in p.p_now.items()}, p_got_up=c(p.p_got_up), p_screen=c(p.p_screen))


MOODY = [scaled(BASE, k) for k in DAY_FACTORS]

DUE = [8.5, 10.0, 11.5, 13.0, 14.5, 16.0, 17.5, 19.0]  # hours; ± 20 min
ACTIVITY_SHARE = {0: (0.60, 0.15, 0.25), 1: (0.40, 0.20, 0.40), 2: (0.65, 0.15, 0.20), 3: (0.55, 0.20, 0.25)}
SCREEN_ON = {0: 0.30, 1: 0.30, 2: 0.30, 3: 0.45}


def period_of(hour: float) -> int:
    return 0 if hour < 11 else 1 if hour < 14 else 2 if hour < 18 else 3


@dataclass
class Result:
    """Per-day counts summed over people (sent, answered, avoided by a drink, paused by the guard) and the
    decisions per (activity × screen, way) of the last 7 days."""
    sent: np.ndarray
    answered: np.ndarray
    avoided: np.ndarray
    waits: np.ndarray
    people: int
    paused: np.ndarray | None = None

    @property
    def rate(self) -> np.ndarray:
        return self.answered / self.sent

    def span(self, a: int, b: int) -> float:
        """Answered ÷ sent over days a..b (1-based, inclusive), in %."""
        return self.answered[a - 1:b].sum() / self.sent[a - 1:b].sum() * 100


def run(policy: str, worlds, people: int = 300, days: int = 30, seed: int = 1, window: int | None = HISTORY_DAYS,
        variant: Variant = SHIPPED, guard: Guard | None = None) -> Result:
    """Simulates `policy` (now, wait, adaptive or oracle) with `worlds(day)` giving the person of each day; `guard`
    adds the fallback to "now" to the adaptive policy."""
    sent = np.zeros(days)
    answered = np.zeros(days)
    avoided = np.zeros(days)
    paused = np.zeros(days)
    waits = np.zeros((len(SITUATIONS), len(variant.waits)))
    per_day = len(DUE)
    for person in range(people):
        rng = np.random.default_rng(seed * 100_003 + person)
        succ = np.zeros((days, variant.situations(), len(variant.waits)))
        tot = np.zeros_like(succ)
        recent: list = []
        pause_until = -1
        for day in range(days):
            world = worlds(day)
            lo = 0 if window is None else max(0, day - window + 1)
            for j, due in enumerate(DUE):
                t = day * per_day + j
                period = period_of(due + rng.uniform(-1 / 3, 1 / 3))
                activity = int(rng.choice(3, p=ACTIVITY_SHARE[period]))
                screen = int(rng.random() < SCREEN_ON[period])
                s = variant.index(activity, screen, period)
                in_pause = guard is not None and t < pause_until
                if policy == "now" or in_pause:
                    arm = 0
                elif policy == "wait":
                    arm = len(variant.waits) - 1
                elif policy == "oracle":
                    arm = int(np.argmax([world.expected(activity, screen, w) for w in variant.waits]))
                else:
                    arm = thompson(variant, succ[lo:day + 1].sum(0), tot[lo:day + 1].sum(0), s, rng)
                paused[day] += in_pause
                if day >= days - 7:
                    waits[activity * len(SCREENS) + screen, arm] += 1
                was_sent, was_answered = world.simulate(activity, screen, variant.waits[arm], rng)
                if not was_sent:
                    avoided[day] += 1
                    continue
                sent[day] += 1
                answered[day] += was_answered
                succ[day, s, arm] += was_answered
                tot[day, s, arm] += 1
                if guard is not None and policy == "adaptive" and not in_pause:
                    recent.append((s, was_answered))
                    if len(recent) >= guard.rounds:
                        if guard_trips(variant, succ[lo:day + 1].sum(0), tot[lo:day + 1].sum(0), recent, guard):
                            pause_until = t + 1 + guard.pause_days * per_day
                        recent = []
    return Result(sent, answered, avoided, waits, people, paused)


def golden(seed: int = 7) -> dict:
    """Golden posterior and guard cases for the Kotlin test, from random histories with a fixed seed."""
    rng = np.random.default_rng(seed)
    cases = []
    for _ in range(6):
        n = int(rng.integers(0, 60))
        history = [
            [SITUATIONS[int(rng.integers(0, len(SITUATIONS)))], ARMS[int(rng.integers(0, 2))], bool(rng.random() < 0.4)]
            for _ in range(n)
        ]
        succ = np.zeros((len(SITUATIONS), 2))
        tot = np.zeros((len(SITUATIONS), 2))
        for key, arm, ok in history:
            succ[SITUATIONS.index(key), ARMS.index(arm)] += ok
            tot[SITUATIONS.index(key), ARMS.index(arm)] += 1
        queries = []
        for s in range(len(SITUATIONS)):
            for a in range(2):
                alpha, beta = posterior(succ, tot, s, a)
                queries.append({"situation": SITUATIONS[s], "arm": ARMS[a], "alpha": alpha, "beta": beta})
        cases.append({"history": history, "queries": queries})
    guards = []
    for i in range(6):
        p_now, p_recent = 0.4 + 0.1 * i, 0.25 + 0.08 * i
        older = [
            [SITUATIONS[int(rng.integers(0, len(SITUATIONS)))], arm, bool(rng.random() < (p_now if arm == "NOW" else 0.5))]
            for arm in (ARMS[int(rng.integers(0, 2))] for _ in range(int(rng.integers(20, 90))))
        ]
        recent = [
            [SITUATIONS[int(rng.integers(0, len(SITUATIONS)))], ARMS[int(rng.integers(0, 2))], bool(rng.random() < p_recent)]
            for _ in range(GUARD.rounds)
        ]
        history = older + recent
        succ = np.zeros((len(SITUATIONS), 2))
        tot = np.zeros((len(SITUATIONS), 2))
        for key, arm, ok in history:
            succ[SITUATIONS.index(key), ARMS.index(arm)] += ok
            tot[SITUATIONS.index(key), ARMS.index(arm)] += 1
        pairs = [(SITUATIONS.index(key), ok) for key, _, ok in recent]
        now = [posterior(succ, tot, s, 0) for s, _ in pairs]
        guards.append({
            "history": history, "recent": recent,
            "expectedNow": float(np.mean([a / (a + b) for a, b in now])),
            "answered": float(np.mean([ok for _, ok in pairs])),
            "trips": guard_trips(SHIPPED, succ, tot, pairs, GUARD),
        })
    return {
        "format": "stillalive-adaptive-timing-golden/2", "priorWeight": PRIOR_WEIGHT, "cases": cases,
        "guard": {"rounds": GUARD.rounds, "margin": GUARD.margin, "pauseDays": GUARD.pause_days, "cases": guards},
    }


COLORS = {"now": "#2a78d6", "wait": "#eb6834", "adaptive": "#1baf7a", "adaptive_all": "#eda100", "oracle": "#52514e",
          "guard": "#8a4fbf"}
LABELS = {
    "now": "Always now (Smart without adaptive timing)", "wait": f"Always wait (≤ {MAX_WAIT} min)",
    "adaptive": "Adaptive (last 28 days)", "adaptive_all": "Adaptive (all history)", "oracle": "Best possible (knows the person)",
    "guard": "Adaptive with the guard (shipped)",
}
SHORT = {"now": "now", "wait": "wait", "adaptive": "adaptive", "adaptive_all": "adaptive (all)", "oracle": "best possible",
         "guard": "with guard"}


def plot(results: dict, title: str, path: Path, change_day: int | None = None) -> None:
    import matplotlib

    matplotlib.use("Agg")
    import matplotlib.pyplot as plt

    fig, ax = plt.subplots(figsize=(8.4, 4.4), dpi=150)
    fig.patch.set_facecolor("#fcfcfb")
    ax.set_facecolor("#fcfcfb")
    days = np.arange(1, len(next(iter(results.values())).rate) + 1)
    ends = []
    for name, r in results.items():
        smooth = np.convolve(r.answered, np.ones(3), "same") / np.convolve(r.sent, np.ones(3), "same") * 100
        ax.plot(days, smooth, color=COLORS[name], linewidth=2, linestyle=(0, (4, 3)) if name == "oracle" else "-", label=LABELS[name])
        ends.append([smooth[-2], name])
    ends.sort()
    for i in range(1, len(ends)):
        ends[i][0] = max(ends[i][0], ends[i - 1][0] + 3.2)
    for y, name in ends:
        ax.annotate(SHORT[name], (days[-1], y), xytext=(6, 0), textcoords="offset points", va="center", fontsize=8.5, color="#52514e")
    if change_day:
        ax.axvline(change_day, color="#52514e", linewidth=1, linestyle=":")
        ax.annotate("habit change", (change_day, 76), xytext=(4, 0), textcoords="offset points", fontsize=8.5, color="#52514e")
    ax.set_xlim(1, days[-1] + len(days) * 0.15)
    ax.set_ylim(0, 80)
    ax.set_xlabel("Day (3-day running mean)", color="#52514e")
    ax.set_ylabel("Reminders answered within 30 min (%)", color="#52514e")
    ax.set_title(title, loc="left", fontsize=11, color="#0b0b0b")
    ax.grid(axis="y", color="#e6e5e1", linewidth=0.8)
    for side in ("top", "right"):
        ax.spines[side].set_visible(False)
    for side in ("left", "bottom"):
        ax.spines[side].set_color("#b9b8b2")
    ax.tick_params(colors="#52514e", labelsize=9)
    ax.legend(loc="lower left", fontsize=8.5, frameon=False, ncol=2)
    fig.tight_layout()
    fig.savefig(path, facecolor=fig.get_facecolor())
    plt.close(fig)


def paused_share(r: Result) -> float:
    """Share of the rounds sent at once because the guard paused the policy, in %."""
    return r.paused.sum() / (r.sent.sum() + r.avoided.sum()) * 100


def table(results: dict, spans) -> list[str]:
    rows = ["| Policy | " + " | ".join(f"days {a}–{b}" for a, b in spans) + " | reminders / day | withdrawn by a drink / day |",
            "| --- " * (len(spans) + 3) + "|"]
    for name, r in results.items():
        person_days = r.people * len(r.sent)
        rows.append(f"| {LABELS[name]} | " + " | ".join(f"{r.span(a, b):.1f} %" for a, b in spans)
                    + f" | {r.sent.sum() / person_days:.2f} | {r.avoided.sum() / person_days:.2f} |")
    return rows


def learned(r: Result, world: Person) -> list[str]:
    rows = ["| Situation | answered: now / wait (true) | best | adaptive sent now / waited (days 24–30) |", "| --- | --- | --- | --- |"]
    for a in range(3):
        for s in range(2):
            exp = [world.expected(a, s, w) for w in SHIPPED.waits]
            share = r.waits[a * 2 + s] / r.waits[a * 2 + s].sum()
            rows.append(f"| {ACTIVITIES[a].lower()} · screen {SCREENS[s].lower()} | {exp[0] * 100:.0f} % / {exp[1] * 100:.0f} % | "
                        f"{'now' if exp[0] >= exp[1] else 'wait'} | {share[0] * 100:.0f} % / {share[1] * 100:.0f} % |")
    return rows


def report(people: int = 300) -> str:
    base = {name: run(name, lambda d: BASE, people) for name in ["now", "wait", "adaptive", "oracle"]}
    base["guard"] = run("adaptive", lambda d: BASE, people, guard=GUARD)
    changed_world = lambda d: BASE if d < 14 else CHANGED  # noqa: E731
    change = {"now": run("now", changed_world, people, days=60)}
    change["adaptive_all"] = run("adaptive", changed_world, people, days=60, window=None)
    change["adaptive"] = run("adaptive", changed_world, people, days=60)
    change["oracle"] = run("oracle", changed_world, people, days=60)
    change["guard"] = run("adaptive", changed_world, people, days=60, guard=GUARD)
    flat = {name: run(name, lambda d: INDIFFERENT, people) for name in ["now", "adaptive", "oracle"]}
    flat["guard"] = run("adaptive", lambda d: INDIFFERENT, people, guard=GUARD)
    guard_variants = {}
    moody_world = lambda d: MOODY[d % len(MOODY)]  # noqa: E731
    moody = {"now": run("now", moody_world, people), "adaptive": run("adaptive", moody_world, people)}
    for g in (Guard(20, 0.10, 7), Guard(40, 0.10, 7), GUARD, Guard(60, 0.05, 7), Guard(60, 0.10, 14)):
        b_ = run("adaptive", lambda d: BASE, people, guard=g)
        m_ = run("adaptive", moody_world, people, guard=g)
        c_ = run("adaptive", changed_world, people, days=60, guard=g)
        f_ = run("adaptive", lambda d: INDIFFERENT, people, guard=g)
        guard_variants[g] = (b_.span(15, 30), m_.span(15, 30), paused_share(m_), c_.span(15, 21), c_.span(22, 28), c_.span(43, 60),
                             paused_share(c_), f_.span(15, 30))
    variants = {}
    for v in (SHIPPED, WITH_PERIOD, THREE_WAYS):
        variants[v.name] = (
            run("adaptive", lambda d: BASE, people, variant=v).span(15, 30),
            run("adaptive", changed_world, people, days=60, variant=v).span(43, 60),
            run("adaptive", lambda d: INDIFFERENT, people, variant=v).span(15, 30),
        )

    plot(base, "Base person: adaptive timing learns when to wait", REPORTS / "adaptive_timing_base.png")
    plot(change, "Habit change on day 15: waiting becomes the wrong choice", REPORTS / "adaptive_timing_habit_change.png", change_day=15)
    plot(flat, "The moment makes no difference: the cost of trying", REPORTS / "adaptive_timing_no_effect.png")

    b, c, f = base, change, flat
    gain = b["adaptive"].span(15, 30) - b["now"].span(15, 30)
    share = (b["adaptive"].span(15, 30) - b["now"].span(15, 30)) / (b["oracle"].span(15, 30) - b["now"].span(15, 30)) * 100
    drop = c["now"].span(15, 21) - c["adaptive"].span(15, 21)
    late_gap = c["now"].span(43, 60) - c["adaptive"].span(43, 60)
    flat_cost = f["now"].span(15, 30) - f["adaptive"].span(15, 30)
    g_base = round(b["guard"].span(15, 30), 1) - round(b["adaptive"].span(15, 30), 1)
    g_flat = round(f["guard"].span(15, 30), 1) - round(f["adaptive"].span(15, 30), 1)
    g_spans = [(15, 21), (22, 28), (29, 42), (43, 60)]
    g_change = [round(c["guard"].span(x, y), 1) - round(c["adaptive"].span(x, y), 1) for x, y in g_spans]
    g_gap = [round(c["now"].span(x, y), 1) - round(c["guard"].span(x, y), 1) for x, y in g_spans]
    lines = [
        "# Adaptive reminder timing — offline evaluation",
        "",
        "Generated by",
        f"`ml/adaptive_timing.py` ({people} simulated people, 8 drink reminders a day, seeded). The policy is the one of",
        "`AdaptiveTiming.kt` — Thompson sampling over two ways (now; wait for a good moment, at most 20 min) in six",
        "situations (activity × screen) with a shared prior, last 28 days. Its posterior is checked against this script",
        "with golden values (`AdaptiveTimingGoldenTest`). The shipped policy has a **guard** (section 4):",
        f"every {GUARD.rounds} rounds of the policy are compared with the estimate for \"now\"; answered more than",
        f"{GUARD.margin * 100:.0f} points less often, every reminder is sent at once for {GUARD.pause_days} days.",
        "",
        "## The simulated person",
        "",
        "When a reminder is due, the person sits (40–65 % depending on the time of day), stands or walks, with the screen on",
        "30 % of the time (45 % in the evening). A reminder sent **now** is answered within 30 min with a probability that",
        "depends on that situation: 25 % sitting with the screen off (focused), 60 % sitting on the phone, 50–60 % standing,",
        "30–45 % walking. While a reminder **waits**, good moments come at random: getting up (on average after 25 min when",
        "sitting), starting to walk (15 min when standing), the screen switched on (30 min while it is off). Sent at such a",
        "moment it is answered with 70 % (getting up) or 65 % (screen); without one it is sent at the deadline and answered",
        "with 85 % of the \"now\" probability. A drink on its own (every 150 min on average) withdraws a waiting reminder.",
        "",
        "These numbers are assumptions that follow the design premise (easier right after getting up or with the",
        "screen on, harder while focused) — not measurements. The other two worlds test what happens when they are wrong.",
        "",
        "## 1. Base person (30 days)",
        "",
        "![Response rate per day, base person](adaptive_timing_base.png)",
        "",
        *table(b, [(1, 7), (8, 14), (15, 30)]),
        "",
        f"From day 15 on adaptive timing answers **{gain:+.1f} percentage points** more reminders than sending at once and",
        f"reaches {share:.0f} % of the possible gain, with fewer reminders (a drink while waiting withdraws one). Day 1",
        "starts with both ways equally likely, which is already better than \"always now\" for this person. What it chose:",
        "",
        *learned(b["adaptive"], BASE),
        "",
        "For this person waiting is better in five of six situations; only when walking with the screen on does sending at",
        "once win — the policy learns that more slowly, because the two ways are close there and the situation is rare.",
        "\"Always wait\" happens to be nearly optimal for this person, but not for the next two.",
        "",
        f"With the guard (section 4) the base person's rate from day 15 on changes by {g_base + 0.0:+.1f} points (the guard sent {paused_share(b['guard']):.1f} % of the rounds at once).",
        "",
        "## 2. Habit change on day 15 (unfavourable case, 60 days)",
        "",
        "From day 15 the person works at home with the phone face up on the desk: a reminder is answered at once with",
        "50–60 %, good moments are rare (getting up every 90 min), and a reminder that comes late is answered less often.",
        "Waiting, the best way before, is now the worst in every situation.",
        "",
        "![Response rate per day, habit change](adaptive_timing_habit_change.png)",
        "",
        *table(c, [(1, 14), (15, 21), (22, 28), (29, 42), (43, 60)]),
        "",
        f"This is where adaptive timing does worse than doing nothing: in the first week after the change it answers",
        f"**{drop:.1f} points fewer** reminders than \"always now\", and even in days 43–60 — when the 28-day window holds",
        f"only rounds after the change — it is still {late_gap:.1f} points behind. Forgetting helps a little (keeping all",
        f"history is {c['adaptive'].span(43, 60) - c['adaptive_all'].span(43, 60):.1f} points worse there); the main reason is the exploration of Thompson sampling with few rounds: with about one round per",
        "situation and day, the posterior of the losing way stays wide enough to be drawn again and again. A person whose",
        "reminders come at bad times can switch adaptive timing off (settings, default on).",
        "",
        "**With the guard** the policy is " + ", ".join(f"{d:+.1f}" for d in g_change)
        + " points better in days " + ", ".join(f"{x}–{y}" for x, y in g_spans) + f" ({paused_share(c['guard']):.0f} % of all rounds",
        "sent at once by the guard). It does not close the gap: it is still " + ", ".join(f"{d:.1f}" for d in g_gap) + " points",
        "behind \"always now\". The reason is in the comparison itself: right after the change the estimate for \"now\" is",
        "also old — the policy had rarely sent at once before (it was the worse way) — so it says \"now\" is answered",
        "about as rarely as before, and the guard trips only once \"now\" has been tried often enough after the change.",
        "",
        "## 3. The moment makes no difference (unfavourable case)",
        "",
        "Every situation gives 45 % now, 45 % at a good moment and 40.5 % at the deadline: waiting can only lose.",
        "",
        "![Response rate per day, no effect](adaptive_timing_no_effect.png)",
        "",
        *table(f, [(1, 7), (8, 14), (15, 30)]),
        "",
        f"The price of trying: {flat_cost:.1f} points from day 15 on. Reminders are never more than with fixed timing.",
        f"With the guard: {g_flat:+.1f} points (it sends at once for {paused_share(f['guard']):.1f} % of the rounds, which costs nothing here).",
        "",
        "## 4. The guard",
        "",
        "Rule: after every block of N rounds decided by the policy, compare their answered share with the mean estimate",
        "for \"now\" (posterior mean, last 28 days, every round) in the situations of those rounds. If the policy was",
        "answered more than the margin less often, send every reminder at once for the pause, then let the policy decide",
        "again and start a new block. Rounds sent during the pause are ordinary learning data for \"now\".",
        "",
        "A fourth world tests the guard against **good and bad days**: the base person, but every answer probability is",
        "× 0.3, × 1.0 and × 1.4 on a lazy, a normal and a good day in turn (like the demo history). A bad day makes every",
        "way worse at once; the guard must not take it for a changed habit. (Without the guard: "
        f"{moody['adaptive'].span(15, 30):.1f} % adaptive, {moody['now'].span(15, 30):.1f} % always now, days 15–30.)",
        "",
        "| N · margin · pause | base | good and bad days | — sent at once | change 15–21 | change 22–28 | change 43–60 | — sent at once | no effect |",
        "| --- | --- | --- | --- | --- | --- | --- | --- | --- |",
        f"| no guard | {b['adaptive'].span(15, 30):.1f} % | {moody['adaptive'].span(15, 30):.1f} % | 0 % | {c['adaptive'].span(15, 21):.1f} % | "
        f"{c['adaptive'].span(22, 28):.1f} % | {c['adaptive'].span(43, 60):.1f} % | 0 % | {f['adaptive'].span(15, 30):.1f} % |",
        *[f"| {g.rounds} · {g.margin * 100:.0f} points · {g.pause_days} days{' (shipped)' if g == GUARD else ''} | {v[0]:.1f} % | {v[1]:.1f} % | "
          f"{v[2]:.1f} % | {v[3]:.1f} % | {v[4]:.1f} % | {v[5]:.1f} % | {v[6]:.1f} % | {v[7]:.1f} % |" for g, v in guard_variants.items()],
        f"| always now | {b['now'].span(15, 30):.1f} % | {moody['now'].span(15, 30):.1f} % | — | {c['now'].span(15, 21):.1f} % | "
        f"{c['now'].span(22, 28):.1f} % | {c['now'].span(43, 60):.1f} % | — | {f['now'].span(15, 30):.1f} % |",
        "",
        "Blocks of 20 rounds were evaluated as well. In the first three worlds they",
        "looked best (a point or so more after the habit change), but a person has good and bad days: a block of 20 — two",
        "and a half days — is often mostly bad days. In the app's demo history (lazy days with 5 % answers) it tripped in",
        "5 of 6 runs and paused the policy for most of the demo; blocks of 40 still tripped in 1 of 8. Blocks of 60 rounds",
        "(about a week) average over the bad days: the shipped guard trips in none of the eight demo histories checked by",
        "`DemoHistoryTest` (14 and 28 days before four dates) and costs nothing in any world here. The price is that it",
        "catches a changed habit late and rarely: it is a safety net for a policy that does clearly worse for a week, not",
        "a cure for the habit change.",
        "",
        "Three other triggers were tried in scratch experiments and not shipped: (1) comparing with the policy's own",
        "expected rate for the ways it chose — reacts faster, but the chosen way's estimate is optimistic, so it trips in a",
        "third of the base person's blocks (about −5 points); (2) an estimate for \"now\" from the last 14 days only — a",
        "point more after the change, a point less for the base person; (3) a comparison inside the block — how far the",
        "waiting rounds fell short of their estimate minus how far the \"now\" rounds did (40 rounds, 25 points). A bad day",
        "lowers both, a changed habit only the waiting rounds, so it is robust to good and bad days and gains 1–2 points",
        "after the change, but costs the base person about a point (3–4 % of its rounds paused). The conservative guard",
        "was kept: **it trips rarely** — in none of the demo histories, for 3 % of the rounds in",
        "the habit-change world — and **adapting to a changed habit remains a known limitation** of the shipped policy.",
        "",
        "## Design choices",
        "",
        "The same evaluation for two richer designs (adaptive policy; base person days 15–30, habit change days 43–60,",
        "no effect days 15–30):",
        "",
        "| Design | base | habit change | no effect |",
        "| --- | --- | --- | --- |",
        *[f"| {name} | {v[0]:.1f} % | {v[1]:.1f} % | {v[2]:.1f} % |" for name, v in variants.items()],
        "",
        "More situations and more ways mean more to explore with the same few rounds; the shipped design is the best or",
        "equal in all three worlds. The time of day has no effect in these simulated worlds, so this comparison cannot",
        "show what it would bring; it is logged with every decision (`hydration.timing_decision.period`) so that real data",
        "can decide.",
        "",
        "## Limits",
        "",
        "- Simulated people with assumed probabilities; whether real moments help this much is what field data has to",
        "  show.",
        "- **The app's demo history is simulated as well.** Its simulated person answers a drink reminder 1.5 times as",
        "  often when standing or walking and 0.75 times as often when sitting (`DemoReactions`). That is an assumption",
        "  built into the demo so that the card *What StillAlive learned* has something to show after the 14-day",
        "  pre-roll — **not a finding from real data**. In a replay the card shows what the policy learned from that",
        "  assumption, nothing about real people.",
        "- **Known limitation: adapting to a changed habit.** With a few rounds a day, Thompson sampling keeps trying the",
        "  worse way for weeks. The guard (section 4) trips rarely and limits it only a little: the estimate it compares",
        "  with is as old as the habit, and it must not mistake bad days for a change. A later version could use fewer,",
        "  coarser situations",
        "  once data shows they behave alike, or",
        "  ask the person after a trip (\"Did your routine change?\") and forget the old rounds on a yes.",
        "- The reward is \"answered within 30 min\" only: it does not see that a later reminder may annoy less.",
        "",
    ]
    return "\n".join(lines)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--golden", action="store_true", help="also write the golden file for the Kotlin test")
    parser.add_argument("--people", type=int, default=300)
    args = parser.parse_args()
    REPORTS.mkdir(parents=True, exist_ok=True)
    (REPORTS / "adaptive_timing.md").write_text(report(args.people), encoding="utf-8")
    if args.golden:
        GOLDEN.parent.mkdir(parents=True, exist_ok=True)
        GOLDEN.write_text(json.dumps(golden(), indent=1) + "\n", encoding="utf-8")
    print("wrote", REPORTS / "adaptive_timing.md")


if __name__ == "__main__":
    main()
