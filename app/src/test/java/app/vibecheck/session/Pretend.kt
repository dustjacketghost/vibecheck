package app.vibecheck.session

import app.vibecheck.data.HistoryItem
import app.vibecheck.data.HistoryLog
import app.vibecheck.data.KeptPlace
import app.vibecheck.data.Listen
import app.vibecheck.data.HeardSongs
import app.vibecheck.data.MissingSongs
import app.vibecheck.data.PlaylistCache
import app.vibecheck.data.PlaylistWatch
import app.vibecheck.data.StatsLog
import app.vibecheck.data.withKeptPlaces
import app.vibecheck.spotify.AlbumSpot
import app.vibecheck.spotify.Device
import app.vibecheck.spotify.LikedList
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.PlaybackState
import app.vibecheck.spotify.PlaylistEntry
import app.vibecheck.spotify.PlaylistPage
import app.vibecheck.spotify.PlaylistVersion
import app.vibecheck.spotify.Spotify
import app.vibecheck.spotify.SpotifyException
import app.vibecheck.spotify.Track
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap

/** The link Spotify would give a song with this short name. */
fun song(name: String) = "spotify:track:$name"

/**
 * A pretend Spotify for tests. Each playlist is a plain list of song links, and it "plays"
 * whatever it's told to. Nothing here touches the internet or anyone's playlists.
 */
class PretendSpotify : Spotify {
    val playlists = mutableMapOf<String, MutableList<String>>()
    /** Liked Songs, the oldest first. */
    val library = mutableSetOf<String>()
    /** When each song was liked again after having been unliked. The others were liked long ago. */
    private val likedAgainAt = mutableMapOf<String, String>()
    private var likes = 0
    private val liked = LikedList { offset, limit ->
        called("likedPage")
        if (limit > LikedList.MOST) throw SpotifyException(400, null, "Invalid limit")
        val all = library.reversed()
        val slice = all.drop(offset).take(limit)
        val entries = slice.mapIndexed { i, uri -> PlaylistEntry(track(uri), offset + i, likedAgainAt[uri] ?: "2026-01-01T00:00:00Z", "Album", "2020") }
        PlaylistPage(entries, slice.size, all.size)
    }

    /**
     * True: removing a song takes out every copy of it, as Spotify is reported to do.
     * False: only the first copy goes. Clean-up has to get both right.
     */
    var removeEveryCopy = true

    /** How many of the next calls to each named method fail, as when the connection drops. */
    val failNext = mutableMapOf<String, Int>()

    /** Playlists that turn away every change, as when someone else has taken your access away. */
    val locked = mutableSetOf<String>()

    /** Every call made, by name, in order. */
    val calls: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf<String>())

    /** How far into the song the pretend Spotify says it is. */
    @Volatile var progressMs = 5_000L
    /** True: how far in is counted from when the song started, instead of always [progressMs]. */
    @Volatile var realProgress = false
    @Volatile private var startedAt = 0L
    @Volatile var playbackChecks = 0

    /** Songs Spotify plays a different copy of: the song asked for, then the copy it says it's playing. */
    val swaps = ConcurrentHashMap<String, Track>()
    /** Songs waiting in Spotify's own Up Next. They play after the next skip, before the session's songs. */
    val upNext: MutableList<Track> = java.util.Collections.synchronizedList(mutableListOf<Track>())
    private var interloper: Track? = null
    /** How many of the next play requests Spotify says yes to and then ignores. */
    @Volatile var ignorePlays = 0
    /** True: says yes to every list of songs and then stops the music, as some versions of its Android app do. */
    @Volatile var ignoresLists = false
    /** The same for songs asked for as part of their album. */
    @Volatile var ignoresAlbums = false
    /** How many of the next skips Spotify answers with "Not found" after going quiet, playing nothing. */
    @Volatile var quietOnNext = 0
    /** The same for the next jumps within a song. */
    @Volatile var quietOnSeek = 0
    /** The album being played, if a song was asked for as part of one. */
    private var album: String? = null

    private val versions = mutableMapOf<String, Int>()
    private var playing: List<String> = emptyList()
    private var at = -1
    /** Tests change this to pause or carry on without VibeCheck, as a phone call does. */
    @Volatile var isPlaying = false

    private fun called(name: String) {
        calls += name
        val left = failNext[name] ?: 0
        if (left > 0) {
            failNext[name] = left - 1
            throw SpotifyException(0, "NETWORK", "Couldn't reach Spotify. Check your connection and try again.")
        }
    }

    fun track(uri: String): Track {
        val name = uri.substringAfterLast(':')
        return Track(name, uri, "Song $name", "Artist", 200_000, artistIds = listOf("artist-$name"))
    }

    /** The playlist's version tag now. It changes with every change, like Spotify's snapshot id. */
    fun version(id: String) = "version-${versions[id] ?: 0}"

    private fun changed(id: String): String {
        versions[id] = (versions[id] ?: 0) + 1
        return version(id)
    }

    /** Someone changes the playlist in the Spotify app, without its version tag moving on. */
    fun changeBehindTheScenes(id: String, change: (MutableList<String>) -> Unit) = change(playlists.getValue(id))

    /** Someone changes the playlist in the Spotify app, and its version tag moves on. */
    fun changeInSpotify(id: String, change: (MutableList<String>) -> Unit) {
        change(playlists.getValue(id))
        changed(id)
    }

    override suspend fun playlistPage(playlistId: String, offset: Int, limit: Int): PlaylistPage {
        if (playlistId == Playlist.LIKED_SONGS_ID) return liked.page(offset, limit)
        called("playlistPage")
        val all = playlists.getValue(playlistId)
        val slice = all.drop(offset).take(limit)
        val entries = slice.mapIndexed { i, uri -> PlaylistEntry(track(uri), offset + i, "2026-01-01T00:00:00Z", "Album", "2020") }
        return PlaylistPage(entries, slice.size, all.size)
    }

    override suspend fun playlistVersion(playlistId: String): PlaylistVersion? {
        if (playlistId == Playlist.LIKED_SONGS_ID) return liked.version()
        called("playlistVersion")
        return PlaylistVersion(version(playlistId), playlists.getValue(playlistId).size)
    }

    override suspend fun addToPlaylist(playlistId: String, trackUri: String, position: Int?): String? {
        called("addToPlaylist")
        if (playlistId in locked) throw SpotifyException(403, null, "You can't change that playlist.")
        val list = playlists.getValue(playlistId)
        if (position != null) {
            if (position > list.size) throw SpotifyException(400, null, "Index out of bounds")
            list.add(position, trackUri)
        } else {
            list.add(trackUri)
        }
        return changed(playlistId)
    }

    override suspend fun addAllToPlaylist(playlistId: String, trackUris: List<String>) {
        called("addAllToPlaylist")
        if (playlistId in locked) throw SpotifyException(403, null, "You can't change that playlist.")
        if (trackUris.size > 100) throw SpotifyException(400, null, "Too many songs")
        playlists.getValue(playlistId) += trackUris
        changed(playlistId)
    }

    override suspend fun removeFromPlaylist(playlistId: String, trackUri: String): String? {
        called("removeFromPlaylist")
        if (playlistId in locked) throw SpotifyException(403, null, "You can't change that playlist.")
        val list = playlists.getValue(playlistId)
        if (removeEveryCopy) list.removeAll { it == trackUri } else list.remove(trackUri)
        return changed(playlistId)
    }

    override suspend fun saveToLibrary(trackUri: String) {
        called("saveToLibrary")
        if (library.add(trackUri)) likedAgainAt[trackUri] = "2026-06-01T00:00:%02dZ".format(++likes)
    }

    override suspend fun removeFromLibrary(trackUri: String) {
        called("removeFromLibrary")
        library -= trackUri
    }

    override suspend fun isInLibrary(trackUri: String): Boolean {
        called("isInLibrary")
        return trackUri in library
    }

    override suspend fun devices(): List<Device> = listOf(Device("phone", "Phone", "Smartphone", isActive = true, isRestricted = false))

    override suspend fun transferPlayback(deviceId: String) = called("transferPlayback")

    override suspend fun playTracks(deviceId: String, trackUris: List<String>) {
        try {
            called("playTracks")
        } catch (e: SpotifyException) {
            // As when the songs before have run out and the new ones never arrived.
            playing = emptyList(); at = -1; isPlaying = false
            throw e
        }
        if (ignorePlays > 0) { ignorePlays--; return }
        album = null
        interloper = null
        if (ignoresLists) { playing = emptyList(); at = -1; isPlaying = false; return }
        playing = trackUris; at = 0; isPlaying = true
        startedAt = System.nanoTime()
    }

    /** Every song is the first of an album of its own, with one more song after it. */
    override suspend fun albumSpot(trackId: String): AlbumSpot? {
        called("albumSpot")
        return AlbumSpot("spotify:album:$trackId", (swaps[song(trackId)] ?: track(song(trackId))).uri)
    }

    override suspend fun playInAlbum(deviceId: String, spot: AlbumSpot) {
        called("playInAlbum")
        if (ignoresAlbums) return
        album = spot.albumUri
        interloper = null
        playing = listOf(spot.trackUri, song("after-" + spot.albumUri.substringAfterLast(':'))); at = 0; isPlaying = true
        startedAt = System.nanoTime()
    }

    /** Someone picks other music in the Spotify app. */
    fun someoneElsePlays(uri: String) {
        album = "spotify:playlist:other"
        playing = listOf(uri); at = 0; isPlaying = true
    }

    override suspend fun resume(deviceId: String) {
        called("resume")
        if (isPlaying) throw refused()
        isPlaying = true
    }

    override suspend fun pause() {
        called("pause")
        if (!isPlaying) throw refused()
        isPlaying = false
    }

    /** What Spotify answers when asked to pause a song that's already paused. */
    private fun refused() = SpotifyException(403, "UNKNOWN", "Player command failed: Restriction violated")

    override suspend fun seek(positionMs: Long) {
        called("seek")
        if (quietOnSeek > 0) { quietOnSeek--; goQuiet(); throw notFound() }
    }

    /** Spotify loses track of the phone: nothing is playing anywhere, as far as it knows. */
    fun goQuiet() {
        playing = emptyList(); at = -1; isPlaying = false
    }

    private fun notFound() = SpotifyException(404, null, "Not found.")

    override suspend fun next() {
        called("next")
        if (quietOnNext > 0) { quietOnNext--; goQuiet(); throw notFound() }
        startedAt = System.nanoTime()
        interloper = upNext.removeFirstOrNull()
        if (interloper != null) return
        // Skipping starts the music, even if it was paused.
        isPlaying = at + 1 < playing.size
        if (isPlaying) at++
    }

    override suspend fun playback(): PlaybackState? {
        playbackChecks++
        val uri = playing.getOrNull(at) ?: return null
        val progress = if (realProgress) (System.nanoTime() - startedAt) / 1_000_000 else progressMs
        return PlaybackState(isPlaying, progress, interloper ?: swaps[uri] ?: swaps.values.firstOrNull { it.uri == uri } ?: track(uri), album)
    }

    /** The song ends by itself and the next one starts, as when a kept song plays through. */
    fun songEnds() {
        if (at + 1 < playing.size) { at++; progressMs = 0 } else isPlaying = false
    }

    /** The last song handed over ends, and Spotify goes back to the first one and stops there. */
    fun batchEndsAtFirstSong() {
        at = 0; progressMs = 0; isPlaying = false
    }
}

