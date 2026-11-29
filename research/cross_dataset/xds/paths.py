"""Locations of data, outputs and the reference implementation. Personal and licensed data are never inside the
repository's tracked files: external datasets live in `data/external/` (git-ignored), the own recordings and UCI HAR
are found through environment variables or command-line options."""
from __future__ import annotations

import os
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
STUDY = HERE.parent
REPO = STUDY.parents[1]
ML = REPO / "ml"

EXTERNAL_DIR = Path(os.environ.get("STILLALIVE_EXTERNAL_DIR", REPO / "data" / "external"))
OWN_DIR = Path(os.environ.get("STILLALIVE_OWN_DIR", REPO / "data" / "raw" / "own"))
UCI_DIR = Path(os.environ.get("STILLALIVE_UCI_DIR", REPO / "data" / "raw" / "uci-har"))

OUT_DIR = STUDY / "out"            # git-ignored: caches, comparison models, per-window predictions
RESULTS_DIR = STUDY / "results"    # committed: per-person aggregate metrics and the summary
MANIFEST = STUDY / "manifest.json"
REPORT = REPO / "ml" / "reports" / "cross_dataset.md"
FIGURES = REPO / "ml" / "reports"
MODELS = REPO / "app" / "src" / "main" / "assets" / "models"


def use_reference_implementation() -> None:
    """Makes `stillalive_ml` (the Python reference of the app, golden-tested against Kotlin) importable."""
    if str(ML) not in sys.path:
        sys.path.insert(0, str(ML))
