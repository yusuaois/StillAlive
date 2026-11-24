"""Copies the app's recordings (and device diagnostics) from a phone to data/raw/own/.
Recordings go to data/raw/own/<recording date>/, diagnostics to data/raw/own/diagnostics/; files of equal size are skipped.
Needs a debug build of the app (adb `run-as`), no root.

Usage:
    python tools/device/pull_recordings.py
    python tools/device/pull_recordings.py --serial <serial>
    python tools/device/pull_recordings.py --delete
"""
from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
PACKAGE = "com.yusuaois.stillalive"
DEFAULT_DEST = REPO_ROOT / "data" / "raw" / "own"
REC_NAME = re.compile(r"^rec-(\d{4})(\d{2})(\d{2})-\d{6}\.(csv|json)$")


def find_adb() -> str:
    candidates = []
    for var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if os.environ.get(var):
            candidates.append(Path(os.environ[var]) / "platform-tools")
    local = REPO_ROOT / "local.properties"
    if local.exists():
        for line in local.read_text(encoding="utf-8").splitlines():
            if line.startswith("sdk.dir="):
                candidates.append(Path(line.split("=", 1)[1].replace("\\:", ":").replace("\\\\", "\\")) / "platform-tools")
    for directory in candidates:
        for name in ("adb.exe", "adb"):
            if (directory / name).exists():
                return str(directory / name)
    found = shutil.which("adb")
    if not found:
        sys.exit("adb not found: set ANDROID_HOME or put platform-tools on the PATH")
    return found


class Device:
    def __init__(self, adb: str, serial: str, package: str):
        self.adb, self.serial, self.package = adb, serial, package

    def run(self, *args: str) -> bytes:
        result = subprocess.run([self.adb, "-s", self.serial, "exec-out", "run-as", self.package, *args], capture_output=True)
        if result.returncode != 0:
            raise RuntimeError((result.stderr or result.stdout).decode(errors="replace").strip())
        return result.stdout

    def list(self, directory: str) -> dict[str, int]:
        """Returns file name -> size in bytes of a directory in the app's data (empty if it does not exist)."""
        try:
            out = self.run("ls", "-l", directory).decode(errors="replace")
        except RuntimeError as e:
            if "No such file" in str(e):
                return {}
            raise
        files = {}
        for line in out.splitlines():
            parts = line.split()
            if len(parts) >= 8 and not line.startswith(("d", "total")):
                files[parts[-1]] = int(parts[4])
        return files

    def read(self, path: str) -> bytes:
        return self.run("cat", path)

    def delete(self, path: str) -> None:
        self.run("rm", path)


def connected_devices(adb: str) -> list[str]:
    out = subprocess.run([adb, "devices"], capture_output=True, text=True, check=True).stdout
    return [line.split()[0] for line in out.splitlines()[1:] if line.strip().endswith("device")]


def pull(device: Device, remote_dir: str, dest_for, delete: bool) -> tuple[int, int]:
    copied = skipped = 0
    for name, size in sorted(device.list(remote_dir).items()):
        target = dest_for(name)
        if target is None:
            continue
        if target.exists() and target.stat().st_size == size:
            skipped += 1
        else:
            data = device.read(f"{remote_dir}/{name}")
            if len(data) != size:
                print(f"  note: {name} changed while copying ({size} → {len(data)} bytes)")
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
            copied += 1
            print(f"  {name} → {target.relative_to(REPO_ROOT) if target.is_relative_to(REPO_ROOT) else target}")
        if delete and target.exists() and target.stat().st_size == size:
            device.delete(f"{remote_dir}/{name}")
    return copied, skipped


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--serial", help="adb serial (needed when several devices are connected)")
    parser.add_argument("--package", default=PACKAGE)
    parser.add_argument("--dest", type=Path, default=DEFAULT_DEST)
    parser.add_argument("--no-diagnostics", action="store_true", help="only recordings")
    parser.add_argument("--delete", action="store_true", help="delete copied files on the phone (after a size check)")
    args = parser.parse_args(argv)

    adb = find_adb()
    serial = args.serial
    if not serial:
        devices = connected_devices(adb)
        if len(devices) != 1:
            sys.exit(f"connected devices: {devices or 'none'} — choose one with --serial")
        serial = devices[0]
    device = Device(adb, serial, args.package)
    print(f"Device {serial}, package {args.package} → {args.dest}")

    def recording_target(name: str) -> Path | None:
        m = REC_NAME.match(name)
        return args.dest / f"{m.group(1)}-{m.group(2)}-{m.group(3)}" / name if m else None

    copied, skipped = pull(device, "files/recordings", recording_target, args.delete)
    print(f"Recordings: {copied} copied, {skipped} already there")
    if not args.no_diagnostics:
        c, s = pull(device, "files/diagnostics", lambda n: args.dest / "diagnostics" / n if n.endswith((".json", ".jsonl")) else None, False)
        print(f"Diagnostics: {c} copied, {s} already there")
    return 0


if __name__ == "__main__":
    sys.exit(main())
