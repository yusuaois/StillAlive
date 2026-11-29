# Adaptive reminder timing

A drink reminder that arrives while a person is focused at the desk is easy to ignore; the same reminder right after
they get up or pick up the phone is more likely to be answered. In Smart mode, StillAlive learns per person *when* a
due drink reminder is best sent. It uses a small contextual bandit: Thompson sampling over two ways of sending in six
situations. This document describes the policy, how it is wired into the hydration plugin, its guard against bad
streaks, and the offline simulation that evaluates it.

Code: [`AdaptiveTiming.kt`][at] (the policy, pure Kotlin), [`HydrationPlugin.kt`][hp] (where it acts),
[`HydrationConfig.kt`][hc] (settings and defaults). Evaluation: [`ml/adaptive_timing.py`][py] →
[adaptive_timing.md](../ml/reports/adaptive_timing.md). Event and metric IDs are listed in `data-contract.md`.

## Where it acts

```mermaid
flowchart LR
  PLAN["Smart plan<br/>(deficit model)"] -->|"due time"| DEC["decide:<br/>situation = activity × screen"]
  HIST["hydration.timing_outcome<br/>(last 28 days)"] --> DEC
  DEC -->|"one Thompson sample per way"| ARM{"now / wait"}
  ARM -->|now| ENG["ReminderEngine<br/>(do-not-disturb, limits, merge)"]
  ARM -->|"wait ≤ max_wait"| MOM["good moment:<br/>getting up, screen on / unlocked,<br/>or the deadline"]
  MOM --> ENG
  ENG --> ROUND["reminder round"]
  ROUND -->|"answered within the response window?"| HIST
  DEC -.->|"hydration.timing_decision"| LOG["event log and the reminder's context snapshot"]
```

- **Smart mode only.** Adaptive timing is active when the reminder mode is Smart and the setting `adaptive_timing` is
  on (`HydrationConfig.adaptive`, [`HydrationConfig.kt`][hc]). Standard mode keeps fixed timing.
- **The plan's time becomes a decision time.** The plugin keeps a timer on the injected clock until the plan says a
  reminder is due, then decides (`scheduleDecision`, `decide` in [`HydrationPlugin.kt`][hp]). The `ReminderEngine`
  receives the reminder only when it is actually sent, so do-not-disturb windows, frequency limits and merging stay
  the engine's job and are unchanged (see `architecture.md`).
- **It never adds a reminder.** Waiting can only delay or withdraw one: a drink logged while a reminder waits moves the
  plan, and the waiting decision is cancelled (`cancelWaiting`). Nothing is learned from a withdrawn decision.

## Situations and ways

| | Values | Source |
| --- | --- | --- |
| Activity | `SITTING` (posture `SEDENTARY` and any other value), `STANDING`, `WALKING` (posture `ACTIVE`) | `situation()` in [`HydrationPlugin.kt`][hp], state `core.activity.posture` |
| Screen | `ON` (screen `ON` or `UNLOCKED`), `OFF` | state `core.device.screen` |
| Ways (arms) | `NOW`; `WAIT` — send at the next good moment, at the latest after the maximum wait | `AdaptiveTiming.Arm` in [`AdaptiveTiming.kt`][at] |

That gives 3 × 2 = 6 situations (`AdaptiveTiming.SITUATIONS`).

**A good moment** (`awaitMoment` in [`HydrationPlugin.kt`][hp]) is whichever comes first:

- getting up or starting to walk: posture `SEDENTARY` → `STANDING`/`ACTIVE`, or `STANDING` → `ACTIVE`;
- the screen switched on from off, or unlocked;
- the deadline: the decision time plus the maximum wait.

The maximum wait is the setting `max_wait`, one of 10, 15 or 20 min, default 20 min (`AdaptiveTiming.MAX_WAIT_CHOICES`,
`HydrationDefaults.MAX_WAIT` in [`HydrationConfig.kt`][hc]). `WAIT` is left out when the deadline would pass the end
of the day's awake window, so a reminder is never pushed into the night.

