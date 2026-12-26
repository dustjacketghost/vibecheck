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
 * tag still matches. When songs were only taken out or added at the end, just what changed is
 * loaded and the copy brought up to date (see PlaylistChanges).
 *
 * A long playlist's copy is a few megabytes, so it isn't written again each time clean-up takes
 * a song out. Those removals go in a small file beside it ([saveRemovals]), and the two are
 * folded together the next time the copy is read.
 */
class PlaylistCache(private val dir: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "playlist-cache"))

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
        val saved = try {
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
            delete(playlistId)
            return@withContext null
        }
        if (!removalsFileFor(playlistId).exists()) return@withContext saved
        // A note that can't be read takes the copy with it: the copy alone would claim songs that are gone.
        val removals = readRemovals(playlistId) ?: return@withContext null
        // The removals belong to one version of the copy. If the copy has been written since, they're already in it.
        if (removals.base != saved.snapshot) {
            removalsFileFor(playlistId).delete()
            return@withContext saved
        }
        val current = Saved(removals.snapshot, removals.total, without(saved.entries, removals.removed))
        // Fold them in now, so the next session's removals start from this version.
        write(playlistId, current.snapshot, current.total, current.entries)
        current
    }

    suspend fun save(playlistId: String, snapshotId: String, total: Int, entries: List<PlaylistEntry>) = withContext(Dispatchers.IO) {
        write(playlistId, snapshotId, total, entries)
    }

    private fun write(playlistId: String, snapshotId: String, total: Int, entries: List<PlaylistEntry>) {
        try {
            dir.mkdirs()
            val json = JSONObject()
                .put("format", FORMAT)
                .put("snapshot", snapshotId)
                .put("total", total)
                .put("entries", JSONArray().apply { entries.forEach { put(toJson(it)) } })
            // Write to a temporary file first, so a half-written file never replaces a good one.
            val tmp = File(dir, "${nameFor(playlistId)}.tmp")
            tmp.writeText(json.toString())
            // Removals noted against the old copy don't apply to the new one.
            removalsFileFor(playlistId).delete()
            if (!tmp.renameTo(fileFor(playlistId))) tmp.delete()
        } catch (e: Exception) {
            DebugLog.e("Couldn't save songs for next time", e)
            delete(playlistId)
        }
    }

    /**
     * Notes that the items at [removed] (their places in the saved copy, lowest first) are no
     * longer in the playlist, without writing every song again. [base] is the version tag the
     * saved copy carries, [snapshot] the playlist's tag now, and [total] how many items it holds
     * now. Each call replaces the note before it, so [removed] is always every removal since the
     * copy was saved.
     */
    suspend fun saveRemovals(playlistId: String, base: String, snapshot: String, total: Int, removed: IntArray) = withContext(Dispatchers.IO) {
        try {
            val json = JSONObject()
                .put("format", FORMAT)
                .put("base", base)
                .put("snapshot", snapshot)
                .put("total", total)
                .put("removed", JSONArray().apply { removed.forEach { put(it) } })
            val tmp = File(dir, "${nameFor(playlistId)}.removed.tmp")
            tmp.writeText(json.toString())
            if (!tmp.renameTo(removalsFileFor(playlistId))) throw java.io.IOException("Couldn't replace the removals file")
        } catch (e: Exception) {
            // Without the note the copy would claim songs that are gone, so it goes too.
            DebugLog.e("Couldn't note the removed songs; the saved songs will load again next time", e)
            delete(playlistId)
        }
    }

    private class Removals(val base: String, val snapshot: String, val total: Int, val removed: IntArray)

    private fun readRemovals(playlistId: String): Removals? {
        val file = removalsFileFor(playlistId)
        return try {
            val json = JSONObject(file.readText())
            val list = json.getJSONArray("removed")
            Removals(
                base = json.getString("base"),
                snapshot = json.getString("snapshot"),
                total = json.getInt("total"),
                removed = IntArray(list.length()) { list.getInt(it) }.also { it.sort() },
            )
        } catch (e: Exception) {
            // The copy can't be trusted without them. Dropping both means one full load from Spotify.
            DebugLog.e("The note of removed songs couldn't be read; loading from Spotify", e)
            delete(playlistId)
            null
        }
    }

    fun has(playlistId: String): Boolean = fileFor(playlistId).exists()

    /** When the saved copy was last known to match Spotify, in milliseconds since 1970. 0 if there's none. */
    fun lastSeen(playlistId: String): Long = fileFor(playlistId).lastModified()

    /** Notes that the saved copy still matches Spotify. */
    fun stillRight(playlistId: String) {
        fileFor(playlistId).setLastModified(System.currentTimeMillis())
    }

    fun delete(playlistId: String) {
        fileFor(playlistId).delete()
        removalsFileFor(playlistId).delete()
    }

    fun clearAll() {
        dir.deleteRecursively()
    }

    private fun nameFor(playlistId: String) = playlistId.filter { it.isLetterOrDigit() }

    private fun fileFor(playlistId: String) = File(dir, "${nameFor(playlistId)}.json")

    private fun removalsFileFor(playlistId: String) = File(dir, "${nameFor(playlistId)}.removed.json")

    companion object {
        /** Bump when the saved format changes, so old copies are ignored. */
        private const val FORMAT = 1

        internal fun toJson(e: PlaylistEntry) = JSONObject()
            .put("id", e.track.id)
            .put("uri", e.track.uri)
            .put("name", e.track.name)
            .put("artists", e.track.artists)
            .put("durationMs", e.track.durationMs)
            .put("image", e.track.imageUrl ?: "")
            .put("explicit", e.track.explicit) // left out when it isn't known
            .put("artistIds", e.track.artistIds.joinToString("|").ifEmpty { null }) // left out when there are none
            .put("position", e.position)
            .put("addedAt", e.addedAt)
            .put("album", e.album)
            .put("releaseDate", e.releaseDate)

        internal fun fromJson(o: JSONObject) = PlaylistEntry(
            track = Track(
                id = o.getString("id"),
                uri = o.getString("uri"),
                name = o.optString("name"),
                artists = o.optString("artists"),
                durationMs = o.optLong("durationMs"),
                imageUrl = o.optString("image").ifEmpty { null },
                explicit = if (o.has("explicit")) o.optBoolean("explicit") else null,
                artistIds = o.optString("artistIds").split('|').filter { it.isNotEmpty() },
            ),
            position = o.getInt("position"),
            addedAt = o.optString("addedAt"),
            album = o.optString("album"),
            releaseDate = o.optString("releaseDate"),
        )

        /**
         * [entries] with the items at the places in [removed] (lowest first) taken out, and
         * everything after them moved up to close the gaps.
         */
        fun without(entries: List<PlaylistEntry>, removed: IntArray): List<PlaylistEntry> {
            if (removed.isEmpty()) return entries
            return entries.mapNotNull { e ->
                // For a place that isn't in the list, binarySearch gives -(removals before it) - 1.
                val found = removed.binarySearch(e.position)
                if (found >= 0) null else e.copy(position = e.position - (-found - 1))
            }
        }
    }
}
