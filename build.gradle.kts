plugins {
    id("com.android.application") version "9.5.3" apply false
    // Also sets the Kotlin version, because the Android Gradle plugin now has Kotlin built in.
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
    // Writes the database code for Room (History) while the app builds.
    id("com.google.devtools.ksp") version "2.3.16" apply false
}
