// Public interface layer between the open app and the closed Pro module.
// Keep this module tiny and dependency-free: it is the contract, not the code.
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
