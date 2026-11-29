# Scripting API

User scripts are small JavaScript modules that run inside the app. A script reads activity data, publishes its own
metrics and events, puts cards on the dashboard and sends reminders — each only with the **capabilities** the user
confirmed when saving it. A script is a plugin like the built-in services: it gets the same data through the same
`PluginContext`, its reminders pass the same ReminderEngine rules, and its cards use the same widget presets
(`architecture.md`).

- Type declarations for editor completion: [`scripting/stillalive.d.ts`](../scripting/stillalive.d.ts).
- Examples shipped with the app: [`app/src/main/assets/scripts/`](../app/src/main/assets/scripts/) —
  `focus_breaks.js`, `walking_minutes.js`, `weekly_trend.js`.
- Implementation: [`core/scripting`](../core/scripting/src/main/kotlin/com/yusuaois/stillalive/core/scripting/) —
  `ScriptManifest.kt` (manifest parser, capabilities, `ScriptLimits`), `ScriptSandbox.kt` (QuickJS runtime and the
  JavaScript prelude), `ScriptBridge.kt` (the Kotlin side of every `sa.*` call), `ScriptPlugin.kt` (triggers,
  failure handling), `ScriptChecker.kt` (the check before saving).
- Every ID a script can read is listed in `data-contract.md`; the app's **Data** page shows the live catalog and copies
  a metric's query JSON.

## Structure

```js
export const manifest = {
  id: "focus_breaks",                       // [a-z][a-z0-9_]{0,31}; the plugin ID becomes user.focus_breaks
  name: { en: "Focus breaks", de: "…", zh: "…" }, // a text or one text per language; English is required
  version: "1.0.0",                         // a short text, at most 16 characters
  description: "Optional",
  capabilities: ["data.read:sedentary.*", "metrics.write", "widgets", "notify"],
  triggers: [{ every: "10m" }, { event: "core.activity.posture_changed" }],
  metrics: [{ id: "score", name: "Focus score", unit: "1", aggregations: ["last", "avg"], default: "last" }],
};

export async function onTrigger(trigger) {
  const sitting = await sa.data.query({ metric: "sedentary.sitting_time", range: "today", agg: "sum" });
  await sa.metrics.push("score", Math.max(0, 100 - sitting.value / 360000));
}
```

- The file is an ES module. `manifest` and `onTrigger(trigger)` must be exported. The manifest is validated strictly:
  unknown fields are errors, and every problem is reported, not only the first.
- Top-level code runs once when the script starts. `onTrigger` may be `async`; invocations of one script never overlap.
- `manifest.metrics` entries: `id` (`[a-z][a-z0-9_]{0,47}`, the metric becomes `user.<script>.<id>`), optional `name`,
  `description`, `unit` (default `"1"`), `aggregations` (default all six), `default` (default `last` if allowed). Declaring
  metrics needs the capability `metrics.write`. A metric whose unit is `ms` or `s` is a duration, `epoch_ms` a
  timestamp, `ratio` a ratio, `count` or `steps` a counter, anything else a gauge.

### Saving and checking

Saving runs `ScriptChecker`: the module is loaded in a sandbox **without any capability** (every `sa.*` call is
refused), so syntax errors come with line numbers, the manifest is parsed and `onTrigger` must exist. If the check
passes and the capability list is new or changed, the app asks the user to confirm it; a script whose capabilities are
unchanged is saved directly. `manifest.id` cannot change after the first save, and an ID that another script already
uses is refused. The capabilities a script may use are the intersection of what its manifest asks for and what the
user confirmed.

## Capabilities

| Capability | Allows |
| --- | --- |
| `data.read:<pattern>` | reading metrics, states and events whose ID matches `<pattern>` — an exact ID (`core.activity.posture`) or a prefix ending in `.*` (`sedentary.*`). The script's own `user.<id>.*` data are always readable. Raw sensor streams are never available. |
| `metrics.write` | `sa.metrics.define`, `sa.metrics.push` (only `user.<id>.<name>`) |
| `events.emit` | `sa.events.emit` (only `user.<id>.<name>`) |
| `notify` | `sa.notify`, `sa.reminders.schedule`, `sa.reminders.cancel` |
| `widgets` | `sa.ui.widget`, `sa.ui.removeWidget` |
| `storage` | `sa.storage.get`, `sa.storage.set` |

