# Development

How to build and test StillAlive, run it on the emulator, drive replays from the command line, start the local
ThingsBoard stack, and regenerate the committed artefacts (replay assets, model files, golden vectors, reports,
notebooks). Commands are run from the repository root; Windows uses `gradlew.bat` and `ml\.venv\Scripts\python`,
Linux and macOS use `./gradlew` and `ml/.venv/bin/python`. The module structure and the rules the build checks are
described in `architecture.md`.

## Requirements

| Tool | Version | Source |
| --- | --- | --- |
| JDK | 21 (`JAVA_HOME`); bytecode target 17 | [`ProjectExtensions.kt`][pe], `jvmTarget` in [`libs.versions.toml`][toml] |
| Gradle | 9.9.2, downloaded by the wrapper | [`gradle-wrapper.properties`](../gradle/wrapper/gradle-wrapper.properties) |
| Android Gradle Plugin, Kotlin | 9.5.2, 2.4.21 | [`libs.versions.toml`][toml] |
| Android SDK | compileSdk 37 (minor 2), targetSdk 36, minSdk 26; plus `platform-tools` and `emulator` | [`libs.versions.toml`][toml] |
| Python | 3.12, only for `ml/`, `tools/` and `iot/` — not needed to build the app | [`ml/requirements.txt`](../ml/requirements.txt) |

Set `ANDROID_HOME` or create `local.properties` with `sdk.dir=…`. Android Studio is optional; everything below works on
the command line. Gradle runs with up to 4 GB heap and the Kotlin daemon with 2 GB
([`gradle.properties`](../gradle.properties)); on a machine that also runs the emulator and ThingsBoard, stop those
before a full build.

## Build and test

```sh
gradlew.bat build test        # Windows
./gradlew build test          # Linux, macOS
```

This compiles every module and runs all JVM unit tests (Robolectric for the Android modules), Android lint, the unit
tests of `build-logic` and the two architecture guards:

- `verifyModuleGraph` — every project dependency must be allowed by `ModuleGraphRules` (a plugin sees only
  `:core:plugin-api`, `:core:model` and `:core:ui`; JVM modules never depend on Android modules; `:core:testing` only
  in tests). Report: `build/reports/module-graph/report.txt`.
- `verifyForbiddenApis` — no real-time API outside the clock implementations, no `NotificationManager` or
  `SensorManager` outside `:core:platform`, no locale-free date patterns, no untranslated built-in text. Report per
  module: `build/reports/forbidden-apis/report.txt`.

Both run as part of `check`; the rule tables are in `architecture.md`. Test JVMs are pinned to the locale `en-US`
([`ProjectExtensions.kt`][pe]), so results do not depend on the machine's language.

Tests worth knowing:

| Test | Module | What it checks |
| --- | --- | --- |
| `OfficeDayEndToEndTest` | `:app` | the *Office day* replay through the real pipeline, classifier, plugins and ReminderEngine, unpaced on a virtual clock: reminder times against the scenario plan, auto-resolutions, merges, the day's KPIs |
| `DemoHistoryTest` | `:app` | the demo-history pre-roll twice with the same seed: identical outcome log and KPIs |
| `DataContractTest`, `CoreCatalogContractTest` | `:app`, `:core:runtime` | every registered ID appears in backticks in `data-contract.md` (the file path is passed as the system property `stillalive.dataContract` by `app/build.gradle.kts` and `core/runtime/build.gradle.kts`) |
| `TranslationCompletenessTest` | `:app` | every string resource and every built-in `LocalizedText` exists in English, German and Chinese |
| golden tests (`GoldenParityV2Test` and the v1 parity test) | `:core:ml` | Kotlin features, probabilities and recognizer decisions equal the Python reference within the tolerance of the golden file |
| `StepDetectorTest` | `:core:sensing` | the software step detector against `steps_golden.json` |
| `AdaptiveTimingGoldenTest` | `:feature:hydration` | the Kotlin posterior of adaptive timing against `adaptive_timing_golden.json` |
| `ConfigMigrationTest` | `:core:database` | Room migrations of `config.db` |
| `SafetyEvaluationTest` | `:app` | writes the tables of [safety_check.md](../ml/reports/safety_check.md) to `app/build/reports/safety/safety_check.md` |

Run one test class: `gradlew.bat :app:testDebugUnitTest --tests "*OfficeDayEndToEndTest*"`; a JVM module:
`gradlew.bat :core:ml:test`. QuickJS sandbox tests run on the plain JVM with the native library of `quickjs-kt`.

