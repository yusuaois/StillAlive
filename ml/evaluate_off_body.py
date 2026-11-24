"""Evaluates the off-body detection of activity recognition v2 on the own recordings in `data/raw/own` (not committed)
and writes `ml/reports/off_body.md`; ground truth is the protocol's phone location and the desk `person` condition.

Usage:
    ml/.venv/Scripts/python ml/evaluate_off_body.py
"""
from __future__ import annotations

import argparse
import datetime as dt
import json
import sys
from pathlib import Path

import numpy as np
import pandas as pd

sys.path.insert(0, str(Path(__file__).resolve().parent))

from stillalive_ml import features_v2 as f2  # noqa: E402
from stillalive_ml import own  # noqa: E402
from stillalive_ml.recognizer_v2 import WINDOW_MS, Recognizer, RecognizerConfig  # noqa: E402

REPO_ROOT = Path(__file__).resolve().parents[1]
MODEL_FILE = REPO_ROOT / "app" / "src" / "main" / "assets" / "models" / "activity_v2.json"
V1_MODEL = REPO_ROOT / "app" / "src" / "main" / "assets" / "models" / "activity_v1.json"
OWN_DIR = REPO_ROOT / "data" / "raw" / "own"
REPORT = REPO_ROOT / "ml" / "reports" / "off_body.md"
HOP_MS = WINDOW_MS // 2


def pct(v) -> str:
    return "–" if v is None or (isinstance(v, float) and np.isnan(v)) else f"{100 * v:.1f} %"


def run(model: dict, s: own.OwnSession, config: RecognizerConfig, has_gyro: bool | None = None, sat_before: bool = False):
    """Runs the recognizer over a session, reset at every continuous run; `sat_before` starts each run as if the
    person had been sitting (as after a pocket-to-desk put-down)."""
    has_gyro = s.has_gyro if has_gyro is None else has_gyro
    names = f2.FEATURE_NAMES["full" if s.has_gyro else "acc_only"]
    x = s.features if has_gyro == s.has_gyro else s.features[:, [names.index(n) for n in f2.FEATURE_NAMES["acc_only"]]]
    rec = Recognizer(model, config)
    out, last = [], None
    for i in range(len(s)):
        if s.run[i] != last:
            rec.reset()
            if sat_before:
                rec.stable_posture = "SEDENTARY"
            last = s.run[i]
        out.append(rec.update(int(s.start[i]), x[i], has_gyro, s.contexts[i]))
    return out


def handling(s: own.OwnSession, has_gyro: bool, config: RecognizerConfig) -> np.ndarray:
    """Windows in which the phone clearly moves: above the recognizer's pick-up level of gyro or acceleration std."""
    names = f2.FEATURE_NAMES["full" if s.has_gyro else "acc_only"]
    if has_gyro:
        return s.features[:, names.index("gyro_mag_mean")] > config.pickup_gyro
    return s.features[:, names.index("acc_mag_std")] > config.pickup_acc


def presence(s: own.OwnSession) -> np.ndarray:
    """True = present at the desk, False = away, None = not a labelled desk window."""
    out = np.full(len(s), None, dtype=object)
    for i in range(len(s)):
        if s.location[i] != "DESK" or s.activity[i] is None:
            continue
        out[i] = (s.person[i] == "PRESENT") if s.person[i] is not None else (s.activity[i] == "SITTING")
    return out


def events(s: own.OwnSession, decisions, moving: np.ndarray):
    """Put-down → OFF_BODY and pick-up → back on the body delays (ms) around the desk steps; a put-down is the end of
    the last handling window before a still run, a pick-up the new frames of the first handling window after it."""
    off = np.array([d.placement == "OFF_BODY" for d in decisions])
    desk = np.array([loc == "DESK" for loc in s.location])
    put, pick = [], []
    n = len(s)
    i = 0
    while i < n:
        if moving[i] or not (i > 0 and moving[i - 1]):
            i += 1
            continue
        j = i
        while j < n and not moving[j] and s.run[j] == s.run[i]:
            j += 1
        if desk[i:j].any() and j - i >= 5:
            t_down = int(s.start[i - 1]) + WINDOW_MS
            first_off = next((k for k in range(i, j) if off[k]), None)
            put.append(np.nan if first_off is None else int(s.start[first_off]) + WINDOW_MS - t_down)
            if j < n and moving[j] and s.run[j] == s.run[i] and first_off is not None:
                t_up = int(s.start[j]) + HOP_MS
                back = next((k for k in range(j, min(n, j + 20)) if not off[k]), None)
                pick.append(np.nan if back is None else int(s.start[back]) + WINDOW_MS - t_up)
        i = j
    return np.asarray(put, float), np.asarray(pick, float)


