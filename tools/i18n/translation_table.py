"""Writes docs/i18n/TRANSLATIONS.md: every UI text in English, German and Chinese, grouped by page.
Sources: the string resources, the LocalizedText.of(en, de, zh) calls in the Kotlin sources, the JSON assets and the
sample scripts.

Usage:
    python tools/i18n/translation_table.py
"""
from __future__ import annotations

import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "build" / "i18n" / "TRANSLATIONS.md"
NL = chr(10)
BS = chr(92)

RESOURCES = {
    "app": ROOT / "app/src/main/res",
    "core:ui": ROOT / "core/ui/src/main/res",
    "core:platform": ROOT / "core/platform/src/main/res",
}

PAGES = [
    ("Navigation and shared", ["nav_", "action_", "more_", "demo_data", "not_medical_advice", "language_"]),
    ("Home, cards and the add-widget wizard", ["home_", "wizard_", "preset_", "range_", "bucket_", "agg_", "widget_"]),
    ("Onboarding and permissions", ["onboarding_", "permission_"]),
    ("Settings", ["settings_", "setting_", "dnd_", "background_", "calibration_"]),
    ("Safety check", ["safety_"]),
    ("Company dashboard export", ["export_"]),
    ("Plugins", ["plugins_", "plugin_state_", "capability_"]),
    ("Scripts", ["scripts_", "script_", "cap_"]),
    ("Data catalog", ["data_"]),
    ("Notifications and the sensing service", ["service_", "channel_", "posture_"]),
    ("Recording, diagnostics and debug", ["recording_", "label_", "location_", "check_", "longrun_", "debug_", "cue_"]),
]

SOURCES = [
    ("feature/sedentary/", "Sedentary reminder: cards, notifications, settings"),
    ("feature/hydration/", "Hydration reminder: cards, notifications, settings"),
    ("feature/activity/", "Activity: cards, states, settings"),
    ("feature/safety/", "Safety check: status, notifications, SMS, settings"),
    ("feature/export/", "Company dashboard export: status, settings"),
    ("core/runtime/src/main/kotlin/com/yusuaois/stillalive/core/runtime/CoreCatalog.kt", "Data catalog (Data page)"),
    ("core/runtime/", "Settings → General, core cards"),
    ("core/permissions/", "Permission rationales (onboarding, Plugins page)"),
    ("core/platform/", "Notification channels"),
    ("core/sensing/", "Calibration"),
    ("core/scripting/", "Scripts"),
    ("core/notify/", "Merged reminders"),
    ("app/", "Debug page"),
]


def esc(s: str) -> str:
    return s.replace("|", BS + "|").replace(NL, " ")


def resource_texts(path: Path) -> dict[str, str]:
    out = {}
    if not path.exists():
        return out
    for e in ET.parse(path).getroot():
        if e.get("translatable") == "false":
            continue
        name = e.get("name")
        if e.tag == "string":
            out[name] = (e.text or "").replace(BS + "'", "'")
        elif e.tag == "plurals":
            items = {i.get("quantity"): (i.text or "").replace(BS + "'", "'") for i in e}
            out[name] = items.get("other") or next(iter(items.values()), "")
    return out


def kotlin_literals(src: str):
    """Yields (start, end, content) of the regular Kotlin string literals outside comments and raw strings."""
    i, n = 0, len(src)
    while i < n:
        c = src[i]
        if src.startswith("//", i):
            j = src.find(NL, i)
            i = n if j < 0 else j
            continue
        if src.startswith("/*", i):
            j = src.find("*/", i + 2)
            i = n if j < 0 else j + 2
            continue
        if src.startswith('"""', i):
            j = src.find('"""', i + 3)
            i = n if j < 0 else j + 3
            continue
        if c == "'":
            j = i + 1
            if j < n and src[j] == BS:
                j += 1
                while j < n and src[j] != "'":
                    j += 1
            else:
                j += 1
            i = j + 1
            continue
        if c == '"':
            j, depth = i + 1, 0
            while j < n:
                ch = src[j]
                if depth == 0:
                    if ch == BS:
                        j += 2
                        continue
                    if ch == '"':
                        break
                    if src.startswith("${", j):
                        depth, j = 1, j + 2
                        continue
                    j += 1
                else:
                    depth += {"{": 1, "}": -1}.get(ch, 0)
                    j += 1
            yield i, j + 1, src[i + 1:j]
            i = j + 1
            continue
        i += 1


HAN = re.compile("[一-鿿]")
COMMA = re.compile(r"\s*,\s*")


