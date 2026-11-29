# Data

Nothing under `data/raw/` or `data/external/` is committed.

## `raw/uci-har/` — UCI HAR

Human Activity Recognition Using Smartphones (Reyes-Ortiz et al., 2013, UCI Machine Learning Repository,
[doi:10.24432/C54S4K](https://doi.org/10.24432/C54S4K)); paper: Anguita, Ghio, Oneto, Parra, Reyes-Ortiz,
*A Public Domain Dataset for Human Activity Recognition Using Smartphones*, ESANN 2013. Licence: CC BY 4.0.

Download the archive from the UCI repository and extract its `UCI HAR Dataset` folder so that
`data/raw/uci-har/train/` and `data/raw/uci-har/test/` exist.

- 30 volunteers (19–48 years), Samsung Galaxy S II worn **on the waist**
- Accelerometer and gyroscope sampled at 50 Hz, labelled manually from video
- 6 classes: WALKING, WALKING_UPSTAIRS, WALKING_DOWNSTAIRS, SITTING, STANDING, LAYING
- Split by subject: train = 21 subjects (7,352 windows), test = 9 subjects (2,947 windows)
- Windows: 128 samples (2.56 s), 50 % overlap

| Path | Content | Unit |
| --- | --- | --- |
| `{train,test}/Inertial Signals/total_acc_{x,y,z}_*.txt` | Raw acceleration including gravity, one window per row | g (multiply by 9.80665 for m/s²) |
| `{train,test}/Inertial Signals/body_acc_{x,y,z}_*.txt` | Acceleration with gravity removed | g |
| `{train,test}/Inertial Signals/body_gyro_{x,y,z}_*.txt` | Angular velocity | rad/s |
| `{train,test}/X_*.txt` | 561 precomputed features, normalised to [-1, 1] | – |
| `{train,test}/y_*.txt`, `subject_*.txt` | Label 1–6 and subject id per window | – |

### Verified properties

- Rows are sorted by subject. For consecutive windows of the same subject, samples 64–127 of window *i* equal samples 0–63 of window *i+1* in 9,442 of the 10,297 consecutive pairs, so the signal can be stitched back into continuous segments.
- Stitching yields **857 segments** (train 600, test 257). Every segment has exactly one label and lasts 4–38 s; sitting segments last about 11–32 s. Long scenarios (for example 45 minutes of sitting) therefore have to be composed from many segments.
- There are no transitions (sit-to-stand), no "phone on the table" class and no pocket placement.

A logistic-regression baseline on the 561 precomputed features is in `analysis/ucihar_exploration.ipynb`.

## `raw/own/` — own recordings (not published)

Pocket and desk recordings of the two participants, P1 and P2, in the app's recording format
(`data/raw/own/<person>/<session>/rec-*.csv` with a `.json` sidecar each; see `docs/data-pipeline.md`). They are
personal motion data and are not part of the repository. `tools/device/pull_recordings.py` copies recordings from a
phone into this layout.

## `external/` — public pocket datasets for the cross-dataset validation

Downloaded by `research/cross_dataset/download.py`, which checks every file against the SHA-256 checksums in
`research/cross_dataset/manifest.json` and extracts only what the study uses
([`research/cross_dataset/README.md`](../research/cross_dataset/README.md)).

| Path | Dataset | Content | Unit and convention |
| --- | --- | --- | --- |
| `external/motionsense/A_DeviceMotion_data/<activity>_<trial>/sub_<n>.csv` | MotionSense (24 people, iPhone 6s, front trouser pocket), GitHub repository at a fixed commit | Core Motion attitude, gravity, rotation rate, user acceleration per trial, 50 Hz, no timestamps | gravity and user acceleration in g with gravity pointing toward the earth (Android: a = −9.80665 · (gravity + user acceleration)); rad/s |
| `external/realworld/thigh/proband<n>/<acc\|gyr>_<activity>[_<part>]_thigh.csv` | RealWorld (HAR), thigh position (15 people, Galaxy S4, trouser pocket), official full archive (deleted after extraction) | accelerometer and gyroscope of seven activities | m/s² including gravity, Android device frame; rad/s; `attr_time` is the delivery time in epoch ms |
| `external/realworld/photos/` (optional, `--photos`) | RealWorld thigh photos | used only to note the trouser type; they show people and are never published | – |

Licences: the MotionSense repository is MIT-licensed and its Kaggle mirror lists the Open Database License; the
RealWorld page states no licence and asks users to cite its paper. Neither dataset is redistributed here.
