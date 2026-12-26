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
    // Fixture paths arrive via -D and the outputs live in runner temp: never cache/reuse results.
    outputs.upToDateWhen { false }
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
    }
}