def kotlin_triples(src: str):
    """Yields (en, de, zh) of three comma-separated literals whose third is Chinese (or all equal), and put("en", ...) labels."""
    lits = []
    for lit in kotlin_literals(src):
        if lits and re.fullmatch(r"\s*\+\s*", src[lits[-1][1]:lit[0]]):
            start, _, content = lits.pop()
            lit = (start, lit[1], content + lit[2])
        lits.append(lit)
    seen = set()
    for a, b, c in zip(lits, lits[1:], lits[2:]):
        if not (COMMA.fullmatch(src[a[1]:b[0]]) and COMMA.fullmatch(src[b[1]:c[0]])):
            continue
        en, de, zh = a[2], b[2], c[2]
        if HAN.search(en) or not (HAN.search(zh) or en == de == zh):
            continue
        key = (en, de, zh)
        if key not in seen:
            seen.add(key)
            yield tuple(s.replace(BS + '"', '"') for s in key)
    for m in re.finditer(r'put\("en", "((?:[^"\\]|\\.)*)"\)\s*put\("de", "((?:[^"\\]|\\.)*)"\)\s*put\("zh", "((?:[^"\\]|\\.)*)"\)', src):
        yield m.group(1), m.group(2), m.group(3)


def json_texts(e, path=""):
    if isinstance(e, dict):
        if isinstance(e.get("en"), str):
            yield path, e.get("en", ""), e.get("de", ""), e.get("zh", "")
        else:
            for k, v in e.items():
                yield from json_texts(v, f"{path}.{k}" if path else k)
    elif isinstance(e, list):
        for i, v in enumerate(e):
            yield from json_texts(v, f"{path}[{i}]")


JS_TEXT = re.compile(r'(?<![\w.])en\s*:\s*(["`])(.*?)\1\s*,\s*de\s*:\s*(["`])(.*?)\3\s*,\s*zh\s*:\s*(["`])(.*?)\5', re.S)


def table(rows, first="Key"):
    lines = [f"| {first} | English | Deutsch | 中文 |", "|---|---|---|---|"]
    lines += [f"| {esc(k)} | {esc(en)} | {esc(de)} | {esc(zh)} |" for k, en, de, zh in rows]
    return NL.join(lines)


def main() -> int:
    parts = [
        "# StillAlive — UI texts in three languages",
        "",
        "Generated by `tools/i18n/translation_table.py` for proofreading the German and Chinese",
        "texts; do not edit by hand. Placeholders: `%1$s`, `%2$d` … in resources, `$name` / `${…}` in Kotlin texts.",
        "Plurals show their `other` form. Completeness is checked by `TranslationCompletenessTest`.",
        "",
    ]
    count = 0

    rows_by_page: dict[str, list] = {title: [] for title, _ in PAGES}
    unplaced = []
    for module, res in RESOURCES.items():
        en = resource_texts(res / "values/strings.xml")
        de = resource_texts(res / "values-de/strings.xml")
        zh = resource_texts(res / "values-zh-rCN/strings.xml")
        for name, text in en.items():
            row = (f"`{name}`", text, de.get(name, "**MISSING**"), zh.get(name, "**MISSING**"))
            page = next((title for title, prefixes in PAGES if any(name.startswith(p) for p in prefixes)), None)
            (rows_by_page[page] if page else unplaced).append(row)
            count += 1
    parts += ["## Part 1 — Screens (string resources)", ""]
    for title, rows in rows_by_page.items():
        if rows:
            parts += [f"### {title}", "", table(rows), ""]
    if unplaced:
        parts += ["### Other", "", table(unplaced), ""]

    parts += ["## Part 2 — Plugins and core (LocalizedText in the code)", ""]
    sections: dict[str, list] = {}
    files = sorted(p for d in ("app", "core", "feature") for p in (ROOT / d).rglob("src/main/kotlin/**/*.kt"))
    for f in files:
        rel = f.relative_to(ROOT).as_posix()
        if rel.startswith("core/testing/"):
            continue
        triples = list(kotlin_triples(f.read_text(encoding="utf-8")))
        if not triples:
            continue
        section = next((title for frag, title in SOURCES if frag in rel), rel)
        sections.setdefault(section, [])
        for en, de, zh in triples:
            if (en, de, zh) not in [(r[1], r[2], r[3]) for r in sections[section]]:
                sections[section].append((f.stem, en, de, zh))
    for title, rows in sections.items():
        parts += [f"### {title}", "", table(rows, "File"), ""]
        count += len(rows)

    parts += ["## Part 3 — Bundled assets", ""]
    assets = ROOT / "app/src/main/assets"
    for folder, title in (("protocols", "Recording protocols (Recording page, spoken cues)"), ("replay/scenarios", "Replay scenarios (Debug page, service notification)")):
        rows = []
        for f in sorted((assets / folder).glob("*.json")):
            for path, en, de, zh in json_texts(json.loads(f.read_text(encoding="utf-8"))):
                rows.append((f"{f.stem}: {path}", en, de, zh))
        parts += [f"### {title}", "", table(rows, "Where"), ""]
        count += len(rows)
    rows = []
    for f in sorted((assets / "scripts").glob("*.js")):
        for m in JS_TEXT.finditer(f.read_text(encoding="utf-8")):
            rows.append((f.name, m.group(2), m.group(4), m.group(6)))
    parts += ["### Sample scripts (Scripts → Start from an example)", "", table(rows, "Script"), ""]
    count += len(rows)

    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(NL.join(parts), encoding="utf-8", newline=NL)
    print(f"{OUT.relative_to(ROOT)}: {count} texts")
    return 0


if __name__ == "__main__":
    sys.exit(main())
