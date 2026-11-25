# Data contract

This is the reference of every data item StillAlive publishes: streams, states, events and metrics with their units and
aggregation semantics, the query JSON, the reminder outcome records, the file formats, the default settings, the IDs
available to scripts and the export telemetry. It is normative: every ID registered in code appears here in
backticks, and two tests compare the runtime catalog with this file (`DataContractTest` in `:app` for the built-in
plugins, `CoreCatalogContractTest` in `:core:runtime` for the core). How the data flow through the system is described
in `architecture.md`; how they are produced in `data-pipeline.md` and `activity-recognition.md`.

Sources: the core catalog [`CoreCatalog.kt`][cc], the plugin manifests in `feature/*/src/main/kotlin/…/*Manifest.kt`
and the defaults objects listed under [Defaults](#defaults).

## Conventions

### Identifiers

- Format `<namespace>.<name>[.<name>…]`, regular expression `^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+$`, at most 96
  characters.
- Namespaces: `core` (the system); the plugin ID of a built-in plugin (`sedentary`, `hydration`, `activity`, `safety`,
  `export`); `user.<scriptId>` for scripts. Reserved plugin IDs: `core`, `user`, `sys`, `app`, `test`.
- Kinds: **stream**, **state**, **event**, **metric**. A stream and the state or metric that persists it may share one
  ID (e.g. `core.device.screen`).
- IDs are stable. Changing the meaning of an ID means a new ID (see [Change rules](#change-rules)).
- IDs never encode a time range: "intake today" is `hydration.intake` queried with `range = today`.

### Time

- Timestamps are epoch milliseconds, UTC (`Long`; a JSON number).
- Local time is used only for local-day logic: buckets (`half_hour`, `hour`, `day`), relative ranges (`today`,
  `this_week`) and time-of-day settings (`"HH:mm"`). The zone comes from `Clock.zone` (the device zone in the app, fixed
  in tests).
- Intervals are half-open `[start, end)`.
- Durations are milliseconds unless a name says otherwise (`…Sec`, `…Min` only in settings).
- Weeks start on Monday (ISO 8601); weekdays are 1 = Monday … 7 = Sunday.

### Units

Canonical units are what the API returns; the UI converts to display units (`min`, `h`, `%`, `l`).

| Unit ID | Meaning | Used for |
| --- | --- | --- |
| `m/s2` | metre per second squared | acceleration, including gravity, Android device frame |
| `m/s3` | metre per second cubed | jerk features |
| `rad/s` | radian per second | angular velocity |
| `rad` | radian | pitch, roll |
| `hz` | hertz | frequency features |
| `ms` | millisecond | durations (default) |
| `s` | second | only where a descriptor says so |
| `epoch_ms` | epoch milliseconds, UTC | timestamp-valued metrics |
| `ml` | millilitre | volumes |
| `steps` | steps | step counts |
| `count` | dimensionless count | counters |
| `ratio` | dimensionless, 0–1 | shares, rates, progress |
| `1` | dimensionless | features without a unit |

**Display.** Durations are shown **truncated** to the completed unit everywhere in the UI — status lines, KPIs,
progress cards, countdowns, legends (29 min 59 s is shown as "29 min"). Other quantities (volumes, counts, percentages)
are rounded. One formatter (`ValueFormat` in `:core:ui`) does both.

UCI HAR import: `total_acc_*` is in g and is multiplied by 9.80665; `body_gyro_*` is already in rad/s. The UCI phone
used the Android device frame (x right, y up along the long edge, z out of the screen), so no axis remapping is
applied.

### Value types, metric sources and aggregation semantics

| `valueType` | Meaning |
| --- | --- |
| `GAUGE` | a level at a point in time (e.g. the current deficit) |
| `COUNTER` | additive increments (e.g. ml drunk, breaks) |
| `DURATION` | an amount of time |
| `TIMESTAMP` | a point in time |
| `RATIO` | a dimensionless share in [0, 1] |

The meaning of an aggregation depends on the metric's **source**. A bucket is a local-time interval (`minute`,
`half_hour`, `hour`, `day`); without a bucket the whole range is one bucket. Open segments end at `min(now, range end)`.

| Source | Observations | `SUM` | `AVG` | `MIN` / `MAX` | `LAST` | `COUNT` |
| --- | --- | --- | --- | --- | --- | --- |
| `Points` | pushed `(at, value)` | Σ value | arithmetic mean (unweighted) | extremes | value with the largest `at` in the bucket | number of points |
| `TimeInState` | time in the given state values, clipped to bucket and mask | total ms | – | – | – | – |
| `TimeShare` | – | – | time(numerator) / time(denominator); denominator `null` = whole bucket ∩ mask | – | – | – |
| `SegmentDurations` | one duration per segment ≥ `minDurationMs`, attributed to the bucket that contains its **end** (open segment: now) | Σ durations | mean duration | extremes | – | number of segments |
| `OpenSegmentAge` | now − start of the open segment if its value matches, else 0 | – | – | – | current value (unbucketed queries only) | – |
| `EventCount` | 1 per matching event | number of events | – | – | – | number of events |
| `EventField` | value of a numeric payload field per matching event | Σ | mean | extremes | last value | number of events |
| `EventRatio` | – | – | count(numerator) / count(denominator) per bucket (`null` if the denominator is 0) | – | – | – |
| `Custom` | computed by the owner's provider | as defined by the metric | | | | |

- Gauges are **not** carried forward: a bucket without observations yields `null`.
- An aggregation not listed in a metric's `aggregations` is rejected with an error, never silently converted.
- Summary statistics over a bucketed series (min, max, mean, sum, count of the buckets) are returned by the DataHub in
  `MetricSeries`, so the UI never computes KPIs itself.

### Privacy classes

| Class | Storage | Leaves the device? | Examples |
| --- | --- | --- | --- |
| `RAW` | memory only; files only in recording mode (explicit opt-in) | never | L0 samples, L1 features, per-window probabilities |
| `PERSONAL` | app-private database | never | states, events, metrics |
| `EXPORTABLE` | app-private database | only as bucketed aggregate, if the descriptor's `ExportPolicy` allows it | the metrics listed under [Export telemetry](#export-telemetry) |

See `privacy.md` for the reasoning.

### Localized text

`LocalizedText` is a JSON object of language tags to strings; `en` is mandatory, `de` and `zh` (Simplified Chinese)
are expected — every built-in text has all three: `{"en": "Sitting today", "de": "…", "zh": "…"}`. A plain string is
accepted as shorthand for `{"en": …}`. Resolution: the app language (the in-app choice, else a supported system
language, else English) → its language part → `en`.

## Layers

| Layer | Content | Persistence | Producer |
| --- | --- | --- | --- |
| L0 raw | multi-channel samples resampled to 50 Hz; device states | memory (`RAW`); device states as L2 states | `SensorSource` + `Resampler` |
| L1 windows | 128-sample windows and their feature vectors | memory (`RAW`) | `Windower`, feature extractor |
| L2 states | class probabilities (stream), smoothed class, posture and placement (states), plugin states | segments in the database | classifier or recognizer, `PostureSmoother`, plugins |
| L3 events | typed discrete events | database | core, plugins, scripts |
| L4 metrics | aggregatable time series (KPIs) | points in the database or derived on demand | metric sources |

## L0 — raw streams and device signals

| ID | Payload | Unit | Rate | Privacy | Notes |
| --- | --- | --- | --- | --- | --- |
| `core.sensor.acc` | `Vec3Frames` (t0, count, xyz float32) | `m/s2` | 50 Hz after resampling | RAW | includes gravity; Android device frame |
| `core.sensor.gyro` | `Vec3Frames` | `rad/s` | 50 Hz after resampling | RAW | optional; without it the `acc_only` model variant is used |
| `core.sensor.steps` | `StepSample {at, cumulative, delta}` | `steps` | on change (hardware batched) | RAW | `TYPE_STEP_COUNTER`, cumulative since boot, needs `ACTIVITY_RECOGNITION`; aggregated into `core.activity.steps` |
| `core.device.screen` | state value | – | on change | PERSONAL | published as the state of the same ID |
| `core.device.charging` | state value | – | on change | PERSONAL | published as the state of the same ID |
| `core.device.call` | state value | – | on change | PERSONAL | from `AudioManager.getMode()` (mode listener from API 31, polled below) — no `READ_PHONE_STATE`; published as the state of the same ID |
| `core.device.media` | state value | – | on change | PERSONAL | from the anonymised playback configurations (`AudioPlaybackCallback`, usage media or game); `STOPPED` only after a few seconds without playback, so a player moving to the next track is no change |
| `core.device.headset` | state value | – | on change | PERSONAL | from the audio output devices (`AudioDeviceCallback`: wired, USB, Bluetooth headsets, hearing aids) — no `BLUETOOTH_CONNECT` |
| `core.device.battery` | metric point | `ratio` | on change (per percent) | PERSONAL | `ACTION_BATTERY_CHANGED` level ÷ scale; published as the metric of the same ID |
| `core.sensor.proximity` | *reserved, not registered* | – | – | RAW | the proximity sensor feeds the v2 recognizer as a context channel (`NEAR`/`FAR` on change) and is not published |

## L1 — windows and features

| ID | Payload | Rate | Privacy |
| --- | --- | --- | --- |
| `core.window.features` | `FeatureWindow {start, end, featureSpecVersion, variant, values: double[], gyroAvailable}` | every 1.28 s (hop 64) | RAW |

- 50 Hz, 128 frames per window (2.56 s), 50 % overlap, as in UCI HAR. The window timestamp is `end`.
- Frames: acceleration `a_t` (m/s²) and angular velocity `ω_t` (rad/s), `t = 0 … 127`.

### Feature specification v1

[`ml/stillalive_ml/features.py`](../ml/stillalive_ml/features.py) is the single source of truth
(`FEATURE_SPEC_VERSION = 1`); the Kotlin port must match it within relative error 1e-4 (golden test). Definitions:

- `ḡ = mean_t(a_t)` (window-mean gravity estimate), `d_t = a_t − ḡ` (dynamic acceleration), `m_t = ‖a_t‖`.
- Standard deviation is the population std (ddof = 0); percentiles use linear interpolation (NumPy default).
- Spectrum: `x_t = (m_t − mean(m)) · w_t` with `w = numpy.hanning(128)`; `P_k = |rfft(x)_k|²`, `k = 0 … 64`,
  `Δf = 50/128 Hz`; total power `T = Σ_{k=1..64} P_k`; ratios are 0 when `T < 1e-12`.
- Correlations are Pearson coefficients, 0 if either standard deviation is < 1e-9.

| # | Name | Definition | Unit |
| --- | --- | --- | --- |
| 0–9 | `acc_mag_mean`, `acc_mag_std`, `acc_mag_min`, `acc_mag_max`, `acc_mag_p10`, `acc_mag_p25`, `acc_mag_p50`, `acc_mag_p75`, `acc_mag_p90`, `acc_mag_iqr` | statistics of `m_t`; IQR = p75 − p25 | `m/s2` |
| 10–12 | `grav_x`, `grav_y`, `grav_z` | components of `ḡ / ‖ḡ‖` | `1` |
| 13 | `pitch` | `atan2(−ḡ_x, √(ḡ_y² + ḡ_z²))` | `rad` |
| 14 | `roll` | `atan2(ḡ_y, ḡ_z)` | `rad` |
| 15 | `grav_mag` | `‖ḡ‖` | `m/s2` |
| 16–18 | `dyn_mag_mean`, `dyn_mag_std`, `dyn_mag_max` | statistics of `‖d_t‖` | `m/s2` |
| 19–21 | `dyn_x_std`, `dyn_y_std`, `dyn_z_std` | std of each component of `d_t` | `m/s2` |
| 22 | `dyn_sma` | `mean_t(|d_x| + |d_y| + |d_z|)` (signal magnitude area) | `m/s2` |
| 23–24 | `jerk_mag_mean`, `jerk_mag_std` | mean of `|m_{t+1} − m_t| · 50`; std of `(m_{t+1} − m_t) · 50` | `m/s3` |
| 25–27 | `corr_xy`, `corr_xz`, `corr_yz` | correlation of acceleration axes | `1` |
| 28 | `fft_dom_freq` | `k* · Δf`, `k* = argmax_{k ≥ 1} P_k` (lowest k on ties) | `hz` |
| 29 | `fft_dom_ratio` | `P_{k*} / T` | `1` |
| 30–34 | `fft_band1` … `fft_band5` | band power / T for bins 1–2, 3–5, 6–8, 9–15, 16–64 (≈ 0.4–0.8, 1.2–2.0, 2.3–3.1, 3.5–5.9, 6.3–25 Hz) | `1` |
| 35 | `fft_entropy` | `−Σ p_k ln p_k / ln 64`, `p_k = P_k / T`, `k ≥ 1` | `1` |
| 36 | `fft_log_power` | `ln(1 + T)` | `1` |
| 37 | `mag_cross_rate` | sign changes of `m_t − mean(m)` per second | `hz` |
| 38–41 | `gyro_mag_mean`, `gyro_mag_std`, `gyro_mag_max`, `gyro_mag_p90` | statistics of `‖ω_t‖` | `rad/s` |
| 42–44 | `gyro_x_std`, `gyro_y_std`, `gyro_z_std` | std of each gyro axis | `rad/s` |

Model variants: `full` uses features 0–44; `acc_only` uses 0–37 (devices without gyroscope).

### Feature specification v2

[`ml/stillalive_ml/features_v2.py`](../ml/stillalive_ml/features_v2.py) is the single source of truth
(`FEATURE_SPEC_VERSION = 2`); the Kotlin port `FeatureExtractorV2` must match it within relative error 1e-4 (golden
test `GoldenParityV2Test`). Spec v2 is used by activity recognition v2 (live sensing, phone in a trouser pocket); the
replays keep spec v1. Every feature named like a v1 feature is computed exactly as in v1. The selection keeps what does
not depend on how the phone is turned in the pocket and adds two values of the gravity direction that do not either:

| # | Name | Definition | Unit |
| --- | --- | --- | --- |
| 0–16 | `acc_mag_std`, `acc_mag_iqr`, `dyn_mag_mean`, `dyn_mag_std`, `dyn_mag_max`, `jerk_mag_mean`, `jerk_mag_std`, `fft_dom_freq`, `fft_dom_ratio`, `fft_band1` … `fft_band5`, `fft_entropy`, `fft_log_power`, `mag_cross_rate` | as v1 | as v1 |
| 17 | `incl_long` | `\|ḡ_y\| / ‖ḡ‖`: \|cos\| of the angle between the phone's long axis and the vertical (thigh angle in a front pocket: ≈ 1 standing, ≈ 0 sitting, top up or down alike); 0 if `‖ḡ‖ < 1e-9` | `1` |
| 18 | `grav_align` | `max(\|ḡ_x\|, \|ḡ_y\|, \|ḡ_z\|) / ‖ḡ‖`: 1 when one device axis is vertical (flat or on an edge); 0 if `‖ḡ‖ < 1e-9` | `1` |
| 19–22 | `gyro_mag_mean`, `gyro_mag_std`, `gyro_mag_max`, `gyro_mag_p90` | as v1 | `rad/s` |

Variants: `full` uses 0–22, `acc_only` 0–18. The motion model uses everything but `incl_long` and `grav_align`.

## L2 — inference streams and states

### Streams

| ID | Payload | Rate | Privacy |
| --- | --- | --- | --- |
| `core.activity.probabilities` | `{at, modelId, classes[], probabilities[]}`: raw classifier output per window | every 1.28 s | RAW |

### States (persisted as segments)

A state has at most one open segment. Segment fields: `state`, `value`, `start`, `end` (`null` while open),
`confidence` (optional, mean over the segment).

Each value of a state descriptor has a localized label and an optional `colorHint`: `"1"`, `"2"` or `"3"` picks a slot
of the fixed categorical chart palette, `"neutral"` the grey for "unknown" or "no signal"; `"1h"` … `"3h"` is the same
slot drawn hatched — a value that is presumed rather than measured. Without a hint the first three non-neutral values
get slots 1–3 in declaration order; further values are shown as "Other". The posture uses `SEDENTARY` = 1, `STANDING` =
2, `ACTIVE` = 3, `UNKNOWN`/`NOT_CARRIED` = neutral — the same colours in the status widget, the timeline and its legend.

| ID | Values | Producer | Notes |
| --- | --- | --- | --- |
| `core.activity.class` | `WALKING` (3), `WALKING_UPSTAIRS` (3), `WALKING_DOWNSTAIRS` (3), `SITTING` (1), `STANDING` (2), `LYING` (1), `UNKNOWN`, `OFF_BODY` ("Phone put down"), `PRESUMED_SITTING` ("Presumed sitting (phone on the desk)", 1h); reserved `PHONE_STATIONARY` | `PostureSmoother` (v1, replays); `PocketRecognizer` (v2, live) | smoothed class. `OFF_BODY` and `PRESUMED_SITTING` come only from v2: the phone is off the body — presumed sitting if the posture before the put-down was SEDENTARY or after an interaction (an unlock or the start of media playback; a screen that merely stays on does not count), for at most `presumed_sitting_cap` since the put-down or the last interaction; otherwise `OFF_BODY`. A put-down segment starts at the put-down (the first still window), not when it was recognised. See `activity-recognition.md` |
| `core.activity.posture` | `SEDENTARY`, `STANDING`, `ACTIVE`, `UNKNOWN`; reserved `NOT_CARRIED` (not emitted) | `PostureMapper` | see the mapping below |
| `core.activity.placement` | `POCKET`, `HAND`, `OFF_BODY` (neutral) | `PocketRecognizer` (v2, live only) | where the phone is: in the trouser pocket while the proximity sensor reads near (left after 2 windows without), else on the body elsewhere (hand, jacket), or put down. No segment in replays (v1 does not know) and while sensing is off |
| `core.sensing.status` | `RUNNING` | sensing pipeline | no segment = not sensing; a gap > 5 s between frames closes the segment |
| `core.device.screen` | `OFF`, `ON`, `UNLOCKED` | device-state receiver | `UNLOCKED` after `USER_PRESENT` |
| `core.device.charging` | `UNPLUGGED`, `AC`, `USB`, `WIRELESS`, `DOCK` | device-state receiver | |
| `core.device.call` | `IDLE`, `RINGING`, `IN_CALL` | audio mode | `IN_CALL` = `MODE_IN_CALL`, `MODE_IN_COMMUNICATION` (also VoIP) or a redirected call (API 33); call screening counts as `IDLE` |
| `core.device.media` | `STOPPED`, `PLAYING` | playback callback | see L0 |
| `core.device.headset` | `NONE`, `CONNECTED` | audio device callback | see L0 |
| `sedentary.bout` | `BOUT` | sedentary plugin | open while a sedentary bout lasts |
| `activity.motion` | `WALKING`, `STILL` (neutral) | activity plugin | `WALKING` while ≥ `walking_min_steps` steps (`core.activity.steps`) lie in the last `walking_window`, else `STILL`; no segment while sensing is off. Re-evaluated on every step bucket and at the exact moment the window falls below the threshold (no polling) |
| `activity.intensity` | `LOW` (neutral), `MEDIUM`, `HIGH` | activity plugin | activity index from the steps of the last `intensity_window`: below `intensity_medium` LOW, below `intensity_high` MEDIUM, else HIGH |
| `hydration.reminder_reason` | `STANDARD_INTERVAL`, `SMART_DEFICIT`, `SMART_ACTIVE`, `SMART_MAX_GAP`, `SMART_CATCH_UP`, `WAITING`, `FOLLOW_UP`, `HELD_BACK` (neutral), `OUTSIDE_AWAKE` (neutral), `WAIT_MOMENT_10`, `WAIT_MOMENT_15`, `WAIT_MOMENT_20` | hydration plugin | why the next drink reminder is where it is: the plan's reason while no round is open, `WAITING` after a first reminder was shown, `FOLLOW_UP` once the round's follow-up is planned or shown, `HELD_BACK` while the engine defers a due reminder (do-not-disturb, minimum gap, cap), `WAIT_MOMENT_*` while adaptive timing waits for a good moment |
| `export.status` | `OFF` (neutral), `NOT_SET_UP` (warning), `CONNECTING` (warning), `CONNECTED` | export plugin | off; switched on but server, token or department missing; waiting for the broker (closed buckets wait in the queue); connected |
| `safety.status` | `OFF`, `NOT_SET_UP` (warning), `WATCHING`, `NOT_NOW`, `DO_NOT_DISTURB`, `PAUSED` (neutral), `SENSING_OFF` (warning), `CHECKING`, `ALERTING`, `CONTACTED` (warning) | safety plugin | off; contact missing (demo mode off); watching the silence; outside the usual active hours; in a do-not-disturb window inside the active hours (the silence keeps counting, the question waits for the end of the window); paused (away, asleep); sensing off; step 1 "Are you OK?"; step 2 alarm; step 3 contact notified. See `safety-check.md` |

Class mapping:

| UCI label | `ActivityClass` | `Posture` |
| --- | --- | --- |
| 1 WALKING | `WALKING` | `ACTIVE` |
| 2 WALKING_UPSTAIRS | `WALKING_UPSTAIRS` | `ACTIVE` |
| 3 WALKING_DOWNSTAIRS | `WALKING_DOWNSTAIRS` | `ACTIVE` |
| 4 SITTING | `SITTING` | `SEDENTARY` |
| 5 STANDING | `STANDING` | `STANDING` |
| 6 LAYING | `LYING` | `SEDENTARY` |
| – (low confidence) | `UNKNOWN` | `UNKNOWN` |
| – (v2: phone off the body, presumed sitting) | `PRESUMED_SITTING` | `SEDENTARY` |
| – (v2: phone off the body, posture unknown) | `OFF_BODY` | `UNKNOWN` |
| – (reserved) | `PHONE_STATIONARY` | `NOT_CARRIED` |

Activity recognition v2 emits the same classes without `LYING`: lying and sitting look the same to a phone in a front
pocket (both SEDENTARY). A still phone in the pocket is `SITTING` when `incl_long` is below the sitting threshold
(`sitThreshold` 0.5 in `activity_v2.json`, or the personal one of a calibration), else `STANDING`; outside the pocket
the last pocket posture is held.

Sedentary means sitting, reclining or lying while awake (`SITTING` + `LYING`). Because sleep is not detected,
sedentary *metrics* only count time inside the user's awake window (`TimeMask.AWAKE`, default 07:00–23:00).

`PostureSnapshot` (returned by `DataReader.posture()`): `posture`, `activityClass`, `confidence`, `since` (start of the
current posture segment), `updatedAt`, `sensing` (running or not).

## L3 — events

Common envelope: `id` (Long), `type`, `at` (epoch ms), `source` (plugin ID), `payload` (JSON object; script events
are limited to 4 KB). Payload field types: `string`, `int`, `long`, `double`, `bool`, `enum(…)`, `object`.

Events are records of what happened and normally never change. A plugin may **correct or delete its own events**
(`EventBus.update(id, payload, at)`, `EventBus.delete(id)`; the host refuses other owners' events). Stores announce it
as `DataChange.EventChanged(type)`; every metric derived from the type recomputes, and lists refresh through
`DataReader.eventChanges(filter)`.

| Type | Payload | Emitted by |
| --- | --- | --- |
| `core.activity.posture_changed` | `from: Posture`, `to: Posture`, `confidence: double`, `previousDurationMs: long` | sensing pipeline |
| `core.session.started` | `realm: enum(LIVE, REPLAY)`, `source: string` (`android`, `replay`, `synthetic`), `scenario: string?`, `speed: double?`, `gyro: bool?`, `steps: bool?` (replay only — a live source reports missing channels as `core.sensing.degraded`), `modelId: string`, `demoHistoryDays: int?`, `seed: long?` | runtime |
| `core.session.stopped` | `reason: string` (`realm_switch:start_live`, `realm_switch:start_replay`, `restart`, `shutdown`, `start_failed`) | runtime |
| `core.demo.history_generated` | `days: int`, `seed: long`, `template: string`, `from: long`, `to: long` | runtime — the demo-history pre-roll finished (REPLAY only) |
| `core.sensing.degraded` | `channel: string` (`ACC`, `GYRO`, `STEPS`, `STEP_DETECTOR`), `reason: string` (`no_sensor`, `permission_denied`) | sensing — when a live source attaches |
| `core.app.interaction` | `kind: enum(OPENED, RESUMED)` (at most one per 5 min) | app — a sign of life |
| `core.plugin.state_changed` | `pluginId: string`, `from: string`, `to: string`, `error: string?` | plugin host |
| `core.data.cleared` | `from: long`, `to: long` | debug page |
| `core.test_diary` | `state: SIT \| STAND` | debug page, debug builds only, LIVE realm: the tester's own log of sitting down and standing up, compared with the app's sitting time by `tools/device/test_days.py sitting` |
| `core.liveness.signal` | `source: enum(MOTION, STEPS, SCREEN, CHARGING, APP, CALL, MEDIA, HEADSET)` | core (`LivenessTracker`) — a sign of life: posture became ACTIVE or STANDING, steps, screen unlocked (a locked screen coming on is no sign: other apps' notifications wake it), power source changed, app used, a call begins (`RINGING`/`IDLE` → `IN_CALL`) or ends (`IN_CALL` → any), media started or stopped, a headset connected or disconnected. Lasting states (playing on, staying connected), a ringing phone nobody answers and the first value after sensing starts are no sign; nor is the screen unlocked within 10 s after the app's own full-screen alarm (`core.reminder.escalated` with `FULL_SCREEN`). At most one per 5 min — the history the safety routine is learned from |
| `core.reminder.scheduled`, `.deferred`, `.suppressed`, `.cancelled`, `.fired`, `.shown`, `.blocked`, `.action`, `.dismissed`, `.expired`, `.auto_resolved`, `.escalated` | see [Reminder outcome records](#reminder-outcome-records) | reminder engine |
| `sedentary.bout_started` | `boutStart: long` | sedentary |
| `sedentary.break` | `boutStart: long`, `boutDurationMs: long`, `breakStart: long` | sedentary — a bout ended by a break |
| `sedentary.reminder_complied` | `reminderId: string`, `latencyMs: long` | sedentary — a break started within the compliance window (5 min) after the reminder |
| `hydration.intake` | `ml: int`, `source: enum(NOTIFICATION, DASHBOARD, MANUAL, SCRIPT, SIMULATED)` | hydration — `SIMULATED` only in the demo-history pre-roll. **Correctable:** the owner may change `at` and `ml` (`edit_intake`) or delete it (`delete_intake`); derived metrics recompute |
| `hydration.round_started` | `mode: enum(STANDARD, SMART)`, `reason: enum(<hydration.reminder_reason>)` | hydration — the first reminder of a round was **shown** |
| `hydration.round_follow_up` | `roundStart: long`, `cause: enum(no_response, later)` | hydration — the round's one follow-up was shown |
| `hydration.round_ended` | `roundStart: long`, `reason: enum(logged, ignored, dismissed, no_response, interrupted)`, `followUp: bool`, `responseMs: long?` (logged only) | hydration — `ignored` (button) and `no_response` are kept apart for adaptive timing |
| `hydration.timing_decision` | `situation: enum(<activity>_<screen>)`, `arm: enum(NOW, WAIT)`, `period: enum(MORNING, MIDDAY, AFTERNOON, EVENING)`, `sampleNow: double?` (absent during the guard's pause), `sampleWait: double?` (absent when waiting would pass the end of the awake time or during the pause), `maxWaitMs: long`, `deadline: long`, `mode: enum(policy, paused)?` (absent = `policy`) | hydration — adaptive timing: a drink reminder was due; the situation, the way chosen and the Thompson samples |
| `hydration.timing_outcome` | `roundStart: long`, `situation`, `arm` (as above), `moment: enum(now, got_up, screen, deadline)`, `waitedMs: long`, `answered: int (0/1)`, `mode: enum(policy, paused)?` | hydration — the round of a decision is over; `answered` = it ended with a drink within the response window (as `hydration.rounds_responded`). Not written for rounds held back by the engine or interrupted. The policy's history and the "learned" card (`pivot`) |
| `hydration.timing_guard` | `rounds: int`, `answered: double` (ratio), `expectedNow: double` (ratio), `until: long` | hydration — the guard of adaptive timing tripped: the policy's last `rounds` rounds were answered clearly less often than "now" is estimated in their situations; every reminder is sent at once until `until`. See `adaptive-timing.md` |
| `export.batch_sent` | `from: long`, `to: long`, `buckets: int` | export — the broker acknowledged (QoS 1) one telemetry message with the buckets `[from, to)` |
| `safety.check_started` | `since: long` (start of the silence: last sign of life or start of the watched period), `lastSign: long` (the last real sign of life, used in every text), `thresholdMs: long` (the threshold that applied, longer while the phone was off the body), `offBody: bool?` (true when it was) | safety — step 1, the question "Are you OK?" |
| `safety.escalated` | `step: int` (2 = alarm, 3 = contact), `lastSign: long` | safety — the ReminderEngine carried out an escalation step |
| `safety.contact` | `demo: bool`, `result: enum(SENT, DEMO, UNAVAILABLE)`, `reason: string?`, `text: string` | safety — the message to the emergency contact, or in demo mode what would have been sent; the text holds only the time of the last sign |
| `safety.check_ended` | `reason: enum(signal, im_ok, paused, disabled, restart)`, `step: int`, `durationMs: long` | safety — a sign of life, "I'm OK" (also swiping the alarm away), a pause or switching off ended the check |
| `safety.paused` | `until: long` (0 = resumed), `reason: enum(AWAY, SLEEP, RESUMED)` | safety — the quick pause ("away", "sleeping") |
| `safety.battery_low` | `level: double` (ratio) | safety — the battery reached the warning level (unplugged) while the safety check is on; one per discharge, armed again when plugged in or back at the re-arm level |
| `user.<scriptId>.<name>` | free JSON object | scripts (capability `events.emit`) |

## L4 — metrics

Columns: value type · canonical unit · default aggregation (other allowed aggregations) · source · semantics. All
built-in metrics are `PERSONAL`; the ones listed under [Export telemetry](#export-telemetry) may leave the device as
aggregates per time bucket.

### `core`

| ID | Type | Unit | Agg | Source | Semantics |
| --- | --- | --- | --- | --- | --- |
| `core.activity.steps` | COUNTER | `steps` | SUM (COUNT) | Points, one per 5 s bucket with steps (bucket start, aligned to the epoch) | steps taken — the **preferred source**: hardware step counter deltas when the source has `TYPE_STEP_COUNTER` (and `ACTIVITY_RECOGNITION`), otherwise the software detection (emulator, replay) |
| `core.activity.steps_sw` | COUNTER | `steps` | SUM (COUNT) | Points, 5 s buckets | steps found in the 50 Hz acceleration by the software detector (`StepDetector`, reference `ml/stillalive_ml/steps.py`, report [step_detection.md](../ml/reports/step_detection.md)); recorded whenever acceleration arrives, next to the hardware counter for comparison |
| `core.activity.steps_detector` | COUNTER | `steps` | SUM (COUNT) | Points, 5 s buckets | steps reported one by one by the hardware step detector (`TYPE_STEP_DETECTOR`); absent without one |
| `core.sensing.coverage` | RATIO | `ratio` | AVG | `TimeShare(core.sensing.status, {RUNNING}, denominator = null)` | share of the range during which sensing ran (data quality) |
| `core.reminder.fired_count` | COUNTER | `count` | SUM | `EventCount(core.reminder.fired)` | delivered reminders; members of a merged notification count individually |
| `core.liveness.last_signal_at` | TIMESTAMP | `epoch_ms` | LAST | Points, at most one per minute with a sign of life | time of the last sign of life (`LivenessTracker`, see `core.liveness.signal`); the safety check's input |
| `core.device.battery` | RATIO | `ratio` | LAST (MIN) | Points, one per change of the percentage | battery charge 0–1 (live only; no value in replays); the safety check's low-battery warning |

The step bucket of 5 s is `STEP_BUCKET_MS` in [`SensingBridge.kt`][sb].

### `sedentary`

| ID | Type | Unit | Agg | Source | Semantics |
| --- | --- | --- | --- | --- | --- |
| `sedentary.current_bout_duration` | DURATION | `ms` | LAST | `OpenSegmentAge(sedentary.bout, {BOUT})` | duration of the ongoing bout, 0 if none |
| `sedentary.sitting_time` | DURATION | `ms` | SUM | `TimeInState(core.activity.posture, {SEDENTARY}, AWAKE)` | sedentary time while awake |
| `sedentary.standing_time` | DURATION | `ms` | SUM | `TimeInState(core.activity.posture, {STANDING}, AWAKE)` | standing time while awake |
| `sedentary.active_time` | DURATION | `ms` | SUM | `TimeInState(core.activity.posture, {ACTIVE}, AWAKE)` | active time while awake |
| `sedentary.longest_bout` | DURATION | `ms` | MAX (AVG, COUNT, SUM, MIN) | `SegmentDurations(sedentary.bout, {BOUT})` | longest bout, attributed by end time |
| `sedentary.long_bouts_count` | COUNTER | `count` | COUNT | `SegmentDurations(sedentary.bout, {BOUT}, minDurationMs = 30 min)` | bouts of at least 30 min (fixed by definition, not a setting) |
| `sedentary.breaks_count` | COUNTER | `count` | SUM | `EventCount(sedentary.break)` | interruptions of bouts |
| `sedentary.ratio` | RATIO | `ratio` | AVG | `TimeShare(core.activity.posture, {SEDENTARY}, {SEDENTARY, STANDING, ACTIVE}, AWAKE)` | sedentary share of classified awake time (`UNKNOWN` excluded) |
| `sedentary.compliance_rate` | RATIO | `ratio` | AVG | `EventRatio(sedentary.reminder_complied, core.reminder.fired where pluginId = sedentary)` | share of sedentary reminders followed by a break within 5 min |
| `sedentary.reminder_threshold` | DURATION | `ms` | LAST | Points, pushed on start and on settings change | current threshold; lets the progress widget bind its goal |

Bout rules: SEDENTARY for at least `min_bout_start` opens a bout (start = beginning of the SEDENTARY period);
non-SEDENTARY for at least `min_break` ends it (end = beginning of the break) and emits `sedentary.break`; `UNKNOWN`
shorter than `unknown_tolerance` is ignored. The reminder (key `bout`) is due `threshold` after the bout start, repeats
`repeat_after` later and only inside the work hours; a detected break resolves it (`auto_resolved`, reason
`break_detected`).

### `hydration`

| ID | Type | Unit | Agg | Source | Semantics |
| --- | --- | --- | --- | --- | --- |
| `hydration.intake` | COUNTER | `ml` | SUM (COUNT, AVG, MAX, LAST) | `EventField(hydration.intake, ml)` | volume drunk; `COUNT` = number of drinks |
| `hydration.goal` | GAUGE | `ml` | LAST | Points | the user's daily goal (setting `daily_goal`) |
| `hydration.expected` | GAUGE | `ml` | LAST | Points | expected cumulative intake `E(t)` of the Smart model |
| `hydration.deficit` | GAUGE | `ml` | LAST (MIN, MAX, AVG) | Points | `D(t) = E(t) − I(t)`; negative means ahead of plan |
| `hydration.progress` | RATIO | `ratio` | LAST | Custom | **completion rate**: intake in the range ÷ the daily goal valid at its end (the last `hydration.goal` point before the range's end), so a changed goal updates it at once and every day of a week chart uses that day's goal |
| `hydration.next_reminder_at` | TIMESTAMP | `epoch_ms` | LAST | Points | planned time of the next drink reminder (during a round: its follow-up); `0` if none (points cannot be null) |
| `hydration.activity_extra` | GAUGE | `ml` | LAST | Points | suggested extra for today's steps `b · steps / 1000` — shown on the Hydration page, **not** part of the goal or the completion rate |
| `hydration.rounds` | COUNTER | `count` | SUM | `EventCount(hydration.round_started)` | reminder rounds started (first reminders shown; follow-ups are not rounds) |
| `hydration.response_rate` | RATIO | `ratio` | AVG | Custom | **response rate**: rounds that started in the range with an intake within the response window (inclusive) of the first reminder ÷ rounds started; `null` without rounds |
| `hydration.rounds_responded` | COUNTER | `count` | SUM | Custom | rounds that **ended** in the range with a drink within the response window of their first reminder — final once the range is over, so the exporter can send it with the bucket (see [Export telemetry](#export-telemetry)) |

Hydration points are pushed on every intake, correction, settings change and every 5 minutes of domain time
(`HydrationDefaults.RECALCULATION`); `hydration.goal` additionally at every local midnight. `hydration.expected` and
`hydration.deficit` are the Smart model's: `E(t) = G · f_awake(t) + b · steps today / 1000`, with `G` the daily goal,
`f_awake(t)` the elapsed share of the awake window and `b` the setting `step_bonus`.

### `activity`

| ID | Type | Unit | Agg | Source | Semantics |
| --- | --- | --- | --- | --- | --- |
| `activity.recent_steps` | GAUGE | `steps` | LAST (MAX, AVG) | Points, on every change and every minute while > 0 | steps of the last `intensity_window` (the activity index as a number) |
| `activity.walking_time` | DURATION | `ms` | SUM | `TimeInState(activity.motion, {WALKING})` | time walking |

Today's steps are `core.activity.steps` with `range = today`; steps per 30 min are the same with `bucket = half_hour`.

### `safety`

| ID | Type | Unit | Agg | Source | Semantics |
| --- | --- | --- | --- | --- | --- |
| `safety.alert_since` | TIMESTAMP | `epoch_ms` | LAST | Points | the last sign of life while the emergency contact is notified (step 3), 0 afterwards; **written only while `alert_platform` is on** (withdrawing the consent during an alarm writes one last 0) and exportable on change as `safetyAlertSince` |
| `safety.threshold` | DURATION | `ms` | LAST | Points, on change | the silence after which the check would start now: max(minimum, the learned 95th percentile of the silences around this time) |

### `export`

| ID | Type | Unit | Agg | Source | Semantics |
| --- | --- | --- | --- | --- | --- |
| `export.backlog` | GAUGE | `count` | LAST (MAX) | Points, on change | closed time buckets not yet acknowledged by the broker (the queue, at most 7 days) |

## Query language (JSON)

Used by `WidgetSpec` bindings and scripts; maps 1:1 to `MetricQuery`.

```json
{ "metric": "sedentary.sitting_time", "range": "today", "bucket": "hour", "agg": "sum" }
```

| Field | Values |
| --- | --- |
| `metric` | metric ID (required) |
| `range` | `"today"` · `"yesterday"` · `"this_week"` · `"last:<duration>"` (e.g. `"last:24h"`, `"last:90m"`) · `"days:<n>"` (the last n local days including today) · `{"from": epochMs, "to": epochMs}` |
| `offset` | optional duration shifting the range into the past, e.g. `"-1d"` for "same period yesterday" |
| `bucket` | `"minute"` · `"half_hour"` · `"hour"` · `"day"` · omitted = single value |
| `agg` | `"sum"` · `"avg"` · `"min"` · `"max"` · `"last"` · `"count"` · omitted = the metric's default |

Durations everywhere (`last:`, `offset`, script triggers `every`) use `<integer><unit>` with units `s`, `m`, `h`, `d`.

Range resolution (`now` = session clock): `today` = [local midnight, now] · `yesterday` = [midnight − 1 d, midnight) ·
`this_week` = [Monday 00:00, now] · `last:X` = [now − X, now] · `days:n` = [midnight − (n − 1) d, now]. Ranges that end
"now" include `now` itself, so something recorded at the current instant (e.g. an intake while a replay is paused) is
visible immediately; time-weighted sources still stop at `now`.

Result (`MetricSeries`; the numbers are illustrative):

```json
{
  "metric": "sedentary.sitting_time", "unit": "ms", "agg": "sum", "bucket": "hour",
  "from": 1795215600000, "to": 1795252800000,
  "value": null,
  "buckets": [ { "start": 1795248000000, "end": 1795251600000, "value": 3000000 } ],
  "summary": { "min": 0, "max": 3000000, "mean": 452727, "sum": 4980000, "count": 11 },
  "computedAt": 1795252800000
}
```

`value` is set for unbucketed queries, `buckets` for bucketed ones.

Event filters (`EventFilter`) use a type pattern plus optional equality conditions on payload fields:
`{"type": "core.reminder.fired", "where": {"pluginId": "sedentary"}}`; a pattern ending in `.*` matches a prefix.

Widget bindings use the same JSON: a **metric binding** is a query; a **state binding** is
`{"state": "core.activity.posture", "range": "today"}`; an **event binding** is
`{"events": "hydration.intake", "where": {…}, "range": "today", "limit": 10}`.

## Reminder outcome records

Every reminder transition is an event `core.reminder.<outcome>`. Payload:

| Field | Type | Present for |
| --- | --- | --- |
| `reminderId` | string | all |
| `key`, `pluginId`, `category` | string | all |
| `priority` | `enum(LOW, NORMAL, HIGH, CRITICAL)` | all |
| `dueAt` | long | all |
| `mergedWith` | string[] | `fired`, `shown`, `action` (when merged) |
| `reason` | string | `deferred` (`quiet_hours`, `min_gap`, `category_rate`), `suppressed` (`quiet_hours`: would be stale by the end), `blocked` (presenter reason: `notifications_disabled`, `permission_denied`, `channel_disabled`), `cancelled` (`cancelled`, the plugin's resolve reason for a reminder that was not shown yet, `realm_switch:<…>` / `restart` / `shutdown` at session end), `expired` (`missed`: not shown within `expiresAfter` of its trigger; `superseded`: replaced by a newer reminder with the same key), `auto_resolved` (plugin reason, e.g. `break_detected`), `scheduled` (`snoozed`), `action` (`merged`: the member was answered by a Later or Ignore button of a merged notification that belonged to another member), `escalated` (the escalation step of a critical reminder: `FULL_SCREEN`, `CONTACT`) |
| `deferredUntil` | long | `deferred` |
| `actionId` | string | `action` (e.g. `snooze`, `ok`, `log`) |
| `latencyMs` | long | `action`, `dismissed`, `expired`, `auto_resolved`, `cancelled` of a shown reminder — time since `shown` |
| `simulated` | bool | all; `true` when the reaction was produced by the demo-history reaction model |
| `context` | `ContextSnapshot` | all (taken at the time of the outcome) |

`ContextSnapshot` (values illustrative):

```json
{
  "localTime": "09:32", "minuteOfDay": 572, "dayOfWeek": 3,
  "posture": "SEDENTARY", "postureDurationMs": 2700000, "postureConfidence": 0.93,
  "screen": "OFF", "charging": "UNPLUGGED",
  "remindersLastHour": 1, "msSinceLastReminder": 900000,
  "realm": "REPLAY",
  "extras": { "boutMs": 2700000 }
}
```

`extras` are the `ReminderRequest.context` values supplied by the plugin (e.g. `boutMs`, `deficitMl`; adaptive timing
adds `timingSituation`, `timingArm`, `timingMode`, `timingMoment`, `timingWaitedMs`, `timingSample_NOW`,
`timingSample_WAIT`). Reminder IDs are generated per session by an injected ID generator, so tests are deterministic.

### Reminder categories and keys

Each category is an Android notification channel (the core's categories and the safety categories use core channels).

| Category | Owner | Name | Priority | Reminder keys | Buttons (`actionId`) |
| --- | --- | --- | --- | --- | --- |
| `sedentary.break` | sedentary | "Sitting breaks" | NORMAL | `bout` | `snooze` (Snooze), `ok` (Acknowledge) |
| `hydration.drink` | hydration | "Drink reminders" | NORMAL (HIGH in Smart mode when the deficit ≥ factor · glass) | `drink` (first reminder and follow-up) | first reminder: `log` (Invoke `intake {ml: glass}`), `later` (Snooze), `ignore` (Acknowledge); follow-up: `log`, `ignore` |
| `safety.check` | safety | "Safety check"; channel `core.safety` | CRITICAL (passes every policy) | `check` | `im_ok` (Invoke). Escalation plan: FULL_SCREEN after `to_full_screen`, CONTACT after `to_contact` more; each step is routed to the plugin as the action `escalation` and recorded as `core.reminder.escalated` (`reason` = step kind) |
| `safety.info` | safety | "Safety check messages"; channel `core.safety` | CRITICAL (never merged or held back) | `contact` | — (what was or would have been sent) |
| `safety.battery` | safety | "Safety check: battery" | HIGH (every policy applies) | `battery` | — asks to charge the phone, because an empty phone cannot check anything; nobody is notified. Resolved (`charging`) when the phone is plugged in |
| `core.debug` | core | "Test notifications" | HIGH | `debug-test-<n>` | `ack`, `snooze` |
| `user.<scriptId>.notify` | a script with `notify` | the script's name; channel `core.script` (shared by all scripts) | LOW / NORMAL / HIGH (never CRITICAL) | `notify` or the script's own key | `ok` |

Core channels: `core.service` (ongoing sensing notification), `core.safety`, `core.script`, `core.debug`.

Merge text: a sedentary reminder carries the text for a merge with `hydration.drink` ("Time for a break — Stand up,
take a walk — and grab a glass of water."); other combinations get the generic "N reminders" text. Buttons of a merged
notification: the **main action** (the first `Invoke` of the first member that has one), then **Later** if every member
has a Snooze and **Ignore** if every member has an Acknowledge. Later and Ignore answer every member with its own
action (its own snooze duration and `actionId`; one `core.reminder.action` per member, `reason: merged` for the
members whose button it was not). The main action answers only its owner; the other members stay tracked, hidden,
until they resolve or expire. Hydration + sedentary therefore shows "Log 250 ml / Later / Ignore".

### Hydration reminder rounds

A **round** is one first reminder plus at most one follow-up.

1. Planning (no round open): Standard — `max(last intake, last round start, awake start) + standard_interval`; Smart —
   the deficit model, with the activity term from the steps of the last 30 min. Both only inside the awake window and
   subject to every engine policy (do-not-disturb windows, minimum gap, cap, merge).
2. The round **starts when the first reminder is shown** (`core.reminder.shown` → `hydration.round_started`).
   Reminders that are suppressed, expire unshown or are blocked start no round and do not count.
3. Without any answer, the one **follow-up** comes `follow_up` later (same key `drink`; it supersedes the first
   notification). **Later** reschedules it to `later` after the button and uses up the follow-up. Later can only be
   pressed before the follow-up, so the reminder it brings always falls inside the response window. The follow-up has
   no Later button and stays until the response window of the first reminder is over.
4. The round **ends** with an intake from any source (`logged`; the notification is withdrawn), **Ignore**
   (`ignored`, no follow-up), swiping a reminder away (`dismissed`), an unanswered follow-up (`no_response`: expired,
   suppressed or blocked), or an app restart during the round (`interrupted`). No new round is planned while one is
   open; the next is planned from the round's start.
5. **Response rate** for a range: rounds whose first reminder was shown in the range; responded = an intake in
   `[start, start + response_window]`. A round past midnight belongs to the day of its first reminder. Follow-ups are
   not counted separately. Because it is computed from the intakes, correcting or deleting a drink changes it.

### Adaptive timing

In Smart mode with `adaptive_timing` on, the plan's time is when a **policy decides**, not when the reminder is sent.
The situation at the due time is activity from `core.activity.posture` (`SEDENTARY`/other → `SITTING`, `STANDING`,
`ACTIVE` → `WALKING`) × screen from `core.device.screen` (`ON`/`UNLOCKED` → `ON`, else `OFF`) — 6 situations. The
period of the local time (`MORNING`, `MIDDAY`, `AFTERNOON`, `EVENING`) is logged but not part of the situation. The
arms are `NOW` and `WAIT` (send at the next good moment, at the latest after `max_wait`). The random source of the
Thompson sampling is `PluginContext.random`, seeded in replays and tests. The reward is
`hydration.timing_outcome.answered`; plugin storage keys of the guard: `timing_guard_since`, `timing_guard_until`.
Policy, guard and evaluation: `adaptive-timing.md`.

The daily review on the Statistics page shows yesterday by default and any of the last 60 days on request; a day is the
local calendar day (23 or 25 h on DST changes).

## File formats

Every format carries a `format` string with a version; readers reject unknown major versions.

### Replay assets (`app/src/main/assets/replay/`)

Generated by [`tools/replay/build_replay_assets.py`](../tools/replay/build_replay_assets.py) from the UCI HAR **test**
split and committed.

- `samples.bin` — little-endian `int16`, frame-interleaved `[acc_x, acc_y, acc_z, gyro_x, gyro_y, gyro_z]`, 12 bytes
  per frame; physical value = raw × channel scale.
- Scales: acc 0.001 m/s² per LSB (range ±32.767 m/s²), gyro 0.00025 rad/s per LSB (±8.19 rad/s). Ranges in the file:
  acc −15.575 … 20.718 m/s², gyro −3.43175 … 3.468 rad/s. Quantization error ≤ 0.0005 m/s² resp. 0.000125 rad/s.
- Size: 257 stitched segments, 205 056 frames (1.14 h at 50 Hz), 2 460 672 bytes.

`index.json`:

```json
{
  "format": "stillalive.replay/1",
  "source": "UCI HAR Dataset v1.0, test split (9 subjects), stitched from 50%-overlap windows",
  "license": "…",
  "sampleRateHz": 50,
  "encoding": "int16le-interleaved",
  "file": "samples.bin",
  "frames": 205056,
  "channels": [
    {"name": "acc_x", "unit": "m/s2", "scale": 0.001},
    {"name": "acc_y", "unit": "m/s2", "scale": 0.001},
    {"name": "acc_z", "unit": "m/s2", "scale": 0.001},
    {"name": "gyro_x", "unit": "rad/s", "scale": 0.00025},
    {"name": "gyro_y", "unit": "rad/s", "scale": 0.00025},
    {"name": "gyro_z", "unit": "rad/s", "scale": 0.00025}
  ],
  "segments": [
    {"id": 0, "subject": 2, "activity": "STANDING", "offset": 0, "length": 1216, "firstWindow": 0, "windows": 18}
  ]
}
```

`offset` and `length` are in frames; `firstWindow`/`windows` refer to rows of the original `*_test.txt` files
(provenance and round-trip test). Source and licence of the dataset: [`data/README.md`](../data/README.md).

### Scenarios (`app/src/main/assets/replay/scenarios/*.json`)

```json
{
  "id": "office_day",
  "name": {"en": "Office day", "de": "…", "zh": "…"},
  "description": {"en": "…", "de": "…", "zh": "…"},
  "start": "08:30",
  "subjects": [4],
  "seed": 1,
  "steps": [
    {"activity": "WALKING", "minutes": 12, "note": "commute"},
    {"activity": "STANDING", "minutes": 3},
    {"activity": "SITTING", "minutes": 63, "note": "focus work"}
  ]
}
```

`minutes` may be fractional. `subjects` is optional: by default one subject is used for the whole scenario (a
consistent "person"); several subjects are rotated per step. For each step the `ScenarioComposer` cycles through
segments of that class (seeded), with a 0.5 s (25-frame) linear crossfade at every join. The replay starts at `start`
local time on the replayed date. `tools/replay/tests/test_scenarios.py` validates schema, durations and that the
subject has segments of every activity used.

| Scenario | Start | Subject | Total | Content |
| --- | --- | --- | --- | --- |
| `office_day` | 08:30 | 4 | 600 min | commute walk 12 min → stand 3 → upstairs 2 → sit 63 → walk 5 → stand 5 → sit 55 → walk 2 → sit 31.5 + stand 0.5 + sit 31 (a short stand that is no break) → downstairs 2 → walk 6 → sit 30 → walk 12 → sit 85 → walk 5 → sit 48 → stand 5 → sit 77 → walk 5 → sit 55 → walk 15 → upstairs 2 → stand 13 → lie 30 |
| `incident_day` | 08:30 | 4 | 630 min | the office day until about 14:00, then lying still for 300 min: the safety check asks, alarms and notifies the contact |
| `sedentary_stress` | 09:00 | 18 | 127 min | walk 2 → sit 120 → walk 5: first reminder, repeats, rate limits |
| `active_day` | 08:00 | 20 | 216 min | a day with much walking |
| `short_mix` | 10:00 | 13 | 10 min | every class within ten minutes, for debugging recognition and smoothing |

### Activity model v1 (`app/src/main/assets/models/activity_v1.json`)

```json
{
  "format": "stillalive.logreg/1",
  "modelId": "activity_v1",
  "featureSpecVersion": 1,
  "classes": ["WALKING", "WALKING_UPSTAIRS", "WALKING_DOWNSTAIRS", "SITTING", "STANDING", "LYING"],
  "classPriors": [],
  "variants": {
    "full":     {"featureNames": ["acc_mag_mean", "…"], "mean": [], "scale": [], "coef": [[]], "intercept": [], "regularizationC": 300.0},
    "acc_only": {"featureNames": ["acc_mag_mean", "…"], "mean": [], "scale": [], "coef": [[]], "intercept": [], "regularizationC": 100.0}
  },
  "training": {"dataset": "UCI HAR v1.0 train split (raw inertial signals)", "subjects": 21, "windows": 7352, "placement": "waist", "createdAt": "…", "crossValidation": "5-fold GroupKFold by subject, macro F1"},
  "evaluation": {"split": "…", "accuracy": {}, "macroF1": {}, "perClassF1": {}, "postureAccuracy": {}}
}
```

`coef` is K × F (classes × features) with rows in `classes` order; probabilities =
`softmax(coef · ((x − mean) / scale) + intercept)`. `classPriors` are the class frequencies of the training data (used
by the HMM smoother). Written by `ml/train.py`; results in [activity_v1.md](../ml/reports/activity_v1.md).

### Activity model v2 (`app/src/main/assets/models/activity_v2.json`)

```json
{
  "format": "stillalive.motion/1",
  "modelId": "activity_v2",
  "featureSpecVersion": 2,
  "motionClasses": ["WALKING", "WALKING_UPSTAIRS", "WALKING_DOWNSTAIRS", "STILL"],
  "motionPriors": [],
  "smootherPriors": [],
  "variants": {
    "full":     {"featureNames": ["acc_mag_std", "…", "gyro_mag_p90"], "mean": [], "scale": [], "coef": [[]], "intercept": [], "regularizationC": 10.0},
    "acc_only": {"featureNames": ["acc_mag_std", "…", "mag_cross_rate"], "mean": [], "scale": [], "coef": [[]], "intercept": [], "regularizationC": 100.0}
  },
  "recognizer": {"sitThreshold": 0.5, "sitSlope": 25.0, "handHold": 0.95, "pocketLeave": 2, "alignMin": 0.95, "floorGyro": 0.01,
                 "floorAcc": 0.07, "enterWindows": 3, "pickupAlign": 0.85, "pickupGyro": 0.3, "pickupAcc": 0.5, "priorMinMs": 15000},
  "training": {"date": "…", "uciWindows": 10299, "ownWindows": 2152, "ownWeight": 1.0, "people": ["P1", "P2"]},
  "evaluation": {"P1": {}, "P2": {}}
}
```

The motion model is `softmax(coef · ((x − mean) / scale) + intercept)` over the motion features of spec v2 (21 in
`full`, 17 in `acc_only`), rows in `motionClasses` order. `smootherPriors` are the six-class priors of the v1 smoother
(`WALKING` … `LYING`): the motion priors with `STILL` split evenly between sitting and standing, `LYING` (never
emitted) tiny. `recognizer` holds the algorithm parameters of `PocketRecognizer` and `recognizer_v2.py` (not health
values; their meaning in `activity-recognition.md`). Written by `ml/train_v2.py`; results in
[activity_v2.md](../ml/reports/activity_v2.md).

### Golden vectors

`core/ml/src/test/resources/golden.json`:

```json
{
  "format": "stillalive.golden/1",
  "featureSpecVersion": 1, "modelId": "activity_v1",
  "classes": ["WALKING", "…"], "featureNames": ["acc_mag_mean", "…"], "units": {"acc": "m/s2", "gyro": "rad/s"},
  "tolerance": {"relative": 1e-4, "absolute": 1e-6},
  "cases": [
    {"id": "test-…", "subject": 2, "label": "…",
     "acc": [[0.0, 0.0, 0.0]], "gyro": [[0.0, 0.0, 0.0]],
     "features": [], "probabilities": {"full": [], "acc_only": []}}
  ]
}
```

50 test windows, stratified by class (fixed seed); `acc`/`gyro` hold 128 rows of physical values (float64,
unquantized); `features` are the 45 `full` features (the `acc_only` features are the first 38). Written by
`ml/export_golden.py`.

`golden_v2.json` (`stillalive.golden/2`, written by `ml/export_golden_v2.py`) holds, for spec v2 and
`activity_v2.json`: the same 50 windows with their spec-v2 features (`acc_only` = the first 19) and the motion
probabilities of both variants (`motion.full`, `motion.acc_only`); a **decision sequence** — a synthetic run (pocket sitting, standing, walking, the
phone in the hand, on the desk, an unlock, the cap running out, a pick-up, a put-down after walking, a video started)
as per-window features and contexts (`proximityNear`, `screen`, `mediaPlaying`, `unlockedEvent`, `mediaStartEvent`)
with the expected `placement`, `activityClass`, `posture`, `confidence`, `offBodySince` and `pSit`; and four
calibration cases (one success, three failures). It is synthetic, so no recording of a person is committed.

Further golden files: `core/sensing/src/test/resources/steps_golden.json` (software step detector, written by
`ml/step_report.py`) and `feature/hydration/src/test/resources/adaptive_timing_golden.json` (posterior of adaptive
timing, written by `ml/adaptive_timing.py --golden`).

### Recording files (recording mode)

Written only while the user records: **guided** by a protocol or **free** with labels tapped by hand. Files in
app-private storage, `files/recordings/rec-<yyyyMMdd-HHmmss>.csv` + `.json`; exported through the share sheet or
`tools/device/pull_recordings.py` (to `data/raw/own/<date>/`, never committed). Collection procedure:
`data-pipeline.md`.

**CSV, format 3** (`stillalive.recording/3`): UTF-8, comma-separated, header row, one row per 50 Hz frame:

```
timestamp,acc_x,acc_y,acc_z,gyro_x,gyro_y,gyro_z,step_counter,screen_on,label_activity,label_phone_location,label_transition,segment,screen_unlocked,screen_on_ms,charging,media_active,proximity_cm,light_lux,vendor_pocket,hw_stationary
```

| Column | Type | Unit / values |
| --- | --- | --- |
| `timestamp` | int | epoch ms (UTC) of the resampled grid point |
| `acc_x … acc_z` | decimal (4 places) | m/s², including gravity, device frame |
| `gyro_x … gyro_z` | decimal (5 places) or empty | rad/s; empty if the device has no gyroscope |
| `step_counter` | int or empty | last cumulative `TYPE_STEP_COUNTER` value (since boot) **the app had received** when the frame was processed — it lags the steps by the counter's update delay |
| `screen_on` | 0 / 1 | |
| `label_activity` | enum or empty | the **person's** activity: `WALKING`, `WALKING_UPSTAIRS`, `WALKING_DOWNSTAIRS`, `SITTING`, `STANDING`, `LYING`; empty = unlabelled (lead-in, pause, step-counting segments) |
| `label_phone_location` | enum or empty | `POCKET`, `DESK`, `HAND`; empty = unlabelled |
| `label_transition` | 0 / 1 | 1 within ± `transitionMs` (default 3 000) of a label change: the person is changing posture. Kept in the file, **excluded from training and evaluation** |
| `segment` | int or empty | guided recording: number of the protocol segment (one attempt at a step); empty in free recordings, lead-ins and pauses |
| `screen_unlocked` | 0 / 1 or empty | the screen is on **and** unlocked (`core.device.screen = UNLOCKED`) |
| `screen_on_ms` | int or empty | how long the screen has been on without interruption at this frame (ms); 0 while it is off |
| `charging` | 0 / 1 or empty | `core.device.charging` ≠ `UNPLUGGED` |
| `media_active` | 0 / 1 or empty | some app plays media (`AudioManager.isMusicActive`, polled once per second) |
| `proximity_cm` | decimal (1 place) or empty | proximity sensor (many phones report only near = 0 / far = max) |
| `light_lux` | decimal (1 place) or empty | ambient light |
| `vendor_pocket` | decimal or empty | *reference only*: a vendor pocket detector, raw value; not used by app logic |
| `hw_stationary` | 0 / 1 or empty | *reference only*: 1 after `TYPE_STATIONARY_DETECT` fired, 0 after `TYPE_MOTION_DETECT` fired; not used by app logic |

A label change applies from its timestamp on, also to frames the sensor hardware delivers later (FIFO batching).
Frames are held back 4 s before they are written, so that a change made by hand (pause, skip, redo, a tap) still marks
the 3 s before it as `transition`. **Format 2** has the first 13 columns, **format 1** the first 11; the reader accepts
all three (`label_transition = 0`, no segments, empty context columns where missing).

**Sidecar** `rec-<…>.json` (`RecordingSidecar`, rewritten at every segment change, so a recording cut short by process
death still describes itself):

| Field | Content |
| --- | --- |
| `format` | `stillalive.recording/3` |
| `appVersion`, `device` (`manufacturer`, `model`, `sdk`), `sensors` (`acc`, `gyro`: name, vendor, resolution, maximumRange, minDelayUs) | provenance |
| `resampling`, `timeBase`, `zone`, `startedAt`, `endedAt` (null while recording), `rows`, `columns` | as named |
| `mode` | `PROTOCOL` or `FREE` |
| `transitionMs` | margin of `label_transition` |
| `metadata` | asked before every recording: `subject` (`P1`, `P2`, … — a code, never a name), `pocketSide` (`LEFT`/`RIGHT`), `screenFacing` (`THIGH`/`OUTWARD`), `phoneTop` (`UP`/`DOWN`), `trousers`, `chair`, `desk`, `notes`; the *orientation* is `<screenFacing>_<phoneTop>`, e.g. `THIGH_UP` |
| `protocol` | the complete protocol that was run |
| `segments` | one entry per step attempt: `segment`, `stepIndex`, `stepId`, `activity`, `location`, `plannedSeconds`, `start`, `end`, `status`, `pausedMs`, `countSteps`, `conditions` |
| `labelChanges` | every label change: `at`, `activity`, `location`, `segment` |
| `protocolCompleted` | `true` = the last step ran out, `false` = stopped early, `null` = still running or free recording |
| `screenOffTimeoutMs` | the system's screen-off timeout at the start (`Settings.System.SCREEN_OFF_TIMEOUT`), null if unreadable; a screen on for longer than this is being watched or used |
| `contextSources` | context column → its source (sensor name, API, DataHub state); missing key = no source on this device |

Segment `status`: `COMPLETED` (ran its full duration) and `STOPPED` (the recording was stopped during it; the data so
far are valid) are used; `SKIPPED` and `ABORTED` ("Redo"; the step follows again as a new segment) are not used for
training or evaluation. A pause leaves the segment open, clears the labels while paused and adds to `pausedMs`. A
segment without a status (cut by process death) is read as `STOPPED`.

Reader: [`ml/stillalive_ml/recording.py`](../ml/stillalive_ml/recording.py) — `load_recording(path)` (validated
DataFrame, formats 1–3; adds `step_id`, `segment_status` and `cond_<key>` per step condition; sidecar in
`df.attrs["metadata"]`), `to_windows(df)` (128-frame windows, hop 64; a window label only if all its frames carry it
and none is in a transition or an unusable segment), `usable_mask`, `find_recordings`.

### Recording protocols (`app/src/main/assets/protocols/*.json`)

The same format serves the pocket protocol (`pocket_default`), the desk protocol (`desk_scenarios`) and the short
calibration protocol (`calibration_short`). Further protocols can be imported in the app (validated; IDs of built-in
protocols are refused).

```json
{
  "format": "stillalive.protocol/1",
  "id": "pocket_default",
  "version": 1,
  "name": {"en": "…", "de": "…", "zh": "…"},
  "description": {"en": "…"},
  "transitionSeconds": 3,
  "steps": [
    {"id": "sit_office", "activity": "SITTING", "location": "POCKET", "seconds": 300, "prepareSeconds": 20,
     "title": {"en": "Sit on an office chair"}, "instruction": {"en": "Put the phone in …"}},
    {"id": "walk_100", "activity": null, "location": "POCKET", "seconds": 90, "countSteps": 100,
     "title": {"en": "Walk and count 100 steps"}, "instruction": {"en": "…"}},
    {"id": "upstairs", "activity": "WALKING_UPSTAIRS", "location": "POCKET", "seconds": 60, "prepareSeconds": 30,
     "optional": true, "title": {"en": "Walk upstairs"}, "instruction": {"en": "…"}}
  ]
}
```

| Field | Rules |
| --- | --- |
| `id` (protocol, step) | `[a-z][a-z0-9_]{0,47}`; step IDs unique |
| `activity` | one of the six model classes, or `null` = not labelled (only to count steps) |
| `location` | `POCKET`, `DESK`, `HAND` |
| `seconds` | labelled duration, 5–3 600 |
| `prepareSeconds` | unlabelled lead-in before the step, 0–600, default 0 |
| `title`, `instruction` | `LocalizedText`; `title` is the short spoken name (default: the instruction) |
| `optional` | may be skipped (shown as such) |
| `countSteps` | steps the person counts during the step (step-counter accuracy) |
| `conditions` | map of what the labels do not express, keys and values `[A-Za-z][A-Za-z0-9_]{0,31}`; copied into every segment. The desk protocol uses `phonePose` (`FLAT`, `UPRIGHT`), `screen` (`OFF`, `ON`, `VIDEO`), `deskActivity` (`TYPING`, `NONE`, `PHONE_USE`), `person` (`PRESENT`, `AWAY`) and `scenario` (`typing`, `still`, `phone_use`, `video`, `away`) |
| `transitionSeconds` | 0–10, default 3 |

In the desk protocol the person sits at one desk throughout, except in the two `away` steps, and the phone lies or
stands on the desk (`DESK`) in every step; the activity label is the person's (`SITTING`, or `WALKING` when away).
`ml/evaluate_recordings.py` and `ml/evaluate_off_body.py` evaluate these steps (see `evaluation.md`).

Cues (vibration always, speech unless switched off): lead-in ("Next: … Starting in N seconds"), step start ("Now: …"),
"In 10 seconds: …" before the next step when a step lasts at least 30 s and the next one has no lead-in, pause and
resume, end.

### Device diagnostics (`files/diagnostics/`)

Written by the debug page, shared through the share sheet or pulled to `data/raw/own/diagnostics/`.

- `device-check-<yyyyMMdd-HHmmss>.json` (`stillalive.device-check/1`, `DeviceCheckReport`): `device` (manufacturer,
  brand, model, Android release, SDK, build), `has*` flags (accelerometer, gyroscope, step counter, step detector,
  wake-up accelerometer), `power` (battery optimisation, power saver, background restriction, standby bucket, idle,
  interactive), `sensors` (every sensor: type, name, vendor, reporting mode, wake-up, max rate, FIFO max/reserved
  events, resolution, range, power) and two measurements:
  - `motionTest`: accelerometer and gyroscope registered like the live source: samples, rate, interval statistics,
    gaps, non-increasing timestamps, delivery delay;
  - `stepTest`: step counter and step detector: counter steps and events, detector steps, update interval, delivery
    delay, first step → first update, last step → final update, the walking rule evaluated on detector times and on
    the counter as the app sees it, and the raw event timelines (`counterEvents`, `detectorTimesS`).

  Both measurements hold a partial wake lock: they measure the sensors, not the CPU going to sleep.
- `longrun-<yyyyMMdd-HHmmss>.json` (`stillalive.longrun/1`, `LongRunReport`): `summary` — duration, share covered by
  `core.sensing.status = RUNNING`, interruptions, screen-off share, heartbeats and late heartbeats, process starts,
  deep-sleep share, wake-lock setting, battery at start and end, drain per hour, `pluggedDuringTest` — plus every
  heartbeat sample. While a test runs, `longrun-active.json` and `<name>.samples.jsonl` hold its state, so that it
  survives process death.

## Defaults

Each owner defines its defaults once and exposes them as settings: [`CoreDefaults`][cd], [`SedentaryDefaults`][sedc],
[`HydrationDefaults`][hydc], [`ActivityDefaults`][actc], [`SafetyDefaults`][safc], [`ExportDefaults`][expc]. Ranges come
from the owners' settings schemas in the same files. Health-related values are marked ♥; **every** ♥ setting shows
"Not medical advice" next to it on the settings page.

Stored in DataStore under `plugin.<owner>.<key>` as JSON literals; durations in milliseconds, times of day as
`"HH:mm"`.

| Owner | Setting | Key | Default | Range |
| --- | --- | --- | --- | --- |
| core | do-not-disturb windows | `dnd_windows` (JSON text of `[{name, start, end, days}]`, days `MON`…`SUN`; a window past midnight belongs to its start day; the older keys `quiet_start`/`quiet_end` are read as the window "Sleep" until windows are saved) | "Sleep" 22:00–08:00 every day | 0–8 windows |
| core | ♥ awake window (profile) | `awake_start`, `awake_end` | 07:00–23:00 | any |
| core | minimum gap between notifications (not CRITICAL) | `min_gap` | 10 min | 0–60 min |
| core | per-category cap | `category_cap` | 4 per hour | 1–12 |
| core | merge window | `merge_window` | 10 min | 0–30 min |
| core | data retention | `retention_days` | 90 days | 7–365 days |
| core | demo-history days (replay only; 0 = off) | `demo_history_days` | 14 days | 0–60 days |
| core | ♥ count a put-down phone as sitting for at most | `presumed_sitting_cap` | 2 h | 15 min – 8 h |
| core | personal calibration of activity recognition v2 (written by the calibration, not edited directly; absent = the default thigh angle) | `activity_calibration` (JSON text of `{sitThreshold, walkingIntensity, standIncl, sitIncl, walkingShare, at, modelId}`) | none | sitting threshold 0.2–0.8 (\|cos\|) |
| sedentary | ♥ threshold | `threshold` | 45 min | 20–120 min |
| sedentary | ♥ repeat after | `repeat_after` | 15 min | 5–60 min |
| sedentary | snooze | `snooze` | 15 min | 5–60 min |
| sedentary | ♥ minimum bout start (SEDENTARY for at least) | `min_bout_start` | 60 s | 30–300 s |
| sedentary | ♥ minimum break | `min_break` | 60 s | 30–600 s |
| sedentary | tolerated `UNKNOWN` inside a bout | `unknown_tolerance` | 120 s | 0–600 s |
| sedentary | work hours (reminders only inside) | `work_start`, `work_end` | 08:00–20:00 | any |
| hydration | ♥ daily goal `G` | `daily_goal` | 2000 ml | 500–5000 ml |
| hydration | reminder mode | `mode` | `SMART` | `STANDARD`, `SMART` |
| hydration | Standard: interval after the last drink or round | `standard_interval` | 60 min | 15–240 min |
| hydration | ♥ Smart: extra per 1 000 steps `b` | `step_bonus` | 60 ml | 0–300 ml |
| hydration | glass (the Log button; Smart: one glass missing) `S` | `glass` | 250 ml | 100–1000 ml |
| hydration | Smart: minimum gap between rounds | `min_gap` | 30 min | 15–120 min |
| hydration | Smart: maximum gap between rounds | `max_gap` | 120 min | 30–240 min (a value below the minimum gap is lifted to it) |
| hydration | Smart: large-deficit factor (HIGH priority when `D ≥ factor · S`) | `large_deficit_factor` | 2.0 | 1.5–4.0 |
| hydration | Later | `later` | 15 min | 10–120 min |
| hydration | follow-up without an answer after | `follow_up` | 15 min | 5–60 min |
| hydration | response window | `response_window` | 30 min | 10–120 min |
| hydration | Smart: adaptive timing | `adaptive_timing` | on | on / off |
| hydration | Smart: wait for a good moment at most | `max_wait` | 20 min | 10, 15, 20 min |
| hydration | quick-add amounts (plus "Other…") | `quick_1`, `quick_2`, `quick_3` | 150, 250, 500 ml | 50–1000 ml |
| activity | walking: steps counted over | `walking_window` | 60 s | 30–300 s |
| activity | walking from | `walking_min_steps` | 20 steps | 5–200 |
| activity | activity index window | `intensity_window` | 30 min | 10–120 min |
| activity | ♥ activity index medium from | `intensity_medium` | 500 steps | 100–5000 |
| activity | ♥ activity index high from | `intensity_high` | 1500 steps | 200–10000 (lifted above "medium") |
| safety | safety check | `enabled` | off | on, off (set on the safety page, with the note that it is not a medical or emergency service) |
| safety | also alert on the service platform | `alert_platform` | off | on, off — a separate consent for the platform alarm *No sign of life*; needs the export to be on |
| safety | emergency contact, phone number | `contact_name`, `contact_phone` | empty | name ≤ 40 characters, `+?[0-9 ]{0,20}` |
| safety | demo mode (no real SMS) | `demo_mode` | on | on, off |
| safety | minimum silence before the check | `min_threshold` | 2 h | 30 min – 6 h |
| safety | alarm after / contact after | `to_full_screen`, `to_contact` | 10 min, 10 min | 2–60 min each |
| safety | default active hours (until learned) | `active_start`, `active_end` | 08:00–22:00 | any |
| export | send to the company dashboard | `enabled` | off | on, off (set on the export page, which shows what is sent) |
| export | server (MQTT broker) | `broker_host` | `10.0.2.2` (the development machine seen from the Android emulator) | host name or IPv4 |
| export | port | `broker_port` | 1883 | 1–65535 |
| export | device access token / token of the demo device | `access_token`, `demo_access_token` | empty | `[A-Za-z0-9_-]{0,64}`, hidden on screen |
| export | department | `department` | empty | `[A-Za-z0-9 _-]{0,32}` |
| export | time bucket | `bucket_minutes` | 15 min | 1, 5, 15, 30, 60 min |

**Fixed by definition** (constants in the same files, not settings): the safety routine is learned from 28 days of
history, with the 95th percentile of the silences (at least 10 samples), a slot counted as active when at least half
of the days had it inside their first-to-last sign, and the default hours weighing like 2 days; the pause "away" lasts
2 h, "sleeping" until 07:00; the low-battery warning comes at 15 % and is armed again at 20 % or when plugged in; the
safety threshold is 1.5× longer while `core.activity.placement` is `OFF_BODY`; the export queue holds at most 7 days and
at most 60 buckets go into one message; a long bout is ≥ 30 min, the compliance window is 5 min; hydration recalculates
every 5 min with an activity window of 30 min and reports "earlier because of activity" from 5 min; step buckets are
5 s; the activity index refreshes every minute while there are recent steps.

Scheduling scopes: sedentary reminders only inside the sedentary work hours; drink reminders only inside the awake
window (hydration has no work-hours setting). Both are additionally subject to the do-not-disturb windows, minimum gap
and per-category cap of the ReminderEngine.

## Scripts (`user.<scriptId>`)

What a script publishes lies in its namespace `user.<scriptId>`, which is also its plugin ID (`scripting.md`). Local
names follow `[a-z][a-z0-9_]{0,47}`, so a script cannot write outside its namespace. It reads the IDs of this document
through `data.read` patterns — an exact ID or a prefix such as `core.*`, `core.activity.*` or `hydration.*`; raw
streams are never readable by scripts.

| Item | ID | Notes |
| --- | --- | --- |
| metrics | `user.<scriptId>.<name>` | source `Points`, resolution per event; declared in `manifest.metrics` or with `sa.metrics.define` (unit from [Units](#units), aggregations, default); at most 16 per script |
| events | `user.<scriptId>.<name>` | free JSON object (≤ 4 KB), capability `events.emit`, at most 60 per minute |
| reminders | category `user.<scriptId>.notify` | see [Reminder categories and keys](#reminder-categories-and-keys); through the ReminderEngine like every plugin |
| widgets | owner `user.<scriptId>`, any widget ID | validated like all specs; may bind only data the script may read; at most 8 per script |
| storage | key `storage` of the plugin key-value store (per realm) | one JSON object, at most 64 KB |
| action | `run` | the script's only action: "Run now" and the buttons of its `actions` cards |

Limits: `ScriptLimits` in [`ScriptManifest.kt`][sl]. Saved scripts (`scripts`: ID, source, granted capabilities,
updated at) and their run logs (`script_logs`: ring buffer of 500 entries per script, with a demo-data flag) live in
`config.db` and are not part of any realm.

## Export telemetry

The exporter plugin (`export`, kind `EXPORTER`) reads only through the `ExportReader`: aggregates of the metrics below,
over whole-minute buckets of at least one minute. Buckets are aligned to the epoch; a bucket is sent once it is closed
(`ts` = its start; in a replay: virtual time). Server side, rule chains and dashboards: `iot-platform.md`; the privacy
argument: `privacy.md`.

| Key | Metric | Period | Unit in the message |
| --- | --- | --- | --- |
| `steps` | `core.activity.steps` (SUM) | bucket | steps |
| `walkingMin` | `activity.walking_time` (SUM) | bucket | minutes (0.1) |
| `sedentaryMin` | `sedentary.sitting_time` (SUM; sitting, reclining, lying while awake) | bucket | minutes (0.1) |
| `intakeMl` | `hydration.intake` (SUM) | bucket | ml |
| `rounds` | `hydration.rounds` (SUM, by the round's start) | bucket | count |
| `roundsResponded` | `hydration.rounds_responded` (SUM, by the round's end) | bucket | count |
| `goalCompletion` | `hydration.progress` over the local day up to the end of the bucket | day so far | fraction (0.001) |
| `safetyAlertSince` | `safety.alert_since` (LAST) | **on change**, at once, `ts` = now | epoch ms; > 0 while the safety check's contact step is active, 0 afterwards. **Only with its own consent**: the safety setting `alert_platform` |

`DataContractTest` checks that exactly these metrics are exportable. The alert key is not part of the bucket messages:
it is sent alone (`[{"ts": now, "values": {"safetyAlertSince": …}}]`) as soon as it changes and the broker is
reachable; the root rule chain raises (> 0) or clears (0) the critical device alarm *No sign of life*
(`iot/rulechains/safety_alarm_nodes.json`) — visible to the operator, never to the company.

Never sent: raw sensor data, posture or activity states, events (single drinks, reminders), names. A sum without data
is 0; other values without data are left out.

**`roundsResponded` and the response rate.** The exporter can only send values that are final when the bucket closes,
so `roundsResponded` counts a round in the bucket in which the round **ended** (with a drink within the response
window), while the response rate (`hydration.response_rate`) is computed afterwards from the drinks and belongs to the
day of the round's **first reminder**. Summed over a day, the exported `roundsResponded` equals the response rate's
numerator except when a round crosses midnight (counted on the first day by the response rate, on the next day by the
export), when a drink is corrected after its bucket was sent (an acknowledged bucket is never sent again; only buckets
after the cursor are recomputed), and when a round ended without a drink (Ignore, swiped away, restart) and a drink
followed still inside the window (the response rate counts it, `roundsResponded` and the adaptive-timing reward do
not).

**Telemetry** (`v1/devices/me/telemetry`, QoS 1, up to 60 buckets per message, oldest first; values illustrative):

```json
[{"ts": 1795507200000, "values": {"bucketMin": 15, "steps": 812, "walkingMin": 7.5, "sedentaryMin": 6.0,
  "intakeMl": 250, "rounds": 1, "roundsResponded": 0, "goalCompletion": 0.425}}]
```

**Client attributes** (`v1/devices/me/attributes`, after every connect and when they change):
`{"department": "Office", "bucketMin": 15, "schema": 1, "realm": "LIVE", "client": "StillAlive <versionName>"}`
(`ExportMessages.kt`; the app's `versionName` is `0.1.0`).

**Devices.** One ThingsBoard device per phone, named by a code (`P1`, `P2`; the demo device `DEMO`; simulated colleagues
`S01`–`S22`), authenticated by its access token as the MQTT user name. REPLAY sends to the demo token only.

**Department aggregates** (`iot/aggregator.py`, written to the department asset; `PP` = per participant):

| Key | Meaning |
| --- | --- |
| `hParticipants`, `dParticipants` | phones that sent at least one bucket in the hour / local day; 0 when locked |
| `hLocked`, `dLocked` | 1 when fewer than `minGroupSize` (k = 5) phones reported — then no other value of that period exists |
| `hStepsPP`, `hWalkingMinPP`, `hSedentaryMinPP`, `hIntakeMlPP` (and `d…`) | sum per phone in the period, averaged over the participants |
| `hResponseRate`, `dResponseRate` | mean of the participants' own `roundsResponded / rounds` (participants with rounds; needs k of them) |
| `dGoalCompletion`, `dGoalReachedShare` | mean of each participant's last `goalCompletion` of the day; share with ≥ 1.0 |

Server attributes of a department: `participantsToday` (number or `< 5`), `stepsPerPersonToday`,
`walkingMinPerPersonToday`, `sedentaryMinPerPersonToday`, `goalCompletionToday`, `responseRateToday` (`—` when
locked), `notice`, `aggregatedAt`; `alarmSedentaryMin` (−1 when locked) is the input of the rule chain *Department
alarms*, compared with the department's `sedentaryAlarmMinPP` (default 300 min, `sedentaryAlarmMinPerPerson` in
`iot/config.json`). Optional differential privacy (`dpEpsilon`, default off): every published mean gets Laplace noise
of scale `bound / (n · ε)` after clipping each contribution to `bound`, seeded by department, period and data so that
recomputing cannot average it away.

## Change rules

- **Adding an ID:** a descriptor in the owner's manifest (or a runtime definition for scripts), its source or provider,
  and a row in this document. The contract tests fail otherwise.
- **Changing semantics** (unit, aggregation meaning, source) of an existing ID is a breaking change: introduce a new
  ID, mark the old one deprecated, bump the contract version.
- **Feature specification:** any change to a feature specification bumps `FEATURE_SPEC_VERSION` and requires a new
  model and new golden vectors; a model's `featureSpecVersion` is checked when it is loaded.
- **File formats** carry a `format` string with a version; readers reject unknown major versions.

[cc]: ../core/runtime/src/main/kotlin/com/yusuaois/stillalive/core/runtime/CoreCatalog.kt
[cd]: ../core/runtime/src/main/kotlin/com/yusuaois/stillalive/core/runtime/CoreDefaults.kt
[sb]: ../core/runtime/src/main/kotlin/com/yusuaois/stillalive/core/runtime/SensingBridge.kt
[sedc]: ../feature/sedentary/src/main/kotlin/com/yusuaois/stillalive/feature/sedentary/SedentaryConfig.kt
[hydc]: ../feature/hydration/src/main/kotlin/com/yusuaois/stillalive/feature/hydration/HydrationConfig.kt
[actc]: ../feature/activity/src/main/kotlin/com/yusuaois/stillalive/feature/activity/ActivityConfig.kt
[safc]: ../feature/safety/src/main/kotlin/com/yusuaois/stillalive/feature/safety/SafetyConfig.kt
[expc]: ../feature/export/src/main/kotlin/com/yusuaois/stillalive/feature/export/ExportConfig.kt
[sl]: ../core/scripting/src/main/kotlin/com/yusuaois/stillalive/core/scripting/ScriptManifest.kt
