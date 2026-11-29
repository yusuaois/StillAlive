# Activity recognition

How StillAlive turns 2.56 s windows of motion data into an activity class (walking, upstairs, downstairs, sitting,
standing, lying), a posture (SEDENTARY, STANDING, ACTIVE, UNKNOWN) and, for live sensing, a placement (POCKET, HAND,
OFF_BODY). Windowing and data are in [`data-pipeline.md`](data-pipeline.md), numbers in [`evaluation.md`](evaluation.md).

## Two pipelines

```mermaid
flowchart TB
    W["Window<br/>128 × acc (+ gyro)"] --> R{Data source}
    R -- "replay (UCI HAR, waist)" --> V1F["Feature spec v1<br/>45 / 38 features"]
    V1F --> V1M["Logistic regression v1<br/>6 classes"]
    V1M --> S1["HMM smoother"]
    R -- "live sensing (trouser pocket)" --> V2F["Feature spec v2<br/>23 / 19 features"]
    V2F --> PL["Placement<br/>proximity"]
    PL --> OB{"Off the body?"}
    OB -- no --> MM["Motion model<br/>walk / up / down / still"]
    MM --> TA["Still: sitting or standing<br/>from the thigh angle"]
    TA --> S2["HMM smoother"]
    OB -- yes --> PS["PRESUMED_SITTING<br/>or OFF_BODY"]
```

`SensingPipeline` is an interface with two implementations ([`SensingPipeline.kt`][pipeline]): `ClassifierPipeline`
(model v1) for replays and `PocketPipeline` (model v2) for live sensing. Replays play UCI HAR recordings from a
waist-worn phone, where the thigh angle that v2 relies on does not exist, so they keep v1. The session-start event
records which model ran (`modelId`).

| Posture | Classes |
| --- | --- |
| SEDENTARY | SITTING, LYING, PRESUMED_SITTING |
| STANDING | STANDING |
| ACTIVE | WALKING, WALKING_UPSTAIRS, WALKING_DOWNSTAIRS |
| UNKNOWN | OFF_BODY, or the smoother's confidence below 0.5 |

Source: `POSTURE_BY_CLASS` in [`model.py`][model], `POSTURE` in [`recognizer_v2.py`][recognizer].

## Feature specification v1

[`features.py`][features-v1] is the single source of truth; [`FeatureExtractor.kt`][extractor] mirrors it line by
line. Input: 128 frames of acceleration including gravity (m/s², device frame) and optionally angular velocity
(rad/s). 45 features with a gyroscope (`full`), the first 38 without (`acc_only`).

| Group | Features | Count |
| --- | --- | ---: |
| Magnitude statistics | mean, std, min, max, p10, p25, p50, p75, p90, IQR of \|a\| | 10 |
| Gravity direction | window-mean gravity as unit vector (`grav_x/y/z`), `pitch`, `roll`, `grav_mag` | 6 |
| Dynamic acceleration (a − gravity) | mean, std, max of its magnitude; std per axis; signal magnitude area | 7 |
| Jerk of the magnitude | mean \|Δm\|·50, std | 2 |
| Axis correlations | Pearson xy, xz, yz | 3 |
| Spectrum of the magnitude | dominant frequency and its power share, five relative band powers (≈ 0.4–0.8, 1.2–2.0, 2.3–3.1, 3.5–5.9, 6.3–25 Hz), spectral entropy, log total power | 9 |
| Mean-crossing rate of the magnitude | crossings per second | 1 |
| Gyroscope | mean, std, max, p90 of \|ω\|; std per axis | 7 |

Every definition is written to be reproducible exactly: population std, NumPy's linear percentiles, gravity = window
mean, spectrum = |rfft(Hann(128) · (m − mean m))|² over bins 1–64, ratios 0 below a total power of 1e-12,
correlations 0 below a std of 1e-9, the dominant bin the lowest on ties ([`features.py`][features-v1]). The 561 UCI
features were not used because they depend on UCI's own filtering of the continuous recording, which cannot be
reproduced exactly on the phone.

## Feature specification v2

