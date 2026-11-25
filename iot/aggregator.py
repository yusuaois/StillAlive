"""Aggregates the phones' buckets into hourly and daily per-department time series and today's snapshot attributes.

Periods with fewer than `minGroupSize` reporting phones are written as locked; per phone only technical attributes.

Usage:
    python iot/aggregator.py
    python iot/aggregator.py --once
"""
from __future__ import annotations

import argparse
import sys
import time as wall
from datetime import date, datetime, timedelta
from zoneinfo import ZoneInfo

import bgm
from tb import Rest, load_config

DEPT_KEYS_HOUR = ["hStepsPP", "hWalkingMinPP", "hSedentaryMinPP", "hIntakeMlPP", "hResponseRate"]
DEPT_KEYS_DAY = ["dStepsPP", "dWalkingMinPP", "dSedentaryMinPP", "dIntakeMlPP", "dResponseRate", "dGoalCompletion", "dGoalReachedShare"]


class Aggregator:
    def __init__(self, config: dict, rest: Rest, history_days: int = 14):
        self.config = config
        self.rest = rest
        self.zone = ZoneInfo(config["timezone"])
        self.k = int(config["minGroupSize"])
        self.epsilon = config.get("dpEpsilon")
        self.history_days = history_days
        self.buckets: dict[str, dict[int, dict]] = {}
        self.loaded_from: int | None = None
        self.fallback = {code: d["name"] for d in config["departments"] for code in d["devices"]}

    def devices(self) -> dict[str, str]:
        return {d["name"]: d["id"]["id"] for d in self.rest.page("/api/tenant/devices", type=self.config["deviceProfile"])}

    def assets(self) -> dict[str, str]:
        return {a["name"]: a["id"]["id"] for a in self.rest.page("/api/tenant/assets", type=self.config["assetProfile"])}

    def department_of(self, device_id: str, name: str) -> str | None:
        for scope in ("CLIENT_SCOPE", "SERVER_SCOPE"):
            attrs = self.rest.get(f"/api/plugins/telemetry/DEVICE/{device_id}/values/attributes/{scope}", keys="department")
            if attrs and str(attrs[0].get("value", "")).strip():
                return str(attrs[0]["value"]).strip()
        return self.fallback.get(name)

    def load(self, device_id: str, name: str, start: int, end: int) -> None:
        data = self.rest.get(
            f"/api/plugins/telemetry/DEVICE/{device_id}/values/timeseries",
            keys=",".join(bgm.KEYS), startTs=start, endTs=end, limit=100_000, agg="NONE", orderBy="ASC",
        ) or {}
        store = self.buckets.setdefault(name, {})
        for key, points in data.items():
            for p in points:
                store.setdefault(int(p["ts"]), {})[key] = float(p["value"])

    def run_once(self) -> dict:
        today = datetime.now(self.zone).date()
        devices = self.devices()
        assets = self.assets()
        first_day = today - timedelta(days=self.history_days if self.loaded_from is None else 1)
        start = bgm.day_bounds(first_day, self.zone)[0]
        end = bgm.day_bounds(today + timedelta(days=1), self.zone)[1]
        groups: dict[str, list[str]] = {}
        for name, device_id in devices.items():
            dept = self.department_of(device_id, name)
            if self.loaded_from is not None:
                for ts in [t for t in self.buckets.get(name, {}) if t >= start]:
                    del self.buckets[name][ts]
            self.load(device_id, name, start, end)
            if dept:
                groups.setdefault(dept, []).append(name)
        self.loaded_from = start if self.loaded_from is None else min(self.loaded_from, start)

        summary = {}
        for dept, asset_id in assets.items():
            members = {n: sorted(self.buckets.get(n, {}).items()) for n in groups.get(dept, [])}
            summary[dept] = self.write_department(asset_id, dept, members, first_day, today)
        self.write_devices(devices, today)
        return summary

    def write_department(self, asset_id: str, dept: str, members: dict, first_day: date, today: date) -> dict:
        series, locked_ranges = [], []
        d = first_day
        while d <= today:
            s, e = bgm.day_bounds(d, self.zone)
            day = bgm.aggregate(members, s, e, "day", self.k, self.epsilon, noise_key=dept)
            series.append({"ts": s, "values": day})
            if day["dLocked"]:
                locked_ranges.append((s, e, DEPT_KEYS_DAY))
            if d >= today - timedelta(days=1):
                for h in range(25):
                    hs = s + h * 3_600_000
                    if hs >= e:
                        break
                    hour = bgm.aggregate(members, hs, hs + 3_600_000, "hour", self.k, self.epsilon, noise_key=dept)
                    if not any(hs <= ts < hs + 3_600_000 for b in members.values() for ts, _ in b):
                        continue
                    series.append({"ts": hs, "values": hour})
                    if hour["hLocked"]:
                        locked_ranges.append((hs, hs + 3_600_000, DEPT_KEYS_HOUR))
            d += timedelta(days=1)
        for s, e, keys in locked_ranges:
            self.rest.delete(f"/api/plugins/telemetry/ASSET/{asset_id}/timeseries/delete", keys=",".join(keys), startTs=s, endTs=e - 1, deleteAllDataForKeys="false")
        if series:
            self.rest.post(f"/api/plugins/telemetry/ASSET/{asset_id}/timeseries/ANY", series)

        today_values = next(x["values"] for x in reversed(series) if "dLocked" in x["values"])
        locked = bool(today_values["dLocked"])
        dash = "—"
        snapshot = {
            "participantsToday": f"< {self.k}" if locked else today_values["dParticipants"],
            "notice": bgm.NOTICE.format(k=self.k) if locked else "",
            "stepsPerPersonToday": dash if locked else today_values["dStepsPP"],
            "sedentaryMinPerPersonToday": dash if locked else today_values["dSedentaryMinPP"],
            "walkingMinPerPersonToday": dash if locked else today_values["dWalkingMinPP"],
            "goalCompletionToday": dash if locked or "dGoalCompletion" not in today_values else today_values["dGoalCompletion"],
            "responseRateToday": dash if locked or "dResponseRate" not in today_values else today_values["dResponseRate"],
            "aggregatedAt": int(wall.time() * 1000),
        }
        self.rest.post(f"/api/plugins/telemetry/ASSET/{asset_id}/attributes/SERVER_SCOPE", snapshot)
        # -1 = no value, which clears the department alarm in the rule chain
        self.rest.post(f"/api/plugins/telemetry/ASSET/{asset_id}/attributes/SERVER_SCOPE", {"alarmSedentaryMin": -1 if locked else today_values["dSedentaryMinPP"]})
        return snapshot

    def write_devices(self, devices: dict[str, str], today: date) -> None:
        s, e = bgm.day_bounds(today, self.zone)
        for name, device_id in devices.items():
            stamps = [ts for ts in self.buckets.get(name, {}) if s <= ts < e]
            self.rest.post(
                f"/api/plugins/telemetry/DEVICE/{device_id}/attributes/SERVER_SCOPE",
                {"bucketsToday": len(stamps), "lastBucketTs": max(stamps) if stamps else 0},
            )


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--once", action="store_true")
    p.add_argument("--every", type=float, default=15.0)
    p.add_argument("--config", default=None)
    args = p.parse_args(argv)
    config = load_config(args.config)
    t = config["tenant"]["admin"]
    agg = Aggregator(config, Rest(config["url"], t["email"], t["password"]))
    while True:
        started = wall.time()
        summary = agg.run_once()
        print(f"{datetime.now():%H:%M:%S} " + "  ".join(f"{d}: {s['participantsToday']}" for d, s in summary.items()), flush=True)
        if args.once:
            return 0
        try:
            wall.sleep(max(0.0, args.every - (wall.time() - started)))
        except KeyboardInterrupt:
            return 0


if __name__ == "__main__":
    sys.exit(main())
