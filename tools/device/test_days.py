"""Test days on real phones: copies the app's live database and evaluates it.
`sitting` compares the debug test diary (`core.test_diary`) with the app's SEDENTARY posture time per local day;
`safety` lists the safety check's questions, escalations and endings per day. `pull` needs a debug build (`run-as`).

Usage:
    python tools/device/test_days.py pull --serial <serial> --person P1
    python tools/device/test_days.py sitting --person P1
    python tools/device/test_days.py safety --person P1
"""
from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import shutil
import sqlite3
import subprocess
import sys
from pathlib import Path
from zoneinfo import ZoneInfo

REPO_ROOT = Path(__file__).resolve().parents[2]
PACKAGE = "com.yusuaois.stillalive"
DB = "data-live.db"
DEST = REPO_ROOT / "data" / "raw" / "own" / "testdays"
TARGET_ERROR = 0.10


def find_adb() -> str:
    sdk = os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME")
    for c in (shutil.which("adb"), sdk and str(Path(sdk) / "platform-tools" / "adb.exe")):
        if c and Path(c).exists():
            return c
    raise SystemExit("adb not found (PATH or $ANDROID_HOME/platform-tools)")


def pull(args) -> None:
    adb = find_adb()
    out = DEST / args.person / dt.date.today().isoformat()
    out.mkdir(parents=True, exist_ok=True)
    for suffix in ("", "-wal", "-shm"):
        r = subprocess.run([adb, "-s", args.serial, "exec-out", "run-as", PACKAGE, "cat", f"databases/{DB}{suffix}"], capture_output=True)
        if r.returncode != 0 or (suffix == "" and not r.stdout):
            if suffix:
                continue
            raise SystemExit(f"could not read {DB}: {r.stderr.decode(errors='replace').strip()} (debug build installed?)")
        (out / f"{DB}{suffix}").write_bytes(r.stdout)
    print(f"copied to {out.relative_to(REPO_ROOT)}")


def latest_db(person: str, path: str | None) -> Path:
    if path:
        return Path(path)
    copies = sorted((DEST / person).glob(f"*/{DB}"))
    if not copies:
        raise SystemExit(f"no copy for {person}: run  test_days.py pull --serial … --person {person}  first")
    return copies[-1]


def connect(path: Path) -> sqlite3.Connection:
    return sqlite3.connect(f"file:{path}?mode=ro", uri=True)


def local_day(ms: int, zone: ZoneInfo) -> dt.date:
    return dt.datetime.fromtimestamp(ms / 1000, zone).date()


def overlap(segments, a: int, b: int, values: set[str]) -> int:
    """Returns the milliseconds of [a, b) covered by segments (start, end or None = open, value) with a value in `values`."""
    total = 0
    for start, end, value in segments:
        if value not in values:
            continue
        s, e = max(start, a), min(end if end is not None else b, b)
        if e > s:
            total += e - s
    return total


def sitting_rows(con: sqlite3.Connection, zone: ZoneInfo) -> list[dict]:
    diary = [(at, json.loads(p).get("state")) for at, p in con.execute(
        "SELECT at, payload FROM events WHERE type = 'core.test_diary' ORDER BY at")]
    posture = con.execute("SELECT start_at, end_at, value FROM segments WHERE state = 'core.activity.posture'").fetchall()
    klass = con.execute("SELECT start_at, end_at, value FROM segments WHERE state = 'core.activity.class'").fetchall()
    days: dict[dt.date, list] = {}
    for at, state in diary:
        days.setdefault(local_day(at, zone), []).append((at, state))
    rows = []
    for day, entries in sorted(days.items()):
        a, b = entries[0][0], entries[-1][0]
        diary_sit = sum(n[0] - e[0] for e, n in zip(entries, entries[1:]) if e[1] == "SIT")
        app_sit = overlap(posture, a, b, {"SEDENTARY"})
        rows.append({
            "day": day, "entries": len(entries), "span_h": (b - a) / 3.6e6, "diary_min": diary_sit / 60000,
            "app_min": app_sit / 60000, "presumed_min": overlap(klass, a, b, {"PRESUMED_SITTING"}) / 60000,
            "unknown_min": overlap(posture, a, b, {"UNKNOWN", "NOT_CARRIED"}) / 60000,
            "error": (app_sit - diary_sit) / diary_sit if diary_sit else float("nan"),
            "open_end": entries[-1][1] == "SIT",
        })
    return rows


def sitting(args) -> None:
    zone = ZoneInfo(args.zone)
    path = latest_db(args.person, args.db)
    rows = sitting_rows(connect(path), zone)
    print(f"# Sitting time: app vs test diary — {args.person} ({path.relative_to(REPO_ROOT) if path.is_relative_to(REPO_ROOT) else path})\n")
    print("| day | diary entries | span | diary: sitting | app: sitting | of which presumed (phone on the desk) | app: unknown | error | within 10 % |")
    print("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |")
    ok_days = 0
    for r in rows:
        ok = abs(r["error"]) <= TARGET_ERROR
        ok_days += ok and not r["open_end"]
        flag = " (open end: last entry SIT)" if r["open_end"] else ""
        print(f"| {r['day']} | {r['entries']} | {r['span_h']:.1f} h | {r['diary_min']:.0f} min | {r['app_min']:.0f} min | "
              f"{r['presumed_min']:.0f} min | {r['unknown_min']:.0f} min | {100 * r['error']:+.1f} % | {'yes' if ok else 'no'}{flag} |")
    if not rows:
        print("| – | no diary entries | | | | | | | |")
    print(f"\nTarget: |error| ≤ 10 % on 3 test days — {ok_days} day(s) within it.")


