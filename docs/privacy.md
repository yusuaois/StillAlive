# Privacy

StillAlive works with continuous motion data from a phone worn on the body — data that reveal a person's daily
routine. The design keeps them on the phone: everything is computed on the device, raw sensor data stay in memory,
nothing is backed up to a cloud, and the only network feature, the company dashboard export, sends aggregates that a
guard in the plugin host restricts by construction. On the platform side, groups smaller than five are never shown,
and noise can optionally be added (differential privacy).

| Principle | Where it is enforced |
| --- | --- |
| On-device processing | activity recognition, metrics and reminders run in the app; no cloud service |
| Raw data in memory only | DataHub streams (privacy class `RAW`); files only in recording mode |
| No cloud backup or device transfer | [`AndroidManifest.xml`][manifest], [`backup_rules.xml`][backup], [`data_extraction_rules.xml`][extract] |
| Aggregates only leave the phone | [`HubExportReader`][reader], `ExportPolicy` per metric, [`ExportGuardTest`][guardtest] |
| No group smaller than k = 5 | [`iot/bgm.py`][bgm] `aggregate`, [`iot/aggregator.py`][agg] |
| Optional Laplace noise | [`iot/bgm.py`][bgm] `laplace`, `mean` |
| Least privilege | capabilities declared per plugin; missing optional ones degrade, not crash |

## On-device processing

The activity model (a JSON file in `app/src/main/assets/models/`), feature extraction, step counting, all metrics,
the reminder engine, the adaptive timing and the safety check's routine all run on the phone (see `architecture.md`
and `activity-recognition.md`). The app declares `INTERNET` only for the export ([`AndroidManifest.xml`][manifest]),
and the exporter opens no connection while its switch is off or not set up; the switch is off by default
(`ExportDefaults.ENABLED = false` in [`ExportConfig.kt`][exportcfg]).

## Data classes

Data fall into three classes (`PrivacyClass` in
[`Metrics.kt`](../core/model/src/main/kotlin/com/yusuaois/stillalive/core/model/data/Metrics.kt)). Every stream
descriptor carries its class; for a metric, its `ExportPolicy` decides whether it is exportable:

| Class | Storage | Leaves the device? | Examples |
| --- | --- | --- | --- |
| `RAW` | memory only; files only in recording mode | never | accelerometer and gyroscope frames, step-counter samples, window features, class probabilities |
| `PERSONAL` | app-private database | never | states, events, metrics |
| `EXPORTABLE` | app-private database | only as an aggregate, if the metric's `ExportPolicy` allows it | the seven bucketed metrics and the safety alert listed below |

The raw streams (`core.sensor.acc`, `core.sensor.gyro`, `core.sensor.steps`, `core.window.features`,
`core.activity.probabilities` in [`CoreCatalog.kt`](../core/runtime/src/main/kotlin/com/yusuaois/stillalive/core/runtime/CoreCatalog.kt))
are hot flows inside the DataHub (`DataHub.publish` only emits to an in-memory `SharedFlow`); they are not written to
the database. User scripts cannot subscribe to a `RAW`
stream at all (`GuardedContext.data.stream` throws `AccessDeniedException` for scripts,
[`GuardedContext.kt`](../core/plugin-host/src/main/kotlin/com/yusuaois/stillalive/core/pluginhost/GuardedContext.kt)).

### Recording mode

Raw sensor data are written to a file only while the user has started a recording
([`RecordingManager.kt`](../core/platform/src/main/kotlin/com/yusuaois/stillalive/core/platform/recording/RecordingManager.kt)):
a CSV of the 50 Hz frames with labels and context signals plus a JSON sidecar, in app-private storage
(`files/recordings/`), invisible to other apps and deleted on uninstall. While it runs, the ongoing notification says
*Recording sensor data*. Recordings leave the phone only when the user shares them (the `FileProvider` exposes only
`recordings/` and `diagnostics/`, [`recording_paths.xml`](../core/platform/src/main/res/xml/recording_paths.xml)) or
copies them with the debug-build tool `tools/device/pull_recordings.py`. The format is described in
`data-contract.md` and `data-pipeline.md`.

