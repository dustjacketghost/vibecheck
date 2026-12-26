package app.vibecheck.newmusic

import app.vibecheck.data.DebugLog
import app.vibecheck.session.PlaylistLoader
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.Spotify
import app.vibecheck.spotify.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Adds songs to playlists without a session, and never one that's there already. If it can't be
 * checked what a playlist holds, nothing is added to it.
 */
internal class SongAdder(private val spotify: Spotify, private val loader: PlaylistLoader) {

    /**
     * What came of it: the songs that were [added], and to which playlist, for Undo. [done] are the
     * songs that are in every playlist now. [problem] is what stopped it, if something did.
     */
    class Outcome(val added: List<Pair<Playlist, Track>>, val done: List<Track>, val problem: Exception?)

    /** Adds [songs] to each of [places], in order. [say] gets progress to show. */
    suspend fun add(songs: List<Track>, places: List<Playlist>, say: (String) -> Unit = {}): Outcome {
        val added = ArrayList<Pair<Playlist, Track>>()
        val inPlace = places.map { HashSet<String>() }
        var problem: Exception? = null
        try {
            places.forEachIndexed { i, place ->
                if (place.isLikedSongs) addToLiked(songs, place, added, inPlace[i], say)
                else addToPlaylist(songs, place, added, inPlace[i], say)
                // Copies of one song under two Spotify ids only go in once, and count as in too.
                songs.mapTo(inPlace[i]) { it.uri }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.e("Couldn't add every song", e)
            problem = e
        }
        return Outcome(added, songs.filter { s -> inPlace.all { s.uri in it } }, problem)
    }

    private suspend fun addToPlaylist(songs: List<Track>, place: Playlist, added: MutableList<Pair<Playlist, Track>>, inPlace: MutableSet<String>, say: (String) -> Unit) {
        val there = loader.load(place, say = say).entries.map { it.track }
        val fresh = withContext(Dispatchers.Default) {
            val known = SongSet(there)
            songs.filter { it in known }.mapTo(inPlace) { it.uri }
            songs.filter { known.add(it) }
        }
        for ((n, chunk) in fresh.chunked(AT_ONCE).withIndex()) {
            say("Adding to ${place.name}… ${n * AT_ONCE} of ${fresh.size}")
            spotify.addAllToPlaylist(place.id, chunk.map { it.uri })
            chunk.forEach {
                added += place to it
                inPlace += it.uri
            }
        }
    }

    /** Spotify can only tell whether the exact song is in Liked Songs, not another copy of it. */
    private suspend fun addToLiked(songs: List<Track>, place: Playlist, added: MutableList<Pair<Playlist, Track>>, inPlace: MutableSet<String>, say: (String) -> Unit) {
        val known = SongSet(emptyList())
        songs.filter { known.add(it) }.forEachIndexed { n, song ->
            say("Adding to ${place.name}… $n of ${songs.size}")
            if (!spotify.isInLibrary(song.uri)) {
                spotify.saveToLibrary(song.uri)
                added += place to song
            }
            inPlace += song.uri
        }
    }

    /** Undo: takes songs out of the playlists they were added to. */
    suspend fun takeBack(added: List<Pair<Playlist, Track>>, say: (String) -> Unit = {}) {
        added.forEachIndexed { n, (place, song) ->
            if (added.size > 1) say("Taking songs back out… $n of ${added.size}")
            if (place.isLikedSongs) spotify.removeFromLibrary(song.uri) else spotify.removeFromPlaylist(place.id, song.uri)
        }
    }

    private companion object {
        /** The most songs Spotify takes in one request. */
        const val AT_ONCE = 100
    }
}

/**
 * Songs, told apart the way a person would. A song often has more than one Spotify id, such as a
 * single that's on the album too. Title, artists and length have to match for that, because an
 * artist can have several songs called "Intro".
 */
internal class SongSet(songs: List<Track>) {
    private val uris = HashSet<String>()
    private val lengths = HashMap<Pair<String, String>, MutableList<Long>>()

    init {
        songs.forEach(::add)
    }

    private fun key(song: Track) = song.name.trim().lowercase() to song.artists.trim().lowercase()

    operator fun contains(song: Track): Boolean =
        song.uri in uris || lengths[key(song)].orEmpty().any { abs(it - song.durationMs) <= SAME_LENGTH_MS }

    /** False if it's in here already. */
    fun add(song: Track): Boolean {
        if (song in this) return false
        uris += song.uri
        lengths.getOrPut(key(song)) { ArrayList(1) } += song.durationMs
        return true
    }

    private companion object {
        /** Two copies of one recording can differ by a moment of silence. */
        const val SAME_LENGTH_MS = 3_000L
    }
}

/** What to say after adding [songs] to [places]. [from] is the release or song they are, or null for the whole page. */
internal fun addedNote(songs: List<Track>, from: String?, places: List<String>, added: Int): String {
    fun count(n: Int) = if (n == 1) "1 song" else "%,d songs".format(n)
    val all = if (from != null) "“$from”" else count(songs.size)
    val names = when (places.size) {
        1 -> places[0]
        else -> places.dropLast(1).joinToString(", ") + " and " + places.last()
    }
    if (added == 0) return if (songs.size == 1 || from != null) "$all is already in $names" else "All $all are already in $names"
    val left = songs.size * places.size - added
    if (left == 0) return "Added $all to $names"
    val what = if (places.size == 1) count(added) + (if (from != null) " from $all" else "") else all
    return "Added $what to $names. " + (if (left == 1) "1 duplicate" else "%,d duplicates".format(left)) + " left out."
}
