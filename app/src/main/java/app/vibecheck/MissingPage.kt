package app.vibecheck

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.vibecheck.background.BackgroundChecks
import app.vibecheck.background.MissingSongsCheck
import app.vibecheck.data.DebugLog
import app.vibecheck.data.MissingSong
import app.vibecheck.data.MissingSongs
import app.vibecheck.data.PlaylistWatch
import app.vibecheck.data.Prefs
import app.vibecheck.session.PlaylistLoader
import app.vibecheck.session.Session
import app.vibecheck.spotify.Playlist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The card and list of songs that went missing, and the bells that say which playlists are watched.
 * [say] shows a message on whatever page is open.
 */
class MissingPage internal constructor(
    private val app: Application,
    private val scope: CoroutineScope,
    private val prefs: Prefs,
    private val loader: PlaylistLoader,
    private val say: (String) -> Unit,
) {
    private val store = MissingSongs(app)

    /** The missing songs not yet dismissed with "Got it". */
    var songs by mutableStateOf<List<MissingSong>>(emptyList())
        private set
    /** The ids of the playlists being watched. */
    var watched by mutableStateOf(prefs.watchedPlaylists.keys)
        private set
    /** The ids of playlists whose songs are being saved for the first time. */
    var saving by mutableStateOf<Set<String>>(emptySet())
        private set
    /** Whether the list of missing songs is showing. */
    var open by mutableStateOf(false)
    /** The song being put back right now, if any. */
    var puttingBack by mutableStateOf<MissingSong?>(null)
        private set
    /** Why the last Put back didn't work, for the list to show. */
    var problem by mutableStateOf<String?>(null)
        private set
    private var lastCheck = 0L

    init {
        // Read now, and again whenever a session or the background check finds something.
        scope.launch { MissingSongs.changes.collect { songs = store.all() } }
    }

    fun refreshWatched() {
        watched = prefs.watchedPlaylists.keys
    }

    fun settingsRestored() = refreshWatched()

    /** Checks the watched playlists while VibeCheck is open, unless that was done a little while ago. */
    fun check() {
        val now = System.currentTimeMillis()
        if (Session.ui.value.running || now - lastCheck < CHECK_AGAIN_MS) return
        lastCheck = now
        scope.launch { MissingSongsCheck.run(app) }
    }

    /** A tap on a playlist's bell: starts or stops watching it. */
    fun toggle(playlist: Playlist) {
        val id = playlist.id
        val before = prefs.watchedPlaylists
        if (id in before) {
            prefs.watchedPlaylists = before - id
            refreshWatched()
            DebugLog.i("Stopped watching a playlist for missing songs")
            scope.launch { store.remove { it.playlistId == id } }
            return
        }
        prefs.watchedPlaylists = before + (id to System.currentTimeMillis())
        refreshWatched()
        DebugLog.i("Started watching a playlist for missing songs")
        // A session keeps its own playlists' songs saved. The next check does it otherwise.
        if (Session.ui.value.running || id in saving) return
        saving = saving + id
        scope.launch {
            try {
                loader.load(playlist)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The next check tries again.
                DebugLog.e("Couldn't save the songs of a playlist to watch", e)
            } finally {
                saving = saving - id
            }
        }
    }

    /** Puts [song] back in its playlist. */
    fun putBack(song: MissingSong) {
        if (puttingBack != null) return
        puttingBack = song
        problem = null
        scope.launch {
            try {
                loader.putBack(song)
                store.putBack(song)
                DebugLog.i("Put a missing song back")
                if (store.all().isEmpty()) {
                    done()
                    say("Put “${song.entry.track.name}” back in ${song.playlistName}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e("Couldn't put a missing song back", e)
                problem = e.message ?: "Couldn't put the song back."
            } finally {
                puttingBack = null
            }
        }
    }

    /** "Got it": the songs have been seen, so the card and the notification go away. */
    fun gotIt() {
        done()
        val seen = songs
        // Only the ones that were on the screen. Another may just have been found.
        scope.launch { store.remove { it in seen } }
    }

    private fun done() {
        open = false
        problem = null
        MissingSongsCheck.clearNotification(app)
    }

    /** Forgets everything here, for logging out. */
    fun forget() {
        done()
        BackgroundChecks.cancel(app)
        prefs.forgetWatchedPlaylists()
        refreshWatched()
        scope.launch {
            store.clear()
            PlaylistWatch.ownRemovals(app).clearAll()
        }
    }

    private companion object {
        const val CHECK_AGAIN_MS = 15 * 60 * 1000L
    }
}
