package app.vibecheck.data

import android.content.Context
import app.vibecheck.spotify.PlaylistEntry
import app.vibecheck.spotify.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Keeps each playlist's songs on the phone, so a long playlist doesn't have to be loaded
 * from Spotify every time. Each saved copy carries the playlist's snapshot id, Spotify's
 * version tag that changes whenever the playlist does. A copy is only used while that
 * tag still matches, so a changed playlist is always loaded fresh.
 */
class PlaylistCache(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "playlist-cache")

    /** The saved songs for [playlistId], or null if there's no saved copy for [snapshotId]. */
    suspend fun load(playlistId: String, snapshotId: String): List<PlaylistEntry>? = withContext(Dispatchers.IO) {
        val file = fileFor(playlistId)
        if (!file.exists()) return@withContext null
        try {
            val json = JSONObject(file.readText())
            if (json.optInt("format") != FORMAT || json.optString("snapshot") != snapshotId) return@withContext null
            val items = json.getJSONArray("entries")
            (0 until items.length()).map { fromJson(items.getJSONObject(it)) }
        } catch (e: Exception) {
            DebugLog.e("Saved songs couldn't be read; loading from Spotify", e)
            file.delete()
            null
        }
    }

    suspend fun save(playlistId: String, snapshotId: String, entries: List<PlaylistEntry>) = withContext(Dispatchers.IO) {
        try {
            dir.mkdirs()
            val json = JSONObject()
                .put("format", FORMAT)
                .put("snapshot", snapshotId)
                .put("entries", JSONArray().apply { entries.forEach { put(toJson(it)) } })
            // Write to a temporary file first, so a half-written file never replaces a good one.
            val tmp = File(dir, "$playlistId.tmp")
            tmp.writeText(json.toString())
            if (!tmp.renameTo(fileFor(playlistId))) tmp.delete()
        } catch (e: Exception) {
            DebugLog.e("Couldn't save songs for next time", e)
            fileFor(playlistId).delete()
        }
    }

    fun has(playlistId: String): Boolean = fileFor(playlistId).exists()

    fun delete(playlistId: String) {
        fileFor(playlistId).delete()
    }

    fun clearAll() {
        dir.deleteRecursively()
    }

    private fun fileFor(playlistId: String) = File(dir, "${playlistId.filter { it.isLetterOrDigit() }}.json")

    private fun toJson(e: PlaylistEntry) = JSONObject()
        .put("id", e.track.id)
        .put("uri", e.track.uri)
        .put("name", e.track.name)
        .put("artists", e.track.artists)
        .put("durationMs", e.track.durationMs)
        .put("image", e.track.imageUrl ?: "")
        .put("position", e.position)
        .put("addedAt", e.addedAt)
        .put("album", e.album)
        .put("releaseDate", e.releaseDate)

    private fun fromJson(o: JSONObject) = PlaylistEntry(
        track = Track(
            id = o.getString("id"),
            uri = o.getString("uri"),
            name = o.optString("name"),
            artists = o.optString("artists"),
            durationMs = o.optLong("durationMs"),
            imageUrl = o.optString("image").ifEmpty { null },
        ),
        position = o.getInt("position"),
        addedAt = o.optString("addedAt"),
        album = o.optString("album"),
        releaseDate = o.optString("releaseDate"),
    )

    private companion object {
        /** Bump when the saved format changes, so old copies are ignored. */
        const val FORMAT = 1
    }
}
