import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
}

// Release signing lives outside the source tree. Without it, the release build is left unsigned.
val signingFile = file(System.getProperty("user.home") + "/.moonrake-signing/signing.properties")
val signing = Properties().apply { if (signingFile.exists()) signingFile.inputStream().use { load(it) } }

// The address offered on the first start of a release build. Everyone has a different one, so it comes from local.properties,
// which is not part of the source: moonrake.address=192.168.1.20
val localFile = rootProject.file("local.properties")
val suggestedAddress = Properties().apply { if (localFile.exists()) localFile.inputStream().use { load(it) } }
    .getProperty("moonrake.address", "").filter { it.isLetterOrDigit() || it in ".:-[]" }
// Likewise the Moonrake relay beside Obico, if there is one: moonrake.obico=192.168.1.30:3335
val suggestedObico = Properties().apply { if (localFile.exists()) localFile.inputStream().use { load(it) } }
    .getProperty("moonrake.obico", "").filter { it.isLetterOrDigit() || it in ".:-[]" }

android {
    namespace = "app.moonrake"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "app.moonrake"
        minSdk = 31
        targetSdk = 37
        versionCode = 6
        versionName = "1.1.0"
    }

    signingConfigs {
        if (signing.isNotEmpty()) {
            create("release") {
                storeFile = file(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
            buildConfigField("String", "SUGGESTED_ADDRESS", "\"$suggestedAddress\"")
            buildConfigField("String", "SUGGESTED_OBICO", "\"$suggestedObico\"")
        }
        debug {
            applicationIdSuffix = ".debug"
            buildConfigField("String", "SUGGESTED_ADDRESS", "\"\"")
            buildConfigField("String", "SUGGESTED_OBICO", "\"\"")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // The app speaks English only, so the libraries' other languages would just mix in.
    androidResources { localeFilters += "en" }
    // Play-only metadata, encrypted for Google. Not wanted in a FOSS build.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    packaging { resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/*.version", "DebugProbesKt.bin", "kotlin-tooling-metadata.json") }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "1000m"
                it.jvmArgs("-XX:+UseSerialGC")
                it.systemProperty("robolectric.graphicsMode", "NATIVE")
                // Screenshots are for people to look at. They are written on every run and not compared.
                it.systemProperty("roborazzi.test.record", "true")
                it.testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
            }
        }
    }
    lint {
        abortOnError = true
        warningsAsErrors = false
        checkDependencies = true
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)
    implementation(libs.androidx.lifecycle.compose)
    implementation(libs.coroutines.android)

    debugImplementation(libs.compose.ui.test.manifest)
    testImplementation(project(":mock"))
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.junit)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    // Runs the drawing code of the G-code view on a software OpenGL ES, where the machine has one.
    testImplementation(libs.jna)
}
