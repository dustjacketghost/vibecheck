package app.vibecheck.session

import app.vibecheck.data.HistoryItem
import app.vibecheck.data.SessionSummary
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.PlaylistEntry
import app.vibecheck.spotify.Track
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** The order VibeCheck plays a playlist's songs in. */
enum class SortOrder(val label: String) {
    PLAYLIST("Playlist order"),
    NEWEST_ADDED("Newest added first"),
    OLDEST_ADDED("Oldest added first"),
    NEWEST_RELEASE("Newest release first"),
    OLDEST_RELEASE("Oldest release first"),
    ARTIST("Artist A–Z"),
    TITLE("Title A–Z"),
    ALBUM("Album A–Z"),
    SHORTEST("Shortest first"),
    LONGEST("Longest first"),
    SHUFFLE("Shuffle");

    fun sort(entries: List<PlaylistEntry>): List<PlaylistEntry> {
        val byText = String.CASE_INSENSITIVE_ORDER
        return when (this) {
            PLAYLIST -> entries.sortedBy { it.position }
            NEWEST_ADDED -> entries.sortedWith(compareByDescending<PlaylistEntry> { it.addedAt }.thenBy { it.position })
            OLDEST_ADDED -> entries.sortedWith(compareBy<PlaylistEntry> { it.addedAt }.thenBy { it.position })
            // Songs with no release date go last either way.
            NEWEST_RELEASE -> entries.sortedWith(compareBy<PlaylistEntry> { it.releaseDate.isEmpty() }.thenByDescending { it.releaseDate }.thenBy { it.position })
            OLDEST_RELEASE -> entries.sortedWith(compareBy<PlaylistEntry> { it.releaseDate.isEmpty() }.thenBy { it.releaseDate }.thenBy { it.position })
            ARTIST -> entries.sortedWith(compareBy(byText) { it: PlaylistEntry -> it.track.artists }.thenBy { it.album.lowercase() }.thenBy { it.position })
            TITLE -> entries.sortedWith(compareBy(byText) { it: PlaylistEntry -> it.track.name }.thenBy { it.position })
            ALBUM -> entries.sortedWith(compareBy(byText) { it: PlaylistEntry -> it.album }.thenBy { it.position })
            SHORTEST -> entries.sortedWith(compareBy<PlaylistEntry> { it.track.durationMs }.thenBy { it.position })
            LONGEST -> entries.sortedWith(compareByDescending<PlaylistEntry> { it.track.durationMs }.thenBy { it.position })
            SHUFFLE -> entries.shuffled()
        }
    }

    companion object {
        fun fromName(name: String?): SortOrder = entries.firstOrNull { it.name == name } ?: PLAYLIST
    }
}

/** Everything chosen on the setup screen before a session starts. */
data class SessionConfig(
    val playlist: Playlist,
    val sort: SortOrder,
    /** When set, skipped songs are removed from [playlist] and kept songs move here. */
    val keepers: Playlist?,
    /** Load the songs from Spotify even if a saved copy looks up to date. */
    val reloadSongs: Boolean = false,
    /**
     * The songs to play, for a session that isn't about a playlist in Spotify. That's New music:
     * [playlist] is then only a name for it ([NEW_MUSIC]), and skipping a song changes nothing in
     * Spotify. A kept song is added to [keepers].
     */
    val songs: List<PlaylistEntry>? = null,
    /** While listening to Liked Songs: whether a skipped song is unliked. A kept one always stays liked. */
    val unlikeSkipped: Boolean = false,
)

/** Stands in for a playlist in New music's sessions, History and Stats. It doesn't exist in Spotify. */
val NEW_MUSIC = Playlist(id = "new-music", uri = "", name = "New music")

/** What the screen and the notification show during a listening session. */
data class SessionUi(
    val running: Boolean = false,
    val playlist: Playlist? = null,
    val listenSeconds: Int = 20,
    val status: String = "",
    val track: Track? = null,
    /** The song after [track], shown on the card waiting behind it. */
    val nextTrack: Track? = null,
    /** True while [track] is already on the card but Spotify hasn't started playing it yet. */
    val starting: Boolean = false,
    /** True if the song before [track] was kept, so its card leaves to the right. */
    val lastWasKept: Boolean = false,
    /** True if the song before [track] ended without being kept or skipped, so its card leaves without a stamp. */
    val lastUndecided: Boolean = false,
    val secondsLeft: Int? = null,
    /** True in hands-on mode: no countdown, so [secondsLeft] stays null and [songSeconds] says how far in the song is. */
    val handsOn: Boolean = false,
    /** True while the song playing now has no countdown because it was asked to play to its end. [secondsLeft] is null then. */
    val toEnd: Boolean = false,
    /** How far into the song Spotify is, and the song's length, both in seconds. Only in hands-on mode or with [toEnd]. */
    val songSeconds: Int? = null,
    val songLength: Int = 0,
    val paused: Boolean = false,
    val kept: Boolean = false,
    /** 1-based place of the current song in VibeCheck's list, and the list's length. */
    val position: Int = 0,
    val total: Int = 0,
    val keptCount: Int = 0,
    /** The playlist kept songs move to, when clean-up is on. */
    val keepers: Playlist? = null,
    /** What happened to the last song, when there's something to say about it. */
    val lastAction: String? = null,
    /** Shown on the Undo button. Null when there's nothing to undo. */
    val undoLabel: String? = null,
    /**
     * The last few keeps and skips, newest first, for the list behind a long press on Undo. It
     * shows the first five; the rest move up as those are taken back.
     */
    val recent: List<RecentChoice> = emptyList(),
    /** Shown once on the home screen after a session ends. */
    val finishedMessage: String? = null,
    /** Shown over Home after Stop or the last song, until it's closed. */
    val summary: SessionSummary? = null,
)

