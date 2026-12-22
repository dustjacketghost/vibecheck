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
import app.vibecheck.data.HeardSongs
import app.vibecheck.data.PlaylistCache
import app.vibecheck.data.Prefs
import app.vibecheck.data.SavedPlaylists
import app.vibecheck.session.Command
import app.vibecheck.session.Haptic
import app.vibecheck.session.HapticStrength
import app.vibecheck.session.Haptics
import app.vibecheck.session.PlaylistLoader
import app.vibecheck.session.Session
import app.vibecheck.session.SessionConfig
import app.vibecheck.session.SessionService
import app.vibecheck.session.SortOrder
import app.vibecheck.spotify.NotLoggedInException
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.SpotifyAuth
import app.vibecheck.spotify.SpotifyClient
import app.vibecheck.ui.Accent
import app.vibecheck.widget.VibeCheckWidget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = Prefs(app)
    private val playlistCache = PlaylistCache(app)
    private val heardSongs = HeardSongs(app)
    private val client = SpotifyClient.get(app)
    private val playlistLoader = PlaylistLoader(client, playlistCache)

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
    var longExtraSeconds by mutableIntStateOf(prefs.longExtraSeconds)
        private set
    var showButtonLabels by mutableStateOf(prefs.showButtonLabels)
        private set
    var hapticStrength by mutableStateOf(HapticStrength.fromName(prefs.hapticStrength))
        private set
    var nudgeBeforeSkip by mutableStateOf(prefs.nudgeBeforeSkip)
        private set
    private val haptics = Haptics(app)
    var accent by mutableStateOf(Accent.fromName(prefs.accent))
        private set

    fun updateAccent(choice: Accent) {
        accent = choice
        prefs.accent = choice.name
    }

    /** A one-time message for the snackbar. */
    var message by mutableStateOf<String?>(null)

    private var myUserId: String? = null

    private val savedPlaylists = SavedPlaylists(app)
    /** When [playlists] last came from Spotify (milliseconds since 1970). */
    private var playlistsLoadedAt = 0L

    init {
        // The list saved last time shows at once, so Listen doesn't wait for Spotify.
        if (loggedIn) {
            savedPlaylists.load()?.let {
                myUserId = it.userId
                playlists = it.playlists
                playlistsLoadedAt = it.savedAt
            }
        }
    }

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
        refreshHeardCount()
        VibeCheckWidget.refreshIdle(getApplication<Application>())
    }

    /**
     * How many songs of the Listen playlist you've already kept or skipped and that are still in
     * it. Listen leaves those out. Refreshed with [refreshHeardCount].
     */
    var heardCount by mutableIntStateOf(0)
        private set

    fun refreshHeardCount() {
        val id = defaultPlaylistId
        viewModelScope.launch {
            val count = if (id == null) 0 else heardSongs.count(id)
            // The playlist may have been changed in Settings while the count was read.
            if (id == defaultPlaylistId) heardCount = count
        }
    }

    /** Start over: Listen plays every song of the Listen playlist again. */
    fun forgetHeardSongs() {
        val id = defaultPlaylistId ?: return
        heardCount = 0
        viewModelScope.launch {
            heardSongs.clear(id)
            DebugLog.i("Start over: forgot which songs of the Listen playlist were kept or skipped")
        }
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

    /**
     * Where kept songs go while listening to [playlist]. Null if nothing is picked, or if the pick
     * is [playlist] itself: a kept song is added there and then taken out of the playlist being
     * played, which would remove the copy just added too.
     */
    fun keepersFor(playlist: Playlist): Playlist? = keepers?.takeIf { it.id != playlist.id }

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
        val target = if (cleaning) keepersFor(playlist) else null
        if (cleaning && target == null) {
            val problem = if (keepers == null) {
                "Pick where kept songs go in Settings first."
            } else {
                "Kept songs can't move to the playlist you're listening to. Pick another place for them in Settings."
            }
            return Result.failure(IllegalStateException(problem))
        }
        return Result.success(SessionConfig(playlist, sortOrder, target, reloadSongs))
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
        forgetPlaylists()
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

    // ---------- The other pages ----------

    /** History: the list, its limits, and putting songs back. */
    val historyPage = HistoryPage(viewModelScope, prefs, client, playlistCache, playlistLoader, { playlists }, { keepers }, { message = it })

    /** Stats: the report and its genres. */
    val stats = StatsPage(viewModelScope, prefs, client) { message = it }

    /** Finding and installing a newer VibeCheck. */
    val updates = AppUpdates(viewModelScope, prefs)

    /** Saving a backup file and restoring from one. */
    val backup = BackupPage(app, viewModelScope, prefs, heardSongs, { message = it }, ::settingsRestored)

    /** Reads every setting again once a backup is restored, so each page shows what's saved now. */
    private fun settingsRestored() {
        listenSeconds = prefs.listenSeconds
        startPercent = prefs.startPercent
        extraSeconds = prefs.extraSeconds
        longExtraSeconds = prefs.longExtraSeconds
        showButtonLabels = prefs.showButtonLabels
        hapticStrength = HapticStrength.fromName(prefs.hapticStrength)
        nudgeBeforeSkip = prefs.nudgeBeforeSkip
        accent = Accent.fromName(prefs.accent)
        sortOrder = SortOrder.fromName(prefs.sortOrder)
        defaultPlaylistId = prefs.defaultPlaylistId
        defaultPlaylistName = prefs.defaultPlaylistName
        cleanUp = prefs.cleanUp
        keepersId = prefs.keepersId
        reloadSongs = false
        DebugLog.i("Clean-up is ${if (cleanUp) "on" else "off"} after restoring a backup")
        refreshHeardCount()
        historyPage.settingsRestored()
        stats.settingsRestored()
        VibeCheckWidget.refreshIdle(getApplication<Application>())
    }

    /** True when the songs of [playlist] are saved on the phone from an earlier session. */
    fun hasSavedSongs(playlist: Playlist) = playlistCache.has(playlist.id)

    fun logOut() {
        prefs.clearTokens()
        playlistCache.clearAll()
        historyPage.deleteAll()
        heardCount = 0
        viewModelScope.launch { heardSongs.clearAll() }
        loggedIn = false
        forgetPlaylists()
    }

    private fun forgetPlaylists() {
        playlists = emptyList()
        myUserId = null
        playlistsLoadedAt = 0L
        savedPlaylists.clear()
    }

    private var refreshingPlaylists = false

    /**
     * Gets your playlists from Spotify and saves the list on the phone. With [quiet], it happens
     * in the background: the list already showing stays usable, and a failure isn't announced.
     */
    fun loadPlaylists(quiet: Boolean = false) {
        if (loading || refreshingPlaylists) return
        viewModelScope.launch {
            if (quiet) refreshingPlaylists = true else loading = true
            try {
                val userId = client.currentUserId()
                val loaded = client.playlists()
                // Logged out while Spotify was answering: the list belongs to nobody now.
                if (!loggedIn) return@launch
                val now = System.currentTimeMillis()
                myUserId = userId
                playlists = loaded
                playlistsLoadedAt = now
                withContext(Dispatchers.IO) { savedPlaylists.save(userId, loaded, now) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: NotLoggedInException) {
                loggedIn = false
                message = e.message
            } catch (e: Exception) {
                if (quiet) {
                    DebugLog.i("Couldn't refresh the list of playlists: ${e.javaClass.simpleName}")
                } else {
                    message = e.message ?: "Couldn't load your playlists."
                }
            } finally {
                loading = false
                refreshingPlaylists = false
            }
        }
    }

    /** Refreshes the saved list of playlists in the background if it's older than [maxAgeMs]. */
    fun refreshPlaylistsIfOlderThan(maxAgeMs: Long) {
        if (playlists.isNotEmpty() && System.currentTimeMillis() - playlistsLoadedAt > maxAgeMs) loadPlaylists(quiet = true)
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

    /** Vibrates for something just tapped or swiped, unless vibration is off. */
    fun vibrate(haptic: Haptic) = haptics.play(haptic)

    /** Also plays a sample, so the strengths can be compared by feel. */
    fun updateHapticStrength(strength: HapticStrength) {
        hapticStrength = strength
        prefs.hapticStrength = strength.name
        haptics.play(Haptic.KEEP)
    }

    /** Turning it on plays the nudge once, to show what to expect. */
    fun updateNudgeBeforeSkip(on: Boolean) {
        nudgeBeforeSkip = on
        prefs.nudgeBeforeSkip = on
        if (on) haptics.play(Haptic.NUDGE)
    }

    fun updateExtraSeconds(seconds: Int) {
        extraSeconds = seconds
        prefs.extraSeconds = seconds
    }

    /** 0 turns the long add-time button off. */
    fun updateLongExtraSeconds(seconds: Int) {
        longExtraSeconds = seconds
        prefs.longExtraSeconds = seconds
    }

    /** Gives the song playing now [extraSeconds] more before it's skipped. */
    fun addTime() = Session.send(Command.AddTime(extraSeconds))

    /** Gives the song playing now [longExtraSeconds] more before it's skipped. */
    fun addLongTime() {
        if (longExtraSeconds > 0) Session.send(Command.AddTime(longExtraSeconds))
    }

    fun updateStartPercent(percent: Int) {
        if (percent == startPercent) return
        startPercent = percent
        prefs.startPercent = percent
        Session.send(Command.ChangeStart(percent))
    }
}

/** What a Spotify song link starts with, before its id. */

