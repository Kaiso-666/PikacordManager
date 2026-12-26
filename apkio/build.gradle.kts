plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":axml"))
    implementation(libs.bcpkix_jdk18on)
    implementation(libs.bcprov_jdk18on)
    implementation(libs.apksig)
    testImplementation(libs.junit)
}

tasks.test {
    // CI points these at real Discord APKs; absent -> test is a no-op.
    listOf("apkio.base", "apkio.split", "apkio.outdir").forEach { key ->
        System.getProperty(key)?.let { systemProperty(key, it) }
    }
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
    }
}
