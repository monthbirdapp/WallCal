// Public interface layer between the open app and the closed Pro module.
// Keep this module tiny and dependency-free: it is the contract, not the code.
plugins {
    id("org.jetbrains.kotlin.jvm")
    `maven-publish`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(17)
}

// Published so the private Pro module can compile against the contract without
// depending on this repo's source tree (no composite-build cycle).
group = "com.monthbird"
version = "0.1.0"

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            artifactId = "pro-api"
        }
    }
}
