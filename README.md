# StillAlive

**On-device recognition of sitting from a phone in the trouser pocket, with pluggable health services.**

Prolonged sitting is easy to measure with a wearable, but most people carry only a phone, usually in a trouser
pocket. StillAlive is an Android app that recognises sitting, standing, walking and lying from the phone's motion
sensors entirely on the device, and runs services on top of that signal: a sedentary reminder, a hydration reminder
whose timing adapts to the person, a safety check for people living alone, an aggregate-only export to a company
dashboard, and user scripts.

The recognition pipeline starts from a model trained on the public UCI HAR dataset (phone at the waist), shows that
it transfers poorly to the pocket, and replaces the posture decision with the inclination of the thigh, measured
by the phone's long axis. On pocket recordings of two participants, posture accuracy rises from 81.8 % / 78.6 % to
99.8 % / 95.8 % (leave-one-person-out), while the motion model keeps recognising walking and stairs. On two public
pocket datasets with 39 further people (MotionSense, RealWorld), the shipped recognizer reaches 95.9 % and 94.9 %
posture accuracy without any adaptation, against 75.4 % and 79.4 % for v1. Classifiers trained within each of these
datasets are more accurate there, but trained on another dataset they fall to 51.9–91.0 %, while the two-stage design
stays at 95.8–97.7 % ([technical report](docs/report/main.pdf)). All feature extraction is implemented twice, in
Python for training and in Kotlin for inference, and checked against shared golden vectors.

<p align="center">
  <img src="docs/images/screenshot_home.png" width="24%" alt="Home dashboard">
  <img src="docs/images/screenshot_activity.png" width="24%" alt="Activity page">
  <img src="docs/images/screenshot_statistics.png" width="24%" alt="Statistics page">
  <img src="docs/images/screenshot_safety.png" width="24%" alt="Safety check page">
</p>

## Main results

| Result | Value | Source |
| --- | --- | --- |
| Model v1 on 9 unseen UCI HAR subjects, 6 classes (with gyroscope / accelerometer only) | accuracy 89.6 % / 85.6 % | [`activity_v1.md`](ml/reports/activity_v1.md) |
| Model v1 on the same subjects, posture level (sedentary / standing / active) | 95.5 % | [`activity_v1.md`](ml/reports/activity_v1.md) |
| Model v1 with the phone in the pocket (own recordings, posture, smoothed) | 79.5 % | [`pocket_eval_v1.md`](ml/reports/pocket_eval_v1.md) |
| Pocket posture accuracy, P1 / P2 held out: v1 → v2 (default threshold) → v2 (personal calibration) | 81.8 % / 78.6 % → 99.8 % / 95.6 % → 99.8 % / 95.8 % | [`activity_v2.md`](ml/reports/activity_v2.md) |
| Standing recall in the pocket, P1 / P2: v1 → v2 after calibration | 0.0 % / 0.0 % → 100.0 % / 97.0 % | [`activity_v2.md`](ml/reports/activity_v2.md) |
| Public pocket datasets without adaptation, posture accuracy, MotionSense (24 people) / RealWorld (15): v1 → v2 | 75.4 % / 79.4 % → 95.9 % / 94.9 % | [`cross_dataset.md`](ml/reports/cross_dataset.md) |
| People at 95 % or more with v2, MotionSense / RealWorld | 75 % / 67 % | [`cross_dataset.md`](ml/reports/cross_dataset.md) |
| Classifiers trained within the same dataset (leave one person out), MotionSense / RealWorld: boosting; logistic regression | 98.8 % / 95.4 %; 98.4 % / 98.7 % | [`cross_dataset.md`](ml/reports/cross_dataset.md) |
| Gap of v2 to in-dataset boosting on MotionSense | 2.9 points [1.0, 6.6], 18 of 24 people better; Holm-corrected p = 0.068 | [`cross_dataset.md`](ml/reports/cross_dataset.md) |
| Trained on another dataset, mean posture accuracy: direct classifier vs two-stage design | 51.9–91.0 % vs 95.8–97.7 % | [`cross_dataset.md`](ml/reports/cross_dataset.md) |
| Personal calibration, MotionSense / RealWorld | +1.6 / +0.1 points (Holm-corrected p = 0.068 / 0.909) | [`cross_dataset.md`](ml/reports/cross_dataset.md) |
| Logistic regression vs one-hidden-layer MLP, sitting F1 on unseen UCI subjects | 0.864 vs 0.844 | [`model_comparison.md`](ml/reports/model_comparison.md) |
| Off-body detection: off-body windows recognised / on-body windows kept (with gyroscope) | 97.4 % / 100.0 % | [`off_body.md`](ml/reports/off_body.md) |
| Delay from putting the phone down to "off the body" (median / max) | 5.1 s / 7.7 s | [`off_body.md`](ml/reports/off_body.md) |
| Software step detection on replayed level walking | 108.2 steps/min; 0 steps while sitting, standing or lying | [`step_detection.md`](ml/reports/step_detection.md) |
| Adaptive reminder timing vs sending at once (simulation, days 15–30) | 53.9 % vs 38.5 % answered (+15.4 points) | [`adaptive_timing.md`](ml/reports/adaptive_timing.md) |
| Safety check with the default minimum of 2 h (28 simulated days) | 0.3 false checks per week, no contact alerted | [`safety_check.md`](ml/reports/safety_check.md) |

