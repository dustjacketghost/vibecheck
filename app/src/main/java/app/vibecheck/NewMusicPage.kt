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
import app.vibecheck.newmusic.NewMusic
import app.vibecheck.newmusic.NewMusicState
import app.vibecheck.newmusic.SongAdder
import app.vibecheck.newmusic.addedNote
import app.vibecheck.newmusic.fromLast
import app.vibecheck.session.NEW_MUSIC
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

    /** Songs that have left the page: kept, skipped, swiped away or added to a playlist here, or kept or skipped before in a playlist. */
    private var gone by mutableStateOf<Set<String>>(emptySet())

    var notice by mutableStateOf<NewMusicNotice?>(null)

    /** What's going on while songs are being added to playlists or taken back out. Null when nothing is. */
    var progress by mutableStateOf<String?>(null)
        private set

    /** The releases to show, newest first, each with only the songs that are still on the page. */
    fun shown(state: NewMusicState): List<Release> = state.releases.fromLast(days, LocalDate.now())
        .map { r -> r.copy(songs = r.songs.filter { it.uri !in gone }) }
        .filter { it.songs.isNotEmpty() }

    /** The songs of [releases], each once, in the order they play. */
    fun toHear(releases: List<Release>): List<Track> = releases.flatMap { it.songs }.distinctBy { it.uri }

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
                gone = heardSongs.load(NEW_MUSIC.id) + history.filter { it.sourceId != NEW_MUSIC.id }.map { it.trackUri }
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

    /**
     * Not interested: [songs] leave the page unheard, and Undo brings them back. [name] is the song
     * or release that was swiped away. Nothing changes in Spotify, History or Stats.
     */
    fun swipeAway(songs: List<Track>, name: String) {
        val uris = songs.mapTo(LinkedHashSet()) { it.uri }
        // Off the page right away. Saving it takes a moment longer.
        gone = gone + uris
        scope.launch {
            try {
                val new = heardSongs.addAll(NEW_MUSIC.id, uris)
                notice = NewMusicNotice("$name removed") { bringBack(new) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e("New music: couldn't save what was swiped away", e)
                notice = NewMusicNotice("Couldn't remove $name.")
                refreshSongs()
            }
        }
    }

    private fun bringBack(uris: Set<String>) {
        scope.launch {
            try {
                heardSongs.removeAll(NEW_MUSIC.id, uris)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e("New music: couldn't bring back what was swiped away", e)
                notice = NewMusicNotice("Couldn't bring it back.")
            }
            refreshSongs()
        }
    }

    private val adder = SongAdder(client, playlistLoader)

    /**
     * Adds [songs] to each of [places], leaving out the ones already there. A song leaves the page
     * once it's in all of them, and Undo brings it back. [from] names the song or release in the
     * note, or is null for everything on the page.
     */
    fun add(songs: List<Track>, from: String?, places: List<Playlist>) {
        if (songs.isEmpty() || places.isEmpty()) return
        change("Adding…") {
            val outcome = adder.add(songs, places) { progress = it }
            val left = heardSongs.load(NEW_MUSIC.id)
            outcome.done.map { it.uri }.distinct().filter { it !in left }.forEach { heardSongs.add(NEW_MUSIC.id, it) }
            val undo = if (outcome.added.isEmpty() && outcome.done.isEmpty()) null else ({ takeBack(outcome) })
            val problem = outcome.problem
            notice = if (problem == null) {
                NewMusicNotice(addedNote(songs, from, places.map { it.name }, outcome.added.size), undo)
            } else {
                val some = if (outcome.added.isEmpty()) "Nothing was added" else "${outcome.added.size} of ${songs.size * places.size} were added before it stopped"
                NewMusicNotice("$some: ${problem.message ?: "Spotify couldn't be reached."}", undo)
            }
            DebugLog.i("New music: added ${outcome.added.size} songs without a session, ${songs.size} picked for ${places.size} places")
        }
    }

    /** Undo: takes the songs out of their playlists again, and puts them back on the page. */
    private fun takeBack(outcome: SongAdder.Outcome) = change("Taking songs back out…") {
        // First, so that none is lost if Spotify stops halfway. Adding them again leaves out the ones still there.
        outcome.done.forEach { heardSongs.remove(NEW_MUSIC.id, it.uri) }
        try {
            adder.takeBack(outcome.added) { progress = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.e("New music: couldn't undo adding songs", e)
            notice = NewMusicNotice("Couldn't take every song back out: ${e.message}")
        }
    }

    /** One change to playlists at a time, in line with a session's own, so two never touch a playlist at once. */
    private fun change(doing: String, work: suspend () -> Unit) {
        if (progress != null) return
        progress = doing
        TidyQueue.add {
            try {
                work()
            } finally {
                progress = null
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
    }
}
