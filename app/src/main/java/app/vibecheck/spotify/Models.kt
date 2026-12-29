package app.vibecheck.spotify

class NotLoggedInException : Exception("Please connect Spotify again.")

class SpotifyException(
    val status: Int,
    val reason: String?,
    message: String,
    /** How long Spotify asked to be left alone, when it's limiting requests. */
    val retryAfterSeconds: Long? = null,
) : Exception(message)

data class Playlist(
    val id: String,
    val uri: String,
    val name: String,
    val ownerId: String = "",
    val ownerName: String = "",
    val collaborative: Boolean = false,
    val trackCount: Int = 0,
    /** The playlist's cover, in a small size if there's a choice. Null if Spotify has none, or it isn't known yet. */
    val imageUrl: String? = null,
) {
    /**
     * True for the Liked Songs stand-in. Its songs are read like a playlist's, the oldest first (see
     * [LikedList]), but they're added and taken out with the library calls, not the playlist calls.
     */
    val isLikedSongs: Boolean get() = id == LIKED_SONGS_ID

    companion object {
        const val LIKED_SONGS_ID = "liked-songs"
        /** Liked Songs isn't a real playlist in the Web API, so VibeCheck uses this stand-in for it. */
        val LikedSongs = Playlist(id = LIKED_SONGS_ID, uri = "spotify:collection:tracks", name = "Liked Songs")
    }
}

data class Track(
    val id: String,
    val uri: String,
    val name: String,
    val artists: String,
    val durationMs: Long,
    /** Album art (or podcast art), largest size first. Null if Spotify has none. */
    val imageUrl: String? = null,
    /** True if Spotify marks the song explicit. Null when that isn't known, as in songs saved before version 0.2.13. */
    val explicit: Boolean? = null,
    /** Spotify's ids for the artists. Empty when that isn't known, as in songs loaded from the saved playlist. */
    val artistIds: List<String> = emptyList(),
)

/** One song in a playlist, with what VibeCheck can sort by. */
data class PlaylistEntry(
    val track: Track,
    /** Where it sits in the playlist, counting every item (0 = first). */
    val position: Int,
    val addedAt: String,
    val album: String,
    val releaseDate: String,
)

data class Artist(val id: String, val name: String)

/**
 * Puts a song's artist names, which come as one line, together with their ids. Null if it isn't
 * clear which id is whose: the ids aren't known, or one of several names has a comma in it.
 */
fun pairArtists(names: String, ids: List<String>): List<Artist>? {
    if (ids.size == 1) return listOf(Artist(ids[0], names))
    val each = names.split(", ")
    return if (ids.isNotEmpty() && each.size == ids.size) ids.zip(each, ::Artist) else null
}

/** An album, EP or single by an artist, without its songs. [date] is a day, or only a month or year for old music. */
data class ReleaseInfo(val id: String, val date: String)

/** An artist's newest releases, and how many there are in all. */
class ReleasePage(val releases: List<ReleaseInfo>, val total: Int)

/** An album, EP or single with its songs. */
data class Release(
    val id: String,
    val name: String,
    val artists: String,
    val artistIds: List<String>,
    /** What Spotify calls it: "album", "single" (EPs too) or "compilation". */
    val type: String,
    val date: String,
    val imageUrl: String?,
    val songs: List<Track>,
)

/**
 * Where to find a song on its album. [trackUri] is the copy Spotify plays in this account's country,
 * which can be a different one from the song that was looked up.
 */
data class AlbumSpot(val albumUri: String, val trackUri: String)

data class Device(
    val id: String,
    val name: String,
    val type: String,
    val isActive: Boolean,
    val isRestricted: Boolean,
)

data class PlaybackState(
    val isPlaying: Boolean,
    val progressMs: Long,
    val track: Track?,
    val contextUri: String?,
)

/**
 * One page of a playlist: its playable songs (local files and unavailable songs are left out),
 * how many items the page held, and the playlist's size.
 */
class PlaylistPage(val entries: List<PlaylistEntry>, val itemCount: Int, val total: Int)

/** A playlist's version tag and how many items it holds. [total] is null if Spotify didn't say. */
class PlaylistVersion(val snapshot: String, val total: Int?)

/** How every Spotify song link starts. The song's id follows. */
const val TRACK_URI = "spotify:track:"