def v1_postures(s: own.OwnSession, v1_model: dict) -> np.ndarray:
    import evaluate_recordings as ev  # noqa: PLC0415
    path = next(p for p in own.find_recordings(OWN_DIR) if p.stem == s.name)
    t, _ = ev.window_table(ev.load_sessions([path]), v1_model)
    by_start = dict(zip(t["start"].to_numpy(), t["smooth_posture"].to_numpy()))
    return np.array([by_start.get(int(st), "UNKNOWN") for st in s.start])


def interaction_rule(decisions, s: own.OwnSession) -> np.ndarray:
    """Alternative rule for comparison (not shipped): off the body = UNKNOWN unless the person interacts."""
    out = []
    for d, c in zip(decisions, s.contexts):
        if d.placement == "OFF_BODY":
            out.append("SEDENTARY" if c.interaction else "UNKNOWN")
        else:
            out.append(d.posture)
    return np.asarray(out)


def evaluate(model: dict, sessions, v1_model: dict) -> dict:
    config = RecognizerConfig.from_json(model["recognizer"])
    results = {"sessions": [], "rows": [], "events": {}, "desk": [], "onbody_false": {}}
    for variant in ("gyro", "acc"):
        put_all, pick_all = [], []
        for s in sessions:
            if variant == "gyro" and not s.has_gyro:
                continue
            g = variant == "gyro"
            d = run(model, s, config, has_gyro=g)
            off = np.array([x.placement == "OFF_BODY" for x in d])
            loc = s.location.astype(str)
            labelled = np.isin(loc, ["DESK", "POCKET", "HAND"]) & np.array([a is not None for a in s.activity])
            truth_off = loc == "DESK"
            results["rows"].append({
                "variant": variant, "session": s.name, "subject": s.subject, "phone": s.phone,
                "off_n": int((labelled & truth_off).sum()), "off_ok": int((labelled & truth_off & off).sum()),
                "on_n": int((labelled & ~truth_off).sum()), "on_ok": int((labelled & ~truth_off & ~off).sum()),
                "pocket_sit_false": int((labelled & (loc == "POCKET") & np.isin(s.activity.astype(str), ["SITTING", "LYING"]) & off).sum()),
            })
            p, k = events(s, d, handling(s, g, config))
            put_all += list(p)
            pick_all += list(k)
            if variant == "gyro" or not s.has_gyro:
                pres = presence(s)
                post = np.array([x.posture for x in d])
                known = np.array([x.posture for x in run(model, s, config, has_gyro=g, sat_before=True)])
                v1 = v1_postures(s, v1_model)
                inter = interaction_rule(d, s)
                for i in np.flatnonzero(pres != None):  # noqa: E711
                    results["desk"].append({"session": s.name, "subject": s.subject, "scenario": s.scenario[i] or (s.step_id[i] or "?"),
                                            "present": bool(pres[i]), "v2": post[i], "known": known[i], "v1": v1[i], "interaction": inter[i], "off": bool(off[i]),
                                            "activity": d[i].activity})
        results["events"][variant] = (np.asarray(put_all), np.asarray(pick_all))
    return results


