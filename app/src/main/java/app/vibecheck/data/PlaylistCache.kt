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
 * tag still matches. When a playlist has only grown, just the new songs at the end are
 * loaded and added to the copy (see SkipRunner.loadSongs).
 */
class PlaylistCache(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "playlist-cache")

    /**
     * A saved copy: the songs, the version tag they match, and how many items the playlist
     * held then (songs Spotify can't play count too, so it can be more than the songs).
     * [total] is -1 for copies saved before VibeCheck kept it.
     */
    class Saved(val snapshot: String, val total: Int, val entries: List<PlaylistEntry>)

    /** The saved copy for [playlistId], whatever version it is, or null if there's none. */
    suspend fun load(playlistId: String): Saved? = withContext(Dispatchers.IO) {
        val file = fileFor(playlistId)
        if (!file.exists()) return@withContext null
        try {
            val json = JSONObject(file.readText())
            if (json.optInt("format") != FORMAT) return@withContext null
            val items = json.getJSONArray("entries")
            Saved(
                snapshot = json.optString("snapshot"),
                total = json.optInt("total", -1),
                entries = (0 until items.length()).map { fromJson(items.getJSONObject(it)) },
            )
        } catch (e: Exception) {
            DebugLog.e("Saved songs couldn't be read; loading from Spotify", e)
            file.delete()
            null
        }
    }

    suspend fun save(playlistId: String, snapshotId: String, total: Int, entries: List<PlaylistEntry>) = withContext(Dispatchers.IO) {
        try {
            dir.mkdirs()
            val json = JSONObject()
                .put("format", FORMAT)
                .put("snapshot", snapshotId)
                .put("total", total)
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
        .put("explicit", e.track.explicit) // left out when it isn't known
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
            explicit = if (o.has("explicit")) o.optBoolean("explicit") else null,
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
