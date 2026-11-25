"""Tests of `tools/device/test_days.py` on a small app-schema database: diary comparison and safety summary."""
from __future__ import annotations

import datetime as dt
import importlib.util
import json
import sqlite3
from pathlib import Path
from zoneinfo import ZoneInfo

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("test_days", ROOT / "tools" / "device" / "test_days.py")
td = importlib.util.module_from_spec(spec)
spec.loader.exec_module(td)
ZONE = ZoneInfo("Europe/Berlin")


def ms(day: str, hhmm: str) -> int:
    return int(dt.datetime.fromisoformat(f"{day}T{hhmm}").replace(tzinfo=ZONE).timestamp() * 1000)


def db() -> sqlite3.Connection:
    con = sqlite3.connect(":memory:")
    con.execute("CREATE TABLE events (id INTEGER PRIMARY KEY, type TEXT, at INTEGER, source TEXT, payload TEXT)")
    con.execute("CREATE TABLE segments (id INTEGER PRIMARY KEY, state TEXT, value TEXT, start_at INTEGER, end_at INTEGER, confidence REAL)")
    return con


def event(con, type_, at, **payload):
    con.execute("INSERT INTO events (type, at, source, payload) VALUES (?, ?, 'core', ?)", (type_, at, json.dumps(payload)))


def segment(con, state, value, a, b):
    con.execute("INSERT INTO segments (state, value, start_at, end_at) VALUES (?, ?, ?, ?)", (state, value, a, b))


def test_sitting_compares_the_diary_span_with_sedentary_time():
    con = db()
    d = "2026-12-02"
    for at, s in (("09:00", "SIT"), ("11:00", "STAND"), ("11:30", "SIT"), ("12:30", "STAND")):
        event(con, "core.test_diary", ms(d, at), state=s)
    segment(con, "core.activity.posture", "SEDENTARY", ms(d, "08:50"), ms(d, "11:05"))
    segment(con, "core.activity.posture", "STANDING", ms(d, "11:05"), ms(d, "11:40"))
    segment(con, "core.activity.posture", "SEDENTARY", ms(d, "11:40"), None)
    segment(con, "core.activity.class", "PRESUMED_SITTING", ms(d, "12:00"), ms(d, "12:30"))
    row = td.sitting_rows(con, ZONE)[0]
    assert row["diary_min"] == 180
    assert row["app_min"] == 125 + 50
    assert row["presumed_min"] == 30
    assert abs(row["error"] - (175 - 180) / 180) < 1e-9
    assert not row["open_end"]


def test_safety_lists_real_questions_apart_from_debug_tests():
    con = db()
    d = "2026-12-03"
    segment(con, "safety.status", "WATCHING", ms(d, "08:00"), ms(d, "20:00"))
    event(con, "core.liveness.signal", ms(d, "09:00"), kind="MOTION")
    event(con, "safety.check_started", ms(d, "14:00"), since=ms(d, "11:30"), lastSign=ms(d, "11:30"), thresholdMs=9_000_000, debug=True)
    event(con, "safety.escalated", ms(d, "14:01"), step=2)
    event(con, "safety.check_ended", ms(d, "14:02"), reason="OK", step=2)
    event(con, "safety.check_started", ms(d, "16:00"), since=ms(d, "13:55"), lastSign=ms(d, "13:55"), thresholdMs=7_200_000)
    event(con, "safety.check_ended", ms(d, "16:03"), reason="SIGNAL", step=1)
    row = td.safety_rows(con, ZONE)[0]
    assert row["watchingH"] == 12
    real = [c for c in row["checks"] if not c["debug"]]
    assert len(real) == 1 and real[0]["maxStep"] == 1 and real[0]["end"] == "SIGNAL"
    assert [c["maxStep"] for c in row["checks"] if c["debug"]] == [2]
