# Safety check

> **Not a medical or emergency service.** The safety check can miss an emergency (phone switched off, flat battery, no
> network, SMS blocked by the system) and can raise false alarms. It does not replace an emergency call — in an
> emergency call 112. The app says the same where the check is switched on
> ([`SafetyConfig.kt`][cfg], [`SafetyManifest.kt`][man]).

A person who lives alone uses their phone every day. If, during their usual active hours, the phone shows no sign of
life for unusually long, the safety check asks whether they are OK, then rings an alarm, and finally notifies an
emergency contact by SMS. The hard parts are learning the person's routine from only a few weeks of their own data and
keeping false alarms rare.

The check is **off by default**, and its SMS step starts in a demo mode that only shows the text
(`SafetyDefaults.ENABLED = false`, `DEMO_MODE = true` in [`SafetyConfig.kt`][cfg]).

Code: [`feature/safety`](../feature/safety/src/main/kotlin/com/yusuaois/stillalive/feature/safety/) ([`Routine.kt`][routine],
[`SafetyPlugin.kt`][plugin], [`SafetyConfig.kt`][cfg]), [`LivenessTracker.kt`][lt] in `core/runtime`,
[`SafetyAlertActivity.kt`][alert] and [`AndroidNotificationPresenter.kt`][presenter] in `core/platform/notify`,
[`SmsContactChannel.kt`][sms] in `core/platform/contact`. Evaluation: [safety_check.md](../ml/reports/safety_check.md).

```mermaid
flowchart LR
  SRC["posture STANDING / ACTIVE · steps ·<br/>screen unlocked · power source · app ·<br/>call begins / ends · media start / stop · headset"] --> LT["LivenessTracker (core)"]
  LT -->|"core.liveness.last_signal_at<br/>core.liveness.signal"| SP["Safety plugin"]
  SP -->|"28 days, 30-min slots,<br/>95th percentile of silences"| RT["Routine"]
  RT --> SP
  SP -->|"CRITICAL reminder + escalation plan"| RE["ReminderEngine"]
  RE -->|"step 1"| N1["Are you OK? · I'm OK"]
  RE -->|"+10 min"| N2["full-screen alarm with sound"]
  RE -->|"+20 min"| SP
  SP -->|"ContactChannel"| SMS["SMS to the emergency contact<br/>(demo mode: shown only)"]
```

## Signs of life

[`LivenessTracker`][lt] lives in the core, listens only to the DataHub and therefore works the same live, in a replay
and in the simulated demo history. A sign of life is a **change the person causes**:

| Source | Counts | Does not count |
| --- | --- | --- |
| `MOTION` | posture changes to `ACTIVE` or `STANDING` | sitting or lying still (the phone could lie on a table) |
| `STEPS` | a step-count point > 0 | |
| `SCREEN` | the screen becomes `UNLOCKED` | a locked screen switching on (`ON`); the screen woken by the app's own full-screen alarm within 10 s (`ALERT_WAKE_MS`) |
| `CHARGING` | any change of the power source | |
| `APP` | using the app (`core.app.interaction` events) | |
| `CALL` | a call begins (`→ IN_CALL`) or ends (`IN_CALL →`) | a phone that rings and nobody answers |
| `MEDIA` | media playback starts or stops | music that keeps playing |
| `HEADSET` | a headset is connected or disconnected | a headset that stays connected |

The first value a source reports after sensing starts, and repeats of the same value, are no change (`changes` in
[`LivenessTracker.kt`][lt]).

**Why only unlocking counts for the screen.** On some systems (ColorOS on the OnePlus 15) every app's notification
wakes the locked screen, so a chat message could end the check of a phone nobody touched. A phone without any lock
screen reports `UNLOCKED` on every wake-up; that remains a limitation.

**Why the alarm's own wake-up is ignored.** The full-screen alarm turns the screen on itself. Counting that as a sign
of life would end the check one second later, before the contact step.

**Calls, media and headsets need no extra permission.** The call state comes from the audio mode
(`AudioManager.getMode()`), media from the anonymised public playback configurations
([`AudioSignals.kt`](../core/platform/src/main/kotlin/com/yusuaois/stillalive/core/platform/sensors/AudioSignals.kt)), headsets from the audio output
devices; no `READ_PHONE_STATE` and no Bluetooth permission is involved. A track change is not a stop: the media source
reports `STOPPED` only after 5 s without playback (`STOP_DELAY_MS`), so a playlist moving on by itself does not hide an incident (a
playlist that ends counts once).

