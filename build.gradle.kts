plugins {
    id("com.android.application") version "8.9.2"
    id("org.jetbrains.kotlin.android") version "2.1.20"
    jacoco
}

jacoco {
    toolVersion = "0.8.13"
}

// Coverage is informational: the reports show what the unit tests exercise,
// and no threshold fails the build.
tasks.withType<Test>().configureEach {
    extensions.configure<JacocoTaskExtension> {
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*")
    }
}

android {
    namespace = "dev.freedive"
    compileSdk = 35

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
        targetSdk = 35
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
        }
    }
}

kotlin {
    jvmToolchain(17)
}

// One coverage report per flavor, from that flavor's debug unit tests.
// Run, for example: ./gradlew jacocoTypedDebugCoverageReport
// The HTML report lands in build/reports/jacoco/<task name>/.
val coverageExcludes = listOf(
    "**/R.class", "**/R\$*.class", "**/BuildConfig.*", "**/Manifest*.*",
    "android/**/*.*"
)

androidComponents {
    onVariants { variant ->
        if (variant.buildType != "debug") return@onVariants
        val title = variant.name.replaceFirstChar { it.uppercase() }
        tasks.register<JacocoReport>("jacoco${title}CoverageReport") {
            group = "verification"
            description = "HTML and XML coverage for the ${variant.name} unit tests."
            dependsOn("test${title}UnitTest")
            reports {
                html.required.set(true)
                xml.required.set(true)
                csv.required.set(false)
            }
            sourceDirectories.setFrom(
                files("src/main/kotlin", "src/main/java", "src/assistant/kotlin", "src/control/kotlin")
            )
            classDirectories.setFrom(
                files(
                    fileTree(layout.buildDirectory.dir("intermediates/javac/${variant.name}/classes")) {
                        exclude(coverageExcludes)
                    },
                    fileTree(layout.buildDirectory.dir("tmp/kotlin-classes/${variant.name}")) {
                        exclude(coverageExcludes)
                    }
                )
            )
            executionData.setFrom(
                fileTree(layout.buildDirectory) {
                    include("outputs/unit_test_code_coverage/${variant.name}/test${title}UnitTest.exec")
                }
            )
        }
    }
}

dependencies {
    "controlImplementation"("com.google.mlkit:genai-prompt:1.0.0")
    "controlImplementation"("com.squareup.okhttp3:okhttp:5.3.2")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.4.1")
}
