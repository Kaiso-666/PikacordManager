plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation(libs.junit)
}

tasks.test {
    // Lets CI point the editor at a real AndroidManifest.xml extracted from Discord's APK.
    listOf("axml.fixture", "axml.out").forEach { key ->
        System.getProperty(key)?.let { systemProperty(key, it) }
    }
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
    }
}