### Python

```sh
python -m venv ml/.venv
ml/.venv/Scripts/python -m pip install -r ml/requirements.txt      # Windows
ml/.venv/bin/python -m pip install -r ml/requirements.txt          # Linux, macOS

ml/.venv/Scripts/python -m pytest                                  # Windows
ml/.venv/bin/python -m pytest                                      # Linux, macOS
```

[`pytest.ini`](../pytest.ini) collects `ml/tests`, `tools/replay/tests` and `iot/tests`. The tests that read the raw
UCI HAR data skip themselves when `data/raw/uci-har/` is missing; the recording reader and the evaluations are tested
on synthetic fixtures. The `iot/` scripts use only the standard library; any Python 3.11+ works for them.

## Emulator

The scripts and commands below assume an x86_64 AVD named `Pixel_9_API_36` (API 36, Google Play image). Create it
once:

```sh
sdkmanager "system-images;android-36;google_apis_playstore;x86_64" "emulator" "platform-tools"
avdmanager create avd -n Pixel_9_API_36 -k "system-images;android-36;google_apis_playstore;x86_64" -d pixel_9
emulator -avd Pixel_9_API_36 -no-boot-anim -no-audio
```

Wait until `adb -s emulator-5554 shell getprop sys.boot_completed` prints `1`. Address every adb command to one device
with `-s` (or `ANDROID_SERIAL`); `gradlew installDebug` installs on every connected device, so install the APK
explicitly:

```sh
gradlew.bat assembleDebug
adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 shell am start -n com.yusuaois.stillalive/.MainActivity
```

On the first start the onboarding asks for the notification and physical-activity permissions and offers live sensing
or the replay demo. Useful commands:

| Command | Purpose |
| --- | --- |
| `adb -s emulator-5554 logcat -s SA/app SA/runtime SA/sensors SA/demo` | app, runtime, sensor and demo logs |
| `adb -s emulator-5554 shell dumpsys activity services com.yusuaois.stillalive` | the foreground service and its type |
| `adb -s emulator-5554 emu sensor set acceleration 0:9.81:0` | tilt the virtual phone (live sensing) |
| `adb -s emulator-5554 emu sensor set proximity 0` | proximity near (`1` = far): exercises the pocket detection of recognition v2 |
| `adb -s emulator-5554 shell cmd locale set-app-locales com.yusuaois.stillalive --locales de` | app language (`zh-CN`, `en-US`; `--locales ''` follows the system) |
| `adb -s emulator-5554 shell cmd uimode night no` and `settings put system user_rotation 0` | light mode and portrait before screenshots |
| `adb -s emulator-5554 exec-out screencap -p > screen.png` | screenshot |
| `adb -s emulator-5554 emu kill` | stop the emulator |

The emulator has no step counter, so live sensing runs degraded (`core.sensing.degraded` in the event log) and the
software step detector supplies `core.activity.steps`. Its accelerometer only produces static or hand-set values, so
recognition is best observed with a replay. A real phone is installed the same way with its own serial (USB debugging
in the developer options; debug builds are needed for `run-as` in the device tools).

On Git Bash, set `MSYS_NO_PATHCONV=1` for adb commands with device paths such as `/sdcard/…`, otherwise the shell
rewrites them into Windows paths.

## Replays and debug intents

A replay runs in its own data realm on a virtual clock (`architecture.md`). In the app: **More → Debug → Data source**,
choose a scenario and a speed (1×, 10×, 60×, 120×) and start it; pause, resume and fast-forward are on the same page,
and **Back to live data** returns to the LIVE realm. Scenarios (`app/src/main/assets/replay/scenarios/`, format and
content in `data-contract.md`): `office_day`, `incident_day`, `sedentary_stress`, `active_day`, `short_mix`. Before
the replayed day the app simulates the demo history (setting *Demo history*, default 14 days); reinstalling the APK
ends a running replay.

Debug builds accept a scripted control intent, handled by
[`DemoLaunch`](../app/src/main/kotlin/com/yusuaois/stillalive/demo/DemoLaunch.kt); a release build ignores it:

```sh
adb -s emulator-5554 shell am start -n com.yusuaois.stillalive/.MainActivity \
    -a com.yusuaois.stillalive.action.DEMO --ez setup true --es scenario office_day --ei speed 60
```