def write_report(model: dict, r: dict, path: Path) -> None:
    rows = pd.DataFrame(r["rows"])
    desk = pd.DataFrame(r["desk"])
    lines = [
        "# Phone off the body — evaluation",
        "",
        f"Generated by `ml/evaluate_off_body.py` on {dt.datetime.now(dt.timezone.utc):%Y-%m-%d %H:%M UTC}. Background "
        "(`pocket_eval_v1.md`): the phone "
        "cannot tell whether the person is still at the desk, but it can tell that it is no longer on the body.",
        "",
        "## What is evaluated",
        "",
        "The recognizer of activity recognition v2 (`recognizer_v2.py`, the app's `PocketRecognizer`, model "
        "`activity_v2.json`) over every recording in order. **Off the body** after "
        f"{model['recognizer']['enterWindows']} windows in a row (about {model['recognizer']['enterWindows'] * 1.28 + 1.28:.0f} s) with the proximity sensor not reading near, "
        f"one axis vertical (alignment ≥ {model['recognizer']['alignMin']}) and the phone at its noise floor (gyroscope magnitude "
        f"< {model['recognizer']['floorGyro']} rad/s; without a gyroscope acceleration std < {model['recognizer']['floorAcc']} m/s²); "
        f"back on the body at a pick-up (proximity near, alignment < {model['recognizer']['pickupAlign']}, gyroscope "
        f"> {model['recognizer']['pickupGyro']} rad/s or acceleration std > {model['recognizer']['pickupAcc']} m/s²). While off the "
        "body: **presumed sitting** (SEDENTARY) if the posture before the put-down was sitting or after an interaction "
        "(an unlock or the start of media playback — changes the person causes, not a screen that stays on), for at most "
        "2 h; otherwise UNKNOWN.",
        "",
        "Each session is evaluated with its gyroscope (the P1 desk recording's 0.1 % gyroscope gaps are interpolated, at most "
        f"{own.MAX_GYRO_GAP} frames) and again without it (accelerometer only, as on phones without a gyroscope).",
        "",
        "## On the body or off the body (per window)",
        "",
        "| sensors | session | person | phone | off the body recognised | on the body kept | pocket sitting/lying taken for off the body |",
        "| --- | --- | --- | --- | ---: | ---: | ---: |",
    ]
    for _, x in rows.iterrows():
        lines.append(f"| {'gyroscope' if x.variant == 'gyro' else 'accelerometer only'} | {x.session} | {x.subject} | {x.phone} | "
                     f"{pct(x.off_ok / x.off_n) if x.off_n else '–'} ({x.off_ok}/{x.off_n}) | "
                     f"{pct(x.on_ok / x.on_n) if x.on_n else '–'} ({x.on_ok}/{x.on_n}) | {x.pocket_sit_false} |")
    for variant, label in (("gyro", "gyroscope"), ("acc", "accelerometer only")):
        sub = rows[rows.variant == variant]
        off_n, off_ok, on_n, on_ok = sub.off_n.sum(), sub.off_ok.sum(), sub.on_n.sum(), sub.on_ok.sum()
        bal = 0.5 * (off_ok / off_n + on_ok / on_n) if off_n and on_n else np.nan
        lines.append(f"| **{label}, all** | | | | **{pct(off_ok / off_n if off_n else np.nan)}** | **{pct(on_ok / on_n if on_n else np.nan)}** | "
                     f"balanced accuracy {pct(bal)} |")
    lines += ["", "The windows right after a put-down count as \"not recognised\" until the detection has its windows together; "
              "the delays below say how long that is.", "", "## Delays", "",
              "| sensors | put-downs | put-down → off the body (median / max) | not recognised | pick-ups | pick-up → on the body (median / max) |",
              "| --- | ---: | ---: | ---: | ---: | ---: |"]
    for variant, label in (("gyro", "gyroscope"), ("acc", "accelerometer only")):
        put, pick = r["events"][variant]
        ok_put, ok_pick = put[~np.isnan(put)], pick[~np.isnan(pick)]
        f = lambda a: f"{np.median(a) / 1000:.1f} s / {np.max(a) / 1000:.1f} s" if len(a) else "–"  # noqa: E731
        lines.append(f"| {label} | {len(put)} | {f(ok_put)} | {int(np.isnan(put).sum())} | {len(pick)} | {f(ok_pick)} |")
    lines += ["", "A put-down is recognised once the phone has lain still for three windows after the last handling window "
              "(the earliest possible decision is about 5 s); the segment is then dated back to the first still window. A "
              "pick-up is recognised in the window in which the motion starts.", ""]

    lines += ["## Time at the desk: what counts as sitting", "",
              "Labelled desk windows (the phone on the desk) by scenario and whether the person was there. SEDENTARY while "
              "present is **right**; SEDENTARY while away is the **cost of the rule** (\"sitting before the put-down "
              "→ keep counting sitting\"). For comparison: model v1 (the app until now) and an alternative rule (off the body = "
              "UNKNOWN unless the person interacts).", "",
              "| scenario | person | windows | v2 (shipped): SEDENTARY | of which presumed | v2, sitting before known | v1: SEDENTARY | interaction rule: SEDENTARY |",
              "| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |"]
    order = ["typing", "still", "phone_use", "video", "away"]
    for (sc, present), g in sorted(desk.groupby(["scenario", "present"]), key=lambda kv: (order.index(kv[0][0]) if kv[0][0] in order else 9, not kv[0][1])):
        lines.append(f"| {sc} | {'present' if present else 'away'} | {len(g)} | {pct((g.v2 == 'SEDENTARY').mean())} | "
                     f"{pct((g.activity == 'PRESUMED_SITTING').mean())} | {pct((g.known == 'SEDENTARY').mean())} | {pct((g.v1 == 'SEDENTARY').mean())} | {pct((g.interaction == 'SEDENTARY').mean())} |")
    pres, away = desk[desk.present], desk[~desk.present]
    lines += [
        "",
        "| | present at the desk: counted as sitting | away: counted as sitting |",
        "| --- | ---: | ---: |",
        f"| **v2 (shipped), as recorded** | **{pct((pres.v2 == 'SEDENTARY').mean())}** | **{pct((away.v2 == 'SEDENTARY').mean())}** |",
        f"| v2, the posture before the first put-down known (sitting) | {pct((pres.known == 'SEDENTARY').mean())} | {pct((away.known == 'SEDENTARY').mean())} |",
        f"| v1 (the app until now) | {pct((pres.v1 == 'SEDENTARY').mean())} | {pct((away.v1 == 'SEDENTARY').mean())} |",
        f"| interaction rule (UNKNOWN unless an interaction) | {pct((pres.interaction == 'SEDENTARY').mean())} | {pct((away.interaction == 'SEDENTARY').mean())} |",
        "",
        f"Windows: {len(pres)} present, {len(away)} away (P1 and P2, desk protocol and the desk steps of the pocket protocol).",
        "",
        "## The price of the rule, honestly",
        "",
        "- **As recorded vs. known before.** Both desk protocols begin with the phone already in the hand at the desk: "
        "the app saw no posture before the first put-down, so it counts that time as unknown until the first unlock or "
        "video — this is what happens right after sensing starts. In daily use the phone comes out of the pocket, where "
        "v2 has seen the person sit; the desk steps of the pocket protocols (`desk_sit`, `desk_away`) and the column "
        "*sitting before known* show that case.",
        "- **Away counted as sitting.** Once the app knows the person sat, every absence with the phone left on the desk "
        "counts as sitting — as much as with model v1, which knew nothing about the desk. The rule trades this for the "
        "time present: the interaction rule (UNKNOWN unless the person touches the phone) would have lost almost all of the time "
        "the person sat at the desk without touching the phone (reading, typing on the computer, a video).",
        "- **The cap limits it.** Without an interaction, presumed sitting ends 2 h after the put-down (setting "
        "*Count a put-down phone as sitting for at most*, 15 min – 8 h). Every recorded absence (3 min) is far shorter; "
        "the cap matters for a phone forgotten on the desk over lunch or after work: at most 2 h of it count.",
        "- **What the user sees.** The Activity page's timeline *Recognised activity today* shows presumed sitting hatched "
        "(\"Presumed sitting (phone on the desk)\"), a phone put down after standing or walking grey (\"Phone put down\").",
        "- **Sedentary reminders.** A reminder during presumed sitting reaches the person if they are at the desk (useful), "
        "or lies on the desk (harmless) — the reasoning behind the rule.",
        "",
        "## Limits",
        "",
        "- Two people, two phones, two desks, six short absences (2–3 min) and nine put-downs — enough to see that the "
        "phone recognises being put down and picked up, not enough for rates of rare events.",
        "- A phone put down **face down** covers its proximity sensor and looks like a pocket; it is then taken as "
        "being in the pocket (lying flat: sitting). Not in the recordings.",
        "- A phone on an **angled stand** that is more than about 18° off flat or upright is not taken as put down "
        "(alignment); not in the recordings either.",
        "- Phones **without a gyroscope** need the acceleration noise floor, which differs between phones (OnePlus "
        "about 6–30 mm/s², Xiaomi 30–65 mm/s² on the desk); see the accelerometer-only rows.",
        "",
    ]
    path.write_text("\n".join(lines), encoding="utf-8")


def main(argv=None) -> int:
    argparse.ArgumentParser(description="Evaluate the off-body detection").parse_args(argv)
    sessions = own.load_all(OWN_DIR)
    if not sessions:
        raise SystemExit("no own recordings in data/raw/own")
    model = json.loads(MODEL_FILE.read_text(encoding="utf-8"))
    v1_model = json.loads(V1_MODEL.read_text(encoding="utf-8"))
    r = evaluate(model, sessions, v1_model)
    write_report(model, r, REPORT)
    print(pd.DataFrame(r["rows"]).to_string())
    for v, (put, pick) in r["events"].items():
        print(v, "put-downs", np.round(put / 1000, 1), "pick-ups", np.round(pick / 1000, 1))
    d = pd.DataFrame(r["desk"])
    print(d.groupby(["scenario", "present"])[["v2", "known", "v1", "interaction"]].agg(lambda c: (c == "SEDENTARY").mean()))
    print("wrote", REPORT)
    return 0


if __name__ == "__main__":
    sys.exit(main())
