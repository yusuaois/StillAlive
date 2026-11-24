"""Validates the hand-written replay scenarios against their schema and the replay index."""
from __future__ import annotations

import json
import re

import pytest

import build_replay_assets as replay
from stillalive_ml.uci import CLASSES

SCENARIO_DIR = replay.DEFAULT_OUT / "scenarios"
SCENARIOS = sorted(SCENARIO_DIR.glob("*.json"))


def load(path):
    return json.loads(path.read_text(encoding="utf-8"))


def index():
    return load(replay.DEFAULT_OUT / "index.json")


def test_the_built_in_scenarios_exist():
    assert {p.stem for p in SCENARIOS} == {"office_day", "sedentary_stress", "active_day", "short_mix", "incident_day"}


@pytest.mark.parametrize("path", SCENARIOS, ids=lambda p: p.stem)
def test_scenario_schema(path):
    s = load(path)
    assert s["id"] == path.stem
    assert {"en", "de"} <= set(s["name"]) and {"en", "de"} <= set(s["description"])
    assert re.fullmatch(r"([01]\d|2[0-3]):[0-5]\d", s["start"])
    assert isinstance(s["seed"], int)
    assert s["steps"], "a scenario needs steps"
    for step in s["steps"]:
        assert step["activity"] in CLASSES
        assert step["minutes"] > 0
    hours, minutes = map(int, s["start"].split(":"))
    total = sum(step["minutes"] for step in s["steps"])
    assert hours * 60 + minutes + total <= 24 * 60, "a scenario must end on the same day"


@pytest.mark.parametrize("path", SCENARIOS, ids=lambda p: p.stem)
def test_every_activity_has_segments_for_the_chosen_subjects(path):
    s = load(path)
    segments = index()["segments"]
    subjects = s.get("subjects") or sorted({seg["subject"] for seg in segments})
    for subject in subjects:
        available = {seg["activity"] for seg in segments if seg["subject"] == subject}
        missing = {step["activity"] for step in s["steps"]} - available
        assert not missing, f"subject {subject} has no segments for {missing}"


def test_office_day_matches_the_data_contract():
    s = load(SCENARIO_DIR / "office_day.json")
    assert s["start"] == "08:30"
    assert sum(step["minutes"] for step in s["steps"]) == 600
    short_stands = [st for st in s["steps"] if st["activity"] == "STANDING" and st["minutes"] < 1]
    assert len(short_stands) == 1
