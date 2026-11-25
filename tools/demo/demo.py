"""Starts, controls and stops the local replay setup: ThingsBoard, simulated colleagues, aggregator, emulator and app.

Every adb command targets the emulator unless --serial names a phone (replay and control commands only).

Usage:
    tools\\demo\\start_demo.cmd [--install] [--browser] [--keep-today] [--date yyyy-mm-dd]
    tools\\demo\\demo.cmd replay <scenario> [--date yyyy-mm-dd]
    tools\\demo\\demo.cmd incident | pause | resume | seek HH:mm | screen-off | status | reset-today
    tools\\demo\\demo.cmd safety-check --step N
    tools\\demo\\demo.cmd --serial <serial> incident
    tools\\demo\\stop_demo.cmd
"""
from __future__ import annotations

import argparse
import datetime
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.request
import webbrowser
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
IOT = ROOT / "iot"
STATE = Path(__file__).resolve().parent / ".state"
PIDS = STATE / "pids.json"
PY = sys.executable

SDK = Path(os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME") or ".")
ADB = str(SDK / "platform-tools" / "adb.exe")
EMULATOR = str(SDK / "emulator" / "emulator.exe")
SERIAL = "emulator-5554"
AVD = "Pixel_9_API_36"
PKG = "com.yusuaois.stillalive"
ACTIVITY = f"{PKG}/.MainActivity"
ACTION = f"{PKG}.action.DEMO"
RECEIVER = f"{PKG}/.demo.DemoCommandReceiver"
APK = ROOT / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
TB_URL = "http://127.0.0.1:9090"
DOCKER_DESKTOP = Path(os.environ.get("ProgramFiles", "C:/Program Files")) / "Docker" / "Docker" / "Docker Desktop.exe"

DETACHED = 0x00000008 | 0x00000200  # DETACHED_PROCESS | CREATE_NEW_PROCESS_GROUP (Windows)
CHILD_ENV = {**os.environ, "PYTHONUTF8": "1", "PYTHONIOENCODING": "utf-8"}


def say(msg: str) -> None:
    print(f"[demo] {msg}", flush=True)


def run(cmd: list[str], cwd: Path | None = None, check: bool = True, quiet: bool = False, timeout: float | None = 600) -> subprocess.CompletedProcess:
    r = subprocess.run(cmd, cwd=cwd, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=timeout, env=CHILD_ENV)
    if not quiet and r.stdout.strip():
        print(r.stdout.strip(), flush=True)
    if check and r.returncode != 0:
        raise SystemExit(f"[demo] failed: {' '.join(cmd)}\n{r.stderr.strip() or r.stdout.strip()}")
    return r


def adb(*args: str, check: bool = True, quiet: bool = True) -> subprocess.CompletedProcess:
    return run([ADB, "-s", SERIAL, *args], check=check, quiet=quiet, timeout=120)


def shell(command: str, check: bool = True) -> str:
    return adb("shell", command, check=check).stdout.strip()


def wait_for(what: str, test, timeout: float, every: float = 3.0) -> None:
    say(f"waiting for {what} ...")
    end = time.time() + timeout
    while time.time() < end:
        try:
            if test():
                return
        except Exception:  # noqa: BLE001
            pass
        time.sleep(every)
    raise SystemExit(f"[demo] {what}: not ready after {timeout:.0f} s")


def load_pids() -> dict:
    return json.loads(PIDS.read_text()) if PIDS.exists() else {}


def save_pids(pids: dict) -> None:
    STATE.mkdir(exist_ok=True)
    PIDS.write_text(json.dumps(pids, indent=1))


def alive(pid: int) -> bool:
    r = subprocess.run(["tasklist", "/FI", f"PID eq {pid}", "/NH"], capture_output=True, text=True)
    return str(pid) in r.stdout


def spawn(name: str, cmd: list[str], cwd: Path = ROOT) -> None:
    pids = load_pids()
    if name in pids and alive(pids[name]):
        say(f"{name} is already running (pid {pids[name]})")
        return
    STATE.mkdir(exist_ok=True)
    log = open(STATE / f"{name}.log", "a", encoding="utf-8")  # noqa: SIM115
    p = subprocess.Popen(cmd, cwd=cwd, stdout=log, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, creationflags=DETACHED, env=CHILD_ENV)
    pids[name] = p.pid
    save_pids(pids)
    say(f"{name} started (pid {p.pid}, log tools/demo/.state/{name}.log)")


def kill_all() -> None:
    pids = load_pids()
    for name, pid in pids.items():
        if alive(pid):
            subprocess.run(["taskkill", "/PID", str(pid), "/T", "/F"], capture_output=True)
            say(f"{name} stopped")
    if PIDS.exists():
        PIDS.unlink()


def thingsboard_up(backfill_days: int, keep_today: bool = False) -> None:
    if shutil.which("docker") is None:
        raise SystemExit("[demo] docker not found: install Docker Desktop (see iot/README.md)")
    if subprocess.run(["docker", "info"], capture_output=True).returncode != 0:
        if DOCKER_DESKTOP.exists():
            say("starting Docker Desktop")
            subprocess.Popen([str(DOCKER_DESKTOP)], creationflags=DETACHED)
        wait_for("Docker", lambda: subprocess.run(["docker", "info"], capture_output=True).returncode == 0, 180, 5)
    say("ThingsBoard: docker compose up -d")
    run(["docker", "compose", "up", "-d"], cwd=IOT)
    wait_for(f"ThingsBoard at {TB_URL}", lambda: urllib.request.urlopen(TB_URL, timeout=5).status == 200, 240, 5)
    say("ThingsBoard set-up (iot/setup.py)")
    run([PY, str(IOT / "setup.py")], quiet=True, timeout=600)
    say(f"colleagues: {backfill_days} days of history")
    run([PY, str(IOT / "simulate_employees.py"), "backfill", "--days", str(backfill_days), "--until", "today"], timeout=900)
    if not keep_today:
        clear_today()
    spawn("aggregator", [PY, str(IOT / "aggregator.py")])
    spawn("colleagues", [PY, str(IOT / "simulate_employees.py"), "follow", "--bucket", "5"])


def clear_today() -> None:
    """Deletes today's telemetry of all phones and departments, today's alarms and every still-active alarm.
    ThingsBoard updates an active alarm instead of raising a new one, so old active alarms would keep their old date.
    Pauses a running emulator replay first, so that no bucket lands after the deletion."""
    if f"{SERIAL}\tdevice" in devices():
        demo_command("--es", "command", "pause")
        time.sleep(2)
    sys.path.insert(0, str(IOT))
    from tb import Rest  # noqa: PLC0415
    from datetime import datetime  # noqa: PLC0415

    config = json.loads((IOT / "config.json").read_text(encoding="utf-8"))
    admin = config["tenant"]["admin"]
    rest = Rest(config.get("url", TB_URL), admin["email"], admin["password"])
    start = int(datetime.now().astimezone().replace(hour=0, minute=0, second=0, microsecond=0).timestamp() * 1000)
    end = start + 2 * 86_400_000  # two days: replays may run ahead of the wall clock
    n = 0
    for kind, path in (("DEVICE", "/api/tenant/devices"), ("ASSET", "/api/tenant/assets")):
        for entity in rest.page(path):
            eid = entity["id"]["id"]
            keys = rest.get(f"/api/plugins/telemetry/{kind}/{eid}/keys/timeseries") or []
            if keys:
                rest.delete(f"/api/plugins/telemetry/{kind}/{eid}/timeseries/delete", keys=",".join(keys), startTs=start, endTs=end,
                            deleteAllDataForKeys="false", deleteLatest="true", rewriteLatestIfDeleted="true")
                n += 1
    today = {a["id"]["id"] for a in rest.page("/api/v2/alarms", startTime=start, endTime=end)}
    active = {a["id"]["id"] for a in rest.page("/api/v2/alarms", statusList="ACTIVE")}
    for alarm_id in today | active:
        rest.delete(f"/api/alarm/{alarm_id}")
    say(f"today cleared: telemetry of {n} devices and departments, {len(today)} alarms of today, "
        f"{len(active - today)} older alarms still active")


def reset_today(args) -> None:
    """Clears today, restarts the colleagues and the aggregator and starts the replay again on the emulator,
    so that today is filled only by the new replay and the colleagues following it."""
    pids = load_pids()
    for name in ("colleagues", "aggregator"):
        if name in pids and alive(pids[name]):
            subprocess.run(["taskkill", "/PID", str(pids[name]), "/T", "/F"], capture_output=True)
    clear_today()
    spawn("aggregator", [PY, str(IOT / "aggregator.py")])
    spawn("colleagues", [PY, str(IOT / "simulate_employees.py"), "follow", "--bucket", "5"])
    if f"{SERIAL}\tdevice" in devices():
        start_replay(args.scenario, 60, date=args.date)


def thingsboard_down() -> None:
    if shutil.which("docker") and subprocess.run(["docker", "info"], capture_output=True).returncode == 0:
        say("ThingsBoard: docker compose stop")
        run(["docker", "compose", "stop"], cwd=IOT, check=False)


def devices() -> str:
    return run([ADB, "devices"], quiet=True).stdout


def emulator_up() -> None:
    if f"{SERIAL}\tdevice" not in devices():
        say(f"starting the emulator {AVD}")
        STATE.mkdir(exist_ok=True)
        log = open(STATE / "emulator.log", "a", encoding="utf-8")  # noqa: SIM115
        subprocess.Popen([EMULATOR, "-avd", AVD, "-no-boot-anim", "-no-audio"], stdout=log, stderr=subprocess.STDOUT,
                         stdin=subprocess.DEVNULL, creationflags=DETACHED)
        wait_for("the emulator", lambda: f"{SERIAL}\tdevice" in devices(), 180)
    wait_for("Android to boot", lambda: shell("getprop sys.boot_completed", check=False) == "1", 300)
    name = adb("emu", "avd", "name").stdout.split()[0]
    if name != AVD:
        raise SystemExit(f"[demo] {SERIAL} is {name}, not {AVD}: stop it first")


def prepare_emulator() -> None:
    """Sets portrait, light mode and normal font, grants the app's permissions and snoozes other notifications."""
    for c in [
        "settings put system accelerometer_rotation 0", "settings put system user_rotation 0", "cmd uimode night no",
        "settings put system font_scale 1.0", "settings put global heads_up_notifications_enabled 1",
        f"pm grant {PKG} android.permission.POST_NOTIFICATIONS", f"pm grant {PKG} android.permission.ACTIVITY_RECOGNITION",
        f"appops set {PKG} USE_FULL_SCREEN_INTENT allow",
        "cmd statusbar collapse",
    ]:
        shell(c, check=False)
    snooze_other_notifications()


def snooze_other_notifications() -> None:
    """Snoozes every notification of other packages for 24 h."""
    dump = adb("shell", "dumpsys notification --noredact", check=False).stdout
    keys = {k for pkg, k in re.findall(r"NotificationRecord\([^:]*: pkg=(\S+) .*?key=([^:]+):", dump) if pkg != PKG}
    for key in keys:
        adb("shell", f"cmd notification snooze --for 86400000 '{key}'", check=False)
    if keys:
        say(f"snoozed {len(keys)} system notification(s) for 24 h")


def install() -> None:
    if not APK.exists():
        raise SystemExit("[demo] no debug APK: run  gradlew.bat assembleDebug  first")
    say(f"installing {APK.name} on {SERIAL}")
    adb("install", "-r", str(APK), quiet=False)


def demo_intent(*extras: str) -> None:
    adb("shell", "am", "start", "--activity-clear-top", "--activity-single-top", "-n", ACTIVITY, "-a", ACTION, *extras)


def demo_command(*extras: str) -> None:
    """Sends a control command (pause, resume, seek, ...) as a broadcast, so the app does not cover the safety alarm."""
    adb("shell", "am", "broadcast", "-n", RECEIVER, "-a", ACTION, *extras)


def start_replay(scenario: str, speed: int, setup: bool = False, date: str | None = None) -> None:
    extras = ["--es", "scenario", scenario, "--ei", "speed", str(speed)]
    if setup:
        extras = ["--ez", "setup", "true", *extras]
    if date:
        extras += ["--es", "date", date]
    on = f" on {date}" if date else ""
    say(f"app: {'demo settings, ' if setup else ''}replay {scenario}{on} at {speed}x (14 days of demo history take about 30 s)")
    if date and date != today_iso():
        say(f"note: ThingsBoard shows the laptop's today ({today_iso()}), not {date}: the replay's buckets land on {date} "
            "and stay out of today's dashboards (start_demo on that day clears them)")
    demo_intent(*extras)


def today_iso() -> str:
    return datetime.date.today().isoformat()


def iso_date(text: str) -> str:
    """argparse type of --date: returns the date as yyyy-mm-dd."""
    try:
        return datetime.date.fromisoformat(text).isoformat()
    except ValueError as e:
        raise argparse.ArgumentTypeError(f"not a date (yyyy-mm-dd): {text}") from e


def incident(args: argparse.Namespace) -> None:
    """Starts the incident-day replay and pauses it at `args.at`, shortly before the safety question."""
    start_replay("incident_day", 60, date=args.date)
    time.sleep(3)  # the new replay session must exist before it can be paused
    demo_command("--es", "command", "pause")
    demo_command("--es", "command", "seek", "--es", "to", args.at)
    say(f"app: after the pre-roll (about 40 s) the replay waits at {args.at}; continue with: demo.cmd resume")


def start(args) -> None:
    if not args.no_thingsboard:
        thingsboard_up(args.days, args.keep_today)
    if args.no_emulator:
        return
    emulator_up()
    if args.install:
        install()
    prepare_emulator()
    start_replay(args.scenario, args.speed, setup=True, date=args.date)
    if args.browser and not args.no_thingsboard:
        webbrowser.open(TB_URL)
    say("ready: health manager health@muster.example / Muster-health-1 -> BGM dashboard; operator operator@stillalive.example")


def stop(args) -> None:
    kill_all()
    if not args.keep_thingsboard:
        thingsboard_down()
    if not args.keep_emulator and f"{SERIAL}\tdevice" in devices():
        say("emulator: emu kill")
        adb("emu", "kill", check=False)
    say("stopped")


def status(_args) -> None:
    for name, pid in load_pids().items():
        say(f"{name}: pid {pid} {'running' if alive(pid) else 'not running'}")
    try:
        say(f"ThingsBoard: HTTP {urllib.request.urlopen(TB_URL, timeout=5).status}")
    except Exception as e:  # noqa: BLE001
        say(f"ThingsBoard: not reachable ({e.__class__.__name__})")
    say("emulator: " + ("running" if f"{SERIAL}\tdevice" in devices() else "not running"))


PHONE_COMMANDS = {"replay", "incident", "pause", "resume", "seek", "screen-off", "safety-check"}


def safety_check(args) -> None:
    """Debug builds: runs the safety check's three steps (question, alarm, message) now, `--step` minutes apart."""
    demo_command("--es", "command", "safety-check", "--ei", "stepMinutes", str(args.step))
    say(f"safety check: question now, alarm after {args.step} min, message after {2 * args.step} min — needs the check on "
        "and set up; logs: adb logcat -s SA/demo SA/plugin/safety")


def main(argv=None) -> int:
    global SERIAL
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--serial", help="a real phone's adb serial (replay and control commands only); default the emulator")
    sub = p.add_subparsers(dest="cmd", required=True)
    s = sub.add_parser("start")
    s.add_argument("--scenario", default="office_day")
    s.add_argument("--speed", type=int, default=60, choices=[1, 10, 60, 120])
    s.add_argument("--days", type=int, default=14, help="days of colleague history to send")
    s.add_argument("--install", action="store_true", help="install the debug APK on the emulator first")
    s.add_argument("--browser", action="store_true", help="open ThingsBoard in the default browser")
    s.add_argument("--keep-today", action="store_true", help="keep today's ThingsBoard data and alarms and the active alarms (deleted by default)")
    s.add_argument("--date", type=iso_date, help="replay this day (yyyy-mm-dd) instead of today, e.g. 2026-12-01")
    s.add_argument("--no-thingsboard", action="store_true")
    s.add_argument("--no-emulator", action="store_true")
    s.set_defaults(func=start)
    t = sub.add_parser("stop")
    t.add_argument("--keep-thingsboard", action="store_true")
    t.add_argument("--keep-emulator", action="store_true")
    t.set_defaults(func=stop)
    r = sub.add_parser("replay", help="switch the app to another replay")
    r.add_argument("scenario")
    r.add_argument("--speed", type=int, default=60, choices=[1, 10, 60, 120])
    r.add_argument("--date", type=iso_date, help="replay this day (yyyy-mm-dd) instead of today, e.g. 2026-12-01")
    r.set_defaults(func=lambda a: start_replay(a.scenario, a.speed, date=a.date))
    i = sub.add_parser("incident", help="the incident day, paused shortly before the safety question (default 15:55)")
    i.add_argument("--at", default="15:55")
    i.add_argument("--date", type=iso_date, help="replay this day (yyyy-mm-dd) instead of today")
    i.set_defaults(func=incident)
    sub.add_parser("pause").set_defaults(func=lambda a: demo_command("--es", "command", "pause"))
    sub.add_parser("resume").set_defaults(func=lambda a: demo_command("--es", "command", "resume"))
    k = sub.add_parser("seek", help="fast-forward the replay to a time of the replayed day, e.g. 15:55")
    k.add_argument("to")
    k.set_defaults(func=lambda a: demo_command("--es", "command", "seek", "--es", "to", a.to))
    sub.add_parser("screen-off", help="turn the emulator's screen off (the safety alarm then comes full screen)").set_defaults(
        func=lambda a: adb("shell", "input keyevent KEYCODE_SLEEP"))
    sub.add_parser("status").set_defaults(func=status)
    c = sub.add_parser("safety-check", help="debug builds: the safety check's three steps now, --step minutes apart")
    c.add_argument("--step", type=int, default=1, choices=range(1, 11), metavar="1-10")
    c.set_defaults(func=safety_check)
    z = sub.add_parser("reset-today", help="clear today's ThingsBoard data and alarms and every active alarm, then replay again (start clears them too)")
    z.add_argument("--scenario", default="office_day")
    z.add_argument("--date", type=iso_date, help="replay this day (yyyy-mm-dd) instead of today")
    z.set_defaults(func=reset_today)
    args = p.parse_args(argv)
    if args.serial:
        if args.cmd not in PHONE_COMMANDS:
            raise SystemExit(f"[demo] --serial is for {', '.join(sorted(PHONE_COMMANDS))}; {args.cmd} manages the emulator")
        SERIAL = args.serial
    args.func(args)
    return 0


if __name__ == "__main__":
    sys.exit(main())
