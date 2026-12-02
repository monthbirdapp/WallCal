# Monthbird

A wall-calendar for repurposed Android tablets, plus a phone app that
controls it over the local network. Free, offline-first, read-only.

Two apps, one repository:

| Module | What it is |
|---|---|
| `:core` | Pure JVM shared layer: time/event model, ICS parsing and recurrence expansion, DST policies. Conformance-tested against the public vectors from [device-calendar-core](https://github.com/monthbirdapp/device-calendar-core). |
| `:app-wall` | One app, two roles: at first run the device picks **wall calendar** (kiosk display, serves the LAN control API) or **phone controller** (discovers wall units via mDNS `_monthbird._tcp` + manual IP, drives settings/subscriptions/refresh over JSON HTTP). |

## LAN control protocol (v0)

The wall unit serves HTTP on port `8734`; messages mirror the
device-calendar-core shadow contract (`desired` vs `reported`, `revision`
bumped on every mutation):

```
GET  /status    → { protocol_version, revision,
                    reported { keep_screen_on, brightness, view_mode, skin,
                               reminders_enabled, screensaver, feeds[], last_sync, uptime_ms,
                               display { font_scale, language, timezone, clock_24, week_start, temp_unit } } }
POST /settings  → { desired { keep_screen_on?, brightness?(1..100), view_mode?("month"|"week"),
                              skin?, reminders_enabled?, display? { font_scale?, language?,
                              timezone?, clock_24?, week_start?, temp_unit? } } }
POST /feeds     → { add?: url, remove?: url }
POST /refresh   → {}
POST /message   → { text }   // message board: the note shows on the wall's screensaver
```

Every setting is one shared state path: the on-device UI and the LAN protocol
both write through the ViewModel/SettingsStore, so remote and local changes
always agree. Discovery is mDNS (`_monthbird._tcp`); manual IP entry is the
fallback when multicast is filtered.
## Conformance

`:core` unit tests evaluate the published [conformance
vectors](https://github.com/monthbirdapp/device-calendar-core/tree/main/vectors/v0)
(time, DST, all-day, recurrence layers) against this implementation. The same
fixtures pass in both the Node validator and the Kotlin implementation —
that is the guarantee.

```
./gradlew :core:test
```

## Status

v0 prototype: month grid + ICS subscriptions + LAN control. No reminders,
no accounts, no write-back to calendar providers. Free-first; Pro features
would later unlock behind a `LicenseRepository` (interface already in place).

## Building

Android Studio or Gradle 8.14.3+, JDK 17, Android SDK 36. `minSdk 23`.

```
./gradlew :app-wall:assembleFossDebug
# APK: app-wall/build/outputs/apk/foss/debug/app-wall-foss-debug.apk
```

`foss` is the open channel: no Billing, no closed code. `play` adds the
private `com.monthbird:pro` artifact only when `MONTHBIRD_PRO_DIR` is set (or
`-PwithPro=true`); see `docs/PRO_MODULE.md`.

## Docs

- Product manual (auto-generated, zh/en): `docs/MANUAL.zh.md`, `docs/MANUAL.en.md`
- Single source of truth for features + free/Pro tiers: `docs/features.json`
- Regenerate: `python tools/gen_manual.py` (or `gradlew genManual`)
- Verify catalog matches code: `python tools/verify_features.py` (or `gradlew verifyFeatures`)

## License

Apache-2.0 — see `LICENSE` and `NOTICE`. The Monthbird name and launcher icon
are not covered by the code license; forks must rename and state that they are
unofficial (`TRADEMARKS.md`). What stays open and what ships only in Pro is
documented in `docs/OPEN_SOURCE.md`.
