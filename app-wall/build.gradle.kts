plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.monthbirdapp.monthbird"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.monthbirdapp.monthbird"
        minSdk = 23
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // java.time on minSdk 23
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    implementation(platform("androidx.compose:compose-bom:2025.06.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.customview:customview:1.1.0")
    // Per-app locales (AppCompatDelegate.setApplicationLocales) below API 33
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("androidx.work:work-runtime-ktx:2.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation(project(":core"))

    // LAN control surface: minimal embedded HTTP server (pad side)
    implementation("org.nanohttpd:nanohttpd:2.3.1")

    // Pairing: QR shown on the wall unit, scanned by the controller
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")

    testImplementation("junit:junit:4.13.2")
}

// Feature catalog guard: docs/features.json must match the code
// (paths, string resources, protocol keys). Run: gradlew verifyFeatures
tasks.register<Exec>("verifyFeatures") {
    group = "verification"
    description = "Checks docs/features.json against the codebase"
    workingDir = rootDir
    commandLine("python", "-I", "tools/verify_features.py")
}

// Regenerate the product manual + FeatureTiers.kt from the catalog.
tasks.register<Exec>("genManual") {
    group = "documentation"
    description = "Generates docs/MANUAL.*.md and FeatureTiers.kt from docs/features.json"
    workingDir = rootDir
    commandLine("python", "-I", "tools/gen_manual.py")
}