A call without its capability throws `SaPermissionError` and is written to the script's log. Capabilities are checked
in the app (Kotlin, `ScriptBridge`) on every call and once more by the access-controlled `PluginContext`; the
JavaScript wrapper is only a convenience. Script capabilities are app-internal and have nothing to do with Android
permissions.

## Triggers

| Trigger | Runs | `trigger` argument |
| --- | --- | --- |
| `{ every: "10m" }` | once when the script starts, then at every multiple of the period counted from local midnight (`10m` → 09:00, 09:10, …); minimum `1m` | `{ type: "every", every: "10m", at, catchUp? }` — `catchUp: true` on the start-up run |
| `{ event: "core.activity.posture_changed", where?: {…} }` | for every matching event; a type ending in `.*` matches a prefix; `where` compares payload fields for equality; needs a `data.read` capability covering the type | `{ type: "event", at, event: { type, at, source, payload } }` |
| "Run now" on the script page, or a button of the script's `actions` card | on demand (the script's action `run`) | `{ type: "manual", at }` |

All times follow the **session clock**: during a replay at 60× a `10m` trigger fires every 10 virtual minutes, and a
script joins a replay after its demo-history pre-roll. While the app process lives (for example with live sensing in
its foreground service) triggers are exact. When the process is dead and live sensing is on, a WorkManager job restarts
it at most every 15 minutes (WorkManager's minimum,
[`ScriptWakeup.kt`](../core/platform/src/main/kotlin/com/yusuaois/stillalive/core/platform/work/ScriptWakeup.kt)); the
script then starts and its `every` triggers run once — missed periods are not replayed one by one.

## The `sa` object

