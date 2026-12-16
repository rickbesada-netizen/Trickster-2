import groovy.json.JsonSlurper

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// One source of truth: the same cloud settings the Windows app uses.
val cloud = JsonSlurper().parse(file("../../gui/cloud_config.json")) as Map<*, *>
val buildNumber = (System.getenv("BUILD_NUMBER") ?: "1").toInt()

android {
    namespace = "com.trickster.mobile"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.trickster.mobile"
        minSdk = 26
        targetSdk = 34
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
        ndk { abiFilters += listOf("arm64-v8a") }   // 64-bit phones only (keeps the app smaller)
        buildConfigField("String", "SUPABASE_URL", "\"${cloud["supabase_url"]}\"")
        buildConfigField("String", "SUPABASE_KEY", "\"${cloud["supabase_anon_key"]}\"")
    }

    signingConfigs {
        create("trickster") {
            // A fixed key, so every new build installs over the old one (your data stays).
            storeFile = file("../trickster-android.keystore")
            storePassword = "trickster"
            keyAlias = "trickster"
            keyPassword = "trickster"
        }
    }

    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("trickster") }
        getByName("release") {
            signingConfig = signingConfigs.getByName("trickster")
            isMinifyEnabled = false
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.webkit:webkit:1.11.0")   // proxy control for the Chromium trial
    implementation("org.mozilla.geckoview:geckoview-omni:[129.0,133.0)")   // Firefox's real browser engine
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
