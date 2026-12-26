plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "app.pikacord.manager"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.pikacord.manager"
        minSdk = 28
        targetSdk = 34
        // Release workflow passes -PpikacordVersionName/-PpikacordVersionCode (from the tag + run number).
        versionName = (findProperty("pikacordVersionName") as String?) ?: "0.1.0"
        versionCode = (findProperty("pikacordVersionCode") as String?)?.toInt() ?: 1
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources {
            // BouncyCastle jars are JAR-signed and multi-release; drop the pieces that clash
            // or are useless on Android (D8 keeps the actual classes).
            excludes += setOf(
                "META-INF/BC2048KE.SF",
                "META-INF/BC2048KE.DSA",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/versions/11/OSGI-INF/MANIFEST.MF",
                "**/module-info.class",
            )
        }
    }
}

dependencies {
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.google.material)
    implementation(libs.kotlinx.coroutines.android)
    implementation(project(":apkio"))
    implementation(project(":axml"))
}
