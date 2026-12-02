# Open-source boundary

Decision date: 2026-12-02. License: **Apache-2.0** (see `LICENSE`, `NOTICE`,
`TRADEMARKS.md`).

## Rule

The public repository must always be a **complete, buildable, runnable app**
from a clean clone:

```bash
git clone https://github.com/monthbirdapp/monthbird-android
cd monthbird-android
./gradlew :app-wall:assembleFossDebug
```

No private module, proprietary SDK, secret key, or store credential may be
required for that command to succeed. CI enforces this.

## What is open (public repo)

- `:core` — time base, event model, ICS parsing, recurrence expansion, DST rules.
- Wall role: month/week views, ICS subscriptions, basic photo screensaver,
  weather, message board, reminders, base themes, display settings, onboarding,
  role switching, privacy/feedback/about, crash log.
- Controller role: discovery, manual connect, remote settings, feed management,
  single-wall control.
- LAN protocol (HTTP/8734, mDNS), conformance vectors, feature catalog and the
  generated manual/spec/test plan.
- Build scripts, Gradle configuration, CI.

Today this is the whole app. The free tier stays fully open after Pro ships.

## What is closed (private repo / module)

Planned Pro value lives outside this repository:

- Play Billing and entitlement checks;
- multi-wall management;
- advanced screensaver playlists;
- settings/feed backup and restore;
- extra theme packs shipped as code;
- cloud relay/signalling/account backend and the client mesh module.

Rules for closed code:

- it may depend on the public module, never the reverse;
- the public build must compile with **no** reference to it;
- public code exposes narrow interfaces (`LicenseRepository`, Pro entry points)
  with no-op defaults, and the closed module plugs in at the `play` build only.

## Build flavors (when Pro starts)

| Flavor | Contents | Distribution |
|---|---|---|
| `foss` | public code only, no Play Billing | GitHub, F-Droid |
| `play` | public code + private `com.monthbird:pro` artifact (source substitution in local dev) | Google Play |

`assembleFossDebug` is the contract. `play` assembly happens only in CI with
the private repo checked out alongside; the public `settings.gradle.kts` must
tolerate the module being absent.

Mechanics, keys and release flow: `PRO_MODULE.md`.

## Never in the public repo

- keystores, signing passwords, Play service-account JSON;
- Cloudflare/GitHub tokens (see `../ops/README.md`; ops lives outside repos);
- store listing source assets and unreleased marketing material;
- customer data, support inbox exports, analytics dumps.

## Trademark

The code license does not grant the Monthbird name or logo. Forks must rename
and disclose that they are unofficial; see `TRADEMARKS.md`.