/** History kept in memory. */
class PretendHistory : HistoryLog {
    val items = ConcurrentHashMap<Long, HistoryItem>()

    override suspend fun add(item: HistoryItem) { items[item.time] = item }
    override suspend fun remove(time: Long) { items.remove(time) }
    override suspend fun setRemoved(time: Long, position: Int?) = change(time) { it.copy(removed = position != null, position = position) }
    override suspend fun setKeptIn(time: Long, places: List<KeptPlace>) = change(time) { if (it.kept) it.withKeptPlaces(places) else it }

    private fun change(time: Long, edit: (HistoryItem) -> HistoryItem) {
        items[time]?.let { items[time] = edit(it) }
    }
}

/** Stats kept in memory. */
class PretendStats : StatsLog {
    val turns: MutableList<Listen> = java.util.Collections.synchronizedList(mutableListOf<Listen>())
    @Volatile var lastArtistIds: List<String> = emptyList()

    override suspend fun prepare() {}
    override suspend fun add(listen: Listen, artistIds: List<String>): Long? {
        turns += listen
        lastArtistIds = artistIds
        return turns.size.toLong()
    }
    override suspend fun markUndone(id: Long) {}
}

/** A stand-in for the phone: a pretend Spotify, and a fresh empty folder for saved songs. */
class PretendHost(override val spotify: PretendSpotify = PretendSpotify()) : SessionHost {
    val folder: File = Files.createTempDirectory("vibecheck-test").toFile()
    override val songs = PlaylistCache(File(folder, "playlist-cache"))
    override val history = PretendHistory()
    override val stats = PretendStats()
    override val heard = HeardSongs(File(folder, "heard-songs"))
    val ownRemovals = HeardSongs(File(folder, "own-removals"))
    val missing = MissingSongs(File(folder, "missing-songs.json"))
    /** The playlists being watched for missing songs, and since when. */
    val watched = ConcurrentHashMap<String, Long>()
    override val watch = PlaylistWatch(missing, ownRemovals) { watched[it] }
    @Volatile var nudges = 0

    override fun now() = System.nanoTime() / 1_000_000
    override fun nudge() { nudges++ }
    /** False: the phone's sound says nothing useful, as when Spotify plays on a speaker. */
    @Volatile var hearsSpotify = true
    @Volatile var onACall = false
    override fun musicPlaying() = hearsSpotify && spotify.isPlaying && !onACall
    override fun inCall() = onACall
    override fun preloadCovers(urls: List<String>) {}
    override fun openSpotify() {}

    fun savedSongsFile(name: String) = File(folder, "playlist-cache/$name")
}
