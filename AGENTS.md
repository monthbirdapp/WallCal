# AGENTS.md — Monthbird working rules

Non-negotiable rules for any agent or human working in this repository.
Read this before writing code. If a change conflicts with this file, change
the file first (with a stated reason), then the code.

## What this repo is

A wall-calendar for repurposed Android tablets, controlled over the local
network from a phone. **One app, one codebase per platform; the role is
chosen at first run** (onboarding asks: this device is the *wall unit* or
the *controller*). Android is one Kotlin app; a future iOS port will be one
Swift app covering iPhone (controller) and iPad (wall unit) the same way.

Modules:
- `:core` — pure JVM. Time base, ICS parsing, recurrence expansion. No
  Android/UI imports ever. Conformance-tested against the public vectors of
  [device-calendar-core](https://github.com/monthbirdapp/device-calendar-core).
- `:app-wall` — the single Android app (`com.monthbird.app`);
  contains both roles, selected in onboarding and persisted in settings.

## Invariants (do not break)

1. **Protocol is the product.** LAN control = HTTP on port 8734, mDNS
   `_monthbird._tcp`, messages are desired/reported JSON with a `revision`
   bumped on every mutation. Routes: `GET /status`, `POST /settings`,
   `POST /feeds`, `POST /refresh`. Any new setting MUST go: SettingsStore →
   ViewModel → (local UI + protocol) — never a UI-only path.
2. **State layer is UI-agnostic.** `:core`, `data/`, ViewModels contain zero
   Compose/View imports. Renderers never parse ICS or own time logic.
3. **Renderers receive whole snapshots.** A renderer's update method takes
   one immutable display-state value; no incremental patching, no renderer
   holding business state.
4. **Classic View owns the hot path.** The month grid stays a single custom
   View drawing in one `onDraw` pass (JIT-bound low-end devices). Lists and
   rarely-changing screens may be Compose.
5. **`ui/theme/DesignSystem.kt` is the only home of color/spacing literals.**
   Skins are data there; both Compose and the classic View derive from the
   same palette (`LocalAppPalette` → `GridPalette`).
6. **`:core` changes must keep the vectors green** (`./gradlew :core:test`;
   the fixtures are copied from device-calendar-core `vectors/v0`).
7. **Drain HTTP bodies.** Every POST handler on the control server must read
   the request body, or keep-alive misparses the next request (this bug
   happened once; do not reintroduce it).
8. **Discovery has a manual fallback.** mDNS is unreliable on some devices;
   the controller always offers manual host:port connect.
9. **The feature catalog is part of the product.** `docs/features.json` is the
   single source for the feature list, free/Pro tiers and the generated
   manuals. Any user-visible feature change updates the catalog in the same
   commit, and `gradlew verifyFeatures` must pass. `docs/MANUAL.*.md` and
   `feature/FeatureTiers.kt` are generated — never hand-edit them. Behavior
   specs (acceptance criteria) belong in the catalog so humans and agents
   read one source of truth.

10. **The public repo is a complete build.** A clean clone must build with
    `./gradlew :app-wall:assembleFossDebug` without any private module,
    proprietary SDK, or secret. Pro/cloud code lives in a private repo and is
    included only by the `play` flavor in CI. Boundary: `docs/OPEN_SOURCE.md`.

## Product rules

- Free-first. No paywalls/watermarks in v1; `LicenseRepository` interface is
  the reserved extension point for a later Pro unlock.
- Pad/wall role must be fully usable standalone, without a controller.
- No reminders, accounts, or calendar write-back yet — these are v0.2+ work,
  not accidents to "fix" by hacking around the state layer.
- Clean-room only: nothing from the client's FotoCube/album_a codebases may
  be copied here.
- Commits: author "Monthbird" <support@monthbird.com>. Do not push
  this repo public without asking.

## Build environment (China mirrors; do not "fix" these URLs)

- Gradle 8.14.3 via huawei mirror; aliyun maven mirrors in
  `settings.gradle.kts`; AGP 8.11.1, Kotlin 2.2.20, minSdk 23 + desugaring.
- `local.properties` (gitignored) pins `sdk.dir` and `org.gradle.java.home`
  (JDK 17 at `C:/Users/last/.jdks/ms-17.0.17`).

## Commands

```
./gradlew :core:test                        # conformance vectors + parser tests
./gradlew :app-wall:assembleFossDebug       # open channel: no Pro, no Billing
./gradlew :app-wall:assemblePlayDebug       # store channel (Pro only if wired)
./gradlew :app-wall:verifyFossPurity        # fail if foss pulls closed code
./gradlew verifyFeatures                    # catalog vs code/strings/protocol
./gradlew genManual                         # regenerate MANUAL.* + FeatureTiers
adb install -r app-wall/build/outputs/apk/foss/debug/app-wall-foss-debug.apk
```

## Debugging notes (learned the hard way)

- MCP emulator screenshots can return stale frames (identical byte sizes).
  Verify UI state with `adb exec-out uiautomator dump` (set
  `MSYS_NO_PATHCONV=1` in Git Bash) instead of screenshots.
- Emulator foreground app can change silently; re-check
  `dumpsys window | grep mCurrentFocus` before interacting.
- The LAN devices 192.168.16.108 / .244 are cloud "emulators"; NSD discovery
  fails on them — use the manual-IP fallback when testing LAN flows.
