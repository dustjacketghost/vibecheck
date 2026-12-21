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
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** A newer VibeCheck published as a GitHub release. */
data class UpdateInfo(
    val build: Int,
    /** Such as 0.2.19. */
    val version: String,
    /** What's new since the installed version, one short line each. */
    val changes: List<String>,
    /** The download's size, or 0 if GitHub didn't say. */
    val bytes: Long,
    val apkUrl: String,
    /** From GitHub's asset digest. The download must match it. */
    val sha256: String?,
) {
    /** As text, to keep between openings of the app. */
    fun toSavedText(): String = JSONObject()
        .put("build", build)
        .put("version", version)
        .put("changes", org.json.JSONArray(changes))
        .put("bytes", bytes)
        .put("apkUrl", apkUrl)
        .put("sha256", sha256 ?: "")
        .toString()

    companion object {
        /** Reads [toSavedText]'s text back. Null if it can't be read, or it isn't newer than this build any more. */
        fun fromSavedText(text: String): UpdateInfo? = try {
            val json = JSONObject(text)
            val changes = json.getJSONArray("changes")
            UpdateInfo(
                build = json.getInt("build"),
                version = json.getString("version"),
                changes = (0 until changes.length()).map { changes.getString(it) },
                bytes = json.optLong("bytes"),
                apkUrl = json.getString("apkUrl"),
                sha256 = json.optString("sha256").ifEmpty { null },
            ).takeIf { it.build > Updater.currentBuild && Updater.isOwnDownload(it.apkUrl) }
        } catch (e: Exception) {
            null
        }
    }
}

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
    val versionName: String get() = BuildConfig.VERSION_NAME
    val currentVersion: String get() = "${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})"

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Returns the latest release if it's newer than this build, otherwise null. */
    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
        val json = JSONObject(fetch("releases/latest") ?: return@withContext null) // null: no releases yet
        val tag = json.optString("tag_name")
        val build = buildOf(tag) ?: return@withContext null
        if (build <= currentBuild) return@withContext null

        val assets = json.optJSONArray("assets") ?: return@withContext null
        val apk = (0 until assets.length())
            .mapNotNull { assets.optJSONObject(it) }
            .firstOrNull { it.optString("name").endsWith(".apk", ignoreCase = true) }
            ?: return@withContext null
        val url = apk.optString("browser_download_url")
        // Only ever install files from this app's own GitHub releases.
        if (!isOwnDownload(url)) return@withContext null
        val sha256 = Regex("""^sha256:([0-9a-fA-F]{64})$""").find(apk.optString("digest").trim())
            ?.groupValues?.get(1)?.lowercase()

        UpdateInfo(
            build = build,
            version = tag.removePrefix("v").substringBeforeLast('-'),
            changes = changesSinceThisBuild(json),
            bytes = apk.optLong("size"),
            apkUrl = url,
            sha256 = sha256,
        )
    }

    /** True if [url] is a file from this app's own GitHub releases. */
    fun isOwnDownload(url: String) = url.startsWith(DOWNLOAD_PREFIX)

    /** GitHub's answer for a path in this repository, or null if there's nothing there. */
    private fun fetch(path: String): String? {
        val request = Request.Builder()
            .url("https://api.github.com/repos/$REPO/$path")
            .header("Accept", "application/vnd.github+json")
            .build()
        return http.newCall(request).execute().use { r ->
            if (r.code == 404) return null
            if (!r.isSuccessful) throw IllegalStateException("GitHub said ${r.code} when checking for updates.")
            r.body?.string().orEmpty()
        }
    }

    /** Tags look like v0.1.0-12, where 12 is the build number. */
    private fun buildOf(tag: String): Int? = Regex("""-(\d+)$""").find(tag)?.groupValues?.get(1)?.toIntOrNull()

    /** What changed in every release newer than this build, newest first. Falls back to only the [latest] one. */
    private fun changesSinceThisBuild(latest: JSONObject): List<String> {
        val releases = try {
            val all = JSONArray(fetch("releases?per_page=30") ?: "[]")
            (0 until all.length()).mapNotNull { all.optJSONObject(it) }
                .filter { !it.optBoolean("draft") && !it.optBoolean("prerelease") }
                .mapNotNull { release -> buildOf(release.optString("tag_name"))?.let { it to release } }
                .filter { (build, _) -> build > currentBuild }
                .sortedByDescending { (build, _) -> build }
                .map { (_, release) -> release }
        } catch (e: Exception) {
            emptyList() // The list is a nicety. The update still works without it.
        }
        return releases.ifEmpty { listOf(latest) }.flatMap { readableChanges(it.optString("body")) }.distinct()
    }

    /**
     * GitHub writes notes as "* Title (0.2.19) by @name in https://...". This keeps only the titles.
     */
    private fun readableChanges(notes: String): List<String> = notes.lines()
        .map { it.trim() }
        .filter { it.startsWith("* ") && "made their first contribution" !in it }
        .map { line ->
            line.removePrefix("* ")
                .replace(Regex("""\s+by @\S+ in https://\S+$"""), "")
                .replace("[skip ci]", "")
                .replace(Regex("""\s*\(v?\d+(\.\d+)+\)"""), "")
                .trim()
        }
        .filter { it.isNotEmpty() }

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
