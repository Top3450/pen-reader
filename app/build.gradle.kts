plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.top3450.penreader"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.top3450.penreader"
        minSdk = 24
        targetSdk = 34
        // เลข build จาก GitHub Actions: build ใหม่เลขมากกว่าเสมอ ติดตั้งทับได้
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = build
        versionName = "build-$build"
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // คีย์เดียวกันทุก build: ติดตั้งเวอร์ชันใหม่ทับของเก่าได้เลย
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    val camerax = "1.3.4"
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.1")
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("com.google.mlkit:digital-ink-recognition:18.1.0")
}
