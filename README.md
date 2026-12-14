# Monthbird

**English** · [中文](README.zh.md)

Turn a spare Android tablet into a calm, always-on family wall calendar.
Your phone is the remote. No account, no ads, no tracking — everything runs
on your own Wi-Fi.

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

### Planned services (interfaces, not screens)

The wall already speaks a complete LAN protocol; the next work is exposing it
to the rest of a home, one small service at a time:

| Service | What it would expose | Status |
|---|---|---|
| **MCP server** | The wall as an MCP tool surface over the existing protocol: read a month/day, list calendars, read settings, change a setting, post a note, push a photo. Any MCP client (desktop assistants, coding agents, dsh) could then read and drive the wall over the LAN — no cloud, no new protocol. | Planned |
| **Home Assistant module** | A standard integration in both directions: HA services (set brightness, switch view, show a message, toggle the screensaver) and HA sensors/events (today's events, next event, weather). | Planned |
| **Festival & birthday easter eggs** | A scheduled scene service: on configured dates (holidays, birthdays, anniversaries) the wall shows a themed card or screensaver scene instead of the plain calendar. Holiday presets are already in; the service turns them into date-triggered scenes. | Partially — presets shipped, scheduling planned |
| **Event push / webhooks** | Outbound JSON on calendar changes and reminders so other home automation can react (doorbell, lights, speaker announcements). | Planned |
| **Docker deployment** | A headless container image of the hub (and later the MCP server / push bridge) with a `docker-compose.yml` that actually runs: data directory as a volume, pairing code printed on boot, healthcheck on the LAN port. The `:hub` module is already pure JVM with no Android APIs, so this is a host shell, not a protocol fork — run it on a NAS/router/any box with Docker. | Planned |
| **IM bridge (opt-in, honest about the boundary)** | A self-hosted bot service that talks to the wall over the LAN and lets a chat app ask "what's on this week" or add an event. The bridge is a separate module with its own trust boundary: per-chat binding, the same per-calendar visibility the wall already has, and read-only outbound by default. Being honest about the cost: once a message leaves the LAN for the chat provider, that provider sees it — so the bridge is off by default, scoped to the calendars you pick, and the wall stays the only place the full picture lives. | Planned |

Nothing above requires an account or leaves the LAN — except the IM bridge,
which says so plainly and is off until you pair it.

## The phone is a real remote

The wall advertises itself on the LAN and the phone controller binds to it
by scanning a QR code on the wall's settings screen — no typing IPs, no
accounts. Once bound, the phone can:

**See and change the wall's settings, live**

- View mode (month / week timeline / week agenda / day / year)
- Skin, font size, display language, clock style, week start, temperature
  unit and timezone
- Brightness (10–100%, app-level — system brightness is never touched)
  and keep-screen-awake
- Reminders on or off, motion level (fastest / balanced / comfort)
- Screensaver: on/off, idle timeout (1/3/5/10/15 min), photo interval
  (30 s–30 min), order (sequence / shuffle)

Every change applies immediately on the wall, and the phone always reads
back what the wall actually holds rather than an optimistic copy.

**Send content to the wall**

- Add, remove and refresh ICS subscription feeds; force a manual refresh
- Push photos from the phone into the screensaver rotation (12 MB per
  image, existing photos are kept)
- Send a short note to the message board — it shows on the screensaver
  with the clock, date and weather
- Create, edit and delete events, birthdays, anniversaries, countdowns and
  checklists from the sofa

**Watch and touch the wall from another device**

- `GET /render` returns the wall's *entire frame* — status bar, month
  title, grid and agenda — drawn by the wall itself offscreen, so a second
  screen shows the wall's own pixels at any size. Optional palettes
  quantise and dither for e-ink panels.
- `POST /tap` replays a real touch through the wall's own view tree, so a
  tap on a remote frame lands on the right cell and the result persists.
- `GET /stream` is a scene-change feed: the wall pushes an identity on
  every repaint and stays silent when idle. No display has to poll.
- `GET /live?since=<revision>&wait=8` is a long-poll revision feed for
  controllers.

**Play video, even on a panel that cannot decode it**

The video screensaver mixes clips into the photo rotation. A panel without
a hardware H.264 decoder can name another device on the same Wi-Fi, which
decodes the clip and streams JPEG frames over `/media/stream` while the
panel only decodes JPEG and draws — the clip still plays on the wall.

**Drive several screens from one hub (each with its own settings)**

One hub can drive several panels: each panel holds no calendar of its own
and shows the hub's, so two screens can never disagree about Thursday.
Every screen is a first-class object with its own name, liveness, tier and
display settings — font size, skin, view, brightness — and the controller
addresses one screen without touching the others. Display settings belong
to the screen; subscriptions, the assistant key and the render node are
household facts that live only on the hub. A screen that does not override
a value reads "same as the hub", and clearing returns it to the household
value, not a hard-coded default. A second hub in another house can act as
a sub-hub: reads come from a cache, every write is forwarded to the
parent, and nothing is stored twice.

## How it talks: the LAN protocol

Everything above travels the same door:

- **HTTP on port 8734**, protobuf bodies, one versioned protocol shared by
  wall, controller and screens.
- **mDNS** (`_monthbird._tcp`) discovery with a **manual IP:port** fallback
  — mDNS is unreliable on some Android builds and a wall must always be
  reachable.
- **Revision-based sync**: every mutation bumps the wall's `revision`; the
  phone and every screen hold caches keyed by it, so an edit anywhere shows
  up everywhere without polling hard.
- **Pairing first**: a controller or sub-hub must be paired once (QR or
  code); requests carry the pairing identity, and the wall trusts nothing
  that was not paired.
- **Offline-first**: the wall keeps working — and keeps showing the
  calendar — with the phone gone or the network down; queued local edits
  land later.

No cloud round-trip is involved in any of the capabilities above.

## Modular LAN deployment — roles you can split across devices

The app is one binary but four roles, and the protocol lets you put each one
where it fits: a wall panel, a phone, an old tablet in a drawer, a NAS, or a
router.

| Role | What it does | Can run headless | Status |
|---|---|---|---|
| **Hub** | Owns the calendars, feeds, tables and per-screen settings; serves the protocol | Yes — the LAN server and handler are a pure-JVM module with no Android APIs | Wall-as-hub shipped; standalone headless host on a NAS/router is planned |
| **Display** | Draws the calendar; holds no data of its own when driven by a hub | — (it needs a screen by definition) | Shipped (wall + thin displays) |
| **Controller** | The phone remote: settings, feeds, photos, notes, events | — | Shipped |
| **Render node** | Renders frames for screens that cannot draw them natively | Yes | Shipped (the wall renders for thin displays); dedicated render box planned |
| **Sub-hub** | Second household: caches reads, forwards writes | Yes | Shipped |

**Thin displays need no installation.** `tools/thin-display.html` is a
single file that opens straight from `file://` on any browser in the same
Wi-Fi — phone, laptop, e-reader browser. Pick the target resolution, enter
the wall's address and pairing code, and the page shows the wall's own
frames (`/render`), taps (`/tap`) and repaints via `/stream`. The e-ink
palettes live on the renderer side, so a low-power panel gets a quantised,
dithered image instead of a grey mess.

**A headless host is a deployment target, not a rewrite.** Everything the
hub does — the HTTP server, routing, pairing, revision log, sealed bodies —
lives in the `:hub` module and touches no Android class; the Android app
only adapts NanoHTTPD to it. That is why "run the hub in a container on the
NAS" is a port of the host shell, not a fork of the protocol: put the same
handler behind any HTTP server, keep the data directory, and every screen,
controller and sub-hub keeps working unchanged.

**One hub per household, many screens.** Screens keep their own display
settings; household facts (feeds, assistant key, render node address) live
once on the hub. Moving the render node or the hub itself is a setting, not
a rebuild — nodes find each other through the protocol.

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
