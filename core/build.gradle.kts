// Pure JVM shared layer: time/event model (device-calendar-core semantics),
// ICS parsing/expansion, and the LAN shadow-message contract. Consumed by
// both :app-wall (pad) and :app-control (phone). No Android dependencies.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Device identity, sealed requests and signatures for pairing/E2E.
    implementation("com.google.crypto.tink:tink-android:1.24.0")

    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

tasks.withType<Test> {
    useJUnit()
}

// Keep the module in the same JVM convention as the Android builds.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        freeCompilerArgs.add("-Xjvm-default=all")
    }
}
