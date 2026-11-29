# Cross-dataset validation of the pocket posture recognizer: analysis plan

Pre-registered on 2026-11-29, after inspecting the raw signals of the datasets and before any recognizer, model or
classifier output on them was computed. Every rule below is fixed; a change after this commit is listed under
*Deviations* at the end, with its reason and date.

## 1. Questions

1. **Zero-shot:** does recognizer v2 (orientation-free motion model, then sitting vs standing from the inclination of the
   phone's long axis with the fixed threshold 0.5) recognise posture for people, phones and datasets it has never seen?
2. **Calibration:** does the app's short personal calibration (a personal threshold) improve it, and for whom?
3. **Reference points:** how does v2 compare with v1 (UCI HAR waist model) and with classifiers trained on the target
   dataset itself (leave-one-person-out, an upper reference)?
4. **Transfer:** which design transfers across datasets: a direct classifier on orientation-dependent features, or the
   two-stage design of v2?

Sitting vs standing from thigh inclination is not new (thigh-worn monitors such as activPAL, the Acti4 method, the
pocket-worn SitFIT, and pocket-phone studies describe the cue). The study evaluates the two-stage recognizer on a phone
in the front trouser pocket and its person-disjoint, cross-dataset generalisation.

## 2. Data

| | MotionSense | RealWorld (HAR), thigh | Own recordings |
| --- | --- | --- | --- |
| People (IDs) | 24 (`MS01`–`MS24`) | 15 (`RW01`–`RW15`) | 2 (`P1`, `P2`) |
| Phone, placement | iPhone 6s, front trouser pocket | Galaxy S4, trouser pocket ("thigh") | OnePlus 15, Xiaomi; front trouser pocket |
| Signals used | Core Motion `gravity` + `userAcceleration` (g), `rotationRate` (rad/s), 50 Hz, no timestamps | accelerometer incl. gravity (m/s²) and gyroscope (rad/s), ~50 Hz | the app's recordings, 50 Hz, with proximity, screen and media context |
| Activities used | sit, std, wlk, ups, dws; jog (robustness only) | sitting, standing, lying, walking, climbingup, climbingdown; running (robustness only); jumping not used | the pocket protocol (sitting, standing, lying, walking, stairs) |

UCI HAR (30 people, waist) is used only for training, as in the app. `download.py` fetches the external datasets and
checks them against `manifest.json`; raw data are never committed or redistributed.

### 2.1 Fixed preprocessing

- **Classes:** dws/climbingdown → WALKING_DOWNSTAIRS; ups/climbingup → WALKING_UPSTAIRS; wlk/walking → WALKING;
  sit/sitting → SITTING; std/standing → STANDING; lying → LYING; jog/running → RUNNING (outside the app's classes;
  scored only as "recognised as active"). Posture: SITTING and LYING → SEDENTARY, STANDING → STANDING, the three walking
  classes → ACTIVE.
- **MotionSense:** only `A_DeviceMotion_data` (the raw accelerometer and gyroscope folders have other lengths and are
  not sample-aligned with it). Acceleration in the Android convention: a = −9.80665 · (gravity + userAcceleration)
  (Core Motion's gravity points toward the earth, Android's accelerometer reads +g upward); angular velocity =
  rotationRate; device axes are the same. Samples are taken as uniformly spaced at 50 Hz. One trial file = one run.
- **RealWorld:** `attr_time` is a delivery time (silences of up to 1.7 s followed by bursts at 1 ms spacing, while every
  file holds 49.95 samples per second), so sample times are reconstructed as uniformly spaced between the first and
  the last timestamp of each file. Accelerometer and gyroscope files of split recordings are paired by maximum time
  overlap. Both are interpolated linearly onto a common grid of epoch multiples of 20 ms over the overlap of the two
  streams. One recording (or part) = one run.
- **Own recordings:** loaded as in `ml/train_v2.py` (`stillalive_ml.own.load_session`, gyroscope gaps of up to 25 frames
  interpolated); runs are split at gaps.
- **Windows:** 128 samples (2.56 s), hop 64, within a run, as in the app; features spec v1 (45) and spec v2 (23) from
  `ml/stillalive_ml` unchanged.
- **Scored windows:** MotionSense: windows that start at least 2 s after the start and end at least 2 s before the end of
  the trial (handling settles within ~2–3 s). RealWorld: windows that start at least 45 s after the start and end at
  least 30 s before the end of the run (activities begin up to 35 s after the start and end up to 24 s before the end).
  Own recordings: labelled pocket windows as in `activity_v2.md`. The recognizer always runs over the whole run; only
  scoring is restricted. Calibration windows (2.3) are excluded from the scored set of **every** method.

### 2.2 Recognizer settings on the external datasets

The external datasets have no proximity, screen or media data. The phone is known to be in a pocket, which is the
recognizer's design condition, so every window gets the context `proximity_near = True` and no interaction events. The
recognizer is reset at the start of every run and processes the run in order. The `full` variant (with gyroscope) is
used everywhere unless stated. Own recordings use their recorded context.

### 2.3 Calibration windows

The app's rule (`stillalive_ml.calibration.calibrate`): stand 30 s, sit 30 s, walk 40 s, each after a 5 s settle; the
sitting threshold is the midpoint of the median `incl_long` standing and sitting, clamped to 0.2–0.8; calibration fails
with fewer than 8 windows in a step, a separation below 0.3, or less than 60 % of the walk recognised as walking (the
motion model's most probable class is not STILL). A failed calibration keeps the threshold 0.5 and is reported.

- MotionSense: from the short trials std_14 (stand), sit_13 (sit), wlk_15 (walk); windows starting at ≥ 7 s (2 s trim
  + 5 s settle) and ending by 7 s + 30/30/40 s and at least 2 s before the end of the trial. Calibration and test
  therefore come from different times the phone was put into the pocket.
- RealWorld: from the standing, sitting and walking runs; windows starting at ≥ 50 s (45 s trim + 5 s settle) and
  ending by 50 s + 30/30/40 s. Same recording as the test windows (optimistic: the phone was not re-pocketed).
- Own recordings: as in `ml/train_v2.py` (first 30 s of *stand* and *sit_office*, 40 s of *walk*, 5 s settle).

## 3. Methods

| ID | Method | Trained on |
| --- | --- | --- |
| `v1` | shipped `activity_v1.json` (spec v1, logistic regression, smoother) | UCI HAR |
| `v2` | shipped `activity_v2.json`, threshold 0.5 | UCI HAR + P1 + P2; for P1/P2 the leave-one-person-out model of `train_v2.py` (UCI + the other person) |
| `v2_uci` | v2 with the motion model trained on UCI HAR only | UCI HAR |
| `v2_cal` | `v2` with the personal threshold of 2.3 | as `v2` |
| `ref_cal` | exploratory reference-direction variant (section 7) | as `v2` |
| `in_lr` | logistic regression on the 45 spec-v1 features + smoother, leave-one-person-out within the target dataset | other people of the target dataset |
| `in_gb` | histogram gradient boosting on 47 features (spec v1 + `incl_long`, `grav_align`) + smoother, leave-one-person-out | other people of the target dataset |

- `in_lr`: z-score + multinomial logistic regression (max_iter 10 000); C from {0.01, 0.1, 1, 10, 100} by 5-fold
  cross-validation grouped by person on the training people, macro F1.
- `in_gb`: `HistGradientBoostingClassifier(max_iter=200, learning_rate=0.1, max_leaf_nodes=31, early_stopping=False,
  random_state=0)`, no tuning.
- Direct classifiers produce a six-class vector in the v1 class order (absent classes 0) and pass through the v1
  smoother (`stillalive_ml.smoothing.smooth`, default configuration) per run, with the training class frequencies as
  priors (floor 1e-3, renormalised).
- `in_lr` and `in_gb` are computed for MotionSense and RealWorld only (two people are too few).

### 3.1 Cross-dataset matrix

Training sources: UCI HAR, MotionSense, RealWorld, own, and "all other datasets" (leave one dataset out). Test sets:
MotionSense, RealWorld, own. A source equal to the test set means leave-one-person-out. Training windows: every
labelled window of the source (scored region of the external datasets including calibration windows, RUNNING excluded;
own pocket and hand windows as in `train_v2.py`; all 10 299 UCI windows).

- **Direct design:** the `in_lr` recipe (45 spec-v1 features including the per-axis gravity direction).
- **Two-stage design:** the v2 motion model recipe of `train_v2.make_model` (orientation-free features, C from
  {0.1, 1, 10, 100} by 5-fold grouped cross-validation) + threshold 0.5 + the v2 recognizer.
- With fewer than 5 training people, C is fixed (direct: 1; two-stage: 10, the shipped value).
- **Learned global threshold:** for each source with pocket sitting and standing (MotionSense, RealWorld, own), the
  boundary −b/w of a logistic regression (C = 1e6) of sitting vs standing on `incl_long` over all its sitting and
  standing windows; applied with the shipped motion model to the other datasets.

## 4. Metrics

Per person, over the scored windows (RUNNING windows only in the last metric). UNKNOWN counts as wrong.

| Metric | Definition |
| --- | --- |
| posture accuracy | share of windows whose predicted posture equals the true posture |
| balanced posture accuracy | mean recall over the true postures present (SEDENTARY, STANDING, ACTIVE) |
| sitting F1, standing F1 | over windows that are truly SITTING or STANDING: F1 of predicted SEDENTARY for sitting, of predicted STANDING for standing |
| sit/stand F1 | mean of the two |
| standing recall, sitting recall | STANDING → STANDING; SITTING → SEDENTARY |
| walking recall, stairs recall | WALKING → ACTIVE; WALKING_UPSTAIRS/DOWNSTAIRS → ACTIVE |
| running recognised as active | RUNNING → ACTIVE (robustness only) |

Summaries per dataset over people: mean with a 95 % BCa bootstrap interval (10 000 resamples of people, seed
20261129; percentile interval if BCa is undefined, a point if all values are equal), median, minimum, share of people
≥ 95 %. External datasets pooled (39 people): mean with a bootstrap stratified by dataset (percentile). Own recordings
(two people): values per person only, no interval or test.

## 5. Statistics

- Paired by person, two-sided Wilcoxon signed-rank test, zero differences split (`zero_method="zsplit"`, scipy default
  `method`), with the mean paired difference (95 % BCa interval) and the matched-pairs rank-biserial correlation.
- **Primary family (6 tests), posture accuracy:** for MotionSense and for RealWorld: `v2` vs `v1`; `v2_cal` vs `v2`;
  `v2` vs `in_gb`. Holm correction, family-wise α = 0.05.
- Everything else is exploratory and reported with uncorrected p-values marked as such: the same pairs on the other
  metrics, `v2` vs `in_lr`, `v2_uci` vs `v2`, `ref_cal` vs `v2_cal`, pooled comparisons.

## 6. Sensitivity and failure analysis

- **Threshold:** `v2` with thresholds 0.30, 0.35, …, 0.70; mean and minimum posture accuracy and sit/stand F1.
- **Oracle threshold per person** (uses the test labels; an analysis, not a method): over the person's scored sitting
  and standing windows, the window-level rule `incl_long < t` → sitting for t = 0.01 … 0.99; the set of t with the
  highest balanced sit/stand accuracy; its range and midpoint; the share of people whose set contains 0.5 or their
  calibrated threshold; Spearman correlation of the midpoint with the calibrated threshold.
- **Proximity unknown:** `v2` with `proximity_near = None` on the external datasets (off-body detection can fire).
- **No smoother:** the posture of the largest entry of the six-class vector per window.
- **No gyroscope:** the shipped `acc_only` variant.
- **Failure analysis** (descriptive): every person with `v2` posture accuracy below 90 % and at least the three lowest
  per dataset. Per person: median `incl_long` standing and sitting, phone top up or down (sign of the gravity component
  along the long axis while standing), screen toward or away from the body, orientation changes between trials
  (MotionSense), errors by true class and predicted posture, share of errors in the first three windows of a run,
  calibration outcome. RealWorld trouser and pocket type noted from the dataset's thigh photos where available
  (categories only; the photos are never published). MotionSense height, weight and sex only as summaries in the
  report, never per person.

## 7. Exploratory: reference-direction inclination (`ref_cal`)

Pre-registered as **exploratory**: not part of the primary tests, not a contribution claim, not in the app. It addresses
phones whose long axis does not follow the thigh (seen in the raw RealWorld data, e.g. one person whose `incl_long`
is about 0.35 standing, sitting and walking).

- Window gravity direction u = the window's mean acceleration / its norm (spec v1 `grav_x`, `grav_y`, `grav_z`).
- Reference r = the normalised mean of u over the standing calibration windows of 2.3.
- Inclination against the reference: c = |u · r|, the cosine of the angle between the current gravity direction and
  the standing direction, folded to 0°–90° like `incl_long` (so turning the phone top up/top down does not matter). It
  equals `incl_long` when r is the device's long axis.
- Threshold: the midpoint of the median c over the standing and the sitting calibration windows, clamped to 0.2–0.8
  (37°–78°). Fails under the same conditions as 2.3 (fewer than 8 windows, separation below 0.3, walking below 60 %);
  then the method falls back to `v2` with threshold 0.5.
- In the recognizer, c replaces `incl_long` in P(sitting) = σ(25 · (threshold − c)); motion model, smoother and
  everything else are those of `v2`.
- Expected weakness, stated in advance: when the phone turns in the pocket after calibration (MotionSense re-pockets it
  for every trial), r no longer describes standing.

## 8. Safeguards against leakage

- Every split is by person; inner cross-validation is grouped by person; the code asserts that training and test
  people are disjoint and that calibration windows are not scored.
- The shipped models (`app/src/main/assets/models/`) and golden files are read-only inputs; their SHA-256 is written
  to the results. They have never seen MotionSense or RealWorld; for P1 and P2, `v2` uses leave-one-person-out models.
- Nothing is tuned on test people: the threshold 0.5 and all recognizer parameters are fixed; personal thresholds use
  only that person's calibration windows, which are not scored; the oracle analysis is labelled as such.
- The preprocessing in 2.1 was fixed from signal inspection (sampling, handling at the edges, onset times), not from
  recognizer results. If an error is found after results are seen, it is fixed, everything is rerun, and the change is
  listed below.

## 9. Outputs

- `research/cross_dataset/results/per_person.csv`: one row per person × method with the metrics of section 4 and
  window counts; no demographic data.
- `research/cross_dataset/results/summary.json`: summaries, tests, sensitivity, matrix, model checksums.
- `ml/reports/cross_dataset.md` and `ml/reports/cross_dataset_*.png`, generated by `report.py`.
- `research/cross_dataset/out/` (git-ignored): caches, comparison models, per-window predictions.

## Deviations

- 2026-11-30, added after the results were seen: a descriptive check of the failure analysis that counts v2 errors in
  walking, stairs and running recordings lying in blocks of at least 10 consecutive non-active windows with a median
  gyroscope magnitude below 0.5 rad/s (stretches without movement inside a recording labelled as moving). Reason: one
  person's stairs errors formed a single block of 301 still windows. It changes no metric, test or scored window; it
  is reported as post-hoc.
- 2026-11-30, terminology only: the classifiers trained on the target dataset (`in_lr`, `in_gb`), called "upper
  reference" above, are called "in-dataset references" in the reports, because the boosting model was not an upper
  bound on RealWorld. No analysis changed; `v2` vs `in_gb` remains the pre-registered third comparison.
