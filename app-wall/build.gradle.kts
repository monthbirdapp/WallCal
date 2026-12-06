import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Closed Pro code is optional: present only when the private source tree is
// wired in (local dev via MONTHBIRD_PRO_DIR, release CI via checkout) or when
// -PwithPro=true points at a published com.monthbird:pro artifact.
val proEnabled = System.getenv("MONTHBIRD_PRO_DIR") != null ||
    providers.gradleProperty("withPro").orNull == "true"
val proVersion = providers.gradleProperty("proVersion").orNull ?: "0.0.0"

// Release signing is optional locally: config/keystore.properties is gitignored.
// CI writes the same file from secrets. Without it, release tasks stay unsigned.
val keystoreProps = Properties().also { props ->
    val f = rootProject.file("config/keystore.properties")
    if (f.exists()) f.inputStream().use { stream -> props.load(stream) }
}
val hasKeystore = !keystoreProps.getProperty("storeFile").isNullOrBlank()

android {
    namespace = "com.monthbird.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.monthbird.app"
        minSdk = 23
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    flavorDimensions += "channel"
    productFlavors {
        // Fully open build: no Billing, no closed artifact, ever.
        create("foss") { dimension = "channel" }
        // Store build: may include com.monthbird:pro when proEnabled.
        create("play") { dimension = "channel" }
    }

    signingConfigs {
        if (hasKeystore) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    packaging {
        resources {
            // .proto sources are build-time inputs. The compiled classes do not
            // need them (no reflection, no dynamic messages), and shipping them
            // costs ~37 KB of APK for nothing a user can use.
            excludes += "**/*.proto"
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
        buildConfig = true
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
    // Local event store lives in :hub; the app only supplies the driver.
    implementation("androidx.work:work-runtime-ktx:2.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation(project(":core"))
    implementation(project(":skin-clay"))
    implementation(project(":hub"))
    implementation(project(":contract"))
    // Optional open media layer (video in the screensaver). A module rather than
    // code in the app so the feature can be packed and dropped as a unit; the
    // app compiles and runs unchanged when its switch is off.
    implementation(project(":media"))
    // Optional open voice layer (spoken morning briefing). Same rule as :media:
    // the app builds and runs without it, and the feature is behind a switch.
    implementation(project(":voice"))
    // Stable seam between the open app and the closed Pro module.
    implementation(project(":pro-api"))

    // LAN control surface: minimal embedded HTTP server (pad side)
    implementation("org.nanohttpd:nanohttpd:2.3.1")

    // Pairing: QR shown on the wall unit, scanned by the controller
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")

    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("junit:junit:4.13.2")
    // Instrumentation tests decode pages with the generated wire types, the
    // same classes the controller uses.
    androidTestImplementation(project(":contract"))

    // Only the store channel can ever see the closed artifact, and only when
    // the private build is actually wired in.
    if (proEnabled) {
        "playImplementation"("com.monthbird:pro:$proVersion")
    }
}

// The assistant briefs itself from the feature catalog. Copying the same file in
// as a generated asset keeps one source of truth: the assistant cannot claim a
// feature the product does not list, and removing a feature removes it from the
// brief. Generated under build/ rather than into src/main/assets so the copy is
// not a tracked file and not part of the source tree the purity check scans.
abstract class CopyFeaturesCatalog : DefaultTask() {
    @get:InputFile
    abstract val catalog: RegularFileProperty

    @get:OutputDirectory
    abstract val outDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val target = outDir.get().asFile
        target.mkdirs()
        catalog.get().asFile.copyTo(File(target, "features.json"), overwrite = true)
    }
}

val copyFeaturesAsset = tasks.register<CopyFeaturesCatalog>("copyFeaturesAsset") {
    catalog.set(rootProject.layout.projectDirectory.file("docs/features.json"))
    outDir.set(layout.buildDirectory.dir("generated/features/assets"))
}
androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(copyFeaturesAsset) { it.outDir }
    }
}

// Feature catalog guard: docs/features.json must match the code
// (paths, string resources, protocol keys). Run: gradlew verifyFeatures
tasks.register<Exec>("verifyFeatures") {
    group = "verification"
    description = "Checks docs/features.json against the codebase"
    workingDir = rootDir
    commandLine("python", "-I", "tools/verify_features.py")
}

// The vendored .proto must match the published contract when both repos are
// checked out, so the copy cannot drift in silence. Skips cleanly in a public
// clone, which has no sibling repository.
tasks.register<Exec>("verifyContract") {
    group = "verification"
    description = "Checks the vendored .proto against DeviceCalendarCore when present"
    workingDir = rootDir
    commandLine("python", "-I", "tools/check_vendored_contract.py")
}

// Regenerate the product manual + FeatureTiers.kt from the catalog.
tasks.register<Exec>("genManual") {
    group = "documentation"
    description = "Generates private manuals under ../docs/WallCal and FeatureTiers.kt"
    workingDir = rootDir
    commandLine("python", "-I", "tools/gen_manual.py")
}

// Mechanical guarantee that the open channel never pulls closed or LGPL code.
//
// The classpath has to be turned into a plain list of strings *before* the task
// runs. Touching `project` or a configuration from inside doLast() is what the
// configuration cache rejects, and it rejects by failing the build rather than
// warning.
//
// `afterEvaluate` because AGP creates the per-flavor classpath configurations
// only after the android block has been evaluated, so they cannot be named
// before that.
afterEvaluate {
    // A lazy provider, so the classpath is resolved when the task runs rather
    // than while the build is being configured (which would make every build
    // pay for it and defeat configuration-cache reuse).
    val modules: Provider<List<String>> =
        configurations.named("fossReleaseRuntimeClasspath").map { classpath ->
            classpath.incoming.resolutionResult.allComponents
                .mapNotNull { component ->
                    component.moduleVersion?.let { "${it.group}:${it.name}" }
                }
                .distinct()
                .sorted()
        }
    // A FileTree is a Gradle model object: capturing it is fine, whereas
    // calling project.fileTree() from inside the action is not.
    val smuggled = fileTree("src") {
        include("**/libeasytier*.so")
        include("**/com/easytier/**")
    }
    tasks.register("verifyFossPurity") {
        group = "verification"
        description = "Fails if the foss runtime classpath contains Pro, Billing or EasyTier code"
        inputs.property("fossRuntimeModules", modules)
        inputs.files(smuggled).withPathSensitivity(PathSensitivity.RELATIVE)
        doLast {
            val forbidden = modules.get().filter {
                // pro-api is the public contract and must stay on the foss
                // classpath; only the closed implementation is forbidden.
                (it == "com.monthbird:pro" || it.startsWith("com.monthbird:pro:")) ||
                    it.startsWith("com.android.billingclient") ||
                    it.contains("easytier", ignoreCase = true)
            }
            check(forbidden.isEmpty()) { "foss build pulled closed or LGPL code: $forbidden" }
            // EasyTier is LGPL-3.0 and lives only in the private Pro module; a
            // .so dropped into app sources would not show up on the classpath.
            check(smuggled.isEmpty) {
                "foss sources contain EasyTier (LGPL) artifacts: ${smuggled.files}"
            }
            println("foss purity OK: no Pro, Billing or EasyTier modules in the foss build")
        }
    }
}
