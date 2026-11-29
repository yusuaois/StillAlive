# IoT platform: the company dashboard

A company that runs workplace health management can offer StillAlive to its employees. With the export switched on,
each phone sends a few aggregates per time bucket over MQTT to a ThingsBoard server run by the service operator. A
small aggregation service turns them into department values with a minimum group size of five, and the company's
health manager sees departments only. This document covers the server side and the message format; the privacy
argument is in `privacy.md`.

Files: [`iot/`](../iot/) — [`docker-compose.yml`][compose], [`config.json`][config], [`setup.py`][setup],
[`aggregator.py`][agg], [`bgm.py`][bgm] (pure logic, tested by [`tests/test_bgm.py`](../iot/tests/test_bgm.py)),
[`simulate_employees.py`][sim], [`tb.py`](../iot/tb.py) (REST and a minimal MQTT client),
[`dashboards.py`](../iot/dashboards.py) with [`dashboards/`](../iot/dashboards/), [`rulechains/`](../iot/rulechains/).
The scripts use the Python standard library only. On the phone: the export plugin
[`feature/export`](../feature/export/src/main/kotlin/com/yusuaois/stillalive/feature/export/).

```mermaid
flowchart LR
  subgraph Phone["Phone (StillAlive)"]
    HUB[("DataHub")] -->|"ExportReader:<br/>aggregates per bucket"| EXP["Export plugin<br/>cursor + recomputed queue"]
  end
  EXP -->|"MQTT 3.1.1, QoS 1<br/>v1/devices/me/telemetry"| MQ["ThingsBoard<br/>MQTT transport"]
  SIM["simulate_employees.py<br/>(22 simulated colleagues)"] -->|MQTT| MQ
  MQ --> DEV[("Devices<br/>(operator's tenant)")]
  DEV -->|"REST, as operator"| AGG["aggregator.py<br/>per hour / day, k ≥ 5, optional ε"]
  AGG -->|"telemetry + attributes"| ASSET[("Department assets<br/>(assigned to the customer)")]
  ASSET -->|"attribute update"| RC["Rule chain<br/>Department alarms"]
  RC --> AL["Alarm<br/>High sedentary time"]
  ASSET --> BGM["Workplace health dashboard<br/>(health manager)"]
  AL --> BGM
  DEV --> OPS["Operations dashboard<br/>(operator)"]
```

**Path of one value.** The sedentary minutes of 09:00–09:15 are computed on the phone from the posture segments
(`sedentary.sitting_time`, summed over the bucket), converted to minutes and sent after 09:15 as `sedentaryMin` in an
MQTT message with QoS 1; ThingsBoard stores it on the phone's device. The aggregator adds it to the department's hour
and day — only if at least five phones of the department reported in that period — and writes the per-person mean to
the department asset. The dashboard shows the mean, and the rule chain raises an alarm when today's mean passes the
department's threshold. The single value never leaves the operator's tenant.

## Why ThingsBoard and MQTT

- **ThingsBoard Community Edition** is self-hosted (Docker), free (Apache 2.0) and needs no account. It has devices,
  tenants and customers, dashboards per customer, and a rule engine with alarms built in — everything in one place,
  including the customer isolation that keeps devices away from the company. Managed clouds (AWS IoT Core, Azure IoT
  Hub) need an account; Node-RED would need users, storage and isolation built by hand.
- **Version 4.3.1.8, not 4.4.** From 4.4 on, the first start needs a licence key from the ThingsBoard portal, that is,
  an account ([`docker-compose.yml`][compose]).
- **MQTT** fits a phone that pushes a handful of numbers every 15 minutes: publish-only over one outgoing TCP connection
  through NAT, small overhead, QoS 1 for at-least-once delivery, and a broker that decouples phones from consumers.
  ThingsBoard's device API is built on it. OPC UA targets machines with rich information models and client/server
  browsing and has no ready support on Android or in ThingsBoard CE's device transport.

## Running it locally

[`docker-compose.yml`][compose] runs one ThingsBoard node (`thingsboard/tb-node:4.3.1.8`, in-memory queue) and
PostgreSQL (`postgres:16.10`):

