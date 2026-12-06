// The CLAY skin as its own package: palette tokens + clay entry art (PNG)
// + the linear icon set (VectorDrawable). Skins are swappable brands, so
// every raw value a restyle would touch lives here, not in :app-wall.
// A future skin is a sibling module (:skin-xxx); the app maps its tokens
// into DesignSystem's SkinSpec and nothing else changes.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.monthbird.app.skin.clay"
    compileSdk = 36

    defaultConfig {
        minSdk = 23
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
}
