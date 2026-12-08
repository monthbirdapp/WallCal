// Optional voice layer: the wall speaking a morning briefing.
//
// Separate from :app-wall for the same reason as :media. Speech synthesis is a
// system service that often is not installed, is missing the right language, or
// costs a noticeable amount of memory on a 1 GB panel; a calendar must not pay
// for any of that. The feature is behind a switch, a capability check and this
// module, so a panel without a TTS engine loads nothing and shows a disabled
// switch with a reason rather than a hidden one.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.monthbird.app.speech"
    compileSdk = 36

    defaultConfig {
        minSdk = 23
        consumerProguardFiles("consumer-rules.pro")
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
    implementation(project(":core"))
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation("junit:junit:4.13.2")
}
