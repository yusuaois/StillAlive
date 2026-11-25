"""Generate the README figures in docs/images/ from committed model metadata.

Usage:
    ml/.venv/Scripts/python tools/docs/make_figures.py
"""
from __future__ import annotations

import json
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
MODEL = ROOT / "app" / "src" / "main" / "assets" / "models" / "activity_v2.json"
OUT = ROOT / "docs" / "images"

VARIANTS = [
    ("v1 (app until now)", "v1: UCI HAR model, waist features"),
    ("v2 before calibration (threshold 0.5)", "v2: thigh angle, default threshold"),
    ("v2 after calibration (personal threshold)", "v2: thigh angle, personal calibration"),
]
COLORS = ["#257de0", "#f47230", "#00b894"]
TEXT, MUTED, GRID = "#1f1f1f", "#5f5f5f", "#e6e6e6"


def posture_accuracy() -> Path:
    """Bar chart of posture accuracy in the pocket per held-out person; returns the PNG path."""
    evaluation = json.loads(MODEL.read_text(encoding="utf-8"))["evaluation"]
    people = sorted(evaluation)
    fig, ax = plt.subplots(figsize=(8, 3.6), dpi=150)
    height, gap = 0.26, 0.02
    for k, ((key, label), color) in enumerate(zip(VARIANTS, COLORS)):
        for i, person in enumerate(people):
            value = 100 * evaluation[person][key]["posture"]
            y = i + (k - 1) * (height + gap)
            ax.barh(y, value, height=height, color=color, label=label if i == 0 else None)
            ax.text(value + 0.6, y, f"{value:.1f} %", va="center", fontsize=8, color=TEXT)
    ax.set_yticks(range(len(people)), [f"{p} held out" for p in people], color=TEXT)
    ax.invert_yaxis()
    ax.set_xlim(0, 108)
    ax.set_xticks(range(0, 101, 20), [f"{v} %" for v in range(0, 101, 20)], color=MUTED, fontsize=8)
    ax.xaxis.grid(True, color=GRID, lw=0.8)
    ax.set_axisbelow(True)
    for side in ("top", "right", "left"):
        ax.spines[side].set_visible(False)
    ax.spines["bottom"].set_color(GRID)
    ax.tick_params(axis="y", length=0)
    ax.set_title("Posture accuracy with the phone in the trouser pocket (leave-one-person-out)",
                 fontsize=10, color=TEXT, loc="left")
    ax.legend(loc="lower center", bbox_to_anchor=(0.45, -0.3), ncol=3, frameon=False, fontsize=8)
    fig.tight_layout()
    OUT.mkdir(parents=True, exist_ok=True)
    path = OUT / "posture_accuracy.png"
    fig.savefig(path, bbox_inches="tight", pad_inches=0.15, metadata={"Software": None})
    plt.close(fig)
    return path


if __name__ == "__main__":
    print(posture_accuracy().relative_to(ROOT))