/** One of the last few keeps or skips of a session. [time] names it when it's taken back. */
data class RecentChoice(val time: Long, val track: Track, val kept: Boolean)

/**
 * The line under the song's name on the media card, the notification and the widget.
 * [withPaused] and [withCountdown] add what only some of those have no other place to show.
 */
fun SessionUi.subtitle(withPaused: Boolean = false, withCountdown: Boolean = false): String {
    val track = track ?: return status.ifBlank { "Getting ready…" }
    return when {
        kept -> "Kept ✓ · ${track.artists}"
        withPaused && paused -> "Paused · ${track.artists}"
        withCountdown && secondsLeft != null -> "Skipping in ${secondsLeft}s · ${track.artists}"
        withCountdown && status.isNotBlank() -> status
        else -> track.artists
    }
}

/** The long add-time button's setting when it plays the song to its end, instead of a number of seconds. */
const val PLAY_TO_END = -1

/**
 * What a press of the long add-time button means while [ui] is on the screen, or null if it means
 * nothing now. [setting] is what Settings says it adds. Set to [PLAY_TO_END], a second press brings
 * the countdown back.
 */
fun longTimeCommand(setting: Int, ui: SessionUi): Command? = when {
    setting == PLAY_TO_END && ui.toEnd -> Command.PlayToEnd(false)
    ui.secondsLeft == null -> null
    setting == PLAY_TO_END -> Command.PlayToEnd(true)
    setting > 0 -> Command.AddTime(setting)
    else -> null
}

sealed interface Command {
    /** True for commands about the song playing now. */
    val needsSong: Boolean
        get() = when (this) {
            Keep, is KeepIn, SkipNow, TogglePause, is AddTime, is PlayToEnd, is JumpTo -> true
            is Choosing -> on
            WaitForVoice -> true
            Undo, is UndoOne, Stop, is ChangeListen, is ChangeStart, is HandsOn, is PutBack, is HistoryKept -> false
        }

    data object Keep : Command
    /**
     * Keeps the song in [places], ticked in the list behind a long press on Keep, instead of the
     * usual place. [position] is the song's [SessionUi.position], so a song that has since taken
     * its place isn't kept by mistake.
     */
    data class KeepIn(val position: Int, val places: List<Playlist>) : Command
    /** That list, or the one of a song's artists to follow, was opened or closed. The countdown waits while it's open, and the music plays on. */
    data class Choosing(val on: Boolean) : Command
    /** Someone started talking, so a song about to be skipped waits a few seconds in case it's a command. */
    data object WaitForVoice : Command
    data object SkipNow : Command
    data object Undo : Command
    /**
     * Takes back one of the last few keeps or skips, picked from the list behind a long press on
     * Undo. [time] is its [RecentChoice.time]. Unlike [Undo], the music stays where it is.
     */
    data class UndoOne(val time: Long) : Command
    /** Pauses Spotify and the countdown, or carries on if already paused. */
    data object TogglePause : Command
    data object Stop : Command
    /** New listening time, in seconds. Applies to the song playing now, too. */
    data class ChangeListen(val seconds: Int) : Command
    /** New start point, as a percent of each song. Jumps the song playing now there, too. */
    data class ChangeStart(val percent: Int) : Command
    /** Hands-on mode on or off: with it, songs play until they're kept or skipped. */
    data class HandsOn(val on: Boolean) : Command
    /** Goes to [seconds] into the song at [position] (see [SessionUi.position]), if that's still the one playing. */
    data class JumpTo(val position: Int, val seconds: Int) : Command
    /** More time for the song playing now, in seconds. */
    data class AddTime(val seconds: Int) : Command
    /** Lets the song playing now play to its end, without a countdown, or gives it a fresh countdown again. */
    data class PlayToEnd(val on: Boolean) : Command
    /**
     * Put back, tapped in History while listening. The session does it itself, so its own list of
     * what's been taken out stays right. Answers false if the song isn't one this session took out.
     */
    class PutBack(val item: HistoryItem, val done: CompletableDeferred<Boolean>) : Command
    /**
     * A song from this session was kept or unkept in History. [addedTo] has the ids of the playlists
     * (or Liked Songs) it was added to, so Undo can take it out again.
     */
    data class HistoryKept(val time: Long, val kept: Boolean, val addedTo: List<String>) : Command
}

/** Shared between the screen, the notification buttons and the background service. */
object Session {
    private val state = MutableStateFlow(SessionUi())
    val ui: StateFlow<SessionUi> = state

    @Volatile
    internal var runner: SkipRunner? = null

    /** Handed from the setup screen to the service that runs the session. */
    @Volatile
    internal var pending: SessionConfig? = null

    fun update(change: (SessionUi) -> SessionUi) = state.update(change)

    fun send(command: Command) {
        // Until the song on the card starts playing, only Undo, Stop and settings do anything.
        // Otherwise a double tap on Skip would also skip a song that was never heard.
        if (ui.value.starting && command.needsSong) return
        runner?.send(command)
    }

    /** Has the session put a song back that it took out. False if there's no session, or it wasn't this one. */
    suspend fun putBack(item: HistoryItem): Boolean {
        val done = CompletableDeferred<Boolean>()
        if (runner?.send(Command.PutBack(item, done)) != true) return false
        return done.await()
    }
}
