// The wire contract, compiled into Java classes.
//
// The .proto files under contract/ are a verbatim copy of the published
// DeviceCalendarCore contract (MIT, see NOTICE). They are vendored rather than
// fetched because the app must build from a clean clone with no network beyond
// Maven Central.
//
// This module exists so the hub and the app share one generated type for every
// message: the server serialises `OccurrencePage`, the controller parses the
// same class, and a field rename is a compile error on both sides instead of a
// silently missing key at runtime.
//
// A plain JVM module, like :core: generated protobuf classes are ordinary Java
// with no Android dependency, so both the Android app and the JVM host can
// consume the same jar.
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("com.google.protobuf")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    // protobuf-javalite has no JsonFormat; the JSON projection is part of the
    // contract, so the full runtime is required. api, not implementation: a
    // consumer handling a generated message needs the base classes too.
    api("com.google.protobuf:protobuf-java:4.28.3")
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.google.protobuf:protobuf-java-util:4.28.3")
}

protobuf {
    protoc {
        // Resolved from Maven Central, so the build needs no protoc on PATH.
        artifact = "com.google.protobuf:protoc:4.28.3"
    }
    // Do not embed the .proto descriptors in the output. They are only needed
    // for reflection and dynamic messages, which this app never does, and they
    // cost ~37 KB of APK.
    generateProtoTasks {
        all().forEach { task -> task.generateDescriptorSet = false }
    }
}

// The vendored files import each other as "contract/v0/device_calendar_core
// .proto" — the published layout — so the proto root must contain a contract/
// directory. It lives at contract/proto/ rather than the repo root: pointing a
// Gradle input at the repo root makes the task hash .gradle/ and build/ as well,
// which fails and is absurd.
sourceSets["main"].proto.srcDir("proto")

tasks.withType<Test> { useJUnit() }
