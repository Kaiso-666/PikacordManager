plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":axml"))
    implementation(libs.bcpkix.jdk18on)
    implementation(libs.bcprov.jdk18on)
    implementation(libs.apksig)
    implementation(libs.dexlib2)
    testImplementation(libs.junit)
}

tasks.test {
    // CI points these at real Discord APKs; absent -> test is a no-op.
    listOf("apkio.base", "apkio.split", "apkio.outdir", "apkio.hbc", "apkio.partsdir").forEach { key ->
        System.getProperty(key)?.let { systemProperty(key, it) }
    }
    // Fixture paths arrive via -D and the outputs live in runner temp: never cache/reuse results.
    outputs.upToDateWhen { false }
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
    }
}