def safety_rows(con: sqlite3.Connection, zone: ZoneInfo) -> list[dict]:
    def events(type_):
        return [(at, json.loads(p)) for at, p in con.execute("SELECT at, payload FROM events WHERE type = ? ORDER BY at", (type_,))]
    started = events("safety.check_started")
    escalated = events("safety.escalated")
    ended = events("safety.check_ended")
    signals = events("core.liveness.signal")
    status = con.execute("SELECT start_at, end_at, value FROM segments WHERE state = 'safety.status'").fetchall()
    days = sorted({local_day(at, zone) for at, _ in started + signals} | {local_day(s, zone) for s, _, _ in status})
    rows = []
    for day in days:
        a = int(dt.datetime.combine(day, dt.time(0), zone).timestamp() * 1000)
        b = int(dt.datetime.combine(day + dt.timedelta(days=1), dt.time(0), zone).timestamp() * 1000)
        checks = []
        for at, p in started:
            if not a <= at < b:
                continue
            nxt = [t for t, _ in started if t > at]
            until = nxt[0] if nxt else b + 86_400_000
            steps = [q.get("step") for t, q in escalated if at <= t < until]
            end = next(((t, q) for t, q in ended if at <= t < until), None)
            checks.append({"at": at, "debug": bool(p.get("debug")), "offBody": bool(p.get("offBody")), "silentSince": p.get("lastSign"),
                           "thresholdMin": (p.get("thresholdMs") or 0) / 60000, "maxStep": max([1] + [s for s in steps if s]),
                           "end": end[1].get("reason") if end else "open", "endAt": end[0] if end else None})
        rows.append({"day": day, "watchingH": overlap(status, a, b, {"WATCHING"}) / 3.6e6,
                     "signals": sum(1 for t, _ in signals if a <= t < b), "checks": checks})
    return rows


def safety(args) -> None:
    zone = ZoneInfo(args.zone)
    path = latest_db(args.person, args.db)
    rows = safety_rows(connect(path), zone)
    hhmm = lambda ms: dt.datetime.fromtimestamp(ms / 1000, zone).strftime("%H:%M") if ms else "–"  # noqa: E731
    print(f"# Safety check on the test days — {args.person}\n")
    print("| day | watching | signs of life | questions (not tests) | alarms | contacts | tests (debug) |")
    print("| --- | ---: | ---: | ---: | ---: | ---: | ---: |")
    false_days = 0
    for r in rows:
        real = [c for c in r["checks"] if not c["debug"]]
        false_days += bool(real)
        print(f"| {r['day']} | {r['watchingH']:.1f} h | {r['signals']} | {len(real)} | {sum(c['maxStep'] >= 2 for c in real)} | "
              f"{sum(c['maxStep'] >= 3 for c in real)} | {sum(c['debug'] for c in r['checks'])} |")
    print("\n## Every question\n")
    print("| day | asked | silent since | threshold | phone off the body | furthest step | ended | test |")
    print("| --- | --- | --- | ---: | --- | ---: | --- | --- |")
    for r in rows:
        for c in r["checks"]:
            print(f"| {r['day']} | {hhmm(c['at'])} | {hhmm(c['silentSince'])} | {c['thresholdMin']:.0f} min | {'yes' if c['offBody'] else 'no'} | "
                  f"{c['maxStep']} | {c['end']} {hhmm(c['endAt'])} | {'yes' if c['debug'] else ''} |")
    print(f"\nTarget: no false alarm in 5 test days — {len(rows)} day(s) with data, {false_days} with a question. "
          "Every question on a normal day is a false alarm (step 1); an alarm (step 2) or a message (step 3) on such a day "
          "is the serious kind.")


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0], formatter_class=argparse.RawDescriptionHelpFormatter, epilog=__doc__)
    sub = p.add_subparsers(dest="cmd", required=True)
    a = sub.add_parser("pull", help="copy data-live.db from a phone (debug build)")
    a.add_argument("--serial", required=True)
    a.add_argument("--person", required=True, help="P1 or P2 (never a name)")
    a.set_defaults(func=pull)
    for name, func in (("sitting", sitting), ("safety", safety)):
        s = sub.add_parser(name)
        s.add_argument("--person", required=True)
        s.add_argument("--db", help="a copied data-live.db (default: the newest copy of --person)")
        s.add_argument("--zone", default="Europe/Berlin")
        s.set_defaults(func=func)
    args = p.parse_args(argv)
    args.func(args)
    return 0


if __name__ == "__main__":
    sys.exit(main())