All functions return promises; errors are thrown as `SaError` subclasses (see [Errors and limits](#errors-and-limits)).
Arguments and results cross the bridge as JSON.

### Data (`data.read`)

| Function | Returns |
| --- | --- |
| `sa.data.query(query)` | a series `{ metric, unit, agg, bucket, from, to, value, buckets: [{start, end, value}], summary, computedAt }` for a query `{ metric, range, offset?, bucket?, agg? }` (the query JSON of `data-contract.md`), e.g. `{ metric: "sedentary.sitting_time", range: "days:7", bucket: "day", agg: "sum" }`. Values are in the metric's canonical unit (durations in ms). |
| `sa.data.latest(metricId)` | the newest value: aggregation `last` over the last 30 days if the metric allows it, otherwise today's value with the metric's default aggregation; `null` without data |
| `sa.data.events({ type, where?, range?, limit? })` | the newest `limit` matching events (default 50, at most 200) as `{ type, at, source, payload }`, oldest first; `range` is a text range (default `today`) |
| `sa.data.posture()` | `{ posture, activity, confidence, since, sensing }`; needs read access to `core.activity.posture` (e.g. `data.read:core.activity.*`) |
| `sa.data.state(stateId)` | `{ value, since, confidence }` of any readable state, e.g. `sedentary.bout` |

Ranges: `today`, `yesterday`, `this_week`, `last:<duration>`, `days:<n>`, `{ from, to }`; buckets `minute`,
`half_hour`, `hour`, `day`; aggregations `sum`, `avg`, `min`, `max`, `last`, `count` as far as the metric allows.
Durations are `<integer><unit>` with `s`, `m`, `h`, `d`.

Examples of scopes:

| Scope | What it opens |
| --- | --- |
| `data.read:sedentary.*` | sitting, standing and active time, bouts, breaks, compliance |
| `data.read:hydration.*` | intake and its events, goal, completion rate `hydration.progress`, response rate `hydration.response_rate`, rounds and their events, the reason state, adaptive timing's `hydration.timing_decision` and `hydration.timing_outcome` |
| `data.read:activity.*` | `activity.motion`, `activity.intensity`, `activity.recent_steps`, `activity.walking_time` |
| `data.read:core.activity.*` | posture, class, placement, `core.activity.steps` |
| `data.read:core.liveness.*` | signs of life: `core.liveness.last_signal_at`, `core.liveness.signal` |
| `data.read:safety.*` | the safety check's state, threshold and events (the contact event holds no phone number) |
| `data.read:export.*` | the exporter's `export.status`, `export.backlog`, `export.batch_sent` — not the exported values |

```js
export const manifest = { id: "kpis", name: "KPIs", version: "1.0",
  capabilities: ["data.read:hydration.*", "data.read:activity.*"], triggers: [{ every: "1h" }] };
export async function onTrigger() {
  const rate = await sa.data.query({ metric: "hydration.response_rate", range: "yesterday" });
  const index = await sa.data.state("activity.intensity");
  console.log("response yesterday", rate.value, "activity", index.value);
}
```

Scripts cannot correct or delete events; only a plugin can change its own records.

### Metrics (`metrics.write`)

| Function | |
| --- | --- |
| `sa.metrics.define({ id, name?, description?, unit?, aggregations?, default? })` | declares `user.<script>.<id>` at run time (same fields as `manifest.metrics`); returns the full ID |
| `sa.metrics.push(id, value, at?)` | records a point for a declared metric; `value` must be a finite number, `at` (epoch ms) must not lie in the future |

Units: `ms`, `s`, `epoch_ms`, `ml`, `steps`, `count`, `ratio`, `1` (dimensionless, default), `m/s2`, `m/s3`, `rad/s`,
`rad`, `hz`. At most 16 metrics per script. A script metric's source is pushed points.

### Events (`events.emit`)

`sa.events.emit(name, payload?)` records `user.<script>.<name>` (`name` matches `[a-z][a-z0-9_]{0,47}`) with a JSON
object payload of at most 4 KB; at most 60 events per minute of session time.

### Dashboard (`widgets`)

`sa.ui.widget(spec)` adds or updates a card; `sa.ui.removeWidget(id)` removes it. `spec` is a `WidgetSpec`:
`{ id, preset, title, bindings, options?, span?, page? }`.

| Preset | Bindings | Options |
| --- | --- | --- |
| `status` | `value`: state | `showConfidence` |
| `kpi` | `value`: metric, no bucket | `unit`, `compareTo` (`yesterday`, `last_week`), `better` (`higher`, `lower`) |
| `progress` | `value`: metric; `goal`: metric or option | `unit`, `goal`, `better` |
| `line` | `series`: 1–3 bucketed metrics of one unit; `markers`: events (optional) | `unit`, `movingAverage`, `averageLine` |
| `bar` | `series`: one bucketed metric; `markers`: events (optional) | `unit`, `movingAverage`, `averageLine` |
| `timeline` | `value`: state | – |
| `countdown` | `target`: metric in `epoch_ms`, no bucket | – |
| `list` | `events` | – (edit and delete options are for plugins) |
| `actions` | – | `buttons`: `{ label, action: "run", args? }` |
| `day_summary` | `items`: metrics with range `today` | `day` |
| `table` | `columns`: metrics with bucket `day` | `averageLine` |
| `pivot` | `events` | `rows`, `columns`, `value` (payload field names) |

`page`: `home` (default), `activity`, `hydration`, `statistics`; `span`: 1 (half width) or 2 (full width). Bindings are
a query (metric), `{ state, range? }` (state) or `{ events, where?, range?, limit? }` (events). Validation is the same
as for built-in widgets (`WidgetValidation.kt` in `:core:model`): unknown presets, bindings, fields and options are
errors, as are unknown IDs, aggregations the metric does not allow and metrics of different units in one chart. An
invalid spec throws `SaValidationError` with every reason. A card may bind only data the script may read, and the
buttons of an `actions` card can only run the script (`action: "run"`). At most 8 cards per script; the user can remove
or reorder them like any other card. `stillalive.d.ts` does not declare the `pivot` preset and its options yet; the app
accepts them.

```js
await sa.ui.widget({
  id: "score", preset: "progress", title: { en: "Focus score" },
  bindings: { value: { metric: "user.focus_breaks.score", range: "today", agg: "last" } },
  options: { goal: 100, better: "higher" },
});

await sa.ui.widget({
  id: "timing", preset: "pivot", title: { en: "Answered per situation" }, page: "hydration",
  bindings: { events: { events: "hydration.timing_outcome", range: "days:28", limit: 2000 } },
  options: { rows: "situation", columns: "arm", value: "answered" },
});
```

### Notifications (`notify`)

| Function | |
| --- | --- |
| `sa.notify({ title, body?, key?, priority? })` | a notification now; returns its key |
| `sa.reminders.schedule({ title, body?, key?, priority?, at? \| in? })` | later: `at` (epoch ms) or `in` (a positive duration such as `"15m"`); returns its key |
| `sa.reminders.cancel(key)` | removes a scheduled or shown reminder |

Texts are strings or one text per language; `body` defaults to the script's name. Keys match `[a-z0-9_-]{1,64}`
(default `notify`); a new reminder with the same key replaces the previous one. Priorities `low`, `normal` (default),
`high` — scripts cannot send critical notifications. Every script reminder has one button (`ok`) and expires after
60 min on screen. Everything goes through the ReminderEngine: do-not-disturb windows, the minimum gap, the hourly cap
per category and merging apply, and outcomes are recorded like those of the built-in services. Category
`user.<script>.notify`, channel "Script notifications" (`core.script`).

### Storage (`storage`)

`sa.storage.get(key)` and `sa.storage.set(key, value)` keep JSON values (`null` deletes; keys of 1–64 characters) — at
most 64 KB per script in total, separate for live data and each replay.

### Other

`sa.log(...values)` and `console.log`, `info`, `debug`, `warn`, `error` write to the script's run log (the newest 500
entries are kept; one entry holds up to 2 000 characters). `sa.now()`, `Date.now()` and `new Date()` return the
**session time** (virtual during a replay).

## Errors and limits

| Error | When |
| --- | --- |
| `SaPermissionError` | missing capability, writing outside `user.<id>`, reading outside the `data.read` scopes, critical priority |
| `SaValidationError` | invalid arguments, unknown or undeclared metric, invalid widget spec, invalid key or ID |
| `SaLimitError` | 16 metrics, 8 cards, 60 events per minute, 64 KB storage, 4 KB event payload |
| `SaError` | base class of the above; also any other refused call |

| Limit | Value | On violation |
| --- | --- | --- |
| run time per evaluation (top-level code, one `onTrigger` call) | 2 s | the script is stopped and marked **failed** |
| memory | 16 MB heap, 512 KB stack | failed |
| source size | 64 KB | not saved or imported |

Values: `ScriptLimits` in [`ScriptManifest.kt`][sm]. A failed script keeps its cards and data; its page shows the
reason (with the line and the first lines of the stack), and **Restart** or saving a fixed version starts it again. An
uncaught exception in `onTrigger` or in top-level code also marks the script failed. Failures are classified by
exception type (timeout, out of memory, import denied, syntax error, thrown error), never by message text.

## Sandbox

- QuickJS through `quickjs-kt`, one runtime per script, all runtimes on one dedicated thread of the app (QuickJS
  runtimes are not thread-safe). A long-running script can delay other scripts, never the built-in services.
- No `import` (static or dynamic — the module loader rejects every name), no `require`, no `std`/`os` modules, no
  network, no files, no Android APIs. The only globals added are `sa`, `console`, `SaError` and its subclasses, and a
  `Date` bound to the session clock; they are frozen and cannot be redefined.
- Every `sa.*` call crosses one JSON bridge into the app, where capabilities, the namespace and the limits are checked
  ([`ScriptBridge.kt`][sb]). Refused calls are logged as warnings.

## Editing outside the app

Export a script on its page (the system file picker), edit it in any editor with
[`stillalive.d.ts`](../scripting/stillalive.d.ts) next to it (VS Code: `/// <reference path="stillalive.d.ts" />` at
the top), and import the file again on the Scripts page (**Import file**). An imported file opens in the editor; saving
it runs the same check and capability confirmation as any other save.

[sm]: ../core/scripting/src/main/kotlin/com/yusuaois/stillalive/core/scripting/ScriptManifest.kt
[sb]: ../core/scripting/src/main/kotlin/com/yusuaois/stillalive/core/scripting/ScriptBridge.kt
