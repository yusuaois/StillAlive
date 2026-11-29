"""Downloads the two external datasets into `data/external/` and checks them against `manifest.json`.

- MotionSense (24 people, iPhone in the front trouser pocket): the device-motion archive and the subject table from
  the authors' GitHub repository at a fixed commit; only `A_DeviceMotion_data/` is extracted.
- RealWorld (HAR) (15 people, thigh = trouser pocket): the official full archive (3.7 GB). Only the thigh
  accelerometer and gyroscope CSVs of the seven activities used are extracted (all parts of split recordings); the
  archive is deleted afterwards unless `--keep-archive` is given. `--photos` also extracts the thigh photos, which show
  identifiable people and are used only to note the trouser/pocket type; they are never published.

Raw data are not redistributed. Usage (from the repository root):

    ml/.venv/Scripts/python research/cross_dataset/download.py            # both datasets
    ml/.venv/Scripts/python research/cross_dataset/download.py --dataset realworld --archive <path to zip>
"""
from __future__ import annotations

import argparse
import hashlib
import io
import json
import re
import shutil
import subprocess
import sys
import urllib.request
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from xds import paths  # noqa: E402

MS_REPO = "https://github.com/mmalekzadeh/motion-sense"
MS_COMMIT = "261cb0d60611a049ab38127738e42cc510ed50f4"
MS_RAW = f"https://raw.githubusercontent.com/mmalekzadeh/motion-sense/{MS_COMMIT}"
MS_FILES = {"A_DeviceMotion_data.zip": "data/A_DeviceMotion_data.zip",
            "data_subjects_info.csv": "data/data_subjects_info.csv",
            "README.md": "README.md", "LICENSE": "LICENSE"}

RW_PAGE = "https://www.uni-mannheim.de/dws/research/projects/activity-recognition/dataset/dataset-realworld/"
RW_ARCHIVE_URL = "http://wifo5-14.informatik.uni-mannheim.de/sensor/dataset/realworld2016/realworld2016_dataset.zip"
RW_ARCHIVE = "realworld2016_dataset.zip"
RW_SUBJECTS = range(1, 16)
RW_ACTIVITIES = ("walking", "sitting", "standing", "lying", "climbingup", "climbingdown", "running")
RW_SENSORS = ("acc", "gyr")


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def fetch(url: str, dest: Path) -> None:
    """Downloads with curl when available (resumable, retries), otherwise urllib."""
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_suffix(dest.suffix + ".part")
    curl = shutil.which("curl")
    if curl:
        subprocess.run([curl, "-sS", "-L", "-C", "-", "--retry", "5", "--retry-delay", "10", "-o", str(tmp), url], check=True)
    else:
        with urllib.request.urlopen(url, timeout=300) as r, tmp.open("wb") as f:
            shutil.copyfileobj(r, f)
    tmp.replace(dest)


def load_manifest() -> dict:
    return json.loads(paths.MANIFEST.read_text(encoding="utf-8")) if paths.MANIFEST.exists() else {}


def check(entry: dict | None, path: Path, write: bool, record: dict, key: str) -> None:
    """Compares a file with its manifest entry, or records it when writing the manifest."""
    digest, size = sha256(path), path.stat().st_size
    if write:
        record[key] = {"bytes": size, "sha256": digest}
        return
    if entry is None:
        raise SystemExit(f"{key}: not in the manifest (run with --write-manifest to record it)")
    if entry["sha256"] != digest or entry["bytes"] != size:
        raise SystemExit(f"{key}: checksum mismatch ({digest}, {size} bytes)")


def motionsense(root: Path, manifest: dict, write: bool) -> dict:
    out = root / "motionsense"
    files = manifest.get("motionsense", {}).get("files", {})
    record: dict = {}
    for name, rel in MS_FILES.items():
        dest = out / name
        if not dest.exists():
            print("downloading", f"{MS_RAW}/{rel}")
            fetch(f"{MS_RAW}/{rel}", dest)
        check(files.get(name), dest, write, record, name)
    target = out / "A_DeviceMotion_data"
    if not target.exists():
        with zipfile.ZipFile(out / "A_DeviceMotion_data.zip") as zf:
            for info in zf.infolist():
                m = re.fullmatch(r"A_DeviceMotion_data/([a-z]{3}_\d+)/(sub_\d+\.csv)", info.filename)
                if m:  # written under names we construct, never the member path itself
                    dest = target / m.group(1) / m.group(2)
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    dest.write_bytes(zf.read(info))
    n = len(list(target.glob("*/sub_*.csv")))
    if n != 360:
        raise SystemExit(f"MotionSense: expected 360 trial files, found {n}")
    print(f"MotionSense: {n} trial files in {target}")
    return {"source": MS_REPO, "commit": MS_COMMIT, "files": record or files}