![Posture accuracy in the pocket](docs/images/posture_accuracy.png)

## Data

**UCI HAR** (Reyes-Ortiz et al., 2013; Anguita et al., 2013): 30 people, a smartphone at the waist, accelerometer
and gyroscope at 50 Hz, six activities. The raw inertial signals are used, not the 561 precomputed features, which
cannot be reproduced on the device: `total_acc` is converted from g to m/s² (× 9.80665), `body_gyro` is in rad/s.
Consecutive 50 %-overlap windows of a subject are stitched back into 857 continuous single-label segments, from
which the replay scenarios are composed. The dataset is not part of this repository; [`data/README.md`](data/README.md)
explains how to obtain it.

**Own recordings.** Two participants: the author (P1) and a volunteer (P2). Each recorded one guided pocket
protocol (sitting, standing, walking, stairs, lying and transitions, with the phone in the front trouser pocket;
P1 45.3 min, P2 38.1 min) and one desk protocol (the phone on the desk while the person sits, works or is away;
20.9 and 20.5 min), with their own phones (OnePlus 15, Xiaomi 22041211AC), resampled by the app to 50 Hz. Labels
come from the protocol: the app announces each step and stores its boundaries with the recording
([`pocket_eval_v1.md`](ml/reports/pocket_eval_v1.md), [`docs/data-pipeline.md`](docs/data-pipeline.md)). The raw
recordings are personal motion data and are **not published**; the repository contains the models trained with
them, aggregate results, and the plots in [`analysis/time_series.ipynb`](analysis/time_series.ipynb).

**Public pocket datasets (evaluation only).** MotionSense (Malekzadeh et al., 2019; 24 people, iPhone 6s in the front
trouser pocket) and the thigh position of RealWorld (HAR) (Sztyler & Stuckenschmidt, 2016; 15 people, Galaxy S4 in a
trouser pocket) test whether the recognizer works for other people and phones. They are downloaded and checked against
SHA-256 checksums by [`research/cross_dataset/download.py`](research/cross_dataset/download.py) and not redistributed
([`research/cross_dataset/README.md`](research/cross_dataset/README.md)).

```mermaid
flowchart LR
    A["Accelerometer + gyroscope<br/>device frame, m/s², rad/s"] --> B["Resampling<br/>50 Hz"]
    B --> C["Windows<br/>128 samples = 2.56 s, 50 % overlap"]
    C --> D["Features<br/>spec v1 / v2"]
    D --> E["Model<br/>logistic regression"]
    E --> F["Smoothing<br/>HMM with hysteresis"]
    F --> G["Recognizer<br/>placement, posture, off-body"]
    G --> H["States, events, metrics<br/>DataHub"]
```

## Methods

- **Features.** Spec v1: 45 features per window (magnitude statistics, gravity direction, jerk, axis correlations,
  spectrum). Spec v2: orientation-free motion features (magnitude, jerk, spectrum, gyroscope magnitude) plus the
  inclination of the phone's long axis, which in a front pocket follows the thigh
  ([`docs/activity-recognition.md`](docs/activity-recognition.md)).
- **Models.** z-score standardisation + multinomial logistic regression. v1 classifies six activities; v2
  classifies motion (walking, stairs up, stairs down, still) and decides sitting vs standing from the thigh angle,
  P(sitting) = σ(25 · (threshold − incl_long)), with a default threshold of 0.5 (60°) or a personal one from a short
  calibration. A causal HMM smoother with hysteresis stabilises the posture.
- **Evaluation.** The regularisation is chosen by 5-fold subject-grouped cross-validation on the UCI train split
  and tested on the 9 unseen test subjects. In the pocket, leave-one-person-out: the motion model of each column is
  trained without the held-out person, whose whole recording then runs through the recognizer in order. The personal
  calibration is evaluated on the same recordings ([`docs/evaluation.md`](docs/evaluation.md)).