## No cloud backup

The manifest sets `android:allowBackup="false"` and both rule files exclude every domain (`root`, `file`, `database`,
`sharedpref`, `external`): [`backup_rules.xml`][backup] for Android 11 and older, [`data_extraction_rules.xml`][extract]
for cloud backup **and** device-to-device transfer on Android 12+. Activity history, settings, recordings and the
export cursor therefore never reach a backup service, and a new phone starts empty.

## Aggregates-only export

The company dashboard export is a plugin of kind `EXPORTER` ([`feature/export`](../feature/export/src/main/kotlin/com/yusuaois/stillalive/feature/export/)).
It is deliberately unable to read more than aggregates:

- **It gets no data scopes.** The plugin host refuses an exporter manifest that declares data scopes or exportable
  metrics of its own (`validate` in
  [`PluginHost.kt`](../core/plugin-host/src/main/kotlin/com/yusuaois/stillalive/core/pluginhost/PluginHost.kt)).
  Its only data access is an `ExportReader`; every other plugin gets `NoExportReader`.
- **The reader returns aggregates only** ([`HubExportReader.kt`][reader]): only metrics whose descriptor has
  `ExportPolicy.allowed`, only with the metric's default aggregation, only over buckets that start and end on whole
  minutes and are at least one minute long (`ExportReader.MIN_BUCKET_MS = 60_000`). Streams, states, events and single
  values are out of reach. Alerts (period `CHANGE`) are read as their latest value only.
- **Scripts cannot add exportable metrics.** A script that defines a metric with an export policy is refused.
- **Tests pin it.** [`ExportGuardTest`][guardtest] checks all three rules;
  [`DataContractTest`](../app/src/test/kotlin/com/yusuaois/stillalive/DataContractTest.kt) pins the list of exported
  keys.

What is sent, per closed time bucket (15 min by default, `ExportDefaults.BUCKET_MINUTES`), is listed in
`iot-platform.md`: steps, walking minutes, sedentary minutes, intake in ml, reminder rounds, answered rounds and the
day's goal completion so far. **Never sent:** raw sensor data, posture or activity states, events (single drinks,
reminders), names. The client attributes contain the department and technical fields only (`attributes` in
[`ExportMessages.kt`](../feature/export/src/main/kotlin/com/yusuaois/stillalive/feature/export/ExportMessages.kt)).
The phone is identified by a device code such as `P1` through its access token, not by the person's name.

**No second copy on the phone.** The exporter stores only a cursor (the end of the last acknowledged bucket). Buckets
after it are recomputed from local data when the connection is back, at most 7 days and at most 60 buckets per message
(`MAX_BACKLOG`, `MAX_BUCKETS_PER_MESSAGE` in [`ExportConfig.kt`][exportcfg]). Switching the export off clears cursor
and queue. A replay sends only to the demo device's token, so simulated data never land on the user's own device.

**The safety alarm needs its own consent.** The metric `safety.alert_since` (the time of the last sign of life while
the emergency contact is being notified) is exportable only on change, and the safety plugin writes it only while the
setting *Also alert on the service platform* is on — off by default and separate from the export switch, because
health totals for a company and an emergency alarm for the service operator serve different purposes. The export page
shows this condition next to the key (`ExportPolicy.condition`). See `safety-check.md`.

## On the platform: k = 5 and optional differential privacy

The phone sends per-device buckets to the service operator's ThingsBoard tenant. The company never sees a device: only
the department assets and the workplace health dashboard are assigned to the company's customer account (see
`iot-platform.md`). Department values are formed by [`iot/aggregator.py`][agg] with the pure function `aggregate` in
[`iot/bgm.py`][bgm].

### Minimum group size