def realworld_members(zf: zipfile.ZipFile):
    """Yields (output name, bytes) for every thigh CSV of the activities used. Split recordings are stored as nested
    archives `<sensor>_<activity>[_<k>]_csv.zip`; part 1 has no number in some of them."""
    for n in RW_SUBJECTS:
        for sensor in RW_SENSORS:
            for act in RW_ACTIVITIES:
                inner_name = f"proband{n}/data/{sensor}_{act}_csv.zip"
                inner = zipfile.ZipFile(io.BytesIO(zf.read(inner_name)))
                nested = [m for m in inner.namelist() if m.endswith(".zip")]
                if nested:
                    for m in nested:
                        part = re.search(r"_(\d)_csv\.zip$", m)
                        k = int(part.group(1)) if part else 1
                        sub = zipfile.ZipFile(io.BytesIO(inner.read(m)))
                        thigh = [x for x in sub.namelist() if x.endswith("_thigh.csv")]
                        if len(thigh) != 1:
                            raise SystemExit(f"{inner_name}/{m}: {len(thigh)} thigh files")
                        yield f"proband{n}/{sensor}_{act}_{k}_thigh.csv", sub.read(thigh[0])
                else:
                    thigh = [x for x in inner.namelist() if x.endswith("_thigh.csv")]
                    if len(thigh) != 1:
                        raise SystemExit(f"{inner_name}: {len(thigh)} thigh files")
                    yield f"proband{n}/{sensor}_{act}_thigh.csv", inner.read(thigh[0])


def realworld(root: Path, manifest: dict, write: bool, archive: Path | None, photos: bool) -> tuple[dict, Path | None]:
    """Extracts and checks the thigh files; returns the manifest entry and the archive that may be deleted once the
    manifest is written."""
    out = root / "realworld"
    thigh_dir = out / "thigh"
    entry = manifest.get("realworld", {})
    files = entry.get("files", {})
    complete = not write and files and all((thigh_dir / k).exists() for k in files)
    record: dict = {}
    archive_record = entry.get("archive")
    used_archive = None
    if not complete or photos:
        archive = archive or out / RW_ARCHIVE
        if not archive.exists():
            print("downloading", RW_ARCHIVE_URL, "(3.7 GB)")
            fetch(RW_ARCHIVE_URL, archive)
        digest = sha256(archive)
        if write:
            archive_record = {"bytes": archive.stat().st_size, "sha256": digest}
        elif archive_record and digest != archive_record["sha256"]:
            raise SystemExit(f"RealWorld archive: checksum mismatch ({digest})")
        with zipfile.ZipFile(archive) as zf:
            if not complete:
                for name, data in realworld_members(zf):
                    dest = thigh_dir / name
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    dest.write_bytes(data)
            if photos:
                members = set(zf.namelist())
                for n in RW_SUBJECTS:
                    if f"proband{n}/images/thigh.png" not in members:  # not every subject has a thigh photo
                        continue
                    dest = out / "photos" / f"proband{n}_thigh.png"
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    dest.write_bytes(zf.read(f"proband{n}/images/thigh.png"))
        used_archive = archive
    names = sorted(str(p.relative_to(thigh_dir)).replace("\\", "/") for p in thigh_dir.rglob("*_thigh.csv"))
    for name in names:
        check(files.get(name), thigh_dir / name, write, record, name)
    if not write and set(names) != set(files):
        raise SystemExit(f"RealWorld: files differ from the manifest: {sorted(set(files) ^ set(names))[:5]}")
    print(f"RealWorld: {len(names)} thigh files in {thigh_dir}")
    return {"page": RW_PAGE, "source": RW_ARCHIVE_URL, "archive": archive_record, "files": record or files}, used_archive


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    p.add_argument("--dataset", choices=("motionsense", "realworld", "all"), default="all")
    p.add_argument("--external-dir", type=Path, default=paths.EXTERNAL_DIR)
    p.add_argument("--archive", type=Path, help="an already downloaded RealWorld archive")
    p.add_argument("--keep-archive", action="store_true")
    p.add_argument("--photos", action="store_true", help="also extract the RealWorld thigh photos (never publish)")
    p.add_argument("--write-manifest", action="store_true", help="record checksums instead of checking them")
    args = p.parse_args(argv)
    manifest = load_manifest()
    archive = None
    if args.dataset in ("motionsense", "all"):
        manifest["motionsense"] = motionsense(args.external_dir, manifest, args.write_manifest)
    if args.dataset in ("realworld", "all"):
        manifest["realworld"], archive = realworld(args.external_dir, manifest, args.write_manifest, args.archive,
                                                   args.photos)
    if args.write_manifest:
        paths.MANIFEST.write_text(json.dumps(manifest, indent=1) + "\n", encoding="utf-8")
        print("wrote", paths.MANIFEST)
    if archive is not None and not args.keep_archive:  # only after the thigh files are checked or recorded
        archive.unlink()
        print("deleted", archive)
    return 0


if __name__ == "__main__":
    sys.exit(main())
