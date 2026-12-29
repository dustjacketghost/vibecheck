package app.vibecheck.data

import android.content.Context
import app.vibecheck.spotify.Playlist
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The list of your playlists, kept on the phone, so VibeCheck can show them and start listening
 * as soon as it opens, without waiting for Spotify. It's replaced whenever the list is loaded again.
 */
class SavedPlaylists(context: Context) {
    private val file = File(context.applicationContext.filesDir, "playlists.json")

    /**
     * [userId] is whose playlists they are, and [savedAt] when they came from Spotify. [likedCount] is
     * how many Liked Songs there were, or 0 if that isn't known.
     */
    class Saved(val userId: String, val playlists: List<Playlist>, val savedAt: Long, val likedCount: Int)

    /** The saved list, or null if there's none or it can't be read. Small enough to read at start-up. */
    fun load(): Saved? {
        if (!file.exists()) return null
        return try {
            val json = JSONObject(file.readText())
            if (json.optInt("format") != FORMAT) return null
            val items = json.getJSONArray("playlists")
            Saved(
                userId = json.getString("userId"),
                playlists = (0 until items.length()).map { i ->
                    val o = items.getJSONObject(i)
                    Playlist(
                        id = o.getString("id"),
                        uri = o.getString("uri"),
                        name = o.optString("name"),
                        ownerId = o.optString("ownerId"),
                        ownerName = o.optString("ownerName"),
                        collaborative = o.optBoolean("collaborative"),
                        trackCount = o.optInt("trackCount"),
                        imageUrl = o.optString("image").ifEmpty { null },
                    )
                },
                // A list from before version 0.2.38 has no covers, so it counts as old and is refreshed soon.
                savedAt = if (json.optBoolean("covers")) json.optLong("savedAt") else 0L,
                likedCount = json.optInt("likedCount"),
            )
        } catch (e: Exception) {
            DebugLog.e("The saved list of playlists couldn't be read; loading it from Spotify", e)
            file.delete()
            null
        }
    }

    fun save(userId: String, playlists: List<Playlist>, savedAt: Long, likedCount: Int) {
        try {
            val json = JSONObject()
                .put("format", FORMAT)
                .put("userId", userId)
                .put("savedAt", savedAt)
                .put("covers", true)
                .put("likedCount", likedCount)
                .put("playlists", JSONArray().apply {
                    playlists.forEach { p ->
                        put(
                            JSONObject()
                                .put("id", p.id)
                                .put("uri", p.uri)
                                .put("name", p.name)
                                .put("ownerId", p.ownerId)
                                .put("ownerName", p.ownerName)
                                .put("collaborative", p.collaborative)
                                .put("trackCount", p.trackCount)
                                .putOpt("image", p.imageUrl)
                        )
                    }
                })
            // Write to a temporary file first, so a half-written file never replaces a good one.
            val tmp = File(file.parentFile, "playlists.tmp")
            tmp.writeText(json.toString())
            if (!tmp.renameTo(file)) tmp.delete()
        } catch (e: Exception) {
            DebugLog.e("Couldn't save the list of playlists for next time", e)
        }
    }

    fun clear() {
        file.delete()
    }

    private companion object {
        const val FORMAT = 1
    }
}
