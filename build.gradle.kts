plugins {
    id("com.android.application") version "8.10.1"
    id("org.jetbrains.kotlin.android") version "2.1.20"
}

android {
    namespace = "dev.freedive"
    compileSdk = 36

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    flavorDimensions += "interaction"
    productFlavors {
        create("typed") { dimension = "interaction" }
        create("assistant") {
            dimension = "interaction"
            minSdk = 31
            applicationIdSuffix = ".assistant"
        }
        create("control") {
            dimension = "interaction"
            minSdk = 31
            applicationIdSuffix = ".control"
        }
    }

    sourceSets {
        getByName("control") {
            java.srcDir("src/assistant/kotlin")
            res.srcDir("src/assistant/res")
        }
        getByName("testControl").java.srcDir("src/testAssistant/kotlin")
        getByName("androidTestTyped").assets.srcDir("src/test/resources")
    }

    buildFeatures { buildConfig = true }

    // Ship both interface languages together.
    bundle {
        language { enableSplit = false }
    }

    defaultConfig {
        applicationId = "dev.freedive"
        minSdk = 26
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = providers.gradleProperty("freediveVersionCode").get().toInt()
        versionName = providers.gradleProperty("freediveVersionName").get()
    }

    buildTypes {
        release {
            // Keep source archives and Git checkouts reproducible.
            vcsInfo.include = false
        }
        debug {
            versionNameSuffix = "-dev"
            enableUnitTestCoverage = true
        }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    "controlImplementation"("androidx.camera:camera-camera2:1.5.3")
    "controlImplementation"("androidx.camera:camera-lifecycle:1.5.3")
    "controlImplementation"("androidx.camera:camera-mlkit-vision:1.5.3")
    "controlImplementation"("androidx.camera:camera-view:1.5.3")
    "controlImplementation"("com.google.android.gms:play-services-mlkit-text-recognition:19.0.2")
    "controlImplementation"("com.google.android.gms:play-services-mlkit-text-recognition-chinese:16.0.2")
    "controlImplementation"("com.google.mlkit:genai-prompt:1.0.0")
    "controlImplementation"("com.squareup.okhttp3:okhttp:5.3.2")
    "controlImplementation"("io.github.webrtc-sdk:android:150.7871.10")
    testImplementation("junit:junit:4.13.2")
    "testControlImplementation"("org.robolectric:robolectric:4.18.1")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.4.1")
}
