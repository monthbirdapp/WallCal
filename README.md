# Monthbird

Turn a spare Android tablet into a calm, always-on family wall calendar.
Your phone is the remote. No account, no ads, no tracking.

| Month | Week timeline | Voice assistant |
|---|---|---|
| ![Month view](screenshots/month.png) | ![Week timeline](screenshots/week-timeline.png) | ![Voice add event](screenshots/voice-add-event.png) |

| Year | Week agenda | Day |
|---|---|---|
| ![Year view](screenshots/year.png) | ![Week agenda](screenshots/week-agenda.png) | ![Day view](screenshots/day.png) |

- Website: <https://monthbird.com>
- Privacy policy: <https://monthbird.com/privacy/>
- Support: <support@monthbird.com>
- Releases and issues: <https://github.com/monthbirdapp>

## Status: what works, what is coming

### Shipped

- **Wall views** — month, week (two layouts: member timeline and agenda
  list), day and year, all sized for a tablet on a wall, light and dark
  themes, portrait and landscape.
- **Your existing calendars** — subscribe to any ICS/iCal link (Google,
  iCloud, Outlook, Fastmail); events refresh in the background and stay
  readable offline.
- **Local events** — create events, birthdays, anniversaries and countdown
  days directly on the wall or from the controller.
- **Phone controller** — discover the wall unit over your own Wi-Fi (mDNS,
  with manual IP fallback), change feeds, skins, brightness, language,
  screensaver and more from the sofa. Everything travels a versioned
  protobuf protocol on port 8734 with revision-based sync.
- **Photo screensaver** with clock, date, weather page and a shared note.
- **Weather page** per-city, with multi-day forecast.
- **Pickers and editing** — date picker shared by every view, event
  creation/editing, per-member calendar colors.
- **Voice assistant (experimental)** — "add a dentist appointment tomorrow
  at three": speech recognition, a small LLM with tool access to the wall's
  real data (read days and months, create and remove events, change
  settings), and structured result cards with real undo. Providers are
  pluggable (any OpenAI-compatible chat endpoint; Microsoft Edge TTS, any
  speech-key ASR/TTS, or the on-device engine); ASR and the assistant
  follow the app language setting.
- **Made for old hardware** — Android 6.0+ (API 23), runs on 1 GB panels;
  the month grid is one classic `View` in a single draw pass, and every
  page has a performance budget.

### Partially done (in the tree, still rough)

- **Voice wake word** — platform recognizer only, foreground-only, no
  far-field tuning.
- **Widget board** — the 12×8 grid exists but few widget kinds.
- **Tables** — grid tables as calendar content; editing flows are thin.
- **Media module** — remote video frames render on a decoder-less panel,
  but only H.264 and one transcode path.

### Planned (not in the code yet)

- Self-hosted **hub** role (headless on a NAS/router) as the sync center
  for several walls.
- End-to-end encrypted **relay** for viewing your wall away from home.
- **Pro** cloud services (closed module, consumed via a maven coordinate —
  never required for the foss build).
- iOS/web controllers, more assistant providers, reminder notifications
  on the controller side.

## Screen size baseline

The design baseline is **1920×1080 (design px)**, scaled proportionally
from the panel's real size and occlusion (the glass frame covers part of
many wall panels, so layouts anchor to the visible window, not the raw
display). Anything from a 10" 1280×720 panel to a 32" 1920×1080 wall unit
should lay out correctly; phone-sized screens work but are not the target.

## Build

Requirements: JDK 17, Android SDK 36, Gradle 8.14.3+ (wrapper included).

```bash
./gradlew :app-wall:assembleFossDebug
# APK: app-wall/build/outputs/apk/foss/debug/app-wall-foss-debug.apk
```

`foss` is the open build: no billing library, no closed code. A `play`
build exists for store packaging and only differs when the private Pro
module is wired in — a plain clone builds both as free apps.

Run the shared logic tests:

```bash
./gradlew :core:test :hub:jvmTest
```

Install on a connected device:

```bash
adb install -r app-wall/build/outputs/apk/foss/debug/app-wall-foss-debug.apk
```

Releases are built by GitHub Actions (`.github/workflows/release.yml`):
push a `v*` tag and it attaches a release APK. With signing secrets
configured the APK is release-signed; without them it falls back to the
debug-signed build so it still installs.

## Voice assistant setup (experimental)

Settings → Assistant: fill in any OpenAI-compatible chat endpoint, a model
name and an API key (for example an [AssemblyAI](https://www.assemblyai.com)
LLM Gateway key with `gemma-4-31b`, which also covers speech recognition
and text-to-speech with the same key). Leave the endpoint blank to keep the
assistant off. The wall sends calendar reads and setting writes as tool
calls; nothing leaves the device except the question and the tool data you
would see on screen.

## Repository layout

| Path | Contents |
|---|---|
| `core/` | Pure JVM time/event model, ICS parsing, recurrence and DST rules; conformance-tested against the public device-calendar-core vectors. |
| `app-wall/` | The Android app: wall and controller roles, UI, LAN server, settings. |
| `hub/` | Shared JVM layout constants and page builders for the wall protocol. |
| `voice/` | Optional speech module: TTS/ASR provider seams, wake word. |
| `media/` | Optional media module: remote video frames, clip playback. |
| `pro-api/` | Small public interface seam; the closed Pro module implements it. |
| `screenshots/` | The images above, from a real 1920×1080 reference panel. |

## Contributing

Bug reports and feature requests: open an issue or email
<support@monthbird.com>. Please keep the `foss` build working — it is the
contract for this repository.

## License

Apache-2.0 — see `LICENSE` and `NOTICE`. The Monthbird name and launcher
icon are not covered by the code license: forks must rename the app and
state that they are unofficial. See `TRADEMARKS.md`.