- **Cross-dataset validation.** A plan registered before any result ([`PLAN.md`](research/cross_dataset/PLAN.md))
  applies the shipped recognizers unchanged to MotionSense and RealWorld, compares them with classifiers trained on
  the other people of the same dataset and with a train-on-one, test-on-another matrix, and tests the main comparisons
  per person (Wilcoxon, Holm correction) ([`cross_dataset.md`](ml/reports/cross_dataset.md),
  [technical report](docs/report/main.pdf)).
- **Off-body detection.** Proximity, the gyroscope noise floor and the orientation detect a phone lying on a desk;
  while it lies there, the posture before the put-down is presumed.
- **Adaptive reminder timing.** A contextual bandit (Thompson sampling) chooses between sending a drink reminder at
  once and waiting up to 20 min for a better moment, per activity × screen situation; evaluated in an offline
  simulation of 300 people whose behaviour parameters are assumptions ([`docs/adaptive-timing.md`](docs/adaptive-timing.md)).
- **Time-series analysis.** Trend, seasonality (gait period), stationarity (ADF, KPSS) and noise of the pocket
  recordings ([`analysis/time_series.ipynb`](analysis/time_series.ipynb)).
- **Safety check.** Learns the active hours, asks after an unusually long silence, escalates to an alarm and an SMS
  to an emergency contact; evaluated on a 28-day simulated history with an incident day
  ([`docs/safety-check.md`](docs/safety-check.md)).
- **Privacy.** Raw sensor data stay in memory on the phone; only per-device aggregates are exported; the dashboard
  aggregator hides groups of fewer than 5 people and can add Laplace noise ([`docs/privacy.md`](docs/privacy.md)).

## Limitations

- **Scripted recordings.** The own data come from two people with one pocket recording each; the cross-dataset study
  adds 39 people from two public datasets. All recordings follow a script (one activity at a time, no free-living
  days), and in RealWorld the calibration windows come from the same recordings as the test windows, which favours
  calibration ([`cross_dataset.md`](ml/reports/cross_dataset.md)).
- **Not everyone is recognised well.** With v2, the worst person reaches 76.8 % on MotionSense and 80.5 % on
  RealWorld: steep sitting thigh angles, a phone lying across the thigh and lying with a raised thigh; label noise in
  RealWorld also counts as error ([`cross_dataset.md`](ml/reports/cross_dataset.md)). Two exploratory ideas are not
  changes to the app: a higher fixed threshold did better on these data, and a calibration against the person's own
  standing direction had a higher mean but was not distinguishable from the calibrated recognizer (pooled +1.0 points
  [−0.1, +3.3], 5 people better, 4 worse) and made some people worse.
- **The off-body rule depends on the phone's sensor noise.** With the proximity reading unknown, it fired on the very
  quiet iPhone signal inside the pocket (MotionSense 95.9 % → 93.6 %) ([`cross_dataset.md`](ml/reports/cross_dataset.md)).
- **Front trouser pocket.** The thigh-angle rule assumes the phone in a front trouser pocket; elsewhere the last
  posture recognised in the pocket is held.
- **Walking of P2.** About one walking or stairs window in nine of P2 was recognised as standing
  ([`activity_v2.md`](ml/reports/activity_v2.md)).
- **Simulations.** The behaviour of the simulated people in the adaptive-timing and safety-check evaluations is a
  set of assumptions, not measurements.
- **Replays use waist data.** The replay scenarios are built from UCI HAR (waist), for which the thigh angle means
  nothing, so replays run model v1.
- **Not a medical device.** Thresholds and goals are configurable defaults, not medical advice; the safety check is
  not an emergency service.

## Reproducing

Requirements: JDK 21, the Android SDK (`ANDROID_HOME`), Python 3.12.

```sh
./gradlew build test                                   # Windows: gradlew.bat build test
python -m venv ml/.venv
ml/.venv/bin/pip install -r ml/requirements.txt        # Windows: ml\.venv\Scripts\pip ...
ml/.venv/bin/python -m pytest                          # Python tests of ml/, tools/replay/ and iot/
```

With UCI HAR in `data/raw/uci-har/` ([`data/README.md`](data/README.md)), from the repository root:

