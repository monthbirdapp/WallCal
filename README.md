# Monthbird

Turn a spare Android tablet into a calm, always-on family wall calendar.
Your phone is the remote. No account, no ads, no tracking.

- Website: <https://monthbird.com>
- Privacy policy: <https://monthbird.com/privacy/>
- Support: <support@monthbird.com>
- Releases and issues: <https://github.com/monthbirdapp>

## What it does

- **Month and week wall views** sized for a tablet on a wall, portrait or
  landscape, light or dark.
- **Your existing calendars** — subscribe to any ICS/iCal link (Google, iCloud,
  Outlook, Fastmail); events refresh in the background and stay readable
  offline.
- **Phone controller** — discover the wall unit over your own Wi-Fi, change
  feeds, skins, brightness, language, screensaver and notes from the sofa.
- **Photo screensaver** with clock, date, weather and a shared note.
- **Made for old hardware** — Android 6.0+ (API 23), including cheap tablets;
  the month grid is a single classic `View` for low-end devices.
- **Local-first** — calendars are stored on the device; the LAN control server
  runs on port 8734 and never leaves your network.

The same APK contains both roles: the first-run screen asks whether this device
is the wall unit or the controller.

## Build

Requirements: JDK 17, Android SDK 36, Gradle 8.14.3+ (wrapper included).

```bash
./gradlew :app-wall:assembleFossDebug
# APK: app-wall/build/outputs/apk/foss/debug/app-wall-foss-debug.apk
```

`foss` is the open build: no billing library, no closed code. A `play` build
exists for store packaging and only differs when the private Pro module is
wired in — a plain clone builds both as free apps.

Run the shared logic tests:

```bash
./gradlew :core:test
```

Install on a connected device:

```bash
adb install -r app-wall/build/outputs/apk/foss/debug/app-wall-foss-debug.apk
```

## Repository layout

| Path | Contents |
|---|---|
| `core/` | Pure JVM time/event model, ICS parsing, recurrence and DST rules; conformance-tested against the public device-calendar-core vectors. |
| `app-wall/` | The Android app: wall and controller roles, UI, LAN server, settings. |
| `pro-api/` | Small public interface seam; the closed Pro module implements it. |

## Contributing

Bug reports and feature requests: open an issue or email
<support@monthbird.com>. Please keep the `foss` build working — it is the
contract for this repository.

## License

Apache-2.0 — see `LICENSE` and `NOTICE`. The Monthbird name and launcher icon
are not covered by the code license: forks must rename the app and state that
they are unofficial. See `TRADEMARKS.md`.