[`features_v2.py`][features-v2] (Kotlin: [`FeatureSpecV2.kt`][spec-v2]) is a **selection** of v1 plus two values of
the gravity direction. Every feature named like a v1 feature is computed exactly as in v1, so the port reuses v1.

| Group | Features | Count |
| --- | --- | ---: |
| Orientation-free acceleration | `acc_mag_std`, `acc_mag_iqr`, `dyn_mag_mean`, `dyn_mag_std`, `dyn_mag_max`, `jerk_mag_mean`, `jerk_mag_std`, the nine spectrum features, `mag_cross_rate` | 17 |
| Geometry | `incl_long`, `grav_align` | 2 |
| Orientation-free gyroscope | `gyro_mag_mean`, `gyro_mag_std`, `gyro_mag_max`, `gyro_mag_p90` | 4 |

23 features with a gyroscope, the first 19 without. The motion model uses everything except the geometry
(21 / 17).

**Why orientation-free.** A phone can sit in a pocket top up or top down, screen in or out, and may turn inside the
pocket. Features built from magnitudes (of acceleration, jerk, rotation) and from the spectrum of the magnitude do
not change when the phone is turned; per-axis gravity components do. With model v1's gravity-direction features the
sitting F1 differed widely between the two participants, while the inclination of the long axis did not
([`pocket_eval_v1.md`](../ml/reports/pocket_eval_v1.md); details in [`evaluation.md`](evaluation.md)).

**Inclination of the long axis (thigh angle).** `incl_long = |g_y| / |g|` is the |cos| of the angle between the
phone's long axis and the vertical. In a front trouser pocket the long axis follows the thigh: about 1 when standing
or walking (thigh vertical), about 0 when sitting or lying (thigh horizontal), whichever way the phone is turned. The
absolute value makes top up and top down identical. `grav_align = max(|g_x|, |g_y|, |g_z|) / |g|` is 1 when one
device axis is vertical, i.e. the phone lies flat or stands on an edge; it is used by the off-body detection. Both
are 0 when |g| < 1e-9.

## Model v1

Z-score standardisation followed by multinomial logistic regression, `softmax(W · (x − mean) / scale + b)`
([`model.py`][model], Kotlin [`LogRegClassifier.kt`][logreg], file `app/src/main/assets/models/activity_v1.json`).
Trained by [`train.py`][train] on the 21 UCI train people; the regularisation C is chosen by 5-fold
subject-grouped cross-validation on macro F1 from {1, 10, 100, 300, 1000}: C = 300 for `full` (45 features) and
100 for `acc_only` (38) ([`activity_v1.md`](../ml/reports/activity_v1.md)).

Logistic regression was chosen because the phone can reproduce it exactly in a few lines and the golden test can lock
it down. A one-hidden-layer MLP and 45 extra sitting/standing features were compared and did not do better on unseen
people ([`model_comparison.md`](../ml/reports/model_comparison.md)). Training uses class indices in contract order, so
the exported rows follow the class list, and `train.py` checks that the exported numbers reproduce scikit-learn's
probabilities with the app's formula.

## Posture smoother

Per-window predictions flicker, especially between sitting and standing. [`smoothing.py`][smoothing] (Kotlin
[`PostureSmoother.kt`][smoother]) runs a causal HMM forward filter over the classes:

- sticky transition matrix: stay probability 0.9 per hop, the rest spread evenly over the other classes;
- emissions: classifier posteriors divided by the class priors (scaled likelihoods);
- **hysteresis:** a class switch needs the filtered probability of the new class to be ≥ 0.6 for 2 consecutive
  windows;
- if the best filtered probability is < 0.5, the posture is UNKNOWN (the class state is kept).

These are algorithm parameters (`SmootherConfig`), not health values. [`PostureTracker.kt`][tracker] dates a change
to the *start* of the window in which it was detected, which with a hold of 2 approximates when the new activity
began.

## Recognizer v2 (live sensing, trouser pocket)

[`recognizer_v2.py`][recognizer] is the reference; [`PocketRecognizer.kt`][pocket] mirrors it. Per window it sees
the spec-v2 features and the context at the window's end: proximity, screen state and media, plus whether the screen
was unlocked or media started since the previous window. Parameters live in the `recognizer` block of
`activity_v2.json` (defaults in `RecognizerConfig`).

