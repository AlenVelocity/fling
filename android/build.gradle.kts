// Plugin versions for the whole project. The app module applies them.
//
// The Android Gradle Plugin (AGP) 9 compiles Kotlin by itself, so there is no
// separate "kotlin-android" plugin. The Compose compiler plugin is still its
// own plugin, and its version is the Kotlin version.

plugins {
    id("com.android.application") version "9.5.1" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}