A phone takes part in a period (hour or local day) if it sent at least one bucket in it. With fewer than
`minGroupSize = 5` participants ([`iot/config.json`](../iot/config.json)) the period gets only `Participants = 0` and
`Locked = 1`; values written earlier for that period are deleted, and today's table shows "Fewer than 5 participants –
no data shown" (`NOTICE` in [`iot/bgm.py`][bgm]). The response rate and the goal completion additionally need at
least k participants that have such a value. The alarm input of a locked department is −1, so no alarm can reveal a
value either.

### Laplace noise (optional)

`dpEpsilon` in [`iot/config.json`](../iot/config.json) is `null` by default (off). With a value ε, each published
per-person mean is clipped and noised ([`iot/bgm.py`][bgm]):

```python
def laplace(rng: random.Random, scale: float) -> float:
    u = rng.random() - 0.5
    return -scale * math.copysign(1, u) * math.log(1 - 2 * abs(u))

def mean(values: list[float], bound: float) -> float:
    clipped = [min(max(v, 0.0), bound) for v in values] if epsilon else values
    m = sum(clipped) / len(clipped)
    if epsilon:
        m = max(0.0, m + laplace(rng, bound / (len(clipped) * epsilon)))
    return m
```

- **Sensitivity.** After clipping each person's contribution to `[0, bound]`, changing one person changes the mean of
  n values by at most `bound / n`; Laplace noise of scale `bound / (n · ε)` makes that mean ε-differentially private.
- **Bounds** (`BOUNDS` in [`iot/bgm.py`][bgm]):

  | Period | steps | walkingMin | sedentaryMin | intakeMl | goalCompletion | responseRate |
  | --- | --- | --- | --- | --- | --- | --- |
  | hour | 8000 | 60 | 60 | 1500 | — | 1.0 (the day's bound) |
  | day | 40000 | 600 | 1000 | 5000 | 2.0 | 1.0 |

- **Seeded noise.** The random generator is seeded from the department, the period start, the period kind, the number
  of participants and the participants' bucket counts (`_rng("dp", noise_key, start, period, n, …)`). The aggregator
  recomputes every period every 15 s; fresh noise each time would let an observer average it away, so the same data
  always get the same noise.
- **What is not noised:** the participant count and the share of participants who reached their drinking goal
  (`dGoalReachedShare`). The alarm input `alarmSedentaryMin` is the published daily sedentary mean, so it is noised
  when ε is set.
- **Budget.** ε applies to each published mean separately; the code does not add up a privacy budget across the keys,
  the hourly and daily series and the days of a department.

`iot/tests/test_bgm.py` covers the lock below k and the reproducible noise.

## Data minimisation

- **Collected:** accelerometer, gyroscope and the step counter at 50 Hz in memory; device states the app derives
  (screen, charging, battery, call, media and headset *changes* — not what is played or who calls); drinks the user
  logs; reminder outcomes.
- **Not collected:** location, audio, camera, contacts other than the one emergency number the user enters, app usage,
  anything typed.
- **The emergency SMS** contains only the time of the last sign of life — no location, no health data.
- **Exported:** seven bucketed aggregates and, with separate consent, one alarm timestamp; the department as an
  attribute; no name.
- **Shown to the company:** department means of at least five people.

## Capabilities and permissions

Plugins declare the capabilities they need; the host maps them to Android permissions or settings
([`Capability.kt`](../core/model/src/main/kotlin/com/yusuaois/stillalive/core/model/capability/Capability.kt),
[`PermissionLogic.kt`](../core/permissions/src/main/kotlin/com/yusuaois/stillalive/core/permissions/PermissionLogic.kt)).
A missing required capability leaves the plugin in `NEEDS_PERMISSION` (not started), a missing optional one in
`DEGRADED`; nothing crashes.

| Capability | Android | Used by | Without it |
| --- | --- | --- | --- |
| `NOTIFICATIONS` | `POST_NOTIFICATIONS` (API 33+) | safety (required), hydration and sedentary (optional) | safety check not started; reminders not shown |
| `ACTIVITY_RECOGNITION`, `BACKGROUND_SENSING` | `ACTIVITY_RECOGNITION`; foreground service type `health` (`FOREGROUND_SERVICE_HEALTH`) | the live sensor source and onboarding; sedentary declares `BACKGROUND_SENSING` (optional) | live sensing unavailable on API 34+ |
| `IGNORE_BATTERY_OPTIMIZATIONS` | system settings screen | settings page (optional) | the system may stop background sensing |
| `SEND_ALERTS` | `SEND_SMS` | safety (optional) | the contact text is shown on the phone instead of sent |
| `FULL_SCREEN_ALERTS` | `USE_FULL_SCREEN_INTENT` (user grant on API 34+) | safety (optional) | the alarm is a loud heads-up notification |
| `NETWORK` | `INTERNET` (install time) | export (required) | — |

No permission is used for calls, media or headsets: they are read from the `AudioManager` (see `safety-check.md`).
Scripts have their own app-internal capabilities, confirmed by the user, and none of them gives network access (see
`scripting.md`).

## The raw recordings

To adapt the activity model from the waist to the trouser pocket and to evaluate it, two participants recorded
themselves with the app's recording mode: **P1 (the author)** with a OnePlus 15 and **P2 (a volunteer)** with a Xiaomi
22041211AC — one guided pocket protocol and one desk protocol each (see `data-pipeline.md` and `evaluation.md`). The
files contain the 50 Hz accelerometer and gyroscope signal, the step counter, the activity and phone-location labels,
context signals (screen, charging, whether media played, proximity, light) and session metadata (person code, pocket
side, phone orientation, trousers, chair, desk). People are identified by their code only.

**They are not published.** A continuous motion signal of a person's body is personal data that can reveal habits and
health and can re-identify a person. Before recording, the participants gave written consent to its use for training
and evaluating the model, with aggregated results made public; afterwards both also agreed to the publication of the
signal plots in [`analysis/time_series.ipynb`](../analysis/time_series.ipynb). The recordings themselves stay on the
phones and the development machine under `data/raw/`, which git ignores. What the repository contains instead:

- reports with aggregates only (counts, accuracies, per-person summaries by code), such as
  [pocket_eval_v1.md](../ml/reports/pocket_eval_v1.md), [activity_v2.md](../ml/reports/activity_v2.md) and
  [off_body.md](../ml/reports/off_body.md);
- the trained model parameters (`app/src/main/assets/models/activity_v2.json`), which were fitted with these recordings
  but contain no individual samples;
- the signal plots of the time-series notebook, with the participants' later consent (the notebook needs the raw
  recordings to re-run; they are not included);
