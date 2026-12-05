// Optional media layer: video and audio for the wall.
//
// Separate from :app-wall on purpose. A photo frame's core job is a calendar,
// and shipping a video decoder in the module every build links against would
// make every wall pay for a feature most of them never turn on. The app depends
// on this module, but the *feature* stays behind a switch and a capability
// check, so a panel without a hardware decoder never loads it and a household
// that wants a photo frame never sees it.
//
// This is the open counterpart to the Pro seam: Pro is closed and optional by
// coordinate; media is open and optional by module. Both keep one rule — the
// app must build, run and be complete without them.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.monthbird.app.media"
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
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation("junit:junit:4.13.2")
}
