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
import app.vibecheck.background.BackgroundChecks
import app.vibecheck.data.DebugLog
import app.vibecheck.data.HeardSongs
import app.vibecheck.data.ListenStats
import app.vibecheck.data.PlaylistCache
import app.vibecheck.data.PlaylistWatch
import app.vibecheck.data.Prefs
import app.vibecheck.data.SavedPlaylists
import app.vibecheck.newmusic.NewMusic
import app.vibecheck.session.CarButtons
import app.vibecheck.session.CarService
import app.vibecheck.session.Command
import app.vibecheck.session.Haptic
import app.vibecheck.session.HapticStrength
import app.vibecheck.session.Haptics
import app.vibecheck.session.ListenPlan
import app.vibecheck.session.PlaylistLoader
import app.vibecheck.session.PLAY_TO_END
import app.vibecheck.session.Session
import app.vibecheck.session.SessionConfig
import app.vibecheck.session.SessionService
import app.vibecheck.session.SortOrder
import app.vibecheck.session.TidyQueue
import app.vibecheck.session.canBeEditedBy
import app.vibecheck.session.keepersNamed
import app.vibecheck.session.longTimeCommand
import app.vibecheck.session.planListen
import app.vibecheck.session.quietly
import app.vibecheck.spotify.NotLoggedInException
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.SpotifyAuth
import app.vibecheck.spotify.SpotifyClient
import app.vibecheck.ui.Accent
import app.vibecheck.ui.KeepScreenOn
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
    private val playlistLoader = PlaylistLoader(client, playlistCache, PlaylistWatch(app))

    var clientId by mutableStateOf(prefs.clientId)
        private set
    var loggedIn by mutableStateOf(prefs.isLoggedIn)
        private set
    var playlists by mutableStateOf<List<Playlist>>(emptyList())
        private set
    /** Liked Songs, with how many there are. Spotify leaves it out of [playlists]. 0 means the number isn't known yet. */
    var likedSongs by mutableStateOf(Playlist.LikedSongs)
        private set

    /** Everything Listen can play: Liked Songs and your playlists. */
    val listenChoices: List<Playlist>
        get() = listOf(likedSongs) + playlists

    var loading by mutableStateOf(false)
        private set
    var listenSeconds by mutableIntStateOf(prefs.listenSeconds)
        private set
    var startPercent by mutableIntStateOf(prefs.startPercent)
        private set
    var handsOn by mutableStateOf(prefs.handsOn)
        private set
    var extraSeconds by mutableIntStateOf(prefs.extraSeconds)
        private set
    var longExtraSeconds by mutableIntStateOf(prefs.longExtraSeconds)
        private set
    var showButtonLabels by mutableStateOf(prefs.showButtonLabels)
        private set
    var keepScreenOn by mutableStateOf(KeepScreenOn.fromName(prefs.keepScreenOn))
        private set
    var carButtons by mutableStateOf(CarButtons.fromName(prefs.carButtons))
        private set
    var hapticStrength by mutableStateOf(HapticStrength.fromName(prefs.hapticStrength))
        private set
    var nudgeBeforeSkip by mutableStateOf(prefs.nudgeBeforeSkip)
        private set
    private val haptics = Haptics(app)
    var voiceCommands by mutableStateOf(prefs.voiceCommands)
        private set
    var voiceTones by mutableStateOf(prefs.voiceTones)
        private set
    var accent by mutableStateOf(Accent.fromName(prefs.accent))
        private set

    fun updateAccent(choice: Accent) {
        accent = choice
        prefs.accent = choice.name
    }

    fun closeSummary() {
        prefs.sessionSummary = null
        Session.update { it.copy(summary = null) }
    }

    /** A one-time message for the snackbar. */
    var message by mutableStateOf<String?>(null)

    private var myUserId: String? = null

    private val savedPlaylists = SavedPlaylists(app)
    /** When [playlists] last came from Spotify (milliseconds since 1970). */
    private var playlistsLoadedAt = 0L

    init {
        // A session may have ended since VibeCheck was last open.
        prefs.sessionSummary?.let { saved ->
            Session.update { if (it.running || it.summary != null) it else it.copy(summary = saved) }
        }
        // The list saved last time shows at once, so Listen doesn't wait for Spotify.
        if (loggedIn) {
            savedPlaylists.load()?.let {
                myUserId = it.userId
                playlists = it.playlists
                playlistsLoadedAt = it.savedAt
                likedSongs = Playlist.LikedSongs.copy(trackCount = it.likedCount)
            }
        }
    }

    /** Playlists you can add songs to: your own and collaborative ones. */
    val editablePlaylists: List<Playlist>
        get() = playlists.filter { canEdit(it) }

    fun canEdit(playlist: Playlist) = playlist.canBeEditedBy(myUserId)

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
        get() = listenChoices.firstOrNull { it.id == defaultPlaylistId }

    /** The same, if songs can be added to it. New music's songs go there unless you pick another place. */
    val listenPlaceToAdd: Playlist?
        get() = defaultPlaylist?.takeIf { listening -> listening.isLikedSongs || editablePlaylists.any { it.id == listening.id } }

    fun updateDefaultPlaylist(playlist: Playlist) {
        defaultPlaylistId = playlist.id
        defaultPlaylistName = playlist.name
        prefs.defaultPlaylistId = playlist.id
        prefs.defaultPlaylistName = playlist.name
        reloadSongs = false
        refreshHeardCount()
        // Until a bell is tapped, the Listen playlist is the one being watched.
        missing.refreshWatched()
        VibeCheckWidget.refreshIdle(getApplication<Application>())
        CarService.refresh()
    }

    /** True once the tip about holding Listen has been shown, or Listen has been held. */
    var holdListenTipDone by mutableStateOf(prefs.holdListenTipDone)
        private set

    fun finishHoldListenTip() {
        if (holdListenTipDone) return
        holdListenTipDone = true
        prefs.holdListenTipDone = true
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

    /** When each playlist was last listened to, by playlist id. Refreshed with [refreshLastHeard]. */
    var lastHeard by mutableStateOf<Map<String, Long>>(emptyMap())
        private set

    fun refreshLastHeard() {
        viewModelScope.launch {
            try {
                lastHeard = ListenStats.lastHeard()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Only the order of the list on Home depends on it.
                DebugLog.e("Couldn't read when playlists were last played", e)
            }
        }
    }

    /**
     * Asks Spotify how many songs the Listen playlist holds now, so Home shows the right number
     * after a session took some out, or after songs were added in Spotify. It's one small request.
     * If it fails, the number already showing stays.
     */
    fun refreshSongCount() {
        val id = defaultPlaylist?.id ?: return
        viewModelScope.launch {
            try {
                // The last songs of a session may still be on their way out of the playlist.
                TidyQueue.waitUntilDone(LAST_CLEAN_UP_MS)
                val count = client.playlistVersion(id)?.total ?: return@launch
                // Null if you logged out while Spotify was answering.
                val shown = listenChoices.firstOrNull { it.id == id } ?: return@launch
                if (shown.trackCount == count) return@launch
                DebugLog.i("The Listen playlist now holds $count songs (was ${shown.trackCount})")
                if (shown.isLikedSongs) likedSongs = shown.copy(trackCount = count)
                val updated = playlists.map { if (it.id == id) it.copy(trackCount = count) else it }
                playlists = updated
                val owner = myUserId ?: return@launch
                // Only this one number is new, so the list as a whole keeps its age.
                val loadedAt = playlistsLoadedAt
                val liked = likedSongs.trackCount
                withContext(Dispatchers.IO) { savedPlaylists.save(owner, updated, loadedAt, liked) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.i("Couldn't refresh the number of songs: ${e.javaClass.simpleName}")
            }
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

    /** Whether songs skipped while listening to Liked Songs are unliked. */
    var unlikeSkipped by mutableStateOf(prefs.unlikeSkipped)
        private set

    fun updateUnlikeSkipped(on: Boolean) {
        unlikeSkipped = on
        prefs.unlikeSkipped = on
        DebugLog.i("Unliking skipped songs turned ${if (on) "on" else "off"} in Settings")
    }

    private var keepersId by mutableStateOf(prefs.keepersId)

    /** Where kept songs go when cleaning up, if it still exists. */
    val keepers: Playlist?
        get() = playlists.keepersNamed(keepersId)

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

    /** Whether holding Keep opens the list of playlists to keep a song in. */
    var holdKeep by mutableStateOf(prefs.holdKeep)
        private set

    fun updateHoldKeep(on: Boolean) {
        holdKeep = on
        prefs.holdKeep = on
    }

    /** The playlists last picked from that list, newest first, and when. */
    var keptInLately by mutableStateOf(prefs.keptInLately)
        private set

    /** Keeps the song at [position] in [places] instead of the usual place, and moves on to the next one. */
    fun keepIn(position: Int, places: List<Playlist>) {
        Session.send(Command.KeepIn(position, places))
        rememberPlaces(places)
    }

    /** Puts [places] at the top of the list the next time. */
    fun rememberPlaces(places: List<Playlist>) {
        val now = System.currentTimeMillis()
        val picked = places.map { it.id to now }
        keptInLately = (picked + keptInLately.filter { (id, _) -> places.none { it.id == id } }).take(KEPT_IN_LATELY)
        prefs.keptInLately = keptInLately
    }

    /** Set when the widget's Listen button opened the app. The home screen starts listening once playlists load. */
    var listenRequested by mutableStateOf(false)

    /** Load the default playlist's songs from Spotify next time, even if a saved copy looks current. */
    var reloadSongs by mutableStateOf(false)

    /** What the Listen button starts, or a reason it can't start yet. */
    fun listenConfig(): Result<SessionConfig> {
        if (defaultPlaylist == null && loading) return Result.failure(IllegalStateException("Still loading your playlists…"))
        val plan = planListen(playlists, myUserId, defaultPlaylistId, cleanUp, keepersId, sortOrder, reloadSongs, unlikeSkipped)
        return when (plan) {
            is ListenPlan.Ready -> Result.success(plan.config)
            is ListenPlan.NotYet -> Result.failure(IllegalStateException(plan.problem.message))
        }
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
                BackgroundChecks.schedule(getApplication<Application>())
                // Connecting again is also how New music gets its permission.
                newMusic.open(getApplication<Application>())
            } else {
                message = error
            }
            follows.backFromSpotify(connected = error == null)
        }
    }

    // ---------- The other pages ----------

    /** New music: what the artists you follow released lately. */
    val newMusic = NewMusicPage(viewModelScope, prefs, client, playlistLoader, heardSongs) { keepers }

    /** The Follow buttons on the song card and in Stats. */
    val follows = Follows(app, viewModelScope, prefs, client) { message = it }

    init {
        // Home loads who you follow too, but VibeCheck can also open straight onto a song that's
        // playing, and its button has to know whether you follow the artist.
        if (loggedIn) NewMusic.showSaved(app)
    }

    /** History: the list, its limits, and putting songs back. */
    val historyPage = HistoryPage(viewModelScope, prefs, client, playlistLoader, { playlists }, { keepers }, { message = it })

    /** Stats: the report and its genres. */
    val stats = StatsPage(viewModelScope, prefs, client) { message = it }

    /** Songs that went missing from the playlists being watched, and which playlists those are. */
    val missing = MissingPage(app, viewModelScope, prefs, playlistLoader) { message = it }

    init {
        if (loggedIn) BackgroundChecks.schedule(app)
    }

    /** Finding and installing a newer VibeCheck. */
    val updates = AppUpdates(viewModelScope, prefs)

    /** Saving a backup file and restoring from one. */
    val backup = BackupPage(app, viewModelScope, prefs, heardSongs, { message = it }, ::settingsRestored)

    /** Reads every setting again once a backup is restored, so each page shows what's saved now. */
    private fun settingsRestored() {
        listenSeconds = prefs.listenSeconds
        startPercent = prefs.startPercent
        handsOn = prefs.handsOn
        extraSeconds = prefs.extraSeconds
        longExtraSeconds = prefs.longExtraSeconds
        showButtonLabels = prefs.showButtonLabels
        keepScreenOn = KeepScreenOn.fromName(prefs.keepScreenOn)
        carButtons = CarButtons.fromName(prefs.carButtons)
        hapticStrength = HapticStrength.fromName(prefs.hapticStrength)
        nudgeBeforeSkip = prefs.nudgeBeforeSkip
        voiceTones = prefs.voiceTones
        accent = Accent.fromName(prefs.accent)
        sortOrder = SortOrder.fromName(prefs.sortOrder)
        defaultPlaylistId = prefs.defaultPlaylistId
        defaultPlaylistName = prefs.defaultPlaylistName
        cleanUp = prefs.cleanUp
        unlikeSkipped = prefs.unlikeSkipped
        keepersId = prefs.keepersId
        holdKeep = prefs.holdKeep
        keptInLately = prefs.keptInLately
        reloadSongs = false
        DebugLog.i("Clean-up is ${if (cleanUp) "on" else "off"} after restoring a backup")
        refreshHeardCount()
        historyPage.settingsRestored()
        missing.settingsRestored()
        stats.settingsRestored()
        newMusic.settingsRestored()
        VibeCheckWidget.refreshIdle(getApplication<Application>())
        CarService.refresh()
    }

    /** True when the songs of [playlist] are saved on the phone from an earlier session. */
    fun hasSavedSongs(playlist: Playlist) = playlistCache.has(playlist.id)

    fun logOut() {
        prefs.clearTokens()
        playlistCache.clearAll()
        historyPage.deleteAll()
        newMusic.forget(getApplication<Application>())
        heardCount = 0
        viewModelScope.launch { heardSongs.clearAll() }
        missing.forget()
        closeSummary()
        loggedIn = false
        forgetPlaylists()
    }

    private fun forgetPlaylists() {
        playlists = emptyList()
        likedSongs = Playlist.LikedSongs
        myUserId = null
        playlistsLoadedAt = 0L
        savedPlaylists.clear()
        CarService.refresh()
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
                // Only a number in the list, so the playlists don't wait on it going well.
                val liked = quietly { client.playlistVersion(Playlist.LIKED_SONGS_ID) }?.total ?: likedSongs.trackCount
                // Logged out while Spotify was answering: the list belongs to nobody now.
                if (!loggedIn) return@launch
                val now = System.currentTimeMillis()
                myUserId = userId
                playlists = loaded
                likedSongs = Playlist.LikedSongs.copy(trackCount = liked)
                playlistsLoadedAt = now
                withContext(Dispatchers.IO) { savedPlaylists.save(userId, loaded, now, liked) }
                CarService.refresh()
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

    /** Turns hands-on mode on or off, for the song playing now too. */
    fun updateHandsOn(on: Boolean) {
        handsOn = on
        prefs.handsOn = on
        Session.send(Command.HandsOn(on))
    }

    /** Goes to another part of the song at [position]. The bar moves right away, before Spotify does. */
    fun jumpTo(position: Int, seconds: Int) {
        Session.update { if (it.position == position && it.songSeconds != null) it.copy(songSeconds = seconds) else it }
        Session.send(Command.JumpTo(position, seconds))
    }

    fun updateShowButtonLabels(show: Boolean) {
        showButtonLabels = show
        prefs.showButtonLabels = show
    }

    fun updateKeepScreenOn(choice: KeepScreenOn) {
        keepScreenOn = choice
        prefs.keepScreenOn = choice.name
    }

    fun updateCarButtons(choice: CarButtons) {
        carButtons = choice
        prefs.carButtons = choice.name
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

    /** Turns voice commands on or off, for the session playing now too. */
    fun updateVoiceCommands(on: Boolean) {
        voiceCommands = on
        prefs.voiceCommands = on
        SessionService.refreshVoice(getApplication<Application>())
    }

    fun updateVoiceTones(on: Boolean) {
        voiceTones = on
        prefs.voiceTones = on
    }

    fun updateExtraSeconds(seconds: Int) {
        extraSeconds = seconds
        prefs.extraSeconds = seconds
    }

    /** 0 turns the long add-time button off, and [PLAY_TO_END] makes it play songs to their end. */
    fun updateLongExtraSeconds(seconds: Int) {
        longExtraSeconds = seconds
        prefs.longExtraSeconds = seconds
        // The button that brings the countdown back is gone now, so this does it.
        if (seconds != PLAY_TO_END && Session.ui.value.toEnd) Session.send(Command.PlayToEnd(false))
    }

    /** Gives the song playing now [extraSeconds] more before it's skipped. */
    fun addTime() = Session.send(Command.AddTime(extraSeconds))

    /** Gives the song playing now [longExtraSeconds] more, or lets it play to its end. */
    fun addLongTime() {
        longTimeCommand(longExtraSeconds, Session.ui.value)?.let { Session.send(it) }
    }

    fun updateStartPercent(percent: Int) {
        if (percent == startPercent) return
        startPercent = percent
        prefs.startPercent = percent
        Session.send(Command.ChangeStart(percent))
    }
}

/** What a Spotify song link starts with, before its id. */


/** How many of the playlists last picked for a song are remembered, to show first the next time. */
private const val KEPT_IN_LATELY = 5

/** How long the count of songs on Home waits for a session's last playlist changes. */
private const val LAST_CLEAN_UP_MS = 60_000L