The time of day (`MORNING` before 11:00, `MIDDAY` before 14:00, `AFTERNOON` before 18:00, `EVENING` after;
`AdaptiveTiming.period`) is logged with every decision but is **not** part of the situation; see
[Design choices](#design-choices).

## The policy: Thompson sampling with a shared prior

For each situation *s* and way *a*, the policy keeps a Beta posterior of the probability that a reminder is answered
(`AdaptiveTiming.posterior` in [`AdaptiveTiming.kt`][at]):

```
p̄_a = (answered_a + 1) / (rounds_a + 2)            # the way's smoothed answer rate over all situations
α   = 1 + 4 · p̄_a       + answered(s, a)
β   = 1 + 4 · (1 − p̄_a) + not_answered(s, a)
```

The prior weight is `PRIOR_WEIGHT = 4.0` pseudo-rounds ([`AdaptiveTiming.kt`][at]). At decision time the policy draws
one sample from Beta(α, β) for every allowed way and takes the largest (`AdaptiveTiming.decide`). Beta samples come
from two Gamma samples (Marsaglia–Tsang, with Box–Muller normals) on the plugin's random source
`PluginContext.random`, which is seeded in replays and tests and unseeded live; the same seed gives the same decisions
(`AdaptiveTimingScenarioTest`).

Only outcomes of the last 28 days count (`HISTORY = 28.days`, at most 5 000 events read, `HISTORY_LIMIT` in
[`HydrationPlugin.kt`][hp]).

**Why this design:**

- **Thompson sampling** has no exploration parameter to tune, explores in proportion to its uncertainty, and the
  Beta-Bernoulli model fits a yes/no reward with a closed-form update that is easy to explain and to check.
- **A shared prior.** A person gets only a few drink reminders a day, so each situation is seen about once or twice a
  day. The prior borrows strength from the other situations: a situation seen twice leans on the way's overall rate,
  one seen often follows its own data.
- **A 28-day window** lets the policy follow changed habits; in the simulation it helps a little after a habit change
  and costs nothing for a stable person (see [Results](#results)).
- **No parametric bandit** (logistic regression, LinUCB): more data-efficient across many features, but harder to
  explain and not needed for six situations.

## Reward and learning data

When a round ends, the plugin emits `hydration.timing_outcome` with the situation, way, moment, waiting time, mode and
`answered` (`endRound` in [`HydrationPlugin.kt`][hp]). **Answered** means the round ended with a logged drink within
the response window (setting `response_window`, default 30 min, `HydrationDefaults.RESPONSE_WINDOW` in
[`HydrationConfig.kt`][hc]), the same definition as the response rate `hydration.response_rate`.

Not learned from:

- a decision withdrawn by a drink while waiting (no reminder was sent);
- a round the engine held back, for example in a do-not-disturb window (`deferred`): it was shown at another time
  than decided, so its outcome says nothing about the decision (`AdaptiveTimingScenarioTest`, "do not disturb").

## The guard

With few rounds per situation, Thompson sampling can keep trying a way that has become worse. The guard limits how
long the policy may do clearly worse than sending at once (`checkGuard` in [`HydrationPlugin.kt`][hp],
`AdaptiveTiming.guardCheck` in [`AdaptiveTiming.kt`][at]):

| Step | Rule | Constant |
| --- | --- | --- |
| Check | after every **60** rounds decided by the policy (`mode = policy`) | `GUARD_ROUNDS = 60` |
| Compare | their answered share with the mean posterior estimate of `NOW` in each round's situation (last 28 days, every mode) | `guardCheck` |
| Trip | answered more than **10 points** less often (`answered < expectedNow − 0.10`) | `GUARD_MARGIN = 0.10` |
| Pause | every reminder is sent at once for **7 days** (`mode = paused`, no sampling), event `hydration.timing_guard` | `GUARD_PAUSE = 7.days` |
| Resume | the policy decides again; a new block of 60 starts | plugin storage `timing_guard_since`, `timing_guard_until` |

Rounds sent during the pause are ordinary learning data for `NOW`; they never count towards a block.

**Why 60 rounds.** A person has good and bad days. In the simulation and in the app's simulated demo history, a block
of 20 rounds (about two and a half days) was often mostly bad days, so the guard took a bad streak for a changed habit
and paused the policy without reason. Blocks of 60 rounds, about a week at 8 reminders a day, average over bad days.
The price is that the guard reacts late and rarely; it is a safety net, not a cure for a habit change (numbers below,
from [adaptive_timing.md](../ml/reports/adaptive_timing.md), section 4).

## Explainable and switchable

- The setting *Smart: adaptive timing* (`adaptive_timing`, default on, `HydrationDefaults.ADAPTIVE_TIMING`) turns it
  off; *Smart: wait for a good moment at most* sets `max_wait` ([`HydrationConfig.kt`][hc]).
- While a reminder waits, the hydration status says so and shows the deadline as the next reminder time
  (`ReminderReason.WAIT_MOMENT_10/15/20`, metric `hydration.next_reminder_at`).
- The card *What StillAlive learned* (widget preset `pivot` over `hydration.timing_outcome`) shows the answered share
  and the number of rounds per situation and way.
- Every decision is logged as `hydration.timing_decision` (situation, way, period, both samples, maximum wait,
  deadline, mode), and the reminder's context snapshot carries `timingSituation`, `timingArm`, `timingMode`,
  `timingMoment`, `timingWaitedMs` and `timingSample_NOW` / `timingSample_WAIT` (`timingContext` in
  [`HydrationPlugin.kt`][hp]).

## Offline simulation

[`ml/adaptive_timing.py`][py] simulates people receiving drink reminders and runs the same policy as the app: the
posterior function is identical (checked by the golden test below), only the random generator differs (NumPy's
`Generator.beta` instead of the Kotlin sampler).

```
ml/.venv/Scripts/python ml/adaptive_timing.py            # report and figures in ml/reports/
ml/.venv/Scripts/python ml/adaptive_timing.py --golden   # also the golden file for the Kotlin test
```

### Assumptions of the simulated person

> **These are assumptions, not measurements.** They encode the premise that a reminder is easier to answer right
> after getting up or with the screen on and harder while focused. Two further worlds test what happens when the
> premise is wrong. Source: `Person`, `DUE`, `ACTIVITY_SHARE`, `SCREEN_ON` in [`ml/adaptive_timing.py`][py] and the
> report's section *The simulated person*.

| Assumption | Value (source: [`ml/adaptive_timing.py`][py]) |
| --- | --- |
| People, reminders | 300 simulated people, 8 drink reminders a day at 8:30, 10:00, 11:30, 13:00, 14:30, 16:00, 17:30, 19:00 (± 20 min) |
| Situation when a reminder is due | sitting 40–65 % depending on the time of day; screen on 30 %, 45 % in the evening |
| Answer probability, sent at once | sitting: 25 % screen off, 60 % screen on; standing: 50 % / 60 %; walking: 30 % / 45 % |
| Good moments while waiting (mean time to the event) | getting up: 25 min when sitting; starting to walk: 15 min when standing; the screen switched on: 30 min while it is off |
| Answer probability at a good moment | 70 % after getting up, 65 % after the screen came on |
| Sent at the deadline | 85 % of the "now" probability |
| Drinks without a reminder | on average every 150 min; one withdraws a waiting reminder |
| Seeds | fixed per person (`seed * 100_003 + person`) |

Worlds (source: `BASE`, `CHANGED`, `INDIFFERENT`, `MOODY` in [`ml/adaptive_timing.py`][py]):

1. **Base person**, 30 days.
2. **Habit change on day 15**, 60 days: the person works at home with the phone face up; a reminder sent at once is
   answered with 50–60 %, good moments are rare (getting up every 90 min), a late reminder is answered less often.
   Waiting, the best way before, becomes the worst in every situation.
3. **The moment makes no difference**: 45 % now, 45 % at a good moment, 40.5 % at the deadline; waiting can only lose.
4. **Good and bad days** (for the guard): the base person with every probability × 0.3, × 1.0, × 1.4 on a lazy, a
   normal and a good day in turn.

Compared policies: always now (Smart without adaptive timing), always wait, adaptive (last 28 days), adaptive (all
history), best possible (knows the person's true probabilities) and adaptive with the guard (what ships).

## Results

All numbers are the share of sent reminders answered within 30 min, copied from
[adaptive_timing.md](../ml/reports/adaptive_timing.md).

**Base person** (report, section 1):

| Policy | days 1–7 | days 8–14 | days 15–30 | reminders / day |
| --- | --- | --- | --- | --- |
| Always now | 39.0 % | 38.8 % | 38.5 % | 8.00 |
| Always wait (≤ 20 min) | 55.8 % | 55.9 % | 56.0 % | 7.37 |
| Adaptive (last 28 days) | 50.7 % | 52.8 % | 53.9 % | 7.53 |
| Best possible | 56.1 % | 56.8 % | 56.8 % | 7.46 |
| Adaptive with the guard (shipped) | 50.7 % | 52.8 % | 53.9 % | 7.53 |

From day 15 on, adaptive timing answers **+15.4 percentage points** more reminders than sending at once and reaches
84 % of the possible gain, with fewer reminders. For this person waiting is better in five of six situations; only
walking with the screen on favours sending at once, and the policy learns that more slowly.

**Habit change on day 15** (report, section 2) — the unfavourable case:

| Policy | days 1–14 | days 15–21 | days 22–28 | days 29–42 | days 43–60 |
| --- | --- | --- | --- | --- | --- |
| Always now | 38.9 % | 53.8 % | 53.1 % | 53.9 % | 54.0 % |
| Adaptive (all history) | 51.7 % | 45.4 % | 46.7 % | 47.2 % | 49.1 % |
| Adaptive (last 28 days) | 51.7 % | 45.4 % | 46.7 % | 49.1 % | 50.6 % |
| Best possible | 56.5 % | 53.5 % | 53.5 % | 54.2 % | 53.8 % |
| Adaptive with the guard (shipped) | 51.7 % | 45.4 % | 46.8 % | 49.2 % | 50.9 % |

Here adaptive timing does worse than doing nothing: **8.4 points fewer** answers than "always now" in the first week
after the change, still 3.4 points behind in days 43–60. Forgetting helps a little (keeping all history is 1.5 points
worse there). The guard adds +0.0 to +0.3 points and leaves the policy 8.4, 6.3, 4.7 and 3.1 points behind in the four
periods after the change; it sends 3 % of all rounds at once. The reason: right after the change the estimate for
"now" is as old as the habit (the policy had rarely sent at once), so the comparison only fails once "now" has been
tried often enough again.

**The moment makes no difference** (report, section 3): always now 44.6 %, adaptive 44.3 %, with the guard 44.2 %
(days 15–30). The price of trying is 0.4 points; never more reminders than fixed timing.

**Guard parameters** (report, section 4; base person and good-and-bad days: days 15–30; habit change: days 43–60):

| N · margin · pause | base | good and bad days | habit change 43–60 | habit change: sent at once | no effect |
| --- | --- | --- | --- | --- | --- |
| no guard | 53.9 % | 49.5 % | 50.6 % | 0 % | 44.3 % |
| 20 · 10 points · 7 days | 53.5 % | 48.7 % | 51.6 % | 22.7 % | 44.4 % |
| 40 · 10 points · 7 days | 53.9 % | 49.5 % | 51.2 % | 7.0 % | 44.4 % |
| **60 · 10 points · 7 days (shipped)** | 53.9 % | 49.5 % | 50.9 % | 3.2 % | 44.2 % |
| always now | 38.5 % | 35.9 % | 54.0 % | — | 44.6 % |

The shipped guard changes the base person and the good-and-bad-days world by nothing, costs 0.1 points when the moment
makes no difference, and does not trip in any of the eight demo histories checked by `DemoHistoryTest` (report,
section 4).

## Design choices

The same evaluation for two richer designs (report, *Design choices*; base days 15–30, habit change days 43–60, no
effect days 15–30):

| Design | base | habit change | no effect |
| --- | --- | --- | --- |
| shipped: 2 ways × 6 situations | 53.9 % | 50.6 % | 44.3 % |
| time of day as context: 2 ways × 24 situations | 52.3 % | 50.2 % | 44.4 % |
| three ways (now, ≤ 10, ≤ 20 min) × 6 situations | 51.7 % | 48.6 % | 43.4 % |

More situations and more ways mean more to explore with the same few rounds. The time of day has no effect in these
simulated worlds, so the comparison cannot show what it would bring for real people; that is why it is logged with
every decision (`hydration.timing_decision.period`) instead of being part of the situation.

## Golden test

[`AdaptiveTimingGoldenTest`][golden] ties the Kotlin policy to the Python simulation, so the report evaluates the
policy that ships:

- `python ml/adaptive_timing.py --golden` writes
  `feature/hydration/src/test/resources/adaptive_timing_golden.json` from a fixed seed (7): 6 random histories with
  α and β for every situation and way (6 × 6 × 2 = 72 queries), and 6 guard cases with their history, the last 60
  rounds, `expectedNow`, `answered` and `trips` (`golden()` in [`ml/adaptive_timing.py`][py]).
- The test checks `PRIOR_WEIGHT`, `GUARD_ROUNDS`, `GUARD_MARGIN` and `GUARD_PAUSE` against the file, every α and β and
  the guard's numbers within 1e-9, and that the guard cases cover both a trip and no trip.

Other tests: `AdaptiveTimingScenarioTest` (getting up releases a waiting reminder, the deadline, a drink withdraws it,
held-back rounds are not learned from, same seed → same decisions, never more reminders than fixed timing, a guard
trip on the 60th round) and `AdaptiveTimingTest` in the same folder.

## Limits

- The simulated people use assumed probabilities. Whether real moments help this much has to be shown with field data.
- The app's demo history (development tooling) is simulated too: its person answers drink reminders 1.5 times as often
  while up and 0.75 times as often while sitting (`DemoReactions` in
  [`DemoHistoryContent.kt`](../app/src/main/kotlin/com/yusuaois/stillalive/demo/DemoHistoryContent.kt)). What the
  *What StillAlive learned* card shows after a replay was learned from that assumption, not from real people.
- **Adapting to a changed habit is a known limitation.** With a few rounds a day the policy keeps trying the worse way
  for weeks; the guard trips rarely and narrows the gap only a little. Possible next steps named in the report: fewer,
  coarser situations once data shows they behave alike, or asking the person after a trip whether their routine
  changed and forgetting the old rounds on a yes.
- The reward is only "answered within the response window"; it does not see that a later reminder may annoy less.

[at]: ../feature/hydration/src/main/kotlin/com/yusuaois/stillalive/feature/hydration/AdaptiveTiming.kt
[hp]: ../feature/hydration/src/main/kotlin/com/yusuaois/stillalive/feature/hydration/HydrationPlugin.kt
[hc]: ../feature/hydration/src/main/kotlin/com/yusuaois/stillalive/feature/hydration/HydrationConfig.kt
[py]: ../ml/adaptive_timing.py
[golden]: ../feature/hydration/src/test/kotlin/com/yusuaois/stillalive/feature/hydration/AdaptiveTimingGoldenTest.kt
