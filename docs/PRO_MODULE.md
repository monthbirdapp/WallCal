# Pro module and channel keys

How closed code and per-channel secrets are kept out of the public repo while
the free build stays complete. See also `OPEN_SOURCE.md`.

## Repos

| Repo | Visibility | Contents |
|---|---|---|
| `monthbird-android` | public | app, `:core`, `:pro-api` (interfaces only) |
| `monthbird-pro` | private | Billing, entitlement, multi-wall, advanced screensaver, backup, theme packs; publishes `com.monthbird:pro` |
| `monthbird-cloud` | private | relay/signalling/account backend, client mesh |
| `monthbird-site` | public | monthbird.com |

## Rule: coordinates, not paths

The app never depends on `project(":pro")`. It depends on a Maven coordinate:

```kotlin
// app-wall/build.gradle.kts
if (proEnabled) {
    "playImplementation"("com.monthbird:pro:$proVersion")
}
```

`proEnabled` comes from an env var or Gradle property:

```kotlin
val proDir = System.getenv("MONTHBIRD_PRO_DIR")          // local dev / CI checkout
val proEnabled = proDir != null || providers.gradleProperty("withPro").orNull == "true"
```

and `settings.gradle.kts` optionally substitutes that coordinate with the local
source build:

```kotlin
val proDir = System.getenv("MONTHBIRD_PRO_DIR")?.let(::File)
if (proDir != null && proDir.resolve("settings.gradle.kts").exists()) {
    includeBuild(proDir)   // Gradle substitutes com.monthbird:pro automatically
}
```

Consequences:

- public clone, no env → `foss` and `play` both build **without** Pro code;
- local dev with `MONTHBIRD_PRO_DIR=../monthbird-pro` → source substitution, no publish step;
- release CI → check out both repos, set the env var, build `play`;
- the public repo contains no private path, URL, or credential.

Do **not** use a git submodule: a public clone would expose the private URL and
fail to initialize.

## The API seam

`:pro-api` is public, tiny, and stable:

```kotlin
interface ProModule {
    fun license(): LicenseState
    fun openMultiWall(activity: Activity)
    // one entry point per closed feature
}
```

- Public app loads it with `ServiceLoader.load(ProModule::class.java)`.
- `monthbird-pro` ships `META-INF/services/...ProModule` and the implementation.
- No impl found → `NoopProModule`, Pro entry points hidden.
- R8 keep rules for the implementation and the service file.

The public app must compile and run against `:pro-api` alone.

## Flavors

| Flavor | Pro dependency | Billing lib | Distribution |
|---|---|---|---|
| `foss` | never | no | GitHub, F-Droid |
| `play` | only when `proEnabled` | inside `monthbird-pro` | Google Play |

`play` without Pro code is a valid free build (useful for store screenshots and
for CI smoke tests). The Billing permission lives in the `play` manifest only.

## Channel keys and signing

Never commit real values. Commit only examples.

```
config/
├─ keys.properties.example      # committed
├─ keys.properties              # gitignored
├─ channel.properties.example
└─ channel.properties           # gitignored
```

`keys.properties` (read by Gradle, injected as `BuildConfig` fields):

```properties
play.billing.enabled=true
cloud.api.base=https://api.monthbird.com
# per-channel overrides, e.g.
channel.play.appId=com.monthbird.app
```

`keystore.properties` (or env vars in CI):

```properties
storeFile=/abs/path/monthbird-upload.jks
storePassword=
keyAlias=upload
keyPassword=
```

Rules:

- missing `keys.properties` must not break `foss` builds; only tasks that need a
  key fail, with a clear message;
- CI writes these files from GitHub Secrets at build time, then deletes them;
- keystore and service-account JSON never enter any repo (public or private);
  keep them in the password manager and CI secrets.

Suggested GitHub Secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`,
`KEY_PASSWORD`, `PLAY_SERVICE_ACCOUNT_JSON`, `GPR_TOKEN` (private Maven read).

## Release flow

1. `monthbird-pro` CI: test, publish `com.monthbird:pro:<version>` to GitHub
   Packages (private).
2. `monthbird-android` public CI: `assembleFossDebug` + tests + catalog check,
   no secrets. This is the open-source contract.
3. Release CI (private workflow or manual): checkout both, set
   `MONTHBIRD_PRO_DIR`, build `assemblePlayRelease`, sign, upload AAB.

## Guard rail

Add a Gradle task that fails if the `foss` runtime classpath contains
`com.monthbird:pro` or `com.android.billingclient`:

```kotlin
tasks.register("verifyFossPurity") {
    doLast {
        val bad = configurations.getByName("fossReleaseRuntimeClasspath")
            .incoming.resolutionResult.allComponents
            .mapNotNull { it.moduleVersion?.let { m -> "${m.group}:${m.name}" } }
            .filter { it.startsWith("com.monthbird:pro") || it.startsWith("com.android.billingclient") }
        check(bad.isEmpty()) { "foss build pulled closed code: $bad" }
    }
}
```

Run it in public CI; it is the mechanical guarantee behind "the open build is
complete and contains no closed code".
