import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

// GitHub Actions sets these from repository secrets (see README).
// If they're missing, the APK is signed with a throwaway debug key instead.
val releaseKeystore = System.getenv("VIBECHECK_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }

android {
    namespace = "app.vibecheck"
    // 37.1: the Android version the app is compiled against (not the one it asks phones to treat
    // it as, which is targetSdk below). The current Compose libraries need at least this.
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "app.vibecheck"
        minSdk = 26
        // Kept at 35 on purpose: raising it opts the app in to newer Android behaviour changes.
        targetSdk = 35
        // Each GitHub build gets a higher number, so new APKs install over old ones.
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionName = "0.2.46"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = System.getenv("VIBECHECK_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("VIBECHECK_KEY_ALIAS")
                keyPassword = System.getenv("VIBECHECK_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // The code shrinker (R8) leaves out code and pictures the app never uses, which makes
            // the APK smaller. Its rules are in proguard-rules.pro.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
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

    lint {
        // The build check runs lint as its own step, so it isn't run a second time while building.
        checkReleaseBuilds = false
    }

    testOptions {
        // The tests run on a computer, where Android itself is only a shell. This makes its
        // calls (such as writing to the system log) do nothing instead of failing.
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.20.0")
    // The media session behind VibeCheck's card in the notification shade's media controls
    implementation("androidx.media:media:1.8.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.browser:browser:1.10.0")
    // Album art. The second line is how Coil fetches pictures from the internet.
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.7.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    // History is saved in a small database on the phone, using Room.
    implementation("androidx.room3:room3-runtime:3.0.3")
    ksp("androidx.room3:room3-compiler:3.0.3")
    // Lets Room use the database built into Android.
    implementation("androidx.sqlite:sqlite-framework:2.7.1")

    // The automatic tests, which run sessions against a pretend Spotify (app/src/test).
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.5.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    // Android's own JSON reader is only a shell on a computer, so the tests bring a working one.
    testImplementation("org.json:json:20261213")

    // The tests that need a real Android, which run on the build check's pretend phone (app/src/androidTest).
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