### 1. Where is the phone

**POCKET** while the proximity sensor reads *near* (a pocket covers it). The phone leaves the pocket only after 2
windows without a near reading (`pocketLeave`), because a phone can read *far* now and then while walking. Otherwise
it is **HAND** (on the body, not in the pocket) or **OFF_BODY** (below). Without proximity data the phone is assumed
to be in the pocket, the design target. The proximity sensor is the one signal that separated the pocket from the
desk and the hand in the recordings (placement recognised in 99.7 % of P1's and 94.9 % of P2's pocket windows,
[`activity_v2.md`](../ml/reports/activity_v2.md)); motion noise was not used because it differs too much between
phones (median motion std while typing at the desk: 6.5 mm/s² on the OnePlus, 46.5 mm/s² on the Xiaomi,
[`pocket_eval_v1.md`](../ml/reports/pocket_eval_v1.md)).

### 2. Motion model

Z-score + multinomial logistic regression over the orientation-free motion features, classes WALKING,
WALKING_UPSTAIRS, WALKING_DOWNSTAIRS and STILL ([`MotionModel.kt`][motion]). [`train_v2.py`][train-v2] trains it on
all 10299 UCI HAR windows and 2152 pocket and hand windows of P1 and P2, own windows with weight 1; C = 10 for `full`
(21 features) and 100 for `acc_only` (17), chosen by 5-fold grouped cross-validation with people as groups
([`activity_v2.md`](../ml/reports/activity_v2.md)).

### 3. Sitting or standing

Only for STILL. In the pocket:

P(sitting) = σ(25 · (threshold − `incl_long`))

with threshold 0.5 (the long axis 60° from vertical) or the personal threshold from the calibration (`sitThreshold`,
`sitSlope` in [`recognizer_v2.py`][recognizer]). Outside the pocket the thigh angle means nothing, so the last posture
seen in the pocket is held: P(sitting) = 0.05 if it was standing, else 0.95 (`handHold`). Using the phone while still
is mostly sitting.

The six-class vector [walk, up, down, still · P(sit), still · (1 − P(sit)), 0] goes through the v1 smoother. Its
priors are the motion model's class frequencies with STILL split evenly between sitting and standing, and a tiny prior
for LYING (`smoother_priors`). Lying is never emitted: a front pocket cannot tell lying from sitting (the thigh is
horizontal in both), and both are SEDENTARY.

### 4. Off the body

