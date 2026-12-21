package app.vibecheck

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.vibecheck.data.DebugLog
import app.vibecheck.data.HistoryItem
import app.vibecheck.data.PlaylistCache
import app.vibecheck.data.SongHistory
import app.vibecheck.data.Prefs
import app.vibecheck.session.Command
import app.vibecheck.session.Session
import app.vibecheck.session.SessionConfig
import app.vibecheck.session.SessionService
import app.vibecheck.session.SortOrder
import app.vibecheck.spotify.NotLoggedInException
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.SpotifyAuth
import app.vibecheck.spotify.SpotifyClient
import app.vibecheck.spotify.SpotifyException
import app.vibecheck.update.UpdateInfo
import app.vibecheck.update.Updater
import app.vibecheck.ui.Accent
import app.vibecheck.widget.VibeCheckWidget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = Prefs(app)
    private val playlistCache = PlaylistCache(app)
    private val client = SpotifyClient.get(app)

    var clientId by mutableStateOf(prefs.clientId)
        private set
    var loggedIn by mutableStateOf(prefs.isLoggedIn)
        private set
    var playlists by mutableStateOf<List<Playlist>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var listenSeconds by mutableIntStateOf(prefs.listenSeconds)
        private set
    var startPercent by mutableIntStateOf(prefs.startPercent)
        private set
    var extraSeconds by mutableIntStateOf(prefs.extraSeconds)
        private set
    var showButtonLabels by mutableStateOf(prefs.showButtonLabels)
        private set
    var accent by mutableStateOf(Accent.fromName(prefs.accent))
        private set

    fun updateAccent(choice: Accent) {
        accent = choice
        prefs.accent = choice.name
    }

    /** A one-time message for the snackbar. */
    var message by mutableStateOf<String?>(null)

    private var myUserId: String? = null

    /** Playlists you can add songs to: your own and collaborative ones. */
    val editablePlaylists: List<Playlist>
        get() = playlists.filter { canEdit(it) }

    fun canEdit(playlist: Playlist) = playlist.ownerId == myUserId || playlist.collaborative

    var sortOrder by mutableStateOf(SortOrder.fromName(prefs.sortOrder))
        private set

    fun updateSortOrder(order: SortOrder) {
        sortOrder = order
        prefs.sortOrder = order.name
    }

    // ---------- What the Listen button plays ----------

    var defaultPlaylistId by mutableStateOf(prefs.defaultPlaylistId)
        private set
    var defaultPlaylistName by mutableStateOf(prefs.defaultPlaylistName)
        private set

    /** The default playlist, once playlists have loaded. */
    val defaultPlaylist: Playlist?
        get() = playlists.firstOrNull { it.id == defaultPlaylistId }

    fun updateDefaultPlaylist(playlist: Playlist) {
        defaultPlaylistId = playlist.id
        defaultPlaylistName = playlist.name
        prefs.defaultPlaylistId = playlist.id
        prefs.defaultPlaylistName = playlist.name
        reloadSongs = false
        VibeCheckWidget.refreshIdle(getApplication<Application>())
    }

    var cleanUp by mutableStateOf(prefs.cleanUp)
        private set

    init {
        // Noted each time the app opens, so the debug log shows if clean-up ever switches off on its own.
        DebugLog.i("Clean-up is ${if (cleanUp) "on" else "off"}")
    }

    fun updateCleanUp(on: Boolean) {
        cleanUp = on
        prefs.cleanUp = on
        DebugLog.i("Clean-up turned ${if (on) "on" else "off"} in Settings")
    }

    private var keepersId by mutableStateOf(prefs.keepersId)

    /** Where kept songs go when cleaning up, if it still exists. */
    val keepers: Playlist?
        get() = keepersId?.let { id ->
            if (id == Playlist.LIKED_SONGS_ID) Playlist.LikedSongs else playlists.firstOrNull { it.id == id }
        }

    fun updateKeepers(playlist: Playlist) {
        keepersId = playlist.id
        prefs.keepersId = playlist.id
        DebugLog.i("Kept songs will go to ${if (playlist.isLikedSongs) "Liked Songs" else "a playlist"}")
    }

    /** Set when the widget's Listen button opened the app. The home screen starts listening once playlists load. */
    var listenRequested by mutableStateOf(false)

    /** Load the default playlist's songs from Spotify next time, even if a saved copy looks current. */
    var reloadSongs by mutableStateOf(false)

    /**
     * What the Listen button starts, or a reason it can't start yet.
     * Clean-up only applies to playlists you can edit.
     */
    fun listenConfig(): Result<SessionConfig> {
        val playlist = defaultPlaylist
            ?: return Result.failure(IllegalStateException(if (loading) "Still loading your playlists…" else "Pick a playlist in Settings first."))
        val cleaning = cleanUp && canEdit(playlist)
        if (cleaning && keepers == null) return Result.failure(IllegalStateException("Pick where kept songs go in Settings first."))
        return Result.success(SessionConfig(playlist, sortOrder, 1, if (cleaning) keepers else null, reloadSongs))
    }

    fun startSession(context: Context, config: SessionConfig) {
        reloadSongs = false
        SessionService.start(context, config)
    }

    /** Makes a new private playlist for kept songs. */
    fun createKeepersPlaylist(name: String, onCreated: (Playlist?) -> Unit) {
        val owner = myUserId ?: return onCreated(null)
        viewModelScope.launch {
            try {
                val created = client.createPlaylist(name, owner)
                playlists = listOf(created) + playlists
                onCreated(created)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "Couldn't create the playlist."
                onCreated(null)
            }
        }
    }

    fun saveClientId(id: String) {
        prefs.clientId = id
        clientId = id
    }

    fun changeClientId() {
        prefs.clearTokens()
        prefs.clientId = null
        clientId = null
        loggedIn = false
    }

    fun onLoginRedirect(uri: Uri) {
        viewModelScope.launch {
            val error = SpotifyAuth.finishLogin(getApplication<Application>(), uri)
            if (error == null) {
                loggedIn = true
                loadPlaylists()
            } else {
                message = error
            }
        }
    }

    /** The last 100 songs kept or skipped, newest first. Refreshed with [loadHistory]. */
    var history by mutableStateOf<List<HistoryItem>>(emptyList())
        private set
    /** The History item being put back right now, if any. */
    var restoring by mutableStateOf<Long?>(null)
        private set

    fun loadHistory() {
        viewModelScope.launch { history = withContext(Dispatchers.IO) { SongHistory.all() } }
    }

    /** Puts a removed song back into the playlist it came from, where it was if possible. */
    fun putBack(item: HistoryItem) {
        if (restoring != null || !item.removed || item.restored) return
        restoring = item.time
        viewModelScope.launch {
            try {
                try {
                    client.addToPlaylist(item.sourceId, item.trackUri, item.position)
                } catch (e: SpotifyException) {
                    // The playlist may be shorter now than when the song was taken out. Add it at the end.
                    if (item.position == null || e.status != 400) throw e
                    client.addToPlaylist(item.sourceId, item.trackUri)
                }
                // The saved copy of that playlist doesn't have this song, so load it fresh next time.
                playlistCache.delete(item.sourceId)
                withContext(Dispatchers.IO) { SongHistory.markRestored(item.time) }
                DebugLog.i("Put a song back from History")
                message = "Put “${item.trackName}” back in ${item.sourceName}"
                history = withContext(Dispatchers.IO) { SongHistory.all() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e("Couldn't put a song back from History", e)
                message = e.message ?: "Couldn't put the song back."
            } finally {
                restoring = null
            }
        }
    }

    /** True when the songs of [playlist] are saved on the phone from an earlier session. */
    fun hasSavedSongs(playlist: Playlist) = playlistCache.has(playlist.id)

    fun logOut() {
        prefs.clearTokens()
        playlistCache.clearAll()
        SongHistory.clear()
        history = emptyList()
        loggedIn = false
        playlists = emptyList()
        myUserId = null
    }

    fun loadPlaylists() {
        if (loading) return
        viewModelScope.launch {
            loading = true
            try {
                myUserId = client.currentUserId()
                playlists = client.playlists()
            } catch (e: CancellationException) {
                throw e
            } catch (e: NotLoggedInException) {
                loggedIn = false
                message = e.message
            } catch (e: Exception) {
                message = e.message ?: "Couldn't load your playlists."
            } finally {
                loading = false
            }
        }
    }

    // ---------- App updates ----------

    var update by mutableStateOf<UpdateInfo?>(null)
        private set
    /** Download progress from 0 to 1 while an update downloads, otherwise null. */
    var updateProgress by mutableStateOf<Float?>(null)
        private set
    var checkingForUpdate by mutableStateOf(false)
        private set

    /**
     * Looks for an update each time the app opens. A check within the last minute is reused so
     * quickly switching apps doesn't hit GitHub over and over; [force] (the Check for updates
     * button) always checks.
     */
    fun checkForUpdate(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (checkingForUpdate || updateProgress != null || (!force && now - prefs.lastUpdateCheck < 60 * 1000L)) return
        viewModelScope.launch {
            checkingForUpdate = true
            try {
                update = Updater.check()
                prefs.lastUpdateCheck = now
                if (force && update == null) message = "You're on the latest version."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (force) message = e.message ?: "Couldn't check for updates."
            } finally {
                checkingForUpdate = false
            }
        }
    }

    fun installUpdate(context: Context) {
        val info = update ?: return
        if (updateProgress != null) return
        viewModelScope.launch {
            updateProgress = 0f
            try {
                val apk = Updater.download(context, info) { updateProgress = it }
                Updater.install(context, apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "The update didn't download."
            } finally {
                updateProgress = null
            }
        }
    }

    fun updateListenSeconds(seconds: Int) {
        if (seconds == listenSeconds) return
        listenSeconds = seconds
        prefs.listenSeconds = seconds
        Session.send(Command.ChangeListen(seconds))
    }

    fun updateShowButtonLabels(show: Boolean) {
        showButtonLabels = show
        prefs.showButtonLabels = show
    }

    fun updateExtraSeconds(seconds: Int) {
        extraSeconds = seconds
        prefs.extraSeconds = seconds
    }

    /** Gives the song playing now [extraSeconds] more before it's skipped. */
    fun addTime() = Session.send(Command.AddTime(extraSeconds))

    fun updateStartPercent(percent: Int) {
        if (percent == startPercent) return
        startPercent = percent
        prefs.startPercent = percent
        Session.send(Command.ChangeStart(percent))
    }
}
