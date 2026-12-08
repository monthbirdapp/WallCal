pluginManagement {
    repositories {
        // Upstream sources first: a public clone must build anywhere, and the
        // aliyun mirrors lag behind Google (KSP 2.2.20-2.0.4 is missing there).
        google {
            content {
                includeGroupByRegex("com\.android.*")
                includeGroupByRegex("com\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        // China mirrors kept as faster fallbacks for local builds.
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
        maven { url = uri("https://maven.aliyun.com/repository/public") }
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/public") }
    }
}

rootProject.name = "Monthbird"
include(":contract")
include(":core")
include(":hub")
include(":pro-api")
// Optional open media layer: video/audio for the wall, behind a switch.
include(":media")
// Optional open voice layer: spoken briefings. Same rule as :media — the app is
// complete without it, and the feature stays behind a switch and a capability.
include(":voice")
include(":skin-clay")
include(":app-wall")

// Optional closed module. Public clones never set this, so nothing is required
// and no private path or URL is committed. When set, Gradle substitutes the
// com.monthbird:pro coordinate with this source build.
System.getenv("MONTHBIRD_PRO_DIR")?.let(::File)?.takeIf {
    it.resolve("settings.gradle.kts").exists()
}?.let { includeBuild(it) }
