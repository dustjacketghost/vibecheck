package app.vibecheck.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import app.vibecheck.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** A newer VibeCheck published as a GitHub release. */
data class UpdateInfo(
    val build: Int,
    val title: String,
    val notes: String,
    val apkUrl: String,
    /** From GitHub's asset digest. The download must match it. */
    val sha256: String?,
)

/**
 * Checks GitHub for a newer release, downloads its APK, checks it, and hands it to Android's
 * installer. Android always asks the user to confirm, and only accepts the update if it's
 * signed with the same key as the installed app.
 */
object Updater {
    private const val REPO = "dustjacketghost/vibecheck"
    private const val DOWNLOAD_PREFIX = "https://github.com/$REPO/releases/download/"

    /** This build's number. GitHub builds use the Actions run number; local builds are 1. */
    val currentBuild: Int get() = BuildConfig.VERSION_CODE
    val currentVersion: String get() = "${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})"

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Returns the latest release if it's newer than this build, otherwise null. */
    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("https://api.github.com/repos/$REPO/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .build()
        val text = http.newCall(request).execute().use { r ->
            if (r.code == 404) return@withContext null // No releases yet
            if (!r.isSuccessful) throw IllegalStateException("GitHub said ${r.code} when checking for updates.")
            r.body?.string().orEmpty()
        }
        val json = JSONObject(text)
        // Tags look like v0.1.0-12, where 12 is the build number.
        val build = Regex("""-(\d+)$""").find(json.optString("tag_name"))?.groupValues?.get(1)?.toIntOrNull()
            ?: return@withContext null
        if (build <= currentBuild) return@withContext null

        val assets = json.optJSONArray("assets") ?: return@withContext null
        val apk = (0 until assets.length())
            .mapNotNull { assets.optJSONObject(it) }
            .firstOrNull { it.optString("name").endsWith(".apk", ignoreCase = true) }
            ?: return@withContext null
        val url = apk.optString("browser_download_url")
        // Only ever install files from this app's own GitHub releases.
        if (!url.startsWith(DOWNLOAD_PREFIX)) return@withContext null
        val sha256 = Regex("""^sha256:([0-9a-fA-F]{64})$""").find(apk.optString("digest").trim())
            ?.groupValues?.get(1)?.lowercase()

        UpdateInfo(
            build = build,
            title = json.optString("name").ifBlank { "Build $build" },
            notes = json.optString("body").take(1_500),
            apkUrl = url,
            sha256 = sha256,
        )
    }

    /** Downloads the update into the app's cache, reporting progress from 0 to 1. */
    suspend fun download(context: Context, update: UpdateInfo, onProgress: (Float) -> Unit): File =
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() } // Only keep the one being downloaded.
            val file = File(dir, "VibeCheck-${update.build}.apk")
            val digest = MessageDigest.getInstance("SHA-256")
            http.newCall(Request.Builder().url(update.apkUrl).build()).execute().use { r ->
                if (!r.isSuccessful) throw IllegalStateException("The download failed (${r.code}).")
                val body = r.body ?: throw IllegalStateException("The download was empty.")
                val total = body.contentLength()
                var done = 0L
                body.byteStream().use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            done += read
                            if (total > 0) onProgress(done.toFloat() / total)
                        }
                    }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (update.sha256 != null && actual != update.sha256) {
                file.delete()
                throw IllegalStateException("The download didn't match GitHub's fingerprint, so it wasn't installed.")
            }
            file
        }

    /** Hands the APK to Android's installer, which asks the user to confirm. */
    suspend fun install(context: Context, apk: File) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("base.apk", 0, apk.length()).use { output ->
                    input.copyTo(output)
                    session.fsync(output)
                }
            }
            val callback = PendingIntent.getBroadcast(
                context,
                sessionId,
                Intent(context, InstallReceiver::class.java),
                // The installer adds its result to this intent, so it has to be mutable.
                PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0),
            )
            session.commit(callback.intentSender)
        }
    }
}
