pluginManagement {
    repositories {
        // China mirrors first; google()/mavenCentral() as fallback.
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        google {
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
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        google()
        mavenCentral()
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