| Command | Writes |
| --- | --- |
| `python ml/train.py` | `app/src/main/assets/models/activity_v1.json`, `ml/reports/activity_v1.md` |
| `python ml/compare_models.py` | `ml/reports/model_comparison.md` |
| `python ml/export_golden.py` | `core/ml/src/test/resources/golden.json` |
| `python tools/replay/build_replay_assets.py` | `app/src/main/assets/replay/` |
| `python ml/step_report.py` | `ml/reports/step_detection.md` |
| `python ml/adaptive_timing.py` | `ml/reports/adaptive_timing.md`, its figures and the golden file of the Kotlin port |
| `python tools/docs/make_figures.py` | `docs/images/posture_accuracy.png` |
| `python research/cross_dataset/download.py` | MotionSense and RealWorld (thigh) in `data/external/`, checked against `manifest.json` |
| `python research/cross_dataset/run.py` | `research/cross_dataset/results/` (needs the own recordings and UCI HAR) |
| `python research/cross_dataset/report.py` | `ml/reports/cross_dataset.md`, its figures, `docs/report/generated/` |
| `latexmk -pdf main.tex` in `docs/report/` | `docs/report/main.pdf` |

`ml/train_v2.py`, `ml/evaluate_recordings.py`, `ml/evaluate_off_body.py` and `analysis/time_series.ipynb` need the
own recordings in `data/raw/own/`, which are not published. Retraining may select a different regularisation C than
the shipped models, because the cross-validation scores of neighbouring values of C differ by less than 0.2
percentage points; the app uses the fixed model files in `app/src/main/assets/models/`. More in
[`docs/development.md`](docs/development.md).

## Repository layout

```
app/            Android app (Compose UI, navigation, dependency injection)
core/           runtime modules: model, common, ml, sensing, datahub, notify, plugin-api, plugin-host,
                scripting, runtime, database, permissions, platform, ui, testing
feature/        built-in plugins: sedentary, hydration, activity, safety, export
ml/             Python reference implementation, training, evaluation, reports
analysis/       notebooks: UCI HAR exploration, time-series analysis
iot/            ThingsBoard set-up, department aggregator, simulator
tools/          replay assets, device tools, development stack, figures
research/       cross-dataset validation: plan, code, tests, per-person results
docs/           technical documentation, technical report (docs/report/)
```

Documentation: [architecture](docs/architecture.md) · [data contract](docs/data-contract.md) ·
[data pipeline](docs/data-pipeline.md) · [activity recognition](docs/activity-recognition.md) ·
[evaluation](docs/evaluation.md) · [adaptive timing](docs/adaptive-timing.md) ·
[safety check](docs/safety-check.md) · [privacy](docs/privacy.md) · [IoT platform](docs/iot-platform.md) ·
[scripting](docs/scripting.md) · [development](docs/development.md) ·
[technical report: cross-dataset validation](docs/report/main.pdf)

## Maintainer

[yusuaois](https://github.com/yusuaois)

## License

The code is released under the [MIT License](LICENSE). Files derived from UCI HAR — the replay assets
(`app/src/main/assets/replay/`), the golden vectors (`core/ml/src/test/resources/golden*.json`,
`core/sensing/src/test/resources/steps_golden.json`) and the models trained on it
(`app/src/main/assets/models/`) — follow the dataset's [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)
licence. Please cite the dataset and the paper:

- Reyes-Ortiz, J., Anguita, D., Ghio, A., Oneto, L., & Parra, X. (2013). *Human Activity Recognition Using
  Smartphones* [Dataset]. UCI Machine Learning Repository. https://doi.org/10.24432/C54S4K
- Anguita, D., Ghio, A., Oneto, L., Parra, X., & Reyes-Ortiz, J. L. (2013). A Public Domain Dataset for Human
  Activity Recognition Using Smartphones. *21st European Symposium on Artificial Neural Networks, Computational
  Intelligence and Machine Learning (ESANN 2013)*, Bruges, Belgium.

The cross-dataset results (`research/cross_dataset/results/`, `ml/reports/cross_dataset*`, `docs/report/`) are
computed from MotionSense and RealWorld (HAR), which are not redistributed here. Please cite them as their authors ask:

- Malekzadeh, M., Clegg, R. G., Cavallaro, A., & Haddadi, H. (2019). Mobile Sensor Data Anonymization. *Proceedings
  of the International Conference on Internet of Things Design and Implementation (IoTDI '19)*, 49–58.
  https://doi.org/10.1145/3302505.3310068
- Sztyler, T., & Stuckenschmidt, H. (2016). On-body localization of wearable devices: An investigation of
  position-aware activity recognition. *2016 IEEE International Conference on Pervasive Computing and Communications
  (PerCom)*, 1–9. https://doi.org/10.1109/PERCOM.2016.7456521

To cite this repository, see [`CITATION.cff`](CITATION.cff).

## Acknowledgements

The P2 recordings were contributed by a volunteer. Thanks to the authors of UCI HAR for making their data public.
