import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.IOException
import java.net.URI
import java.security.MessageDigest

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
        versionName = "0.2.44"
        // Leaves out the speech engine's code for old 32-bit phones.
        ndk { abiFilters += "arm64-v8a" }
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
        debug {
            // For the pretend phone that the build check runs.
            ndk { abiFilters += "x86_64" }
        }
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

    packaging {
        jniLibs {
            // Squeezes the speech engine inside the APK, which makes updates a smaller download.
            useLegacyPackaging = true
            // Ways to use it from other languages, which VibeCheck doesn't need.
            excludes += setOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
        }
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

// ---------- The speech engine for voice commands ----------
//
// sherpa-onnx (https://github.com/k2-fsa/sherpa-onnx, Apache 2.0) isn't in the usual library
// stores, so the build downloads it and its English model from the project's own releases. Each
// file has to match the fingerprint written here, so a file that was swapped can't get in.

/** Downloads one file and checks its fingerprint. */
abstract class Download : DefaultTask() {
    @get:Input abstract val url: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:OutputFile abstract val file: RegularFileProperty

    @TaskAction fun download() {
        val out = file.get().asFile
        var lastProblem: Exception? = null
        repeat(3) {
            try {
                URI(url.get()).toURL().openStream().use { from -> out.outputStream().use { from.copyTo(it) } }
                val digest = MessageDigest.getInstance("SHA-256")
                out.inputStream().use { from ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val read = from.read(buffer)
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                    }
                }
                val found = digest.digest().joinToString("") { "%02x".format(it) }
                if (found == sha256.get()) return
                out.delete()
                throw GradleException("${url.get()} has the fingerprint $found, not ${sha256.get()}")
            } catch (e: IOException) {
                lastProblem = e
            }
        }
        throw GradleException("Couldn't download ${url.get()}", lastProblem)
    }
}

/** Takes the four files the app needs out of the model's archive. */
abstract class UnpackVoiceModel : DefaultTask() {
    @get:InputFile abstract val archive: RegularFileProperty
    @get:OutputDirectory abstract val assets: DirectoryProperty
    @get:Inject abstract val archives: ArchiveOperations
    @get:Inject abstract val files: FileSystemOperations

    @TaskAction fun unpack() {
        val names = mapOf(
            "encoder-epoch-99-avg-1.int8.onnx" to "encoder.onnx",
            "decoder-epoch-99-avg-1.onnx" to "decoder.onnx",
            "joiner-epoch-99-avg-1.int8.onnx" to "joiner.onnx",
            "tokens.txt" to "tokens.txt",
        )
        files.sync {
            from(archives.tarTree(archives.bzip2(archive.get().asFile))) {
                include { it.isDirectory || it.name in names }
                eachFile { path = "voice/${names.getValue(name)}" }
            }
            includeEmptyDirs = false
            into(assets)
        }
        check(names.values.all { assets.file("voice/$it").get().asFile.exists() }) { "The voice model's archive is missing files" }
    }
}

val sherpaReleases = "https://github.com/k2-fsa/sherpa-onnx/releases/download"
val downloadSpeechEngine = tasks.register<Download>("downloadSpeechEngine") {
    url = "$sherpaReleases/v2.0.4/sherpa-onnx-2.0.4.aar"
    sha256 = "1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc"
    file = layout.buildDirectory.file("speech/sherpa-onnx-2.0.4.aar")
}
val downloadVoiceModel = tasks.register<Download>("downloadVoiceModel") {
    url = "$sherpaReleases/asr-models/sherpa-onnx-zipformer-small-en-2023-06-26.tar.bz2"
    sha256 = "c8bff1091c26c49731cddbcd60ef18061142ea11523df1b73bf1b14451b9c15e"
    file = layout.buildDirectory.file("speech/zipformer-small-en.tar.bz2")
}
val unpackVoiceModel = tasks.register<UnpackVoiceModel>("unpackVoiceModel") {
    archive = downloadVoiceModel.flatMap { it.file }
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(unpackVoiceModel, UnpackVoiceModel::assets)
}

dependencies {
    // Voice commands: the speech engine, downloaded above.
    implementation(files(downloadSpeechEngine.flatMap { it.file }))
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