| Setting | Value |
| --- | --- |
| Web UI and REST API | port 9090 (`TB_HTTP_PORT`, container port 8080) |
| MQTT | port 1883 (`TB_MQTT_PORT`), **without TLS** |
| Memory | ThingsBoard `mem_limit: 1800m` with `-Xms512M -Xmx1200M`; PostgreSQL `mem_limit: 512m` |
| Device inactivity timeout | 600 s (`DEFAULT_INACTIVITY_TIMEOUT`) |

```
cd iot
docker compose run --rm -e INSTALL_TB=true thingsboard-ce   # once: database schema
docker compose up -d                                         # start; the UI answers after about a minute
cd ..
python iot/setup.py                                          # tenant, users, profiles, rule chains, departments, phones, dashboards
python iot/simulate_employees.py backfill --days 14          # simulated history
python iot/aggregator.py --once                              # department values
docker compose stop                                          # when not needed
```

Use `127.0.0.1` rather than `localhost` for local addresses from Python. The one-command scripts in `tools/demo/`
(starting ThingsBoard, set-up, backfill, aggregator and simulator together with the emulator) are development
tooling; see `development.md`.

### Local demo credentials — change them

[`config.json`][config] and [`docker-compose.yml`][compose] contain **fixed credentials for a local development set-up
only**. They are public in this repository and **must be changed for any deployment**:

| Role | Login | Sees |
| --- | --- | --- |
| system administrator (ThingsBoard default) | `sysadmin@thingsboard.org` / `sysadmin` | tenants only |
| service operator (tenant admin of *StillAlive Service*) | `operator@stillalive.example` / `StillAlive-operator-1` | phones, rule chains, the operations dashboard |
| health manager of the fictional customer *Muster GmbH* | `health@muster.example` / `Muster-health-1` | the workplace health dashboard only (opens on login) |
| PostgreSQL | `postgres` / `postgres` | — |
| Device access tokens | `stillalive-` + the lower-case device code (`stillalive-demo`, `stillalive-p1`, …; `tokenPrefix`) | — |

### Set-up script

[`setup.py`][setup] is idempotent: it looks everything up by name and only creates or updates what is missing. As the
system administrator it creates the operator's tenant and its admin; as the operator it creates the device profile
`stillalive-phone`, imports the rule chain *Department alarms*, adds the safety-alarm branch to the Root Rule Chain,
creates the asset profile `department` (with *Department alarms* as its rule chain), the customer and its user, one
asset per department (assigned to the customer, with the server attributes `sedentaryAlarmMinPP` and
`minGroupSize`), one device per phone with its fixed token and the operator's `department` attribute, and imports both
dashboards. The health manager's home dashboard is set to the workplace health dashboard.

The demo company in [`config.json`][config] (`timezone` Europe/Berlin):

| Department | Devices | Shown? |
| --- | --- | --- |
| Office | `DEMO` (the emulator replay), `P1`, `P2`, `S01`–`S06` | yes |
| Sales | `S07`–`S14` (8) | yes |
| Workshop | `S15`–`S19` (exactly 5) | yes |
| Lab | `S20`–`S22` (3) | no — "Fewer than 5 participants – no data shown" |

## Message format

The phone connects with **MQTT 3.1.1**, user name = the device access token, clean session, keep-alive 60 s, automatic
reconnect from 1 s doubling up to 2 min (`HiveMqTransport` in
[`ExportTransport.kt`](../feature/export/src/main/kotlin/com/yusuaois/stillalive/feature/export/ExportTransport.kt)).
It publishes with **QoS 1**; a bucket leaves the queue only after the broker's PUBACK. A duplicate after a lost PUBACK
is harmless, because ThingsBoard stores telemetry by timestamp. There is no Last Will: ThingsBoard's MQTT transport
does not evaluate one, so presence comes from ThingsBoard's own device state (`active`, `lastActivityTime`, the
inactivity timeout).

Buckets are aligned to the epoch and sent once closed; `ts` is the bucket start (virtual time in a replay). The bucket
length is a setting: 1, 5, 15, 30 or 60 min, default 15 min (`BUCKET_OPTIONS`, `BUCKET_MINUTES` in
[`ExportConfig.kt`][exportcfg]); 1 min is for demonstrations.

**Telemetry keys** (`ExportPolicy` of each metric descriptor; format in
[`ExportMessages.kt`](../feature/export/src/main/kotlin/com/yusuaois/stillalive/feature/export/ExportMessages.kt),
mirrored by `SUM_KEYS` and `DAY_KEYS` in [`bgm.py`][bgm]):