Output: `core.liveness.last_signal_at` (at most one point per minute, the value is the signal's time) and
`core.liveness.signal` events (at most one per 5 min, with the source) — the history the routine is learned from
([`LivenessTracker.kt`][lt]). IDs are listed in `data-contract.md`.

## Learning the routine from few data

[`Routine.learn`][routine] runs every local midnight over the whole days of the learning window:

| Parameter | Value | Source |
| --- | --- | --- |
| Learning window | 28 days | `SafetyDefaults.LEARNING_WINDOW` |
| Day groups | working days and weekends, learned separately | `Routine.group` |
| Slots | 48 slots of 30 min | `Routine.SLOTS` |
| Active slot | lies between the day's first and last sign of life on ≥ 50 % of the days | `ACTIVE_PROBABILITY = 0.5` |
| Prior | the default active hours 08:00–22:00 weigh like 2 days | `PRIOR_DAYS = 2.0`, `ACTIVE_START`, `ACTIVE_END` |
| Normal silence | 95th percentile of the silences around this time of day (± 2 slots) | `GAP_QUANTILE = 0.95` |
| Minimum samples | 10; with fewer, all of the group's silences are pooled; with fewer still, no learned value | `MIN_GAP_SAMPLES = 10` |

(all in [`SafetyConfig.kt`][cfg] and [`Routine.kt`][routine])

Design rationale:

- **Active means awake, not moving.** A slot is active if it lies between the day's first and last sign. An earlier
  approach that counted only slots *with* a sign switched the watch off during long afternoon desk blocks. With awake
  time, normal quiet periods raise the threshold instead of stopping the watch.
- **A silence is counted only up to the end of the usual active time**, so the night's sleep is not learned as a
  "normal silence" of the evening.
- **The prior makes the first days usable.** With no history, the default active hours apply; each new day shifts the
  estimate towards the person's own routine. Days without any sign (phone off, app not used) are left out.
- **The threshold adapts per time of day:** `threshold = max(minimum, learned 95th percentile)`
  (`Routine.threshold`). People with long regular quiet times (a nap, long reading) get a longer threshold there
  automatically.

The safety page shows the learned usual active hours (`Routine.activeHours`).

## Watching

[`SafetyPlugin.evaluate`][plugin] runs every minute (`TICK = 1.minutes`) and on every relevant change:

- **Not watched** while the check is off or not set up, while paused, while sensing is off, or outside the learned
  active slots. Sensing switched off is never counted as silence.
- **The silence** is counted from the latest of: the last sign of life, the last "I'm OK", and the start of the watched
  period. Waking up is therefore not "silent since last night", and sensing switched back on is not silence.
- **The threshold** is the routine's threshold for this time of day; the minimum is the setting *Ask after at least*,
  default 2 h, range 30 min–6 h (`MIN_THRESHOLD`, [`SafetyConfig.kt`][cfg]).
- **Phone off the body.** When activity recognition reports `core.activity.placement = OFF_BODY` (the phone was put
  down), the watch continues with a threshold 1.5 times longer (`OFF_BODY_FACTOR = 1.5`): a person who left the phone
  on the desk should not be asked after the usual silence. See `activity-recognition.md` and
  [off_body.md](../ml/reports/off_body.md).
- **Pauses:** quick buttons *away* (2 h, `AWAY_PAUSE`) and *sleeping* (until 07:00, `SLEEP_UNTIL`); a pause ends a
  running check, and resuming starts a new watched period.

### Do-not-disturb windows

Do-not-disturb windows (from the user profile) **only defer the question**. Inside the active hours the silence keeps
counting through the window; the question waits until the window ends and comes at once if the silence is already past
the threshold (status `DO_NOT_DISTURB`). Steps 2 and 3 always count from the question. A window outside the active
hours (such as a night-time "Sleep" window) is simply not watched.

Rationale: if the window restarted the count, an incident just before a one-hour meeting window would be noticed up to
one threshold later, while the question's text still named the time of the last sign. The evaluation shows the
difference (below).

The check's reminders themselves are `CRITICAL`, and the `ReminderEngine` delivers `CRITICAL` reminders past every
policy — do-not-disturb, frequency limits, merging
([`Policies.kt`](../core/notify/src/main/kotlin/com/yusuaois/stillalive/core/notify/Policies.kt)). Once asked, the
question is never held back.

## Staged escalation

| Step | When (defaults) | What happens | Source |
| --- | --- | --- | --- |
| 1. Question | silence ≥ threshold | CRITICAL notification *Are you OK?* — "No sign of activity on your phone since HH:MM" — with the button *I'm OK* | `startCheck` in [`SafetyPlugin.kt`][plugin] |
| 2. Alarm | 10 min after step 1 (setting 2–60 min) | full-screen alarm with sound and vibration | `TO_FULL_SCREEN`, [`SafetyAlertActivity.kt`][alert] |
| 3. Contact | another 10 min later (setting 2–60 min) | SMS to the emergency contact; with separate consent also a platform alarm | `TO_CONTACT`, `contact` in [`SafetyPlugin.kt`][plugin] |

**The engine carries the escalation.** The question is a `ReminderRequest` with an `EscalationPlan` (full screen
after 10 min, contact after 20 min). The `ReminderEngine` runs the steps for shown, unanswered reminders, persists the
progress so a process death does not lose it, records `core.reminder.escalated`, and routes every step back to the
plugin as the action `escalation`. The plugin keeps the open check in its storage and continues it after a restart
(`restoreEpisode`).

**The check ends at once** on any sign of life, on *I'm OK* (notification or full-screen button), when the check's
notification is swiped away (somebody touched the phone), on a pause, or when the check is switched off. The engine
then stops the escalation plan with the reminder.

**Full-screen alarm.** The presenter posts the alarm as category `ALARM` with a full-screen intent to
`SafetyAlertActivity`, which shows over the lock screen with one large *I'm OK*, plays the default alarm sound with
`USAGE_ALARM` in a loop and vibrates in a repeating pattern until answered; it closes itself once its notification is
gone ([`SafetyAlertActivity.kt`][alert]). The question is removed before the alarm is posted, and the alarm gets its
own group with `GROUP_ALERT_CHILDREN`, because the system launches a full-screen intent only for a new, alerting
notification ([`AndroidNotificationPresenter.kt`][presenter]). On Android 14+ full-screen intents need the user's grant
(capability `FULL_SCREEN_ALERTS`); without it the same alarm is a loud heads-up notification.

**SMS to the emergency contact.** The plugin gets a `ContactChannel` only because it declares the optional capability
`SEND_ALERTS` (`GuardedContacts` refuses without the `SEND_SMS` permission). The text contains only the time of the
last real sign of life: "StillAlive: no sign of activity on this phone since HH:MM, and no answer to the check. Please
check on me. (Automatic message, not an emergency service.)" — no location, no health data. [`SmsContactChannel`][sms]
reports `Sent` only when the system confirms every part within 60 s (`CONFIRM_TIMEOUT`); ColorOS, for example, asks
before every SMS an app sends, in a dialog that cancels itself, so an unattended phone cannot send. In demo mode,
without the permission, or without confirmation, the plugin shows the text as a CRITICAL notification instead and
records the result (`DEMO`, `UNAVAILABLE`) in `safety.contact`.

**Platform alarm (optional).** Only when the company dashboard export is on **and** the separate setting *Also alert on
the service platform* is on (default off, `ALERT_PLATFORM = false`), step 3 writes `safety.alert_since` (the time of
the last sign) and the exporter sends it at once; the platform raises the device alarm *No sign of life*, visible to
the service operator only. It is cleared when the check ends or the consent is withdrawn. See `iot-platform.md` and
`privacy.md`.

**What the phone must allow.** The safety page lists the SMS permission, Android's full-screen permission and the
manufacturer switches the app cannot read (for ColorOS: banners and lock screen in the app's notification settings and
"show on lock screen" in its permissions; without them the alarm stays behind the lock screen).

## Low battery

An empty phone cannot check anything. While the check is on and the phone is unplugged, the first battery reading at or
below **15 %** emits `safety.battery_low` and shows *Battery at N % — please charge your phone* ("When the battery is
empty, the safety check cannot work. Nobody is notified about this.") with priority `HIGH`, so do-not-disturb and the
other engine policies apply: it is a request, not an alarm. It is shown once per discharge and armed again when the
phone is plugged in or back at **20 %** (`LOW_BATTERY = 0.15`, `BATTERY_REARM = 0.20` in [`SafetyConfig.kt`][cfg]).
The contact is never involved.

## Controlling false alarms

| Measure | Effect |
| --- | --- |
| Watch only learned active hours | nights and the person's usual sleep are never watched |
| Threshold per time of day = max(minimum, 95th percentile of normal silences) | long regular quiet times raise the threshold |
| Minimum 2 h by default | rare false questions for a desk worker (evaluation below) |
| Off the body: threshold × 1.5 | a phone left on the desk is asked about later |
| Three steps, 10 + 10 min | a false question is usually answered or ended by the next sign before anyone is contacted |
| Swiping the check's notification away counts as an answer | any touch ends the check |
| Pauses *away* and *sleeping* | for known exceptions (a long nap, the phone left at home) |
| Low-battery request at 15 % | fewer silent failures |
| Demo mode on by default | nothing is sent until the user sets up a contact and switches demo mode off |

## Evaluation

The tables in [safety_check.md](../ml/reports/safety_check.md) are generated by
[`SafetyEvaluationTest`](../app/src/test/kotlin/com/yusuaois/stillalive/SafetyEvaluationTest.kt) on the real runtime:

```
gradlew.bat :app:testDebugUnitTest --tests *SafetyEvaluationTest*   # writes app/build/reports/safety/safety_check.md
```

It runs 28 days of simulated demo history (office days, weekends with a nap, seeded variation) with the sedentary,
hydration, activity and safety plugins and default settings (routine default 08:00–22:00 until learned,
do-not-disturb "Sleep" 22:00–08:00). The simulated person answers a check by swiping it away or not at all. Then
comes an incident day: the usual office day until 13:58, a few steps until 14:00, then six hours without any sign of
life. A fourth variant adds a do-not-disturb window 15:00–16:00 on the incident weekday.

| Minimum threshold | False checks in 28 days | per week | Alarms (step 2) | Contacts (step 3) | Incident: step 1 at | → step 1 | → step 2 | → step 3 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 90 min | 6 | 1.5 | 0 | 0 | 15:28 | 90 min | 100 min | 110 min |
| 120 min (default) | 1 | 0.3 | 0 | 0 | 15:58 | 120 min | 130 min | 140 min |
| 180 min | 0 | 0.0 | 0 | 0 | 16:58 | 180 min | 190 min | 200 min |
| 120 min + do-not-disturb 15–16 | 2 | 0.5 | 1 | 0 | 16:00 | 122 min | 132 min | 142 min |

(source: [safety_check.md](../ml/reports/safety_check.md); the last sign of life on the incident day was at 13:58 in
every variant; 974 signs of life in the 28 days.)

Reading the numbers (from the report):

- **False checks.** At the default minimum of 2 h the simulated person gets one check in four weeks (0.3 per week), on
  a weekend evening when a film ran past two hours without getting up. **No variant contacted anyone**: every false
  check was answered or ended by the next sign of life within 20 minutes.
- **Detection.** The question comes exactly one threshold after the last sign, the alarm 10 min and the contact 20 min
  later: 15:58 / 16:08 / 16:18 at 2 h.
- **Do-not-disturb defers only.** With the window, 2 h pass at 15:58 inside it, so the question comes at 16:00 — two
  minutes later than without the window.
- **Trade-off.** Each extra hour of minimum threshold delays help by an hour; 2 h keeps false checks well below one per
  week for this person and is the default.

## Limits

- **Simulated data, not people.** The history comes from one seeded template with variation; real routines are less
  regular, and the simulated person's answer (swipe or nothing) is a simple model.
- **Live-only signs** (calls, media, headsets) do not appear in the simulated history and do not change the numbers.
- **Not handled automatically:** a long lie-down during the day (use the *sleeping* pause) and the phone left at home
  (the off-body threshold only lengthens the wait).
- **Travel across time zones is not handled.** The routine is learned in the phone's current local time; after a
  flight the active hours are shifted until four weeks of new history replace the old ones. Pausing the check while
  travelling is the workaround.
- **Delivery depends on the device.** A flat battery, no network, a system dialog in front of every SMS, or
  manufacturer settings that hide the alarm behind the lock screen can each stop the check from reaching anyone.

[cfg]: ../feature/safety/src/main/kotlin/com/yusuaois/stillalive/feature/safety/SafetyConfig.kt
[man]: ../feature/safety/src/main/kotlin/com/yusuaois/stillalive/feature/safety/SafetyManifest.kt
[routine]: ../feature/safety/src/main/kotlin/com/yusuaois/stillalive/feature/safety/Routine.kt
[plugin]: ../feature/safety/src/main/kotlin/com/yusuaois/stillalive/feature/safety/SafetyPlugin.kt
[lt]: ../core/runtime/src/main/kotlin/com/yusuaois/stillalive/core/runtime/LivenessTracker.kt
[alert]: ../core/platform/src/main/kotlin/com/yusuaois/stillalive/core/platform/notify/SafetyAlertActivity.kt
[presenter]: ../core/platform/src/main/kotlin/com/yusuaois/stillalive/core/platform/notify/AndroidNotificationPresenter.kt
[sms]: ../core/platform/src/main/kotlin/com/yusuaois/stillalive/core/platform/contact/SmsContactChannel.kt
