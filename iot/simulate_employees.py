"""Simulated colleagues: each simulated phone publishes over MQTT the same messages as the app's exporter.
`backfill` sends past days, `live` follows the wall clock, `follow` keeps up with the demo device's newest bucket.
Buckets are deterministic per seed, device and day, so sending one again overwrites it with the same values.

Usage:
    python iot/simulate_employees.py backfill --days 14
    python iot/simulate_employees.py live
    python iot/simulate_employees.py follow --bucket 5
"""
from __future__ import annotations

import argparse
import json
import sys
import time as wall
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

import bgm
from tb import Mqtt, Rest, load_config, token_of

CLIENT = "StillAlive simulator"


def departments(config: dict) -> dict[str, str]:
    return {code: d["name"] for d in config["departments"] for code in d["devices"]}


class Simulator:
    def __init__(self, config: dict, bucket_min: int):
        self.config = config
        self.zone = ZoneInfo(config["timezone"])
        self.bucket_min = bucket_min
        self.department = departments(config)
        self.employees = {code: bgm.Employee(code, config["seed"], self.zone) for code in config["simulated"]}
        self.sent_until: dict[str, int] = {}

    def send(self, code: str, start: int, end: int) -> int:
        """Publishes the buckets of [start, end) of one colleague; returns how many."""
        buckets = self.employees[code].buckets(start, end, self.bucket_min)
        if not buckets:
            return 0
        m = self.config["mqtt"]
        client = Mqtt(m["host"], m["port"], token_of(self.config, code), f"sim-{code}")
        try:
            client.publish("v1/devices/me/attributes", json.dumps(bgm.attributes(self.department[code], self.bucket_min, CLIENT)))
            for i in range(0, len(buckets), 96):
                client.publish("v1/devices/me/telemetry", json.dumps(bgm.telemetry(buckets[i:i + 96], self.bucket_min)))
        finally:
            client.close()
        self.sent_until[code] = max(self.sent_until.get(code, 0), buckets[-1][0] + self.bucket_min * 60_000)
        return len(buckets)

    def send_all_until(self, end: int, default_start: int) -> int:
        n = 0
        for code in self.employees:
            start = self.sent_until.get(code, default_start)
            if end - start >= self.bucket_min * 60_000:
                n += self.send(code, start, end)
        return n


def now_ms() -> int:
    return int(wall.time() * 1000)


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("mode", choices=["backfill", "live", "follow"])
    p.add_argument("--days", type=int, default=14, help="backfill: days before today")
    p.add_argument("--until", choices=["now", "today"], default="now",
                   help="backfill: up to now, or up to the start of today (then 'follow' sends today along with the replay)")
    p.add_argument("--bucket", type=int, default=15, choices=[1, 5, 15, 30, 60], help="bucket length in minutes")
    p.add_argument("--every", type=float, default=5.0, help="live/follow: seconds between rounds")
    p.add_argument("--config", default=None)
    args = p.parse_args(argv)
    config = load_config(args.config)
    sim = Simulator(config, args.bucket)
    zone = sim.zone
    today = datetime.now(zone).date()
    today_start, today_end = bgm.day_bounds(today, zone)

    if args.mode == "backfill":
        start = bgm.day_bounds(today - timedelta(days=args.days), zone)[0]
        n = sim.send_all_until(now_ms() if args.until == "now" else today_start, start)
        print(f"backfill: {n} buckets of {len(sim.employees)} colleagues since {today - timedelta(days=args.days)}")
        return 0

    rest = None
    demo_id = None
    if args.mode == "follow":
        t = config["tenant"]["admin"]
        rest = Rest(config["url"], t["email"], t["password"])
        demo_id = rest.get("/api/tenant/devices", deviceName=config["demoDevice"])["id"]["id"]
    print(f"{args.mode}: {len(sim.employees)} colleagues, {args.bucket}-min buckets (Ctrl+C to stop)")
    try:
        while True:
            if args.mode == "live":
                until = now_ms()
            else:
                latest = rest.get(f"/api/plugins/telemetry/DEVICE/{demo_id}/values/timeseries", keys="steps").get("steps")
                until = (int(latest[0]["ts"]) + 60_000) if latest else 0
                until = min(until, today_end)
            n = sim.send_all_until(until, today_start)
            if n:
                print(f"{datetime.fromtimestamp(until / 1000, zone):%H:%M} sent {n} buckets", flush=True)
            wall.sleep(args.every)
    except KeyboardInterrupt:
        return 0


if __name__ == "__main__":
    sys.exit(main())