| Key | Metric | Period | Unit in the message |
| --- | --- | --- | --- |
| `steps` | `core.activity.steps` (sum) | bucket | steps |
| `walkingMin` | `activity.walking_time` (sum) | bucket | minutes (0.1) |
| `sedentaryMin` | `sedentary.sitting_time` (sum; sitting, reclining, lying while awake) | bucket | minutes (0.1) |
| `intakeMl` | `hydration.intake` (sum) | bucket | ml |
| `rounds` | `hydration.rounds` (sum, by the round's start) | bucket | count |
| `roundsResponded` | `hydration.rounds_responded` (sum, by the round's end) | bucket | count |
| `goalCompletion` | `hydration.progress` over the local day up to the end of the bucket | day so far | fraction (0.001) |
| `safetyAlertSince` | `safety.alert_since` (latest) | on change, at once | epoch ms; > 0 while the safety check's contact step is active, 0 afterwards; only with its own consent (see `safety-check.md`) |

A sum without data is 0; other values without data are left out. Durations are converted from ms to minutes.

Telemetry, topic `v1/devices/me/telemetry`, up to 60 buckets per message, oldest first:

```json
[{"ts": 1795507200000, "values": {"bucketMin": 15, "steps": 812, "walkingMin": 7.5, "sedentaryMin": 6.0,
  "intakeMl": 250, "rounds": 1, "roundsResponded": 0, "goalCompletion": 0.425}}]
```

The alert is sent alone as soon as it changes: `[{"ts": <now>, "values": {"safetyAlertSince": …}}]`.

Client attributes, topic `v1/devices/me/attributes`, after every connect and when they change:

```json
{"department": "Office", "bucketMin": 15, "schema": 1, "realm": "LIVE", "client": "StillAlive 1.0.0"}
```

**Queue without a disk copy.** The phone stores only a cursor (the end of the last acknowledged bucket) and recomputes
later buckets from local data when the connection returns, at most 7 days back (`MAX_BACKLOG`). An acknowledged bucket
is never sent again, so a drink corrected after its bucket was sent changes the phone's own numbers but not the
platform's.

**`roundsResponded` and the response rate.** The exporter can only send values that are final when the bucket closes,
so it counts an answered round in the bucket in which the round *ended*, while the app's response rate
(`hydration.response_rate`) belongs to the day of the round's first reminder. Summed over a day they agree except for
a round across midnight, a drink corrected after its bucket was sent, and a round that ended without a drink followed
by a drink still inside the response window.

## Aggregator

[`aggregator.py`][agg] runs as the operator, by default every 15 s (`--every`; `--once` for one pass). The first pass
loads the last 14 days of every device's buckets, later passes reload yesterday and today (late and replayed
buckets). For every department asset it writes, using `aggregate` in [`bgm.py`][bgm]:

| Key | Meaning |
| --- | --- |
| `hParticipants`, `dParticipants` | phones that sent at least one bucket in the hour / local day; 0 when locked |
| `hLocked`, `dLocked` | 1 when fewer than `minGroupSize` (5) phones reported; then no other value of that period exists, and earlier values are deleted |
| `hStepsPP`, `hWalkingMinPP`, `hSedentaryMinPP`, `hIntakeMlPP` (and `d…`) | sum per phone in the period, averaged over the participants |
| `hResponseRate`, `dResponseRate` | mean of the participants' own `roundsResponded / rounds` (participants with rounds; needs 5 of them) |
| `dGoalCompletion`, `dGoalReachedShare` | mean of each participant's last `goalCompletion` of the day; share with ≥ 1.0 |

Daily values are written for every loaded day, hourly values for yesterday and today only (hours without any data
are skipped). Server attributes of a department hold today's snapshot for the table: `participantsToday` (a number or
`< 5`), `stepsPerPersonToday`, `walkingMinPerPersonToday`, `sedentaryMinPerPersonToday`, `goalCompletionToday`,
`responseRateToday` (`—` when locked), `notice`, `aggregatedAt`, and `alarmSedentaryMin` (−1 when locked) as the rule
chain's input. Per phone it writes only the technical attributes `bucketsToday` and `lastBucketTs` for the operator.

Optional Laplace noise (`dpEpsilon`, off by default) is described in `privacy.md`.

**Why a service and not the rule engine.** Grouping by department, counting distinct reporting phones per hour and per
day and leaving out whole periods is awkward in rule nodes, and per-device calculated fields cannot see other devices.

