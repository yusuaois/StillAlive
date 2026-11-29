# Data pipeline

How motion data get from a sensor (or a dataset) to a window of features that the recognizer can classify, and how
the training and evaluation data were collected. The recognizer itself is described in
[`activity-recognition.md`](activity-recognition.md), the results in [`evaluation.md`](evaluation.md), stream and file
identifiers in [`data-contract.md`](data-contract.md), and what is stored where in [`privacy.md`](privacy.md).

```mermaid
flowchart LR
    A["Raw signals<br/>accelerometer, gyroscope<br/>(phone or UCI HAR)"] --> B["Resampling<br/>linear, 50 Hz grid"]
    B --> C["Windows<br/>128 frames = 2.56 s<br/>hop 64 (50 %)"]
    C --> D["Features<br/>spec v1 or v2"]
    D --> E["Model<br/>logistic regression"]
    E --> F["Smoothing<br/>HMM + hysteresis"]
    F --> G["Recognizer<br/>class, posture, placement"]
    P["Proximity, screen, media"] --> G
```

The same chain runs in Python (training and evaluation, `ml/stillalive_ml/`) and in Kotlin (on the phone,
`core/sensing` and `core/ml`); both are kept identical by golden-vector tests
([`activity-recognition.md`](activity-recognition.md#pythonkotlin-parity)).

## 1. Data sources

### 1.1 UCI HAR (public dataset)

Human Activity Recognition Using Smartphones (Anguita et al., ESANN 2013), described in
[`data/README.md`](../data/README.md); the raw files are not committed.

| Property | Value | Source |
| --- | --- | --- |
| People | 30, phone (Samsung Galaxy S II) worn on the **waist** | [`data/README.md`](../data/README.md), [`uci.py`][uci] |
| Sampling | accelerometer and gyroscope at 50 Hz | [`data/README.md`](../data/README.md) |
| Classes | WALKING, WALKING_UPSTAIRS, WALKING_DOWNSTAIRS, SITTING, STANDING, LAYING (renamed `LYING`) | [`uci.py`][uci] |
| Split | train 21 people / 7352 windows, test 9 unseen people / 2947 windows | [`activity_v1.md`](../ml/reports/activity_v1.md) |
| Windows | 128 samples (2.56 s), 50 % overlap | [`data/README.md`](../data/README.md) |

**Units.** [`uci.py`][uci] reads the raw inertial signals, not the 561 precomputed features (those cannot be
reproduced exactly on a phone). `total_acc_*` is given in g and is multiplied by 9.80665 to get m/s² including
gravity; `body_gyro_*` is already rad/s. The dataset used the Android device frame, so no axes are remapped.

**Stitching.** Consecutive windows of one person overlap by 64 samples. In 9,442 of the 10,297 consecutive pairs the
overlap is identical, so the windows can be joined back into continuous signals: 857 segments (train 600, test 257),
each with one label and 4–38 s long ([`data/README.md`](../data/README.md)).
[`build_replay_assets.py`][replay-build] never assumes the overlap: it joins window *i* to window *i − 1* only if the
person and label match and the 64 overlapping samples are equal, then cuts every stitched segment back into windows
and checks that it reproduces the original windows exactly.

UCI HAR has no transitions, no "phone on a desk" and no trouser pocket, and its licence prohibits commercial use
([`data/README.md`](../data/README.md)). It is used for the motion part of the models, as a benchmark, and for the
replays.

### 1.2 Own recordings

Two participants, **P1 (the author)** and **P2 (a volunteer)**, each recorded only themselves, one pocket protocol and
one desk protocol each ([`pocket_eval_v1.md`](../ml/reports/pocket_eval_v1.md)):

| Recording | Person | Phone | Protocol | Pocket | Orientation | Trousers | Minutes | Windows | Labelled |
| --- | --- | --- | --- | --- | --- | --- | ---: | ---: | ---: |
| rec-20261124-125318 | P1 | OnePlus 15 (PLK110) | pocket | right | `THIGH_DOWN` | jeans | 45.3 | 2088 | 1333 |
| rec-20261124-134106 | P1 | OnePlus 15 (PLK110) | desk | – | – | jeans | 20.9 | 923 | 781 |
| rec-20261124-131643 | P2 | Xiaomi 22041211AC | pocket | left | `THIGH_UP` | sweatpants | 38.1 | 1787 | 1355 |
| rec-20261124-141458 | P2 | Xiaomi 22041211AC | desk | – | – | sweatpants | 20.5 | 962 | 797 |

Orientation is `<screen facing>_<phone top>`: both participants carried the phone in the front trouser pocket with
the screen towards the thigh, P1 top down, P2 top up.

**Collection rules.**

- People are identified only by a code (`P1`, `P2`) entered in the app before each recording; names never appear in a
  file, file name, note or report.
- Recorded: accelerometer and gyroscope (resampled to 50 Hz), the hardware step counter, the labels, context signals
  (screen on/unlocked and for how long, charging, *whether* media is playing, proximity, ambient light, two
  reference-only vendor detectors) and session metadata (code, pocket side, orientation, trousers, chair, desk, a
  free note). Not recorded: location, audio, camera, contacts, app usage, *what* is played, anything typed.
- Written consent is required before the first recording. It states what is recorded, that the data stay on the
  participant's phone and the maintainer's computer, are never committed or shared, that only aggregates appear in
  reports, and that the participant can withdraw at any time, after which every recording with their code is deleted.
  The signed copies are kept outside the repository. After the recordings, both participants also agreed to the
  publication of the signal plots in [`analysis/time_series.ipynb`](../analysis/time_series.ipynb).
- **On the phone** recordings are in app-private storage (`files/recordings/`), invisible to other apps and deleted
  with the app. **Transfer** over USB or wireless adb with [`tools/device/pull_recordings.py`][pull] (uses `run-as`,
  so it needs a debug build but no root; `--delete` removes the files from the phone after a verified copy), not
  through the share sheet to cloud services or messengers. **On the computer** they live only in `data/raw/own/`,
  which git ignores. **Withdrawal:** delete every recording whose sidecar has the person's code.
- The raw recordings are not published. [`ml/reports/`](../ml/reports/) contains aggregates per person code only;
  the only plots of the recorded signals are those in the time-series notebook.

## 2. Acquisition on the phone

### 2.1 Sensor sources

[`AndroidSensorSource`][android-source] registers:

| Sensor | Role | Registration |
| --- | --- | --- |
| `TYPE_ACCELEROMETER` | required | 20 000 µs period, up to 10 s hardware FIFO batching |
| `TYPE_GYROSCOPE` | optional; without it the `acc_only` model variants are used | same as the accelerometer |
| `TYPE_STEP_COUNTER`, `TYPE_STEP_DETECTOR` | optional; need `ACTIVITY_RECOGNITION` on API 29+ | `SENSOR_DELAY_NORMAL` |
| `TYPE_PROXIMITY` | where the phone is (`NEAR` / `FAR`, on change; no permission) | `SENSOR_DELAY_NORMAL` |

plus screen, charging, battery, call, media and headset state from broadcasts and `AudioManager`
([`SensorSource.kt`][sensor-source]). The listener runs on its own `HandlerThread` and only copies samples into
columnar batches of 25 samples (0.5 s). Missing channels are reported as degraded (`no_sensor`, `permission_denied`)
instead of failing.

**Timestamps.** `SensorEvent.timestamp` is on the `elapsedRealtimeNanos` base. A `TimeAnchor` pairs it with epoch
time from the injected clock (`epoch = epochMs + (tNanos − elapsedNanos) / 1e6`); resampling works on the monotonic
base, so a wall-clock change cannot distort the signal.

### 2.2 Checking a phone

The in-app device check ([`DeviceCheck.kt`][device-check], statistics from [`SamplingAnalysis.kt`][sampling])
registers the sensors like the live source for 60 s and reports the actual rate, the interval distribution, gaps
(> 3 × the median interval), non-increasing timestamps and the delivery delay, together with whether each motion
sensor is a wake-up sensor and its FIFO size.

- Phones deliver at their own rate rather than exactly the requested 50 Hz; the resampler interpolates onto the 20 ms
  grid, so the windows are unaffected.
- Many phones have only **non-wake-up** motion sensors. With the CPU suspended, samples queue in the sensor hub's FIFO
  and are lost once it is full; this is why live sensing holds a wake lock.

### 2.3 Wake lock

Because the motion sensors cannot wake the CPU, [`SensingService`][service] holds a partial wake lock
(`StillAlive:sensing`) while live sensing runs (a debug-page switch, on by default), during every recording and during
a replay. Without it, long still periods (exactly what the app measures) would show up as sensing gaps, and every
timer (reminders, protocol cues) would wait until something else woke the phone. The alternatives were weaker: a
wake-up accelerometer does not exist on many phones, and exact alarms are rate-limited in Doze.

A third-party app freezer was seen dropping the lock without telling the app (`isHeld` stayed true), so the service
renews it (release + acquire) every 30 s while it is wanted ([`SensingService.kt`][service], `RENEW_EVERY_TICKS`).
Freezers that freeze the whole process must whitelist the app; the debug page's long-run test
([`LongRunAnalysis.kt`][longrun]) reports interruptions, late heartbeats, the deep-sleep share and the battery drain
in %/h and mAh/h, with the lock on or off.

### 2.4 Steps

The hardware step counter is the preferred step source. A software detector ([`steps.py`][steps], Kotlin port
[`StepDetector.kt`][step-detector]) runs on the 50 Hz acceleration wherever acceleration arrives (also on the
emulator and in replays): magnitude minus a 1 s exponential baseline, a 5-sample mean, peaks above 1.0 m/s² at least
300 ms apart, and a run counts only from 4 regular steps (intervals ≤ 1 200 ms) on, so that a single bump (sitting
down, putting the phone down) is not a step. Its accuracy is in [`evaluation.md`](evaluation.md#step-detection).

## 3. Resampling

[`Resampler`][resampler] interpolates accelerometer and gyroscope samples linearly onto a 50 Hz grid at epoch
multiples of 20 ms. A grid point is emitted once both channels have samples on either side of it.

- A gap of more than 100 ms between two samples is never interpolated across; output restarts after it, and so does
  the windower (frames are no longer contiguous).
- If the gyroscope stops delivering for 2 s while the accelerometer continues, the resampler drops to acc-only frames.
- A gap of more than 5 s between frames ends the `core.sensing.status` segment ([`SensingBridge.kt`][bridge]), so
  time without data shows as "not sensing".

Replay frames are already on the 50 Hz grid and skip this step.

## 4. Windows

128 frames (2.56 s) with a hop of 64 (50 % overlap), identical to UCI HAR, so a model trained on UCI windows sees the
same input on the phone ([`Windower.kt`][windower], [`uci.py`][uci]). A window's timestamp is its end; a new window
comes every 1.28 s. A batch that does not continue exactly where the previous one ended restarts windowing.
[`recording.py`][recording] cuts recordings the same way and breaks continuity at any step between rows larger than
30 ms.

Because neighbouring windows overlap by 50 %, every evaluation splits by person or session, never by random windows
([`evaluation.md`](evaluation.md)).

## 5. Labelling by guided protocol

Own data are labelled by a **guided recording**: the app walks through a protocol
([`ProtocolRunner.kt`][protocol-runner], protocols in [`app/src/main/assets/protocols/`][protocols]) and the label of
every frame is the step's activity and phone location. The person does not tap labels. Cues come from the phone, so it
can stay in the pocket with the screen off: two vibration pulses and (optionally) a spoken instruction at each
change, one short pulse 10 s before a change, a long pulse when the phone has to be moved. Pause, redo, skip and stop
need a long press, so that a bump in the pocket does nothing.

- **Segments.** Every attempt at a step is a segment with a status: `COMPLETED` and `STOPPED` are used; `SKIPPED` and
  `ABORTED` (redo) are not ([`recording.py`][recording], `USABLE_STATUSES`).
- **Transitions.** Frames within 3 s of a label change are marked `label_transition = 1` and excluded from training
  and evaluation (`DEFAULT_TRANSITION_MS` in [`RecordingWriter.kt`][recording-writer]). Frames are held back 4 s before
  writing (`HOLDBACK_MS` in [`RecordingManager.kt`][recording-manager]), so that a change made by hand still marks the
  3 s before it.
- **Window labels.** A window gets a label only if every one of its frames carries the same label and none is in a
  transition or an unusable segment (`pure` policy of `to_windows`).

**Pocket protocol** ([`pocket_default.json`][pocket-protocol], 24 steps, about 40 min): sit on an office chair (5 min),
stand (3), walk (4), walk and count 100 steps, upstairs (1), downstairs (1), sit on a sofa (3), lie (2), six
sit–stand pairs of 20 s each, then with the phone on the desk: sit (3) and walk away (3), and with the phone in the
hand: sit (3) and walk counting 100 steps. The two stairs steps are optional.

**Desk protocol** ([`desk_scenarios.json`][desk-protocol], 7 steps, about 20 min): the phone lies or stands on the
desk throughout while the person types (3 min), sits still without touching the desk (3), uses the phone lying flat
(2), watches a video with the phone upright (3) and flat (2), and walks away twice, once with the screen off (3) and
once with the video still playing (2). Step conditions (`scenario`, `person`: `PRESENT`/`AWAY`, `screen`, `phonePose`)
are written into every segment; this protocol is what the off-body evaluation is built on.

**Calibration protocol** ([`CalibrationProtocol.kt`][calibration-protocol]): stand, sit, walk in the front pocket; it
writes no file (see [`activity-recognition.md`](activity-recognition.md#personal-calibration)).

## 6. Recording file format

Recording only runs while the user has started it. Each recording is a pair
`files/recordings/rec-<yyyyMMdd-HHmmss>.csv` + `.json` ([`data-contract.md`](data-contract.md) has every field).

**CSV (format 3)**, one row per 50 Hz frame:

| Columns | Content |
| --- | --- |
| `timestamp` | epoch ms of the grid point |
| `acc_x`, `acc_y`, `acc_z` | m/s² including gravity, device frame |
| `gyro_x`, `gyro_y`, `gyro_z` | rad/s, empty without a gyroscope |
| `step_counter` | last cumulative hardware counter value the app had received |
| `screen_on` | 0 / 1 |
| `label_activity`, `label_phone_location` | the person's activity (six classes) and `POCKET` / `DESK` / `HAND`; empty = unlabelled |
| `label_transition`, `segment` | within 3 s of a change; protocol segment number |
| `screen_unlocked`, `screen_on_ms`, `charging`, `media_active`, `proximity_cm`, `light_lux` | context signals |
| `vendor_pocket`, `hw_stationary` | reference only, not used by app logic |

The reader accepts the older formats 2 (first 13 columns) and 1 (first 11).

**Sidecar JSON** ([`RecordingSidecar.kt`][sidecar]), rewritten at every segment change so that a recording cut by
process death still describes itself: app version, device and sensor models, resampling and time base, metadata
(person code, pocket side, orientation, trousers, chair, desk, note), the complete protocol, every segment with
status, every label change, whether the protocol completed, the screen-off timeout, and the source of each context
column on this device.

## 7. Quality checks

| Where | Check |
| --- | --- |
| [`recording.py`][recording] `load_recording` | header is format 1, 2 or 3; acceleration never empty; `screen_on` and `label_transition` are 0/1; only known activity and location labels; timestamps strictly increasing without duplicates; every segment number exists in the sidecar; a segment without a status (process death) is read as `STOPPED` |
| [`recording.py`][recording] `to_windows` | no window spans a step of more than 30 ms; only pure, non-transition, usable-segment windows get labels |
| [`own.py`][own] | gyroscope gaps of at most 25 frames are filled by linear interpolation (the P1 desk recording has 0.1 % gyroscope gaps, [`off_body.md`](../ml/reports/off_body.md)); sessions are also evaluated without the gyroscope |
| [`SamplingAnalysis.kt`][sampling] | device check: actual rate, interval mean/std/percentiles, gaps (> 3 × median), non-increasing timestamps, delivery delay |
| [`LongRunAnalysis.kt`][longrun] | long-run test: interruptions of `core.sensing.status`, late heartbeats, process restarts, deep-sleep share, battery drain |
| [`StepLatencyAnalysis.kt`][step-latency] | device check: step counter update interval, first step to first update, delivery delay |
| Resampler, windower, `SensingBridge` | gaps > 100 ms restart windowing; gaps > 5 s end the sensing status |
| [`pocket_eval_v1.md`](../ml/reports/pocket_eval_v1.md) | labels agree with physics: median \|cos\| of the long axis to the vertical is P1 sitting 0.21, standing 0.97; P2 sitting 0.14, standing 0.98 |

[`fixtures.py`][fixtures] generates synthetic guided recordings in the same format so that the evaluation scripts can
be tested without real data; their numbers are meaningless by construction and are never used for training.

## 8. Replay assets

Replays let the app run whole days without a phone in a pocket (tests, development, the emulator).
[`build_replay_assets.py`][replay-build] stitches the UCI HAR **test** split only (9 people), so that the model, trained
on the train split, only ever sees unseen people in a replay:

- `samples.bin`: little-endian int16, six interleaved channels per frame; acc 0.001 m/s² and gyro 0.00025 rad/s per
  step ([`build_replay_assets.py`][replay-build], `SCALES`).
- `index.json`: 257 segments with person, activity, offset and length, 205 056 frames at 50 Hz
  ([`index.json`][replay-index]).
- Scenarios (`replay/scenarios/*.json`) list activities with durations; [`ScenarioComposer`][composer] fills each step
  by cycling through that person's segments of the class in a seeded order, with a 25-frame (0.5 s) linear crossfade
  at every join. [`ReplayDriver`][replay-driver] plays them on a virtual clock at 1×, 10×, 60×, 120× or unpaced.

Replays run model v1, because UCI data come from the waist, where the thigh angle of model v2 does not exist
([`activity-recognition.md`](activity-recognition.md)). The software step detector on these data is evaluated in
[`step_detection.md`](../ml/reports/step_detection.md).

[uci]: ../ml/stillalive_ml/uci.py
[recording]: ../ml/stillalive_ml/recording.py
[own]: ../ml/stillalive_ml/own.py
[steps]: ../ml/stillalive_ml/steps.py
[fixtures]: ../ml/stillalive_ml/fixtures.py
[replay-build]: ../tools/replay/build_replay_assets.py
[replay-index]: ../app/src/main/assets/replay/index.json
[pull]: ../tools/device/pull_recordings.py
[protocols]: ../app/src/main/assets/protocols/
[pocket-protocol]: ../app/src/main/assets/protocols/pocket_default.json
[desk-protocol]: ../app/src/main/assets/protocols/desk_scenarios.json
[android-source]: ../core/platform/src/main/kotlin/com/yusuaois/stillalive/core/platform/sensors/AndroidSensorSource.kt
[service]: ../core/platform/src/main/kotlin/com/yusuaois/stillalive/core/platform/service/SensingService.kt
[device-check]: ../core/platform/src/main/kotlin/com/yusuaois/stillalive/core/platform/diagnostics/DeviceCheck.kt
[recording-manager]: ../core/platform/src/main/kotlin/com/yusuaois/stillalive/core/platform/recording/RecordingManager.kt
[sensor-source]: ../core/sensing/src/main/kotlin/com/yusuaois/stillalive/core/sensing/source/SensorSource.kt
[resampler]: ../core/sensing/src/main/kotlin/com/yusuaois/stillalive/core/sensing/resample/Resampler.kt
[sampling]: ../core/sensing/src/main/kotlin/com/yusuaois/stillalive/core/sensing/diagnostics/SamplingAnalysis.kt
[longrun]: ../core/sensing/src/main/kotlin/com/yusuaois/stillalive/core/sensing/diagnostics/LongRunAnalysis.kt
[step-latency]: ../core/sensing/src/main/kotlin/com/yusuaois/stillalive/core/sensing/diagnostics/StepLatencyAnalysis.kt
[step-detector]: ../core/sensing/src/main/kotlin/com/yusuaois/stillalive/core/sensing/steps/StepDetector.kt
[protocol-runner]: ../core/sensing/src/main/kotlin/com/yusuaois/stillalive/core/sensing/recording/ProtocolRunner.kt
[recording-writer]: ../core/sensing/src/main/kotlin/com/yusuaois/stillalive/core/sensing/recording/RecordingWriter.kt
[sidecar]: ../core/sensing/src/main/kotlin/com/yusuaois/stillalive/core/sensing/recording/RecordingSidecar.kt
[calibration-protocol]: ../core/sensing/src/main/kotlin/com/yusuaois/stillalive/core/sensing/pipeline/CalibrationProtocol.kt
[composer]: ../core/sensing/src/main/kotlin/com/yusuaois/stillalive/core/sensing/replay/ScenarioComposer.kt
[replay-driver]: ../core/sensing/src/main/kotlin/com/yusuaois/stillalive/core/sensing/replay/ReplayDriver.kt
[windower]: ../core/ml/src/main/kotlin/com/yusuaois/stillalive/core/ml/window/Windower.kt
[bridge]: ../core/runtime/src/main/kotlin/com/yusuaois/stillalive/core/runtime/SensingBridge.kt
