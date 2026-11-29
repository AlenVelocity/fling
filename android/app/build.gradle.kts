import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The key a released APK is signed with lives outside this repository. Its
// place and passwords are read from Gradle properties, which belong in
// ~/.gradle/gradle.properties and never in a file that is committed:
//
//   fling.keystore=C:/Users/you/.fling/fling-release.jks
//   fling.keystorePassword=...
//   fling.keyAlias=fling
//   fling.keyPassword=...
//
// Android only installs an update over an app signed with the same key, so
// whoever publishes releases has to keep that file.
val releaseKeystore: String? = providers.gradleProperty("fling.keystore").orNull

android {
    namespace = "dev.fling.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.fling.app"
        // Android 13. Fling relies on per-app share targets, predictable
        // haptics and the modern network service discovery from that release.
        minSdk = 33
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = providers.gradleProperty("fling.keystorePassword").orNull
                keyAlias = providers.gradleProperty("fling.keyAlias").orNull ?: "fling"
                keyPassword = providers.gradleProperty("fling.keyPassword").orNull
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Without a release key (see the top of this file) the debug key
            // signs it, so `assembleRelease` still gives an APK you can
            // install on your own phone.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

dependencies {
    // These are the newest versions built for Android 16 (API 36), which is
    // what compileSdk above is set to. Later versions refuse to build until
    // the Android 17 platform is installed and compileSdk is raised to 37.

    // The BOM pins every Compose library to versions that work together.
    implementation(platform("androidx.compose:compose-bom:2026.03.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")

    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.core:core-ktx:1.17.0")

    // WebSocket client.
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation("junit:junit:4.13.2")
    // The real org.json, which Android only provides on a device.
    testImplementation("org.json:json:20250517")
}
