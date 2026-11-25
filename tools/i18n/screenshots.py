"""Takes screenshots of the main pages in English, German and Chinese into build/screenshots/<lang>/.
Needs a running emulator (Android 13+) with a debug build; starts the office-day replay at 60x and pauses it at --at,
then per language sets the app language, runs a few virtual minutes and captures each page.

Usage:
    python tools/i18n/screenshots.py [--serial <serial>] [--at 11:40] [--no-replay]
    python tools/i18n/screenshots.py --readme    # English Home, Activity, Statistics, Safety -> docs/images/
"""
from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "build" / "screenshots"
IMAGES = ROOT / "docs" / "images"
README_SHOTS = {"1_home": "home", "2_activity": "activity", "4_statistics": "statistics", "7_safety": "safety"}
PACKAGE = "com.yusuaois.stillalive"
ACTIVITY = f"{PACKAGE}/.MainActivity"
DEMO = f"{PACKAGE}.action.DEMO"
RECEIVER = f"{PACKAGE}/.demo.DemoCommandReceiver"
LANGUAGES = {"en": "en-US", "de": "de", "zh": "zh-CN"}

os.environ["MSYS_NO_PATHCONV"] = "1"
serial = "emulator-5554"


def adb(*args: str, capture: bool = False) -> str:
    result = subprocess.run(["adb", "-s", serial, *args], capture_output=True, check=True)
    return result.stdout.decode("utf-8", "replace") if capture else ""


def shell(command: str) -> str:
    return adb("shell", command, capture=True)


def ui() -> str:
    shell("uiautomator dump /sdcard/sa_ui.xml")
    return shell("cat /sdcard/sa_ui.xml")


def bounds(xml: str, attr: str, value: str):
    for node in re.findall(r"<node [^>]*>", xml):
        if f'{attr}="{value}"' in node:
            m = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
            if m:
                x1, y1, x2, y2 = map(int, m.groups())
                return (x1 + x2) // 2, (y1 + y2) // 2
    return None


def tap(tag: str, timeout: float = 8) -> None:
    end = time.time() + timeout
    while time.time() < end:
        point = bounds(ui(), "resource-id", tag)
        if point:
            shell(f"input tap {point[0]} {point[1]}")
            time.sleep(1.5)
            return
        time.sleep(1)
    raise RuntimeError(f"{tag} not found")


def swipe_up(times: int = 1) -> None:
    for _ in range(times):
        shell("input swipe 540 1800 540 700 300")
        time.sleep(0.8)


def scroll_top() -> None:
    for _ in range(4):
        shell("input swipe 540 700 540 1900 150")
    time.sleep(1)


def shot(lang: str, name: str) -> None:
    folder = OUT / lang
    folder.mkdir(parents=True, exist_ok=True)
    png = subprocess.run(["adb", "-s", serial, "exec-out", "screencap", "-p"], capture_output=True, check=True).stdout
    (folder / f"{name}.png").write_bytes(png)
    print("  ", lang, name)


def command(*extras: str) -> None:
    adb("shell", "am", "broadcast", "-n", RECEIVER, "-a", DEMO, *extras)


def start_replay(at: str) -> None:
    adb("shell", "am", "start", "-n", ACTIVITY, "-a", DEMO, "--ez", "setup", "true", "--es", "scenario", "office_day", "--ei", "speed", "60")
    print("replay started; waiting for the demo history (about 40 s)")
    time.sleep(45)
    command("--es", "command", "pause")
    command("--es", "command", "seek", "--es", "to", at)
    time.sleep(5)


def set_language(tag: str) -> None:
    shell(f"cmd locale set-app-locales {PACKAGE} --locales {tag}")
    time.sleep(3)


def capture(lang: str, pages: set[str]) -> None:
    command("--es", "command", "resume")
    time.sleep(8)
    command("--es", "command", "pause")
    shell(f"am start -n {ACTIVITY}")
    time.sleep(2)
    if "tabs" in pages:
        for tab, name in (("tab_home", "1_home"), ("tab_activity", "2_activity"), ("tab_hydration", "3_hydration"), ("tab_statistics", "4_statistics")):
            tap(tab)
            scroll_top()
            shot(lang, name)
    if "settings" in pages:
        tap("tab_home")
        tap("nav_settings")
        scroll_top()
        shot(lang, "5_settings")
        swipe_up(2)
        shot(lang, "5_settings_2")
        shell("input keyevent KEYCODE_BACK")
        time.sleep(1)
    if "notifications" in pages:
        shell("cmd statusbar expand-notifications")
        time.sleep(2)
        clear = bounds(ui(), "text", "Clear all")
        if clear:
            shell(f"input tap {clear[0]} {clear[1]}")
            time.sleep(2)
        shell("cmd statusbar collapse")
        time.sleep(1)
        command("--es", "command", "safety-check", "--ei", "stepMinutes", "10")
        time.sleep(3)
        shell("cmd statusbar expand-notifications")
        time.sleep(2)
        shot(lang, "6_notifications")
        shell("cmd statusbar collapse")
        time.sleep(1)
    if "pages" not in pages:
        return
    tap("tab_more")
    tap("more_safety")
    scroll_top()
    shot(lang, "7_safety")
    swipe_up(2)
    shot(lang, "7_safety_2")
    shell("input keyevent KEYCODE_BACK")
    time.sleep(1)
    tap("more_export")
    scroll_top()
    shot(lang, "8_export")
    shell("input keyevent KEYCODE_BACK")
    time.sleep(1)


def main() -> int:
    global serial
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL", "emulator-5554"))
    parser.add_argument("--at", default="11:40", help="time of the replayed day to stop at")
    parser.add_argument("--no-replay", action="store_true", help="use the replay that is already running")
    parser.add_argument("--languages", default="en,de,zh")
    parser.add_argument("--pages", default="tabs,settings,notifications,pages", help="tabs, settings, notifications, pages (safety, export)")
    parser.add_argument("--readme", action="store_true", help="English tabs and pages only; copy the README screenshots to docs/images/")
    args = parser.parse_args()
    if args.readme:
        args.languages, args.pages = "en", "tabs,pages"
    serial = args.serial
    shell("settings put system user_rotation 0")
    shell("cmd uimode night no")
    if not args.no_replay:
        start_replay(args.at)
    for lang in args.languages.split(","):
        print("language", lang)
        set_language(LANGUAGES[lang])
        capture(lang, set(args.pages.split(",")))
    shell(f"cmd locale set-app-locales {PACKAGE} --locales ''")
    print(f"screenshots in {OUT.relative_to(ROOT)}")
    if args.readme:
        IMAGES.mkdir(parents=True, exist_ok=True)
        for name, short in README_SHOTS.items():
            shutil.copyfile(OUT / "en" / f"{name}.png", IMAGES / f"screenshot_{short}.png")
        print(f"README screenshots in {IMAGES.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
