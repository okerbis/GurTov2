plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.jarvis.glasses"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.jarvis.glasses"
        minSdk = 29
        targetSdk = 35
        versionCode = 3
        versionName = "0.2.1"
        manifestPlaceholders["appLabel"] = "@string/app_name"
    }

    buildTypes {
        // Separate test APK: installs beside the known-working app (different application ID, label and data),
        // so testing never overwrites or unpairs it. Debug-signed like the debug build.
        create("staging") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".test"
            versionNameSuffix = "-test"
            manifestPlaceholders["appLabel"] = "JARVIS Test"
            matchingFallbacks += listOf("debug")
        }
        release {
            isMinifyEnabled = false
            // No release signing config is stored in Git. Sign locally (see android/README.md).
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    buildFeatures {
        buildConfig = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.window:window:1.3.0")
    implementation("androidx.window:window-java:1.3.0")

    testImplementation("junit:junit:4.13.2")
    // android.jar stubs org.json in local unit tests; use the real implementation there.
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
}
