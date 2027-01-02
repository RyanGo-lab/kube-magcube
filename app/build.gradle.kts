plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.kube.magcube"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.kube.magcube"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "1.5.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    val p0TestKeystore = file("p0test.keystore")
    signingConfigs {
        create("p0test") {
            storeFile = p0TestKeystore
            storePassword = System.getenv("KUBE_P0TEST_STORE_PASSWORD") ?: "p0test_preview_only"
            keyAlias = System.getenv("KUBE_P0TEST_KEY_ALIAS") ?: "p0test"
            keyPassword = System.getenv("KUBE_P0TEST_KEY_PASSWORD") ?: "p0test_preview_only"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("debug")
        }
        debug {
            isMinifyEnabled = false
        }
        create("p0test") {
            initWith(getByName("release"))
            applicationIdSuffix = ".p0test"
            versionNameSuffix = "-p0test"
            matchingFallbacks += listOf("release", "debug")
            signingConfig = if (p0TestKeystore.exists()) {
                signingConfigs.getByName("p0test")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        noCompress += "tflite"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            it.testLogging {
                showStandardStreams = true
                events("passed", "skipped", "failed")
            }
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    // Jetpack Compose（轻量高定 UI，零第三方大库）
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")

    // Jetpack WindowManager（折叠屏与大屏适配）
    implementation("androidx.window:window:1.3.0")
    implementation("androidx.window:window-core:1.3.0")

    // Jetpack CameraX（轻量离线相机扫色，RGBA_8888 + COMPATIBLE）
    val cameraxVersion = "1.4.1"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")

    // 端侧 TFLite 魔方检测引擎（CPU + XNNPACK 4 线程，100% 离线）
    implementation("org.tensorflow:tensorflow-lite:2.16.1")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
