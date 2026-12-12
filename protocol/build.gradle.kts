// Dongle protocol layer (Carlinkit CPC200). Pure Kotlin/JVM: runs in unit tests without a device.
// Phone-platform specifics (Android Auto now, CarPlay later) stay out of this module's core.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin { jvmToolchain(17) }

dependencies {
    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }
