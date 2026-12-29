package app.vibecheck.spotify

import app.vibecheck.data.DebugLog

/**
 * What a listening session asks of Spotify: reading and changing playlists and Liked Songs, and
 * controlling playback. [SpotifyClient] is the real thing. Tests use a pretend Spotify, so
 * clean-up and Undo can be tried without touching anyone's playlists.
 */
interface Spotify {
    // ---------- Playlists and Liked Songs ----------

    /**
     * The items of a playlist from [offset], at most [limit] (100 is the most Spotify gives).
     * Also works for Liked Songs, with the oldest one first. See [LikedList].
     */
    suspend fun playlistPage(playlistId: String, offset: Int, limit: Int = 100): PlaylistPage

    /**
     * The playlist's current version tag, which changes whenever the playlist does, and its size,
     * in one request. Null if Spotify sent no version tag. Also works for Liked Songs.
     */
    suspend fun playlistVersion(playlistId: String): PlaylistVersion?

    /**
     * Adds a song to a playlist, at [position] if given, otherwise at the end.
     * Returns the playlist's new version tag, if Spotify sent one.
     */
    suspend fun addToPlaylist(playlistId: String, trackUri: String, position: Int? = null): String?

    /** Adds songs to the end of a playlist, at most 100 at once. */
    suspend fun addAllToPlaylist(playlistId: String, trackUris: List<String>)

    /**
     * Removes a song from a playlist. Only works on playlists you own or collaborate on. Spotify
     * takes out every copy of the song. Returns the playlist's new version tag, if Spotify sent one.
     */
    suspend fun removeFromPlaylist(playlistId: String, trackUri: String): String?

    /** Saves to Liked Songs. */
    suspend fun saveToLibrary(trackUri: String)

    /** Takes a song out of Liked Songs. */
    suspend fun removeFromLibrary(trackUri: String)

    suspend fun isInLibrary(trackUri: String): Boolean

    // ---------- Playback (needs Spotify Premium) ----------

    suspend fun devices(): List<Device>

    /** Makes [deviceId] the device Spotify plays on. Wakes up a phone that's been sitting idle. */
    suspend fun transferPlayback(deviceId: String)

    /** Plays these songs in this order. */
    suspend fun playTracks(deviceId: String, trackUris: List<String>)

    /** Which album a song is on, for [playInAlbum]. Null if Spotify doesn't say. */
    suspend fun albumSpot(trackId: String): AlbumSpot?

    /** Plays an album from one of its songs on. Spotify carries on with the rest of the album after it. */
    suspend fun playInAlbum(deviceId: String, spot: AlbumSpot)

    /** Carries on playing whatever is paused on [deviceId]. */
    suspend fun resume(deviceId: String)

    suspend fun pause()

    suspend fun seek(positionMs: Long)

    suspend fun next()

    /** Returns null when nothing is playing anywhere. */
    suspend fun playback(): PlaybackState?

    /** Every song in a playlist from [from] on, page by page, plus the playlist's size. */
    suspend fun playlistEntries(
        playlistId: String,
        from: Int = 0,
        onProgress: (loaded: Int, total: Int) -> Unit = { _, _ -> },
    ): Pair<List<PlaylistEntry>, Int> {
        val result = mutableListOf<PlaylistEntry>()
        var position = from
        var total = 0
        while (true) {
            val page = playlistPage(playlistId, position)
            total = page.total
            // An empty page means there's nothing more, whatever the total says. Stops an endless loop.
            if (page.itemCount == 0) {
                if (total > position) DebugLog.e("Playlist page came back empty at $position of $total; stopping there")
                total = position
                break
            }
            result += page.entries
            position += page.itemCount
            onProgress(position - from, total - from)
            if (position >= total) break
        }
        DebugLog.i("Loaded ${position - from} playlist items from $from, ${result.size} playable")
        return result to total
    }
}

/**
 * The device a session should play on: this phone if Spotify lists it (the one playing now if
 * there are several), otherwise whatever is playing now. Null if there's nothing suitable.
 */
fun pickDevice(devices: List<Device>): Device? {
    val usable = devices.filter { !it.isRestricted }
    val phones = usable.filter { it.type.equals("Smartphone", ignoreCase = true) }
    return phones.firstOrNull { it.isActive } ?: phones.firstOrNull() ?: usable.firstOrNull { it.isActive }
}