| Extra | Meaning |
| --- | --- |
| `setup` (bool) | write the development settings: onboarding done, example do-not-disturb windows, export to the host machine (`10.0.2.2:1883`, demo token, department `Office`, 1-minute buckets, on), safety check on in demo mode with a sample contact and the platform alarm on |
| `scenario`, `speed`, `history`, `date` | start that replay at 1, 10, 60 or 120×, with `history` days of demo history, on the date `yyyy-MM-dd` (default today) |
| `command` | `pause`, `resume`, `live` (back to live sensing), `seek` with `to` = `HH:mm`, `safety-check` with `stepMinutes` 1–10 (the safety check's three steps now, for testing) |
| `exportHost`, `exportToken`, `exportDemoToken`, `department`, `bucket`, `export` | export settings one by one, for a real phone where typing over adb is unreliable |

`am start` brings the app to the front. To control a running replay without that — for example while the safety
check's full-screen alarm is showing — send the same `command` extras as a broadcast to the exported debug receiver
`com.yusuaois.stillalive/.demo.DemoCommandReceiver` (debug manifest only), which is what `tools/demo/demo.py` does.

Two further debug-only tools are on **More → Debug**: the test diary (*I sit down* / *I stand up*, event
`core.test_diary`, LIVE only), read back by `tools/device/test_days.py`; and the device check and long-run test, whose
files `tools/device/pull_recordings.py` copies to `data/raw/own/` (see `data-pipeline.md`).

## Demo tooling (`tools/demo/`)

One-command scripts that bring up the whole local set-up — ThingsBoard, its set-up and simulated history, the
aggregator and simulated colleagues in the background, the emulator and the app with the development settings and a
60× replay — and control it afterwards. They are development tooling, written for Windows (they call `adb.exe`,
`emulator.exe` and Docker Desktop); `demo.py` takes the SDK from `ANDROID_SDK_ROOT` or `ANDROID_HOME`, expects the AVD
`Pixel_9_API_36` and uses only the Python standard library.

| Command | Does |
| --- | --- |
| `tools\demo\start_demo.cmd [--install] [--browser] [--keep-today] [--date yyyy-MM-dd]` | Docker Desktop → `docker compose up` in `iot/` → `iot/setup.py` → 14 days of simulated colleague history → today's data and every active alarm deleted (unless `--keep-today`) → aggregator and colleague simulator in the background → emulator → permissions, portrait, light mode → app with the development settings and the `office_day` replay at 60×. `--install` installs the existing `app-debug.apk` (it does not build); `--browser` opens ThingsBoard |
| `tools\demo\demo.cmd replay <scenario> [--date …]` | another replay |
| `tools\demo\demo.cmd incident` | the `incident_day` replay, paused at 15:55 after the pre-roll; `resume` continues |
| `tools\demo\demo.cmd pause` / `resume` / `seek HH:mm` | control the virtual clock (broadcasts, the app stays in the background) |
| `tools\demo\demo.cmd screen-off` | turn the emulator's screen off, so the safety alarm comes full screen |
| `tools\demo\demo.cmd safety-check --step N` | the safety check's three steps now, N minutes apart (debug builds; the check must be on and set up) |
| `tools\demo\demo.cmd reset-today` | delete today's ThingsBoard data and every active alarm, restart the background scripts, replay again |
| `tools\demo\demo.cmd status` | background scripts, ThingsBoard, emulator |
| `tools\demo\demo.cmd --serial <serial> …` | send the control commands to a real phone instead of the emulator |
| `tools\demo\stop_demo.cmd` | stop the background scripts, ThingsBoard and the emulator |

Logs and process IDs go to `tools/demo/.state/` (not committed). ThingsBoard's dashboards show the host machine's
current day, so a replay of another `--date` does not appear in them. From a shell where `cmd //c` is unavailable, run
`ml/.venv/Scripts/python tools/demo/demo.py <command>` directly.

## ThingsBoard for local development

The company-dashboard stack in `iot/` (ThingsBoard CE and PostgreSQL in Docker, the idempotent `iot/setup.py`, the
aggregator and the colleague simulator) is described in `iot-platform.md`, including ports, memory and the start
commands. The accounts and tokens in `iot/config.json` and `iot/docker-compose.yml` are **local demo credentials**:
they are public in this repository and must be changed for any deployment. From the emulator the host machine is
`10.0.2.2`, which is the default broker host of the export settings. Run `docker compose stop` in `iot/` when the stack
is not needed.

## Reproducing generated artefacts

Building the app never needs Python: every artefact below is committed. The scripts regenerate them. They need the UCI
HAR data in `data/raw/uci-har/` (see [`data/README.md`](../data/README.md)) and, where noted, own recordings in
`data/raw/own/`, which are personal data and not published.

| Script | Writes | Needs |
| --- | --- | --- |
| `tools/replay/build_replay_assets.py` | `app/src/main/assets/replay/samples.bin`, `index.json` | UCI HAR |
| `ml/train.py` | **`app/src/main/assets/models/activity_v1.json`**, `ml/reports/activity_v1.md` and its confusion-matrix PNGs | UCI HAR |
| `ml/export_golden.py` | **`core/ml/src/test/resources/golden.json`** (run after `ml/train.py`) | UCI HAR |
| `ml/compare_models.py` | `ml/reports/model_comparison.md` | UCI HAR |
| `ml/step_report.py` | `ml/reports/step_detection.md`, **`core/sensing/src/test/resources/steps_golden.json`** | replay assets |
| `ml/evaluate_recordings.py` | `ml/reports/pocket_eval_v1.md` (`--fixture`: a synthetic fixture → `pocket_eval_fixture.md`) | own recordings |
| `ml/train_v2.py` | **`app/src/main/assets/models/activity_v2.json`**, `ml/reports/activity_v2.md` | UCI HAR and own recordings |
| `ml/export_golden_v2.py` | **`core/ml/src/test/resources/golden_v2.json`** (run after `ml/train_v2.py`) | UCI HAR |
| `ml/evaluate_off_body.py` | `ml/reports/off_body.md` | own recordings |
| `ml/adaptive_timing.py [--golden]` | `ml/reports/adaptive_timing.md` and its PNGs; with `--golden` also **`feature/hydration/src/test/resources/adaptive_timing_golden.json`** | nothing (simulation) |
| `SafetyEvaluationTest` (Gradle, see above) | `app/build/reports/safety/safety_check.md`, the source of `ml/reports/safety_check.md` | nothing (demo history) |
| `tools/i18n/translation_table.py` | `docs/i18n/TRANSLATIONS.md` | nothing |
| `tools/i18n/screenshots.py` | `docs/screenshots/i18n/<lang>/` | a running emulator with a debug build |

Files in **bold** are read by the app or by its tests. Rewriting them changes what the app ships or what the parity
tests compare against:

- `ml/train.py` and `ml/train_v2.py` rewrite the model files in `app/src/main/assets/models/`.
- `ml/export_golden.py` and `ml/export_golden_v2.py` rewrite the golden files of `:core:ml`; after retraining a model,
  run the matching export so that the Kotlin golden tests compare against the new model.
- `ml/step_report.py` rewrites the step-detector golden file; `ml/adaptive_timing.py --golden` rewrites the
  adaptive-timing golden file.

**Retraining is not bit-reproducible in its model choice.** Both training scripts choose the regularisation C by
5-fold grouped cross-validation over a small grid (`C_GRID` in [`model.py`][model] and [`train_v2.py`][tv2]). The
cross-validation scores of the best values lie close together: for model v1 on the UCI HAR train split, the macro F1
of the two best values of C (100 and 300) differ by less than 0.2 percentage points for both variants (scores of
`select_c` in [`model.py`][model]). A different library version or platform can therefore select a neighbouring C
and produce a slightly different model. The app does not retrain: it ships the fixed model files
(`activity_v1.json` with C = 300 and 100, `activity_v2.json` with C = 10 and 100), and the reports in `ml/reports/`
describe exactly those files.

### Notebooks

- `analysis/ucihar_exploration.ipynb` — exploration of UCI HAR and the 561-feature baseline (needs `data/raw/uci-har/`).
- `analysis/time_series.ipynb` — trend, seasonality, stationarity and noise of the own recordings (needs
  `data/raw/own/`); committed with its outputs.

Run a notebook headless with the packages of `ml/requirements.txt` (`nbformat`, `nbclient`, `ipykernel`):

```sh
ml/.venv/Scripts/python -c "import nbformat; from nbclient import NotebookClient; p='analysis/time_series.ipynb'; nb=nbformat.read(p, as_version=4); NotebookClient(nb, kernel_name='python3', resources={'metadata': {'path': 'analysis'}}).execute(); nbformat.write(nb, p)"
```

[pe]: ../build-logic/src/main/kotlin/com/yusuaois/stillalive/buildlogic/ProjectExtensions.kt
[toml]: ../gradle/libs.versions.toml
[model]: ../ml/stillalive_ml/model.py
[tv2]: ../ml/train_v2.py