## Rule chains and alarms

| Rule chain | Trigger | Logic | Alarm |
| --- | --- | --- | --- |
| *Department alarms* ([`department_alarms.json`](../iot/rulechains/department_alarms.json)), the asset profile's rule chain | attribute update containing `alarmSedentaryMin` | fetch the department's server attribute `sedentaryAlarmMinPP` (300 if missing); value ≥ 0 and above the threshold → create, otherwise clear | *High sedentary time*, severity WARNING, propagated to the owner (the customer) and the tenant |
| Safety branch in the Root Rule Chain ([`safety_alarm_nodes.json`](../iot/rulechains/safety_alarm_nodes.json)), behind the *Post telemetry* output of the message type switch | telemetry containing `safetyAlertSince` | > 0 → create, 0 → clear | *No sign of life* on the device, severity CRITICAL, propagated to the tenant only; details: the time of the last sign, no location, no health data |

The threshold `sedentaryAlarmMinPerPerson` is 300 min per person per day in [`config.json`][config] and can be changed
per department as the asset's server attribute `sedentaryAlarmMinPP`. A locked department sends −1 and clears its
alarm.

## Dashboards

Both are committed as JSON in [`iot/dashboards/`](../iot/dashboards/) (generated by
[`dashboards.py`](../iot/dashboards.py) from the pinned version's widget types) and imported by the set-up script.

**Workplace health view** — *BGM — departments* ([`bgm.json`](../iot/dashboards/bgm.json)), assigned to the customer:

- a note: departments only, a department is shown only when at least 5 employees sent data, values are averages, not
  medical advice;
- *Departments today*: participants, steps, walking and sedentary minutes per person, goal completion, response rate,
  notice;
- *Steps per person* and *Sedentary minutes per person*, last 7 days; *Today per hour: sedentary minutes per person*;
  *Drinking goal reached*, last 7 days;
- *Alarms* (the department alarms).

ThingsBoard lets a customer user read only entities assigned to its customer. Only the department assets and this
dashboard are assigned, so no device and no single person's telemetry is reachable from it.

**Operator view** — *Operations — phones* ([`operations.json`](../iot/dashboards/operations.json)), tenant only:

- *Phones*: name, department, `active`, `lastActivityTime`, `lastBucketTs`, `bucketsToday`, `realm`, `client`;
- *Phone alarms (safety check)* and *Department alarms*.

## Simulated colleagues

A department needs at least five reporting phones before anything is shown. For development,
[`simulate_employees.py`][sim] publishes for the 22 simulated colleagues `S01`–`S22` exactly what the app publishes,
over MQTT with each device's token (the generator is `Employee` in [`bgm.py`][bgm]: a seeded routine per person with
lazy, normal and good days, office days and weekends, drinks and reminder rounds):

| Mode | What it does |
| --- | --- |
| `backfill --days 14` | sends the buckets of the last 14 days (default `--days 14`) up to now, or up to the start of today with `--until today` |
| `live` | keeps sending every closed bucket in wall time |
| `follow` | reads the newest bucket of the `DEMO` device and sends the colleagues' buckets up to it, so a replay at 60× keeps the Office at five or more participants |

`--bucket` sets the bucket length (1, 5, 15, 30 or 60 min, default 15). Sending a bucket again overwrites it with the
same values, because the data are deterministic per seed, device and day.

## Transport security

The local set-up sends MQTT **without TLS** on port 1883, and the device tokens travel in plain text. That is acceptable
only on a local network: the development machine, the Android emulator (which reaches the host as `10.0.2.2`, the
app's default broker host) and phones in the same Wi-Fi. A deployment must use **MQTTS on port 8883** with a server
certificate (the HiveMQ client supports it with `.sslWithDefaultConfig()`) and could move from access tokens to X.509
device certificates, together with changed credentials (above) and device enrolment in which the company, not the
employee, assigns the department (see `privacy.md`).

[compose]: ../iot/docker-compose.yml
[config]: ../iot/config.json
[setup]: ../iot/setup.py
[agg]: ../iot/aggregator.py
[bgm]: ../iot/bgm.py
[sim]: ../iot/simulate_employees.py
[exportcfg]: ../feature/export/src/main/kotlin/com/yusuaois/stillalive/feature/export/ExportConfig.kt
