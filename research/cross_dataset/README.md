# Cross-dataset validation of the pocket posture recognizer

Does recognizer v2 (orientation-free motion model, then sitting vs standing from the inclination of the phone's long
axis) work for other people, other phones and other datasets? The study evaluates it on two public datasets with a
phone in the trouser pocket and on the two own recordings, against model v1, classifiers trained on the target
dataset and a cross-dataset train/test matrix.

- Plan, pre-registered before any result: [`PLAN.md`](PLAN.md)
- Report: [`ml/reports/cross_dataset.md`](../../ml/reports/cross_dataset.md)
- Per-person results: [`results/per_person.csv`](results/per_person.csv); summaries and tests: [`results/summary.json`](results/summary.json)

## Data

| Dataset | Source | Licence / terms | Cite |
| --- | --- | --- | --- |
| MotionSense | [github.com/mmalekzadeh/motion-sense](https://github.com/mmalekzadeh/motion-sense), commit `261cb0d` | repository MIT; the Kaggle mirror lists the Open Database License for the database | Malekzadeh, Clegg, Cavallaro, Haddadi: *Mobile Sensor Data Anonymization*, IoTDI 2019, doi:10.1145/3302505.3310068 |
| RealWorld (HAR) | [Universität Mannheim, dataset page](https://www.uni-mannheim.de/dws/research/projects/activity-recognition/dataset/dataset-realworld/) | no licence stated; the page asks users to cite the paper | Sztyler, Stuckenschmidt: *On-body Localization of Wearable Devices: An Investigation of Position-Aware Activity Recognition*, PerCom 2016 |
| UCI HAR (training only) | see [`data/README.md`](../../data/README.md) | CC BY 4.0 | see the main README |
| Own recordings (P1, P2) | not published | – | – |

Raw data are never committed or redistributed. Only aggregate results per person are published.

## Reproducing

From the repository root, with the environment of `ml/requirements.txt` (`ml/.venv`):

```sh
python research/cross_dataset/download.py      # ~0.4 GB kept; downloads the 3.7 GB RealWorld archive once and deletes it
python research/cross_dataset/run.py           # ~15 min on 32 cores; writes results/ and out/
python research/cross_dataset/report.py        # writes ml/reports/cross_dataset.md, the figures, docs/report/generated/
python -m pytest research/cross_dataset/tests  # synthetic tests, no data needed
cd docs/report && latexmk -pdf main.tex        # technical report (LaTeX, biblatex/biber)
```

The technical report [`docs/report/main.pdf`](../../docs/report/main.pdf) takes every number and table from
`docs/report/generated/`, which `report.py` writes from `results/`; its references are in
[`docs/report/refs.bib`](../../docs/report/refs.bib).

`download.py` checks every file against [`manifest.json`](manifest.json) (SHA-256). `run.py` needs the own recordings
and UCI HAR; it finds them through `--own-dir` / `STILLALIVE_OWN_DIR` (default `data/raw/own`) and `--uci-dir` /
`STILLALIVE_UCI_DIR` (default `data/raw/uci-har`). Window caches, comparison models and per-window predictions are
written to `out/` (git-ignored). The app's models in `app/src/main/assets/models/` and the golden files are only read;
their SHA-256 is recorded in `results/summary.json`.

## Code

| File | Role |
| --- | --- |
| `download.py` | downloads and checks the datasets; extracts only the files used |
| `xds/data.py` | loading, unit and sign conversion, resampling, windows, trimming, calibration windows |
| `xds/methods.py` | v1, v2, calibration, reference-direction variant, comparison classifiers |
| `xds/metrics.py`, `xds/stats.py` | per-person metrics; bootstrap intervals, Wilcoxon tests, Holm correction |
| `run.py`, `report.py` | all experiments; the report |

Feature extraction, models, smoother, recognizer and calibration are imported unchanged from `ml/stillalive_ml`, the
Python reference that golden-vector tests keep identical to the app's Kotlin code.
