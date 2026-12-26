package app.vibecheck

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.vibecheck.data.DebugLog
import app.vibecheck.data.HeardSongs
import app.vibecheck.data.Prefs
import app.vibecheck.data.SongHistory
import app.vibecheck.data.inWords
import app.vibecheck.newmusic.NewMusic
import app.vibecheck.newmusic.NewMusicState
import app.vibecheck.newmusic.fromLast
import app.vibecheck.session.NEW_MUSIC
import app.vibecheck.session.NEW_MUSIC_KEPT
import app.vibecheck.session.PlaylistContents
import app.vibecheck.session.PlaylistLoader
import app.vibecheck.session.SessionConfig
import app.vibecheck.session.SortOrder
import app.vibecheck.session.TidyQueue
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.PlaylistEntry
import app.vibecheck.spotify.Release
import app.vibecheck.spotify.SpotifyClient
import app.vibecheck.spotify.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** A note at the bottom of the screen. [undo], when set, takes the change back. */
class NewMusicNotice(val text: String, val undo: (() -> Unit)? = null)

/**
 * The New music page: which releases it shows, adding songs to playlists from it, and the
 * session its button starts. Finding the releases is [NewMusic]'s work.
 */
class NewMusicPage internal constructor(
    private val scope: CoroutineScope,
    private val prefs: Prefs,
    private val client: SpotifyClient,
    private val playlistLoader: PlaylistLoader,
    private val heardSongs: HeardSongs,
    private val keepers: () -> Playlist?,
) {
    /** How many days back the page goes. */
    var days by mutableIntStateOf(prefs.newMusicDays)
        private set

    fun updateDays(choice: Int) {
        days = choice
        prefs.newMusicDays = choice
    }

    /** Whether Spotify lets VibeCheck see who you follow. Until then the page asks for it. */
    var allowed by mutableStateOf(prefs.canSeeFollowed)
        private set

    /** Songs that have left the page: skipped here, or kept or skipped before in a playlist. */
    private var gone by mutableStateOf<Set<String>>(emptySet())

    /** Songs kept or added from here. They stay on the page with a tick. */
    var kept by mutableStateOf<Set<String>>(emptySet())
        private set

    var notice by mutableStateOf<NewMusicNotice?>(null)

    /** True while songs are being added to playlists. */
    var adding by mutableStateOf(false)
        private set

    /** The releases to show, newest first, each with only the songs that are still on the page. */
    fun shown(state: NewMusicState): List<Release> = state.releases.fromLast(days, LocalDate.now())
        .map { r -> r.copy(songs = r.songs.filter { it.uri in kept || it.uri !in gone }) }
        .filter { it.songs.isNotEmpty() }

    /** The songs of [releases] still to hear, each once, in the order they play. */
    fun toHear(releases: List<Release>): List<Track> =
        releases.flatMap { it.songs }.filter { it.uri !in kept }.distinctBy { it.uri }

    /** Call when VibeCheck opens: shows what was found before and checks for more if it's been a while. */
    fun open(context: Context) {
        allowed = prefs.canSeeFollowed
        NewMusic.showSaved(context)
        refreshSongs()
        NewMusic.check(context)
    }

    fun checkNow(context: Context) {
        NewMusic.check(context, now = true)
    }

    /** Spotify may have taken the permission back, which shows after a check. */
    fun refreshAllowed() {
        allowed = prefs.canSeeFollowed
    }

    /** Works out again which songs were kept or skipped, after a session or a change in History. */
    fun refreshSongs() {
        scope.launch {
            try {
                val history = withContext(Dispatchers.IO) { SongHistory.all() }
                val (here, elsewhere) = history.partition { it.sourceId == NEW_MUSIC.id }
                // A keep that was undone in History isn't in its playlist any more.
                val unkept = here.filter { !it.kept }.mapTo(HashSet()) { it.trackUri }
                val done = heardSongs.load(NEW_MUSIC.id)
                kept = heardSongs.load(NEW_MUSIC_KEPT) - unkept
                gone = done + elsewhere.map { it.trackUri }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e("New music: couldn't read which songs were kept or skipped", e)
            }
        }
    }

    /**
     * A session with [songs]. Skips change nothing in Spotify. Keeps go to the usual place for
     * kept songs, whether or not clean-up is on, or to Liked Songs if none is picked.
     */
    fun session(songs: List<Track>) = SessionConfig(
        playlist = NEW_MUSIC.copy(trackCount = songs.size),
        sort = SortOrder.PLAYLIST,
        keepers = usualPlace,
        songs = songs.mapIndexed { i, track -> PlaylistEntry(track, i, addedAt = "", album = "", releaseDate = "") },
    )

    val usualPlace: Playlist get() = keepers() ?: Playlist.LikedSongs

    /** Adds [songs] to each of [places], leaving out the ones already there. [what] names them in the note. */
    fun add(songs: List<Track>, what: String, places: List<Playlist>) {
        if (adding || songs.isEmpty() || places.isEmpty()) return
        adding = true
        // In line with a session's own changes, so two of them never touch a playlist at the same time.
        TidyQueue.add {
            val added = ArrayList<Pair<Playlist, Track>>()
            val new = songs.filter { it.uri !in kept }
            try {
                for (place in places) {
                    val contents = PlaylistContents(client, playlistLoader, place)
                    for (song in songs) {
                        if (addOne(place, contents, song.uri)) added += place to song
                    }
                }
                songs.forEach { markKept(it.uri) }
                val names = places.map { it.name }.inWords()
                notice = when {
                    added.isEmpty() -> NewMusicNotice("“$what” is already in $names")
                    else -> NewMusicNotice("Added “$what” to $names") { takeBack(added, new) }
                }
                DebugLog.i("New music: added ${added.size} songs without a session")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e("New music: couldn't add everything", e)
                val some = if (added.isEmpty()) "" else " ${added.size} of ${songs.size * places.size} were added."
                notice = NewMusicNotice(
                    "Couldn't add “$what”: ${e.message?.trimEnd('.')}.$some",
                    if (added.isEmpty()) null else ({ takeBack(added, emptyList()) }),
                )
            } finally {
                adding = false
                refreshSongs()
            }
        }
    }

    /** False if the song was there already. Spotify takes out every copy at once, so a second one would make Undo remove both. */
    private suspend fun addOne(place: Playlist, contents: PlaylistContents, uri: String): Boolean {
        if (place.isLikedSongs) {
            if (client.isInLibrary(uri)) return false
            client.saveToLibrary(uri)
            return true
        }
        if (contents.has(uri)) return false
        client.addToPlaylist(place.id, uri)
        contents.added(uri)
        return true
    }

    private suspend fun markKept(uri: String) {
        if (uri !in heardSongs.load(NEW_MUSIC_KEPT)) heardSongs.add(NEW_MUSIC_KEPT, uri)
        if (uri !in heardSongs.load(NEW_MUSIC.id)) heardSongs.add(NEW_MUSIC.id, uri)
    }

    private fun takeBack(added: List<Pair<Playlist, Track>>, untick: List<Track>) {
        if (adding) return
        adding = true
        TidyQueue.add {
            try {
                for ((place, song) in added) {
                    if (place.isLikedSongs) client.removeFromLibrary(song.uri) else client.removeFromPlaylist(place.id, song.uri)
                }
                for (song in untick) {
                    heardSongs.remove(NEW_MUSIC_KEPT, song.uri)
                    heardSongs.remove(NEW_MUSIC.id, song.uri)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e("New music: couldn't undo adding songs", e)
                notice = NewMusicNotice("Couldn't take every song back out: ${e.message}")
            } finally {
                adding = false
                refreshSongs()
            }
        }
    }

    internal fun settingsRestored() {
        days = prefs.newMusicDays
        refreshSongs()
    }

    /** For logging out. */
    fun forget(context: Context) {
        NewMusic.clear(context)
        allowed = false
        gone = emptySet()
        kept = emptySet()
    }
}
