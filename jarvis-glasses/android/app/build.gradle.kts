plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val dailyTrial = providers.gradleProperty("jarvisDaily").orNull == "true"
val visionTrial = providers.gradleProperty("jarvisVision").orNull == "true"

android {
    namespace = "com.jarvis.glasses"
    compileSdk = 35

    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        applicationId = "com.jarvis.glasses"
        minSdk = 29
        targetSdk = 35
        versionCode = if (dailyTrial) 12 else 7
        versionName = if (dailyTrial) "0.6.4" else "0.4.0"
        manifestPlaceholders["appLabel"] = "@string/app_name"
    }

    // Optional personal signing key for the Full build, from environment variables only (never from Git), so new
    // versions install as updates instead of needing an uninstall. Without it the Full build is debug-signed.
    val personalKey = System.getenv("JARVIS_KEYSTORE")?.takeIf { file(it).exists() }
    signingConfigs {
        if (personalKey != null) create("personal") {
            storeFile = file(personalKey)
            storePassword = System.getenv("JARVIS_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("JARVIS_KEY_ALIAS") ?: "jarvis"
            keyPassword = System.getenv("JARVIS_KEY_PASSWORD") ?: System.getenv("JARVIS_KEYSTORE_PASSWORD")
        }
    }

    buildTypes {
        // Full personal build for ADB installation: keeps the NotificationListenerService (only the apps the user
        // selects are read; sensitive content is filtered; replies need confirmation). Installs beside the Test
        // build and the original app, with its own data and pairing.
        create("full") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".full"
            versionNameSuffix = "-full"
            manifestPlaceholders["appLabel"] = "JARVIS Full"
            matchingFallbacks += listOf("debug")
            if (personalKey != null) signingConfig = signingConfigs.getByName("personal")
        }
        // Separate test APK: installs beside the known-working app (different application ID, label and data),
        // so testing never overwrites or unpairs it. Debug-signed like the debug build.
        create("staging") {
            initWith(getByName("debug"))
            manifestPlaceholders["trialIcon"] = if (dailyTrial) "@drawable/daily_eye" else "@drawable/vision_eye"
            if (dailyTrial) {
                isDebuggable = false
                signingConfig = signingConfigs.getByName(if (personalKey != null) "personal" else "debug")
            }
            applicationIdSuffix = if (dailyTrial) ".daily" else if (visionTrial) ".vision" else ".test"
            versionNameSuffix = if (dailyTrial) "-daily" else if (visionTrial) "-vision" else "-test"
            manifestPlaceholders["appLabel"] = if (dailyTrial) "JARVIS Daily" else if (visionTrial) "JARVIS Vision" else "JARVIS Test"
            matchingFallbacks += listOf("debug")
        }
        release {
            isMinifyEnabled = false
            // No release signing config is stored in Git. Sign locally (see android/README.md).
        }
    }
    // One synthetic marker fixture for the JVM and device checks.
    sourceSets.getByName("androidTest").assets.srcDir("src/test/resources")
    if (dailyTrial) sourceSets.getByName("staging").manifest.srcFile("src/daily/AndroidManifest.xml")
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

    // Device checks (emulator or phone): never part of an installed APK.
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