The phone cannot tell whether the person is still at the desk (see [`evaluation.md`](evaluation.md#phone-on-the-desk)),
but it can tell that it is no longer on the body.

| Step | Rule | Parameters ([`recognizer_v2.py`][recognizer]) |
| --- | --- | --- |
| Candidate window | proximity not near, one axis vertical, phone at its noise floor | `grav_align` ≥ 0.95; gyro magnitude mean < 0.01 rad/s, without a gyroscope acceleration std < 0.07 m/s² |
| Enter OFF_BODY | 3 candidate windows in a row (about 5 s), dated back to the first one | `enterWindows` = 3 |
| Leave (pick-up) | the alignment is gone or clear motion | `grav_align` < 0.85, or gyro > 0.3 rad/s (acceleration std > 0.5 m/s²) |

Only motion ends the state. A video playing or typing on the same desk shakes the phone a little and does not, and
neither does a near reading alone (a phone on a desk can read near now and then). The hardware stationary detector is
not used: it is not available on every phone and adds nothing to the noise-floor test. While off the body the
smoother is frozen; it continues after the pick-up.

**What the time means.**

- **PRESUMED_SITTING** (posture SEDENTARY) if the posture before the put-down was SEDENTARY, meaning the last posture
  that lasted at least 15 s (`priorMinMs`), so that the seconds of handling do not count. Also after an
  **interaction**, which restarts the cap.
- **OFF_BODY** (posture UNKNOWN) otherwise, e.g. a phone put down after standing or walking, and once the cap has
  run out.
- **Interaction** = an unlock or the start of media playback: changes the person causes. A screen that merely stays on
  is not one (a long screen timeout or an app can keep it on untouched). Touches inside other apps cannot be seen
  without an accessibility permission, which the app does not request.
- **Cap:** presumed sitting ends after the setting *Count a put-down phone as sitting for at most* (default 2 h,
  15 min – 8 h, [`CoreDefaults.kt`][core-defaults]) without an interaction.

The reasoning: if the person sat before putting the phone down, a missed sedentary reminder costs more than an extra
one. At the desk it is useful; on an abandoned desk it is harmless. The cap limits what a forgotten phone adds to the
day's sitting time. The Activity page's timeline draws presumed sitting hatched and a put-down after standing or
walking grey, so the user sees which time was inferred. The safety check keeps watching a phone off the body with a
1.5× longer threshold (`OFF_BODY_FACTOR` in [`SafetyConfig.kt`][safety-config]; see
[`safety-check.md`](safety-check.md)).

Results: placement `core.activity.placement` (live only), class `core.activity.class` with the extra values
`OFF_BODY` and `PRESUMED_SITTING`, posture `core.activity.posture` ([`data-contract.md`](data-contract.md)).

## Personal calibration

[`calibration.py`][calibration] (Kotlin [`Calibration.kt`][calibration-kt], guided by
[`CalibrationProtocol.kt`][calibration-protocol]): stand 30 s, sit 30 s, walk 40 s with the phone in the front
pocket, each after a 5-second lead-in. Windows in the first 5 s of a step are skipped (settling). The protocol runner's
vibration and speech cues guide it, so the screen can stay off.

- **Sitting threshold** = midpoint between the median `incl_long` standing and sitting, clamped to 0.2–0.8. It is
  the person's own boundary instead of the fixed 0.5.
- **Walking intensity** = median `dyn_mag_mean` of the walking windows that were recognised as walking (m/s²). It is
  stored and shown, and it works as a check. It does not change the model: both participants' walking was
  recognised without it ([`activity_v2.md`](../ml/reports/activity_v2.md)).
- **Fails, nothing changes,** with fewer than 8 windows in a step, less than 0.3 between standing and sitting (not a
  front pocket, or the person did not sit), or under 60 % of the walk recognised as walking.

The windows stay in memory. Only the result is stored (core setting `activity_calibration`). Settings → *Activity
recognition* shows the model, the calibration and its date, runs it, and resets it to 60°. "Personalisation" here is
a personal decision boundary, not retraining: one person's calibration provides too few windows to retrain the model.

## Step detection

The software step detector ([`steps.py`][steps], [`StepDetector.kt`][step-detector]) is described in
[`data-pipeline.md`](data-pipeline.md#24-steps). It is checked frame by frame against the Python reference on 8
replay segments (`steps_golden.json`, written by `export_step_golden` in [`steps.py`][steps]).

## Python/Kotlin parity

Features, models, smoother, recognizer and calibration exist twice: Python for training and evaluation, Kotlin on the
phone. Golden files written from Python and checked by Kotlin unit tests keep them identical:

| Golden file | Written by | Contents | Test |
| --- | --- | --- | --- |
| `core/ml/src/test/resources/golden.json` | [`export_golden.py`][export-golden] | 50 UCI HAR test windows (fixed seed, stratified by class): raw input, spec-v1 features, probabilities of both v1 variants | [`GoldenParityTest.kt`][golden-test] |
| `core/ml/src/test/resources/golden_v2.json` | [`export_golden_v2.py`][export-golden-v2] | the same 50 windows with spec-v2 features and motion probabilities; a synthetic sequence (pocket sitting, standing, walking, taken out, put on a desk, unlock, cap running out, pick-up, put-down after walking, video) with the expected decision per window; calibration cases (one success, three failures) | [`GoldenParityV2Test.kt`][golden-v2-test] |
| `core/sensing/src/test/resources/steps_golden.json` | [`steps.py`][steps] | 8 replay segments with the expected step frames | [`StepDetectorTest.kt`][step-test] |

Tolerance: relative error 1e-4, absolute 1e-6 near zero ([`export_golden.py`][export-golden], `TOLERANCE`). The v2
sequence is synthetic, so no recording of a person is committed. Whenever a model is retrained, its golden file has to
be exported again.

## Code

| Python (`ml/stillalive_ml/`) | Kotlin | Role |
| --- | --- | --- |
| [`uci.py`][uci] | – | UCI HAR loader, units, class order |
| [`features.py`][features-v1] | [`FeatureExtractor.kt`][extractor] | spec v1 |
| [`features_v2.py`][features-v2] | [`FeatureSpecV2.kt`][spec-v2] | spec v2 |
| [`model.py`][model] | [`LogRegClassifier.kt`][logreg] | model v1, posture mapping |
| [`smoothing.py`][smoothing] | [`PostureSmoother.kt`][smoother] | HMM smoother |
| [`recognizer_v2.py`][recognizer] | [`PocketRecognizer.kt`][pocket], [`MotionModel.kt`][motion] | recognizer v2 |
| [`calibration.py`][calibration] | [`Calibration.kt`][calibration-kt], [`CalibrationProtocol.kt`][calibration-protocol] | personal calibration |
| [`steps.py`][steps] | [`StepDetector.kt`][step-detector] | software step detection |
| – | [`SensingPipeline.kt`][pipeline], [`PostureTracker.kt`][tracker] | pipelines per data source, state changes |

[uci]: ../ml/stillalive_ml/uci.py
[features-v1]: ../ml/stillalive_ml/features.py
[features-v2]: ../ml/stillalive_ml/features_v2.py
[model]: ../ml/stillalive_ml/model.py
[smoothing]: ../ml/stillalive_ml/smoothing.py
[recognizer]: ../ml/stillalive_ml/recognizer_v2.py
[calibration]: ../ml/stillalive_ml/calibration.py
[steps]: ../ml/stillalive_ml/steps.py
[train]: ../ml/train.py
[train-v2]: ../ml/train_v2.py
[export-golden]: ../ml/export_golden.py
[export-golden-v2]: ../ml/export_golden_v2.py
[extractor]: ../core/ml/src/main/kotlin/com/yusuaois/stillalive/core/ml/features/FeatureExtractor.kt
[spec-v2]: ../core/ml/src/main/kotlin/com/yusuaois/stillalive/core/ml/features/FeatureSpecV2.kt
[logreg]: ../core/ml/src/main/kotlin/com/yusuaois/stillalive/core/ml/classifier/LogRegClassifier.kt
[smoother]: ../core/ml/src/main/kotlin/com/yusuaois/stillalive/core/ml/smoothing/PostureSmoother.kt
[pocket]: ../core/ml/src/main/kotlin/com/yusuaois/stillalive/core/ml/v2/PocketRecognizer.kt
[motion]: ../core/ml/src/main/kotlin/com/yusuaois/stillalive/core/ml/v2/MotionModel.kt
[calibration-kt]: ../core/ml/src/main/kotlin/com/yusuaois/stillalive/core/ml/v2/Calibration.kt
[golden-test]: ../core/ml/src/test/kotlin/com/yusuaois/stillalive/core/ml/GoldenParityTest.kt
[golden-v2-test]: ../core/ml/src/test/kotlin/com/yusuaois/stillalive/core/ml/GoldenParityV2Test.kt
[pipeline]: ../core/sensing/src/main/kotlin/com/yusuaois/stillalive/core/sensing/pipeline/SensingPipeline.kt
[tracker]: ../core/sensing/src/main/kotlin/com/yusuaois/stillalive/core/sensing/pipeline/PostureTracker.kt
[calibration-protocol]: ../core/sensing/src/main/kotlin/com/yusuaois/stillalive/core/sensing/pipeline/CalibrationProtocol.kt
[step-detector]: ../core/sensing/src/main/kotlin/com/yusuaois/stillalive/core/sensing/steps/StepDetector.kt
[step-test]: ../core/sensing/src/test/kotlin/com/yusuaois/stillalive/core/sensing/StepDetectorTest.kt
[core-defaults]: ../core/runtime/src/main/kotlin/com/yusuaois/stillalive/core/runtime/CoreDefaults.kt
[safety-config]: ../feature/safety/src/main/kotlin/com/yusuaois/stillalive/feature/safety/SafetyConfig.kt
