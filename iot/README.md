# iot/ — company dashboard (ThingsBoard)

StillAlive phones send aggregates per time bucket over MQTT to ThingsBoard; the aggregator forms department values with
a minimum group size of 5, and the company's health manager sees departments only. Design, message format, set-up and
the local demo credentials: [`docs/iot-platform.md`](../docs/iot-platform.md); privacy: [`docs/privacy.md`](../docs/privacy.md).

| File | Purpose |
| --- | --- |
| `docker-compose.yml` | ThingsBoard CE 4.3.1.8 + PostgreSQL 16, memory-capped; UI on port 9090, MQTT on 1883 |
| `config.json` | the demo company: tenant, customer, users, departments, phones, k = 5, ε, alarm threshold |
| `setup.py` | creates or updates everything through the REST API (safe to run again) |
| `simulate_employees.py` | simulated colleagues in the app's message format (backfill, live, follow the demo device) |
| `aggregator.py` | department aggregates per hour and day (k ≥ 5, optional Laplace noise), today's table, alarm input |
| `dashboards.py`, `dashboards/*.json` | the health-manager and operations dashboards |
| `rulechains/*.json` | the rule chains that raise "High sedentary time" and "No sign of life" |
| `bgm.py`, `tb.py`, `tests/` | shared logic (tested with `pytest`), REST and minimal MQTT clients — standard library only |

Quick start (Docker running; commands from the repository root, Python 3.11+ without extra packages):

```sh
docker compose -f iot/docker-compose.yml run --rm -e INSTALL_TB=true thingsboard-ce   # once: database schema
docker compose -f iot/docker-compose.yml up -d
python iot/setup.py
python iot/simulate_employees.py backfill --days 14
python iot/aggregator.py --once
```

The accounts in `config.json` are local demo credentials for development only; change them for any deployment.
