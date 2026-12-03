// Hub data layer: the models and persistence the hub owns, independent of any
// UI. A Kotlin Multiplatform module with two JVM targets so one source set
// serves both hosts:
//
//   androidTarget -> the wall app (framework SQLite driver)
//   jvm           -> a headless host on a NAS or an always-on box (bundled driver)
//
// The module must be KMP rather than plain JVM: a plain JVM module would drag
// room-runtime-jvm alongside app-wall's room-runtime-android, and the duplicate
// classes fail the build. Declaring both targets lets Gradle pick the variant
// each consumer needs from the same source.
//
// Never depend on room-ktx here — it publishes no JVM variant; coroutine
// support already ships in room-runtime.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.library")
    id("com.google.devtools.ksp")
}

kotlin {
    jvmToolchain(17)

    androidTarget()

    jvm()

    sourceSets {
        // JVM-only shared source set: the LAN routes and the JSON they speak.
        // They cannot live in commonMain because org.json is a JVM API, and
        // they must not live in app-wall because a headless host serves the
        // same routes. jvmCommonMain is the intersection of the two hosts.
        val jvmCommonMain by creating {
            dependsOn(commonMain.get())
            dependencies {
                api(project(":core"))
                // Generated wire types: the same class serialises on the hub and
                // parses on the controller, so field drift is a compile error.
                api(project(":contract"))
                api("androidx.room:room-runtime:2.7.2")
                implementation("org.json:json:20240303")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            }
        }

        val androidMain by getting { dependsOn(jvmCommonMain) }

        val commonMain by getting {
            dependencies {
                api(project(":core"))
                api(project(":contract"))
                // api, not implementation: HubDatabase extends RoomDatabase, a
                // type the consuming app must be able to see.
                api("androidx.room:room-runtime:2.7.2")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
                implementation("org.json:json:20240303")
            }
        }
        val commonTest by getting {
            dependencies {
                implementation(kotlin("test"))
            }
        }
        val jvmMain by getting {
            dependsOn(jvmCommonMain)
            dependencies {
                // Bundled SQLite for the desktop JVM host: does not rely on the
                // host's libsqlite. Ships linux_x64, linux_arm64, osx_x64,
                // osx_arm64, windows_x64 only — no 32-bit x86, no 32-bit ARM, no
                // MIPS. That is a limit on *JVM hosts*, not on Android: Android
                // uses sqlite-framework (the system libsqlite.so) and has no
                // native library in the APK at all, so 32-bit Android devices
                // run the hub fine (measured on RK3326 / armeabi-v7a).
                implementation("androidx.sqlite:sqlite-bundled:2.5.1")
            }
        }
        val jvmTest by getting {
            dependencies {
                implementation("junit:junit:4.13.2")
                // JsonFormat reprojection: the JSON path is tested against the
                // schema rather than against a hand-written expectation.
                implementation("com.google.protobuf:protobuf-java-util:4.28.3")
            }
        }
    }
}

android {
    namespace = "com.monthbird.app.hub"
    compileSdk = 36
    defaultConfig { minSdk = 23 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    add("kspAndroid", "androidx.room:room-compiler:2.7.2")
    add("kspJvm", "androidx.room:room-compiler:2.7.2")
}

ksp {
    // Schema history is source: it is what makes future migrations reviewable.
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

/**
 * Runs the headless hub on this machine.
 *
 * This is the replacement for the old `testdata/serve_status.sh` fixture: a
 * hand-written status document could only ever describe the protocol, so it
 * drifted the moment a field changed. The real hub speaks the same schema the
 * app does, so a controller pointed at it exercises the actual code.
 *
 *   ./gradlew :hub:hubRun -PhubArgs="build/hub-data 8734"
 */
tasks.register<JavaExec>("hubRun") {
    group = "application"
    description = "Serve the LAN protocol without Android (default: build/hub-data 8734)"
    mainClass.set("com.monthbird.app.hub.host.HeadlessHub")
    val jvmMain = kotlin.jvm().compilations.getByName("main")
    classpath(jvmMain.output.allOutputs, jvmMain.runtimeDependencyFiles)
    args = (project.findProperty("hubArgs") as String?)
        ?.trim()?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }
        ?: emptyList()
}
