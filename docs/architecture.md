# Architecture

StillAlive turns the phone's motion sensors into standardised activity data and runs pluggable services on top of it:
built-in plugins (sedentary and hydration reminders, an activity plugin, a safety check, an exporter) and user scripts.
This document describes how the code is organised and why: the modules and the rules the build enforces, runtime
sessions and data realms, the time model, the DataHub, the plugin system, the ReminderEngine, persistence and
threading. Every ID mentioned here is defined in `data-contract.md`; the script API is in `scripting.md`; building and
testing in `development.md`; the sensing pipeline in `data-pipeline.md` and `activity-recognition.md`.

Package root and application ID: `com.yusuaois.stillalive`.

## Design rules

The architecture is built around eight rules. Each one is enforced by code, a build check or a test, not by
convention alone:

| Rule | Enforced by |
| --- | --- |
| **Built-in features are plugins.** A feature module sees only the plugin API, the model and (for custom UI) the UI module; plugins never depend on each other. User scripts run through the same plugin interface. | `verifyModuleGraph` (part of `check`), see [Dependency rules](#dependency-rules) |
| **Time only from the injected `Clock`.** No business code reads real time, so a replay can run on a virtual clock. | `verifyForbiddenApis` (part of `check`); inside scripts `Date` is rebound to the session clock |
| **Data only through the DataHub.** Every stream, state, event and metric has a namespaced ID registered in the catalog. A new KPI is a `MetricDescriptor` plus a source, never a calculation in the UI. | `DataContractTest` and `CoreCatalogContractTest` fail if a registered ID is missing from `data-contract.md` |
| **Notifications only through the ReminderEngine.** It owns quiet hours, rate limits, merging, dedupe and the outcome log. | plugins have no Android dependency; `NotificationManager` is a forbidden API outside `:core:platform` |
| **Capabilities, degrade instead of crash.** Plugins declare required and optional capabilities; a missing one puts the plugin into `NEEDS_PERMISSION` or `DEGRADED`. | the `PluginHost` state machine |
| **Python and Kotlin compute identical features.** Training (Python) and inference (Kotlin) share one feature definition. | golden-vector tests in `:core:ml` (see `development.md`) |
| **Privacy.** Raw sensor data stay in memory; only recording mode, switched on by the user, writes them to a file. Anything that leaves the phone is an aggregate. | raw layers have no store; the exporter reads only bucketed aggregates (see `privacy.md`) |
| **Health values are configurable.** Thresholds and goals are settings with defaults defined once per owner; the settings page marks them "Not medical advice". | `DataContractTest` lists the health-related settings |

## Modules

JVM modules contain no Android code and are tested on the plain JVM, without Robolectric. Android modules contain
everything that touches the framework. This split keeps the domain logic (pipeline, DataHub, plugins, reminders,
scripts) fast to test and makes the Android boundary explicit.

| Module | Kind | Responsibility |
| --- | --- | --- |
| `:core:model` | JVM | IDs, units, `LocalizedText`, domain enums (`ActivityClass`, `Posture`), data descriptors, the `Clock` interface, `MetricQuery` and its JSON form, `WidgetSpec` and its validation, settings schemas, `Capability`. No logic beyond validation. |
| `:core:common` | JVM | `SystemClock`, `VirtualClock`, `WallTimeSource`, `AppDispatchers`, `TrackedDispatchers`, logging, ID generators. |
| `:core:plugin-api` | JVM | The plugin SPI: `StillAlivePlugin`, `PluginFactory`, `PluginManifest`, `PluginContext` and its facets, reminder request types, `ExportReader`, `ContactChannel`. |
| `:core:ml` | JVM | Windowing, feature extraction (ports of the Python feature specifications), the logistic-regression classifier, the HMM posture smoother, the pocket recognizer of activity recognition v2. |
| `:core:sensing` | JVM | `SensorSource`, resampler, sensing pipelines, software step detector; replay (assets, scenario composer, replay driver); recording files and protocols; analysis of device diagnostics. |
| `:core:datahub` | JVM | `DataHub`, `DataCatalog`, the metric query engine, live observation, store ports and in-memory stores. |
| `:core:notify` | JVM | `ReminderEngine`, policy chain, merging, outcome records; ports `NotificationPresenter`, `WakeupScheduler`, `PendingReminderStore`. |
| `:core:plugin-host` | JVM | `PluginHost`, the access-controlled `PluginContext`, plugin state machine, ports for plugin sources, dashboard and settings. |
| `:core:scripting` | JVM | QuickJS sandbox, `ScriptPlugin`, the `sa.*` bridge, manifest parser, trigger scheduling, port `ScriptStore`. |
| `:core:runtime` | JVM | Composition root of the domain runtime: `RuntimeController`, `RuntimeSession`, realms, `SensingBridge`, `ActivityRecorder`, `LivenessTracker`, the core catalog and defaults, `DashboardService`, demo-history simulation and its posture-timeline DSL. Runs a whole replay headless in a JVM test. |
| `:core:testing` | JVM, test only | `TestRuntime` (virtual clock, in-memory stores, the real engine and host, a fake presenter) and fakes. |
| `:core:database` | Android | Room: the LIVE data database `data-live.db` and `config.db`; implementations of the store ports. |
| `:core:permissions` | Android | Capability → Android permission or setting, status flow, request helpers; the per-API-level logic is a pure function (`PermissionLogic`). |
| `:core:platform` | Android | `SensingService` (foreground service of type `health`), `AndroidSensorSource`, device-state receivers, `AndroidNotificationPresenter` and `ReminderActionReceiver`, boot receiver, WorkManager fallbacks, recording, device diagnostics, app language. |
| `:core:ui` | Android, Compose | Material 3 theme, components, value and date formatters, widget preset renderers, settings form renderer. |
| `:feature:sedentary`, `:feature:hydration`, `:feature:activity`, `:feature:safety`, `:feature:export` | JVM | The built-in plugins. |
| `:app` | Android application | `Application`, `MainActivity`, navigation, screens, Hilt wiring, demo-history content and debug tooling. |

Outside Gradle: `ml/` (Python: feature reference, training, evaluation, golden vectors, recording reader),
`tools/` (replay asset builder, device tools, demo and translation tooling), `iot/` (ThingsBoard set-up and
aggregator, see `iot-platform.md`) and `scripting/` (`stillalive.d.ts`).

### Module graph

Arrows point from a module to what it may depend on in main scope, as allowed by [`ModuleGraphRules`][mg] (edges
implied by others are omitted). Dashed boxes are Android modules. `:app` depends on every module; its edges and
`:core:testing` (test scope only) are left out.

```mermaid
flowchart BT
  model[":core:model"]
  common[":core:common"] --> model
  api[":core:plugin-api"] --> model
  ml[":core:ml"] --> common
  sensing[":core:sensing"] --> ml
  datahub[":core:datahub"] --> api
  datahub --> common
  notify[":core:notify"] --> datahub
  host[":core:plugin-host"] --> notify
  scripting[":core:scripting"] --> api
  scripting --> common
  runtime[":core:runtime"] --> host
  runtime --> sensing
  runtime --> scripting
  sed[":feature:sedentary"] --> api
  hyd[":feature:hydration"] --> api
  act[":feature:activity"] --> api
  saf[":feature:safety"] --> api
  exp[":feature:export"] --> api
  database[":core:database"]:::android --> runtime
  permissions[":core:permissions"]:::android --> common
  platform[":core:platform"]:::android --> runtime
  platform --> permissions
  ui[":core:ui"]:::android --> api
  ui --> common
  classDef android stroke-dasharray: 5 5
```

### Dependency rules

`verifyModuleGraph` is registered on the root project and runs with `check` ([`RootConventionPlugin`][rcp]). It reads
every project dependency of every Gradle configuration, classifies it as main or test scope and checks it against
[`ModuleGraphRules`][mg]:

| Rule | Meaning |
| --- | --- |
| R0 | Every module must be listed in the rules; an unknown module fails the check. |
| R1 | `:feature:*` may depend only on `:core:plugin-api`, `:core:model` and `:core:ui` (test scope also `:core:testing`). A feature never depends on another feature. |
| R2 | A JVM module never depends on an Android module. |
| R4 | `:core:testing` is allowed only in test configurations. |
| R5 | Every core module has an explicit list of allowed main-scope dependencies (the graph above); anything else fails. |

Feature modules apply the convention plugin `stillalive.plugin`, which adds exactly `:core:plugin-api`, `:core:model`
and, for tests, `:core:testing`. Ports are defined by the module that uses them and implemented in `:core:database` or
`:core:platform`; `:app` wires them with Hilt.

`verifyForbiddenApis` is registered on every module and runs with its `check` ([`ProjectExtensions`][pe]). It scans
the main Kotlin and Java sources after blanking comments and string literals, so documentation that mentions an API
does not trigger it ([`ForbiddenApis`][fa]):

| Rule IDs | Forbidden | Allowed in |
| --- | --- | --- |
| `current-time-millis`, `nano-time`, `java-time-now`, `java-clock`, `android-system-clock`, `thread-sleep`, `coroutine-delay`, `coroutine-timeout`, `java-util-date`, `kotlin-monotonic` | every way of reading or waiting on real time (`System.currentTimeMillis`, `Instant.now`, `SystemClock.*`, `delay(`, `withTimeout(`, `Date()`, `TimeSource.Monotonic`, …) | the clock implementations `SystemClock.kt`, `SystemWallTimeSource.kt` and the sensor time base `BootClock.kt` |
| `notification-manager` | `NotificationManager`, `NotificationManagerCompat` | `:core:platform` |
| `sensor-manager` | `SensorManager` | `:core:platform` |
| `implicit-locale-date-pattern`, `implicit-locale-localized-date` | date patterns and localized date styles without an explicit locale | `DateFormats.kt` |
| `untranslated-text` | `LocalizedText.verbatim(` (a text without all three UI languages) | `:core:testing` and a short allowlist of files that show user or script content |

## Runtime and sessions

Everything that lives on one timeline is bundled in a **`RuntimeSession`** ([`RuntimeSession.kt`][rs]): its `Clock`,
the stores of one data realm, the `DataHub`, the `ReminderEngine`, the `PluginHost` and the `SensingBridge` with the
active sensing pipeline. The process-wide `RuntimeController` owns at most one session and switches between them; UI,
service and receivers observe `RuntimeController.session` and follow a switch with `flatMapLatest`. The LIVE session
is started in `Application.onCreate`, so notification actions and WorkManager wake-ups always find a running engine.

Session states: `CREATED → STARTING → (PRE_ROLL) → RUNNING → STOPPING → STOPPED` ([`Realm.kt`][realm]); `PRE_ROLL`
exists only for a replay with demo history.

```mermaid
sequenceDiagram
  participant App as Application
  participant RC as RuntimeController
  participant S as RuntimeSession
  participant FGS as SensingService
  App->>RC: onCreate → start LIVE
  RC->>S: create (SystemClock, data-live.db)
  S->>S: recover open segments · engine restores reminders · PluginHost starts plugins
  App->>FGS: sensing enabled → startForegroundService
  FGS->>S: attach AndroidSensorSource
  Note over RC,S: a replay is started
  RC->>S: stop LIVE (close segments, stop plugins, engine shutdown)
  RC->>S: create REPLAY (VirtualClock, in-memory stores)
  S->>S: optional pre-roll: demo history
  FGS->>S: attach replay source + ReplayDriver
```

- **Start order:** recover open segments (LIVE) → engine `restore()` → `PluginHost` starts the plugins (catalog
  entries, default widgets once, capability evaluation, `start(ctx)` under a watchdog) → reminders of plugins that did
  not start are cancelled → notification channels → engine loop → demo-history pre-roll (REPLAY) →
  `core.session.started` → heartbeat (LIVE) or replay driver (REPLAY).
- **Stop order:** sources → segments closed at the watermark → plugins → `engine.shutdown` → remaining open segments
  closed → `core.session.stopped` → storage released.
- **Process death (LIVE).** The session writes a heartbeat into the core's key-value store once per domain minute
  (`clock.ticks(1.minutes)` in [`RuntimeSession.kt`][rs]). On the next LIVE start every open segment is closed at that
  heartbeat before plugins start, so a killed process loses at most about a minute of state. Pending reminders are
  persisted and restored by the engine.
- **Service.** `SensingService` keeps the process alive while live sensing, a replay or a recording runs. Live sensing
  has one switch in the settings; while it is off the service stops and neither the boot receiver nor the WorkManager
  fallbacks restart the app for sensing.

## Data realms: LIVE and REPLAY

| Realm | Clock | Stores | Source | Sensing pipeline |
| --- | --- | --- | --- | --- |
| `LIVE` | `SystemClock` | `data-live.db` (Room, persistent) | `AndroidSensorSource`, while live sensing is on | `PocketPipeline` (activity recognition v2, see `activity-recognition.md`) |
| `REPLAY` | `VirtualClock` | fresh in-memory stores for every replay run | replay of the stitched UCI HAR test split, or a synthetic timeline | `ClassifierPipeline` (v1: the replays play waist-worn data, for which the thigh angle of v2 does not exist) |

The pipeline is chosen per realm by `RuntimeEnvironment.pipelineFactory`; `core.session.started` records the model ID.

Why two realms: a replay must never touch the user's own data, and re-running a replay must never double-count.
Switching realms therefore stops the current session (sources stop, open segments are closed at the watermark,
plugins stop, the engine removes the realm's visible notifications) and starts a new one. Configuration — dashboard
layout, scripts, plugin enablement, settings — is shared by both realms. LIVE reminders stay persisted while a replay
runs and are re-evaluated when LIVE resumes.

While the REPLAY realm is active the UI marks everything as **demo data**: a fixed banner above the dashboard and on the
Data page, the sub-text of every notification and of the service notification, and a flag on script log entries.

## Time model

Two notions of time are kept strictly apart:

- **Domain time** (`Clock`, [`Clock.kt`][clock]) is the time the user's day runs on: real in LIVE, virtual in REPLAY.
  All business logic uses it — segments, timers, reminders, aggregation, "today". It offers `now()`, the `zone` for
  local-day logic, `awaitUntil(epochMs)` and `ticks(period)`, which emits each boundary aligned to local midnight once
  domain time has reached it, in order, including boundaries missed during a fast-forward or device sleep.
- **Wall time** (`WallTimeSource`) is monotonic real time for infrastructure only: replay pacing, UI refresh
  throttling, the script watchdog, the plugin start-up watchdog. Plugins and scripts never see it.

```kotlin
interface Clock {
    fun now(): Long                       // epoch ms, UTC
    val zone: ZoneId                      // local-day logic only
    suspend fun awaitUntil(epochMs: Long)
    fun ticks(period: Duration): Flow<Long>
}
```

- `SystemClock` waits in slices of at most 60 s and re-checks `now()` (`MAX_SLICE_MS`, [`SystemClock.kt`][sc]), so it
  survives wall-clock jumps and Doze.
- `VirtualClock` ([`VirtualClock.kt`][vc]) holds `now` in a `StateFlow`; `advanceTo` is monotonic and is called by the
  replay driver or a test; `nextWakeup()` returns the earliest deadline any coroutine waits for.
- **Event time, not processing time.** Every derived datum carries the timestamp of the data it came from (window end,
  segment boundaries). A timer that fires late still uses its scheduled time as its logical timestamp.
- **Watermark.** The replay driver advances the virtual clock to the end of a batch only after the pipeline has consumed
  it, so timers never run ahead of the posture data they depend on.
- **Replay driver** ([`ReplayDriver.kt`][rd]): every 20 ms of wall time it emits `speed × 20 ms` of frames and then
  advances the clock. Speeds 1×, 10×, 60×, 120× and unpaced (tests and fast-forward). Pause stops the batches; seeking
  forward runs unpaced to the target, so every timer and metric in between is processed; seeking backward restarts
  the scenario. Unpaced runs wait for quiescence every 256 frames.
- **Demo history.** A replay can first simulate past days (setting *Demo history*, default 14 days,
  `CoreDefaults.DEMO_HISTORY_DAYS`, [`CoreDefaults.kt`][cd]) so that week charts, the safety routine and adaptive timing
  have history. `SyntheticHistorySimulator` writes a seeded office-day posture timeline through the same
  `ActivityRecorder` the pipeline uses — no sensor data, no pipeline — while the real plugins and the real engine run.
  Reminders go to a simulated user instead of Android; their reactions travel the normal paths and are flagged
  `simulated` in the outcome log. The simulator jumps the clock event by event (plan changes, reactions, actions,
  `nextWakeup()`) and waits for `awaitQuiescence()` after every step; REPLAY sessions run on serial
  `TrackedDispatchers` and in-memory stores, so the same seed gives the same history on every run. The demo history is
  synthetic; it exists only in the REPLAY realm and is labelled as demo data.

## DataHub

### Layers

| Layer | Content | Persistence |
| --- | --- | --- |
| L0 raw | samples resampled to 50 Hz; device states | memory only (privacy class `RAW`); device states become L2 states |
| L1 windows | 128-sample windows and their feature vectors | memory only (`RAW`) |
| L2 states | class probabilities (stream), smoothed class, posture, placement and plugin states | segments in the database |
| L3 events | typed discrete events, including every reminder outcome | database |
| L4 metrics | aggregatable time series (KPIs) | pushed points in the database, or derived on demand |

There is deliberately no store for L0 and L1; only recording mode writes raw frames to a file.

```mermaid
flowchart LR
  AS["AndroidSensorSource<br/>acc · gyro · steps · screen · charging · proximity"] -->|"L0 raw batches"| RES["Resampler<br/>50 Hz grid"]
  RS["Replay source<br/>stitched UCI HAR frames"] -->|"L0 frames"| PIPE
  RES --> PIPE["SensingPipeline<br/>windows → features → recognition → smoothing"]
  PIPE -->|"L2 class · posture · placement"| HUB[("DataHub<br/>catalog · states · events · metrics")]
  AS -->|"device states"| HUB
  HUB -->|"DataReader"| PL["Plugins and scripts"]
  PL -->|"own metrics · states · events"| HUB
  PL -->|"ReminderRequest"| RE["ReminderEngine"]
  RE -->|"L3 outcome events"| HUB
  RE --> NP["NotificationPresenter"]
  HUB -->|"MetricQuery · observe"| UI["Dashboard widgets"]
  HUB -->|"ExportReader: bucketed aggregates"| EX["Exporter plugin → MQTT"]
```

Resampling ([`Resampler.kt`][res]) interpolates linearly onto a grid at epoch multiples of 20 ms and never interpolates
across a gap of more than 100 ms between samples (`maxGapMs`); the windower then restarts. A gap of more than 5 s
between frames ends the `core.sensing.status` segment (`statusGapMs`, [`SensingBridge.kt`][sb]). Android sensor
timestamps are on the monotonic boot time base and are converted to epoch time with an anchor taken at session start
and on clock changes, so a wall-clock change never distorts the signal. Details: `data-pipeline.md`.

### Catalog and descriptors

Every data item is described in one `DataCatalog`, filled from plugin manifests (including the system pseudo-plugin
`core`, [`CoreCatalog.kt`][cc]) and from runtime definitions by scripts. Kinds: `StreamDescriptor` (payload, unit,
rate, privacy class), `StateDescriptor` (values with labels and colour hints), `EventDescriptor` (payload fields) and
`MetricDescriptor` (unit, value type, allowed and default aggregation, resolution, source, export policy). The app's
**Data** page renders the live catalog with units and current values and can copy a metric's query JSON.

### Metric sources and queries

A metric is either **pushed** (`Points`) or **derived declaratively** from states and events: `TimeInState`,
`TimeShare`, `SegmentDurations`, `OpenSegmentAge`, `EventCount`, `EventField`, `EventRatio`; `Custom` lets the owner
register a provider (used where a value depends on settings, such as the hydration completion rate). Declarative
sources are data, not code, so the aggregation semantics are defined once (`data-contract.md`) and hold for every
built-in metric and every script.

The query engine resolves a range against the session clock, splits it into local-time buckets (DST-safe), treats open
segments as ending at `now`, clips segments exactly at bucket edges and applies the aggregation. Bucketed results also
carry summary statistics, so the UI never computes a KPI itself.

```kotlin
interface DataReader {
    fun <T : Any> stream(id: StreamId<T>): Flow<T>
    fun posture(): StateFlow<PostureSnapshot>
    fun state(id: StateId): StateFlow<StateSnapshot>
    suspend fun query(q: MetricQuery): MetricSeries
    fun observe(q: MetricQuery): Flow<MetricSeries>          // history + live updates
    suspend fun events(filter: EventFilter, range: TimeRange, limit: Int = 200): List<Event>
    fun eventFlow(filter: EventFilter): Flow<Event>
    fun pointFlow(metric: MetricId): Flow<MetricPoint>       // new points of a Points metric
    fun eventChanges(filter: EventFilter): Flow<Unit>        // added, corrected or deleted
    suspend fun segments(state: StateId, range: TimeRange): List<StateSegment>
    fun catalog(): DataCatalogView
}
```

`observe` recomputes when a store reports a change to one of the metric's inputs, when the range touches `now` and the
source is time-dependent, or when the catalog changes. Recomputation is conflated and throttled to at most one per
250 ms of wall time (`observeThrottle`, [`DataHub.kt`][dh]), so a fast replay does not flood the UI.

The write side (`setState`, `appendEvent`, `pushPoint`, `updateEvent`, `deleteEvent`) belongs to core components.
Plugins write only through namespace-checked facades; a plugin may correct or delete only its own events, and every
metric derived from that event type recomputes.

### Stores

Store ports are defined in `:core:datahub` and `:core:notify` and implemented twice: by Room in `:core:database` and by
plain in-memory classes (REPLAY realm and tests; guarded by a JVM lock, never suspending, so the pre-roll can wait for
exact quiescence). One contract suite in `:core:testing` runs against both, so half-open ranges, event order for equal
timestamps, segment clamping and the change feed behave identically.

| Port | Content |
| --- | --- |
| `EventStore` | L3 events (`type`, `at`, `source`, JSON payload), indexed by type and time |
| `SegmentStore` | L2 state segments (`state`, `value`, `start`, `end` or open, `confidence`) |
| `PointStore` | pushed L4 points (`metric`, `at`, `value`) |
| `KeyValueStore` | private JSON state per plugin and realm |
| `PendingReminderStore` | pending and shown reminders, written through by the engine |

## Plugin system

### SPI

```kotlin
interface StillAlivePlugin {
    val manifest: PluginManifest
    suspend fun start(ctx: PluginContext)   // launch work in ctx.scope and return quickly
    suspend fun stop() {}
}
interface PluginFactory { val manifest: PluginManifest; fun create(): StillAlivePlugin }
```

Plugins are contributed as a Hilt multibinding `Set<PluginFactory>`; scripts come from the config database through a
second plugin source. A factory, not an instance, is bound so that every session gets fresh plugin objects and no
state can leak from a replay into LIVE.

The `PluginManifest` ([`Plugin.kt`][pl]) declares the plugin ID (which is its namespace; `core`, `user`, `sys`, `app`
and `test` are reserved), names, version, kind (`SYSTEM`, `BUILT_IN`, `SCRIPT`, `EXPORTER`), required and optional
capabilities, data access patterns, its metrics, states, events and streams, default widgets, a settings schema,
reminder categories and actions (targets for widget and notification buttons).

`PluginContext` is the plugin's only window to the system:

| Facet | Purpose |
| --- | --- |
| `clock`, `scope` | session clock; a coroutine scope with a supervisor job on the plugin's own serial dispatcher |
| `data` | a `DataReader` filtered by the manifest's data access |
| `metrics`, `states`, `events` | publishers restricted to the plugin's namespace and declared IDs |
| `reminders`, `actions`, `widgets` | the ReminderEngine client, action handlers, dashboard widgets owned by the plugin |
| `settings`, `storage`, `profile` | settings values, private key-value store, the shared awake window and do-not-disturb windows |
| `capabilities` | current status of every capability |
| `realm`, `random` | LIVE or REPLAY; a random source seeded per session and plugin in replays and tests, unseeded live |
| `export` | `ExportReader`, only for `EXPORTER` plugins: bucketed aggregates of exportable metrics, nothing else |
| `contacts` | `ContactChannel` for the safety check (needs `SEND_ALERTS`) |

### Host lifecycle and isolation

```mermaid
stateDiagram-v2
  [*] --> DISABLED
  DISABLED --> CHECKING: enable
  CHECKING --> NEEDS_PERMISSION: required capability missing
  NEEDS_PERMISSION --> CHECKING: capability granted
  CHECKING --> STARTING: manifest valid
  STARTING --> RUNNING: all capabilities
  STARTING --> DEGRADED: optional capability missing
  DEGRADED --> RUNNING: capability granted
  RUNNING --> FAILED: uncaught exception or start watchdog
  DEGRADED --> FAILED
  FAILED --> STARTING: user restarts
  RUNNING --> DISABLED: disable
  DEGRADED --> DISABLED: disable
```

- **Start:** validate the manifest (every ID inside the plugin's namespace, descriptors and widget specs valid) →
  register catalog entries, reminder categories and actions → evaluate capabilities → build the access-controlled
  context → `start(ctx)` under a wall-time watchdog of 5 s (`startTimeout`, [`PluginHost.kt`][ph]).
- **Isolation:** each plugin runs on its own serial dispatcher under a supervisor job, so plugin code is
  single-threaded and cannot block core threads. An uncaught exception marks the plugin `FAILED`, cancels its scope and
  pending reminders, turns its widgets into "plugin failed" cards and emits `core.plugin.state_changed`; the app and
  the other plugins keep running.
- **Access control:** every facade call is checked — writes must target the plugin's own namespace and declared IDs,
  reads must match the data access patterns, raw streams need explicit scopes and are never granted to scripts.
  Violations throw `AccessDeniedException` (for scripts a `SaPermissionError`).
- **Default widgets** are added once per plugin and widget; a widget the user removed does not come back.

### Capabilities and permissions

Capabilities ([`Capability.kt`][cap]): `NOTIFICATIONS`, `ACTIVITY_RECOGNITION`, `BACKGROUND_SENSING`,
`IGNORE_BATTERY_OPTIMIZATIONS`, `SEND_ALERTS`, `FULL_SCREEN_ALERTS`, `NETWORK`, and the reserved
`HEALTH_CONNECT_HYDRATION`. Status: `GRANTED`, `DENIED`, `PERMANENTLY_DENIED`, `NOT_APPLICABLE`. `:core:permissions`
maps each capability to the Android permission or setting of the running API level (`PermissionLogic`, a pure function
that is unit-tested per API level) and refreshes the status on every resume, so returning from the system settings
updates plugins and UI. Live sensing runs as a foreground service of type `health`, which on Android 14 and later needs
`FOREGROUND_SERVICE_HEALTH` and the runtime permission `ACTIVITY_RECOGNITION`; without it the sedentary plugin shows
"needs permission" instead of crashing.

Script capabilities (`data.read:<pattern>`, `metrics.write`, `events.emit`, `notify`, `widgets`, `storage`) are
app-internal and separate from Android permissions; see `scripting.md`.

## ReminderEngine

### Requests

A plugin schedules a `ReminderRequest` ([`Reminders.kt`][rem]): a key (unique per plugin; the same key updates instead
of duplicating), a category declared in the manifest (one notification channel each), a priority (`LOW`, `NORMAL`,
`HIGH`, `CRITICAL`), a trigger (`Now` or `At(epochMs)`), title and body as `LocalizedText`, up to three actions
(`Snooze`, `Acknowledge`, `Invoke` a plugin action), `expiresAfter`, context extras for the outcome log and, for
`CRITICAL` reminders, an `EscalationPlan` (steps `RENOTIFY`, `FULL_SCREEN`, `CONTACT` after given delays). The client
also offers `cancel(key)` and `resolve(key, reason)` (the condition no longer applies, recorded as `auto_resolved`).

### Policy chain

Every due reminder passes the chain ([`Policies.kt`][pol]); the first decision other than *deliver* wins:

1. **Critical bypass:** `CRITICAL` skips every rule (it is still logged).
2. **Do not disturb:** inside any do-not-disturb window (each with its own weekdays; overlapping or adjoining windows
   form one quiet period) the reminder is deferred to the end of the quiet period, or suppressed if it would be stale
   by then. Reason `quiet_hours`.
3. **Minimum gap** between any two notifications (default 10 min) — defer, reason `min_gap`.
4. **Category rate** (default at most 4 per category per hour) — defer until a slot frees, reason `category_rate`.
5. **Adaptive slot:** a pass-through rule. Adaptive timing of drink reminders lives inside the hydration plugin, which
   hands its reminder over once it has decided (see `adaptive-timing.md`).

Defaults: `CoreDefaults.MIN_GAP`, `PER_CATEGORY_PER_HOUR`, `MERGE_WINDOW`, `DND_WINDOWS` ([`CoreDefaults.kt`][cd]); all
are settings.

### Merging, dedupe and staleness

- **Dedupe:** requests are keyed by plugin and key; a new request replaces the pending one or updates the visible
  notification.
- **Merge:** when a reminder is delivered, every other pending non-critical reminder of a different category due
  within the merge window (default 10 min) is pulled forward into the same notification, with a merge text if one
  plugin provides it for the combination, otherwise a generic "N reminders" text. Each member keeps its own outcome
  records. Buttons of a merged notification: the main action (the first `Invoke` of the first member that has one),
  then *Later* if every member has a snooze and *Ignore* if every member has an acknowledge; Later and Ignore answer
  every member with its own action.
- **Staleness:** a reminder that could not be shown within `expiresAfter` of its requested time (process death,
  deferral) is recorded as `expired` with reason `missed` instead of arriving late. Critical reminders are never
  dropped.

The engine behaves like an actor: state changes happen under one mutex and never while plugin code runs; a scheduler
loop waits with `clock.awaitUntil(nextDue)` or for a new request. Pending and shown reminders are written through to
the `PendingReminderStore`; after process death `restore()` reloads them and rebuilds the rate-limit history from the
`core.reminder.fired` events of the last hour.

```mermaid
stateDiagram-v2
  [*] --> SCHEDULED: schedule
  SCHEDULED --> SCHEDULED: same key / deferred
  SCHEDULED --> CANCELLED: cancel
  SCHEDULED --> SUPPRESSED: policy
  SCHEDULED --> SHOWN: due and delivered (alone or merged)
  SCHEDULED --> BLOCKED: notifications disabled
  SHOWN --> ACTION: button
  SHOWN --> DISMISSED: swiped away
  SHOWN --> EXPIRED: expiresAfter elapsed
  SHOWN --> AUTO_RESOLVED: plugin resolve
  SHOWN --> CANCELLED: plugin cancel
  SHOWN --> ESCALATED: escalation step (critical)
```

### Outcome records

Every transition is written as an L3 event `core.reminder.<outcome>` (`scheduled`, `deferred`, `suppressed`,
`cancelled`, `fired`, `shown`, `blocked`, `action`, `dismissed`, `expired`, `auto_resolved`, `escalated`) with a
context snapshot: posture and how long it has lasted, local time and weekday, screen and charging state, reminders in
the last hour, time since the last reminder, realm and the plugin's extras; terminal outcomes carry the latency since
`shown`. The schema is in `data-contract.md`. This log is the input of the compliance and response-rate KPIs and the
learning data of adaptive timing.

### Delivery

`AndroidNotificationPresenter` in `:core:platform` posts on one channel per reminder category plus core channels for
the service notification, the safety check, script reminders and test notifications. Buttons are broadcasts to
`ReminderActionReceiver` carrying realm, reminder ID and action ID; swiping away is the delete intent. When a broadcast
starts the process, the receiver waits up to 8 s of wall time for the LIVE session ([`ReminderActionReceiver.kt`][ara])
and forwards to `ReminderEngine.onUserAction`, which records the event, handles snooze and acknowledge and routes
`Invoke` actions to the owning plugin. Intents from a realm that is no longer active only cancel the notification.
Without notification permission the presenter reports `Blocked` and the engine records `blocked`.

In LIVE, timers are clock-based coroutines while the process runs; whenever the earliest due time changes, a WorkManager
one-time request is scheduled as an inexact fallback in case the process dies (no exact alarms). In REPLAY, everything
runs on the virtual clock and nothing is scheduled with WorkManager.

## Persistence

| Store | Technology | Realm | Content |
| --- | --- | --- | --- |
| `data-live.db` | Room | LIVE | events, state segments, metric points, pending reminders, plugin key-value data. The setting `retention_days` (default 90 days, `CoreDefaults.RETENTION_DAYS`, [`CoreDefaults.kt`][cd]) exists, but the current code does not yet delete older data |
| in-memory | `InMemoryRealmStorage` | REPLAY | the same ports, dropped when the replay stops |
| `config.db` | Room, schema version 3 ([`ConfigDatabase.kt`][cfg]) | shared | dashboard widgets and their pages, per-widget seeding marks, plugin enablement, scripts with granted capabilities, script logs |
| settings | DataStore Preferences | shared | core and plugin settings (`plugin.<owner>.<key>`), onboarding and sensing flags |
| `files/recordings/` | CSV + JSON sidecar | – | only while the user records |
| `files/protocols/`, `files/diagnostics/` | JSON | – | imported recording protocols; device check and long-run test results |
| APK assets | – | – | replay samples, index and scenarios, model files, recording protocols, example scripts |

Room schemas are exported to `core/database/schemas/`. `config.db` holds the user's own configuration, so its schema
changes come with migrations (versions 1 → 2 → 3, tested by `ConfigMigrationTest`).

## Threading

| Work | Where |
| --- | --- |
| UI, lifecycle callbacks, receivers | main thread; receivers hand off with `goAsync()` |
| Sensor callbacks | a dedicated `HandlerThread`; samples are copied into primitive arrays |
| Sensing pipeline (resample → smooth) | a serial dispatcher (`Default.limitedParallelism(1)`, [`AppDispatchers.kt`][ad]) |
| DataHub | LIVE: Room suspend DAOs; REPLAY: in-memory, on the caller's thread |
| Each plugin | LIVE: its own serial dispatcher; REPLAY: the session's serial dispatcher |
| ReminderEngine | the session scope; all state changes under one mutex |
| Scripts | one dedicated thread named `js` for every QuickJS runtime (QuickJS runtimes are not thread-safe) |
| Replay driver | the pipeline dispatcher, paced by `WallTimeSource` |
| Fallback work | WorkManager `CoroutineWorker`, LIVE only |

In the REPLAY realm the session's dispatchers are `TrackedDispatchers` in serialised mode: everything except the
pipeline and QuickJS runs on one serial dispatcher that counts its in-flight tasks, and `awaitQuiescence()` waits until
none is left. This makes the demo-history pre-roll and unpaced replays deterministic.

## Built-in plugins

| Plugin | Input | What it does | Details |
| --- | --- | --- | --- |
| `sedentary` | `core.activity.posture` | sedentary bouts (`sedentary.bout`), break detection, the stand-up reminder inside work hours, auto-resolution when the user gets up | `data-contract.md` |
| `hydration` | `hydration.intake`, `core.activity.steps`, posture and screen | daily goal and completion, Standard and Smart reminder timing in rounds, adaptive timing | `data-contract.md`, `adaptive-timing.md` |
| `activity` | `core.activity.steps`, `core.sensing.status` | walking or still, activity index, recent steps, walking time; event-driven through `pointFlow` | `data-contract.md` |
| `safety` | `core.liveness.*`, `core.activity.placement` | learns the routine and asks "Are you OK?" after an unusual silence, then escalates | `safety-check.md` |
| `export` | `ExportReader` only | sends bucketed aggregates over MQTT | `iot-platform.md`, `privacy.md` |

[mg]: ../build-logic/src/main/kotlin/com/yusuaois/stillalive/buildlogic/guards/ModuleGraphRules.kt
[fa]: ../build-logic/src/main/kotlin/com/yusuaois/stillalive/buildlogic/guards/ForbiddenApis.kt
[rcp]: ../build-logic/src/main/kotlin/com/yusuaois/stillalive/buildlogic/RootConventionPlugin.kt
[pe]: ../build-logic/src/main/kotlin/com/yusuaois/stillalive/buildlogic/ProjectExtensions.kt
[rs]: ../core/runtime/src/main/kotlin/com/yusuaois/stillalive/core/runtime/RuntimeSession.kt
[realm]: ../core/runtime/src/main/kotlin/com/yusuaois/stillalive/core/runtime/Realm.kt
[sb]: ../core/runtime/src/main/kotlin/com/yusuaois/stillalive/core/runtime/SensingBridge.kt
[cc]: ../core/runtime/src/main/kotlin/com/yusuaois/stillalive/core/runtime/CoreCatalog.kt
[cd]: ../core/runtime/src/main/kotlin/com/yusuaois/stillalive/core/runtime/CoreDefaults.kt
[clock]: ../core/model/src/main/kotlin/com/yusuaois/stillalive/core/model/time/Clock.kt
[cap]: ../core/model/src/main/kotlin/com/yusuaois/stillalive/core/model/capability/Capability.kt
[sc]: ../core/common/src/main/kotlin/com/yusuaois/stillalive/core/common/time/SystemClock.kt
[vc]: ../core/common/src/main/kotlin/com/yusuaois/stillalive/core/common/time/VirtualClock.kt
[ad]: ../core/common/src/main/kotlin/com/yusuaois/stillalive/core/common/AppDispatchers.kt
[rd]: ../core/sensing/src/main/kotlin/com/yusuaois/stillalive/core/sensing/replay/ReplayDriver.kt
[res]: ../core/sensing/src/main/kotlin/com/yusuaois/stillalive/core/sensing/resample/Resampler.kt
[dh]: ../core/datahub/src/main/kotlin/com/yusuaois/stillalive/core/datahub/DataHub.kt
[pol]: ../core/notify/src/main/kotlin/com/yusuaois/stillalive/core/notify/Policies.kt
[pl]: ../core/plugin-api/src/main/kotlin/com/yusuaois/stillalive/core/pluginapi/Plugin.kt
[rem]: ../core/plugin-api/src/main/kotlin/com/yusuaois/stillalive/core/pluginapi/Reminders.kt
[ph]: ../core/plugin-host/src/main/kotlin/com/yusuaois/stillalive/core/pluginhost/PluginHost.kt
[ara]: ../core/platform/src/main/kotlin/com/yusuaois/stillalive/core/platform/notify/ReminderActionReceiver.kt
[cfg]: ../core/database/src/main/kotlin/com/yusuaois/stillalive/core/database/ConfigDatabase.kt
