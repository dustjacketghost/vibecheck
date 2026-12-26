package app.vibecheck.data

import android.content.Context
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.PlaylistEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A song that left a watched playlist without VibeCheck taking it out. */
data class MissingSong(
    val playlistId: String,
    val playlistName: String,
    /** The song. Its position is the place it had when it was last seen. */
    val entry: PlaylistEntry,
    /** The place to put it back in: right after the song that used to come before it. */
    val place: Int,
    /** When it was last seen in the playlist and when it was found missing, in milliseconds since 1970. */
    val lastSeenAt: Long,
    val foundAt: Long,
    /** True if it may still be in the playlist, as a song Spotify can't play any more. */
    val unsure: Boolean = false,
)

/** The missing songs VibeCheck hasn't been told "Got it" about yet, saved on the phone. */
class MissingSongs(private val file: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "missing-songs.json"))

    suspend fun all(): List<MissingSong> = locked { read() }

    /** Adds [songs], in place of any older note about the same song in the same playlist. */
    suspend fun add(songs: List<MissingSong>) {
        if (songs.isEmpty()) return
        change { old -> (old.filter { o -> songs.none { it.isSameAs(o) } } + songs).takeLast(MOST_KEPT) }
    }

    suspend fun remove(which: (MissingSong) -> Boolean) = change { old -> old.filterNot(which) }

    /** Forgets [song], now back in its playlist, and moves the places of the songs that go after it. */
    suspend fun putBack(song: MissingSong) = change { old ->
        old.filterNot { it.isSameAs(song) }.map {
            val after = it.playlistId == song.playlistId &&
                (it.place > song.place || it.place == song.place && it.entry.position > song.entry.position)
            if (after) it.copy(place = it.place + 1) else it
        }
    }

    suspend fun clear() = change { emptyList() }

    private fun MissingSong.isSameAs(other: MissingSong) =
        playlistId == other.playlistId && entry.track.uri == other.entry.track.uri

    private suspend fun change(edit: (List<MissingSong>) -> List<MissingSong>) = locked {
        val old = read()
        val new = edit(old)
        if (new != old) {
            write(new)
            changed.value++
        }
    }

    private fun read(): List<MissingSong> {
        if (!file.exists()) return emptyList()
        return try {
            val items = JSONObject(file.readText()).getJSONArray("songs")
            (0 until items.length()).map { i ->
                val o = items.getJSONObject(i)
                MissingSong(
                    playlistId = o.getString("playlistId"),
                    playlistName = o.optString("playlistName"),
                    entry = PlaylistCache.fromJson(o.getJSONObject("song")),
                    place = o.getInt("place"),
                    lastSeenAt = o.optLong("lastSeenAt"),
                    foundAt = o.optLong("foundAt"),
                    unsure = o.optBoolean("unsure"),
                )
            }
        } catch (e: Exception) {
            DebugLog.e("The list of missing songs couldn't be read", e)
            emptyList()
        }
    }

    private fun write(songs: List<MissingSong>) {
        if (songs.isEmpty()) {
            file.delete()
            return
        }
        val items = JSONArray()
        songs.forEach {
            items.put(
                JSONObject()
                    .put("playlistId", it.playlistId)
                    .put("playlistName", it.playlistName)
                    .put("song", PlaylistCache.toJson(it.entry))
                    .put("place", it.place)
                    .put("lastSeenAt", it.lastSeenAt)
                    .put("foundAt", it.foundAt)
                    .put("unsure", it.unsure)
            )
        }
        file.parentFile?.mkdirs()
        // Written beside the real file and then swapped in, so the list is never left half-written.
        val draft = File(file.path + ".tmp")
        draft.writeText(JSONObject().put("songs", items).toString())
        if (!draft.renameTo(file)) draft.delete()
    }

    private suspend fun <T> locked(work: () -> T): T = withContext(Dispatchers.IO) { lock.withLock { work() } }

    companion object {
        /** Goes up whenever the list changes, so Home can read it again. */
        val changes: StateFlow<Int> get() = changed
        private val changed = MutableStateFlow(0)
        /** One for the whole app: a session, the background check and Home each hold their own MissingSongs. */
        private val lock = Mutex()
        /** Enough for a playlist that lost a lot at once, without the file growing without end. */
        private const val MOST_KEPT = 500
    }
}

/**
 * Keeps an eye on the watched playlists. Whenever a playlist's saved songs are compared with what
 * Spotify has now, [compare] notes the ones that are gone and that VibeCheck didn't take out itself.
 */
class PlaylistWatch(
    val missing: MissingSongs,
    /** For each playlist, the songs VibeCheck has asked Spotify to take out. */
    private val ownRemovals: HeardSongs,
    /** Since when a playlist is watched, in milliseconds since 1970. Null if it isn't. */
    private val watchedSince: (String) -> Long?,
) {
    constructor(context: Context) : this(MissingSongs(context), ownRemovals(context), { Prefs(context).watchedPlaylists[it] })

    /**
     * Compares the songs [saved] on the phone, last known to be right at [lastSeenAt], with the ones
     * in the playlist [now]. [unsure] when some may still be there but can't be played.
     */
    suspend fun compare(playlist: Playlist, saved: List<PlaylistEntry>, lastSeenAt: Long, now: List<PlaylistEntry>, unsure: Boolean) {
        val uris = withContext(Dispatchers.Default) { now.mapTo(HashSet()) { it.track.uri } }
        val own = ownRemovals.load(playlist.id)
        // A song that's gone doesn't need its note any more. It's no longer among the saved ones either.
        ownRemovals.keepOnly(playlist.id, uris)
        // Whatever changed before its bell was turned on isn't news.
        val since = watchedSince(playlist.id) ?: return
        if (lastSeenAt < since) return
        val found = withContext(Dispatchers.Default) {
            missingFrom(saved, now, own).map { (entry, place) ->
                MissingSong(playlist.id, playlist.name, entry, place, lastSeenAt, System.currentTimeMillis(), unsure)
            }
        }
        // One that came back by itself, or was added again in Spotify, isn't missing any more.
        missing.remove { it.playlistId == playlist.id && it.entry.track.uri in uris }
        if (found.isNotEmpty()) DebugLog.i("${found.size} of them weren't taken out by VibeCheck, so they count as missing")
        missing.add(found)
    }

    companion object {
        /** Kept the same way as the songs already heard: a small file per playlist, one song per line. */
        fun ownRemovals(context: Context) = HeardSongs(File(context.applicationContext.filesDir, "own-removals"))

        /**
         * The [saved] songs that aren't in the playlist [now], leaving out VibeCheck's [own] removals,
         * each with the place it would go back in. A song that's still there under another Spotify id
         * doesn't count: Spotify sometimes swaps one copy of a song for another.
         */
        fun missingFrom(saved: List<PlaylistEntry>, now: List<PlaylistEntry>, own: Set<String>): List<Pair<PlaylistEntry, Int>> {
            val placeNow = HashMap<String, Int>()
            val songsNow = HashSet<Pair<String, String>>()
            now.forEach {
                placeNow.putIfAbsent(it.track.uri, it.position)
                songsNow += it.track.name to it.track.artists
            }
            val found = mutableListOf<Pair<PlaylistEntry, Int>>()
            val seen = HashSet<String>()
            var place = 0
            for (entry in saved.sortedBy { it.position }) {
                val still = placeNow[entry.track.uri]
                if (still != null) {
                    place = still + 1
                } else if (entry.track.uri !in own && (entry.track.name to entry.track.artists) !in songsNow && seen.add(entry.track.uri)) {
                    found += entry to place
                }
            }
            return found
        }
    }
}