- golden vectors and replay assets built from the public UCI HAR dataset and from synthetic signals, not from the
  recordings.

## Limits

- **The department is entered on the phone.** In this implementation the employee types the department in the export
  settings and the phone sends it as an attribute. A real deployment must let the company assign it when it enrols a
  phone (for example one provisioning key per department), otherwise one person could move into or out of a small
  department and undermine the minimum group size.
- **The operator sees per-device buckets.** The service operator's tenant stores each phone's aggregates; the guarantee
  towards the company rests on ThingsBoard's customer isolation and on the aggregator.
- **No TLS on the local network.** The development set-up uses plain MQTT on port 1883; a deployment must use MQTTS
  (see `iot-platform.md`).
- **Differential privacy is off by default** and, when on, is applied per published mean without a total budget.

[manifest]: ../app/src/main/AndroidManifest.xml
[backup]: ../app/src/main/res/xml/backup_rules.xml
[extract]: ../app/src/main/res/xml/data_extraction_rules.xml
[reader]: ../core/plugin-host/src/main/kotlin/com/yusuaois/stillalive/core/pluginhost/HubExportReader.kt
[guardtest]: ../core/plugin-host/src/test/kotlin/com/yusuaois/stillalive/core/pluginhost/ExportGuardTest.kt
[exportcfg]: ../feature/export/src/main/kotlin/com/yusuaois/stillalive/feature/export/ExportConfig.kt
[bgm]: ../iot/bgm.py
[agg]: ../iot/aggregator.py
