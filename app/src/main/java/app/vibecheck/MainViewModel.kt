package app.vibecheck

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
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
import app.vibecheck.data.HistoryStats
import app.vibecheck.data.SongHistory
import app.vibecheck.data.ListenStats
import app.vibecheck.data.StatsPeriod
import app.vibecheck.data.StatsReport
import app.vibecheck.data.Prefs
import app.vibecheck.data.SavedPlaylists
import app.vibecheck.session.Command
import app.vibecheck.session.Haptic
import app.vibecheck.session.HapticStrength
import app.vibecheck.session.Haptics
import app.vibecheck.session.PlaylistContents
import app.vibecheck.session.PlaylistLoader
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What Settings shows after checking for updates by hand. */
enum class UpdateCheck { NONE, UP_TO_DATE, FAILED }

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = Prefs(app)
    private val playlistCache = PlaylistCache(app)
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
        return Result.success(SessionConfig(playlist, sortOrder, 1, target, reloadSongs))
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

    /** Every song kept or skipped, newest first. Refreshed with [loadHistory]. */
    var history by mutableStateOf<List<HistoryItem>>(emptyList())
        private set
    /** The History item being changed right now (put back, kept, unkept or played), if any. */
    var restoring by mutableStateOf<Long?>(null)
        private set
    /** A short note shown at the bottom of History, with an Undo when the change can be taken back. */
    var historyNotice by mutableStateOf<HistoryNotice?>(null)

    /** How History is shown: a HistoryView name (list, cover wall or timeline). Remembered between visits. */
    var historyView by mutableStateOf(prefs.historyView)
        private set

    fun updateHistoryView(name: String) {
        historyView = name
        prefs.historyView = name
    }

    /** History's limits from Settings: days, songs and megabytes to keep, 0 = no limit. */
    var historyMaxDays by mutableStateOf(prefs.historyMaxDays)
        private set
    var historyMaxSongs by mutableStateOf(prefs.historyMaxSongs)
        private set
    var historyMaxMb by mutableStateOf(prefs.historyMaxMb)
        private set
    /** How many songs History holds and how much room they take, for Settings. */
    var historyStats by mutableStateOf<HistoryStats?>(null)
        private set

    /**
     * Runs History work that reads or changes its database. If the database fails, the person
     * gets a message and the app stays open.
     */
    private fun historyWork(failure: String, work: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e(failure, e)
                message = "$failure. Try again, and share the debug log if it keeps happening."
            }
        }
    }

    fun loadHistoryStats() {
        historyWork("Couldn't read History's size") { historyStats = withContext(Dispatchers.IO) { SongHistory.stats() } }
    }

    /** How many songs new limits would drop right away, so Settings can ask first. Null if History couldn't be read. */
    suspend fun songsPastLimits(days: Int, songs: Int, mb: Int): Int? = try {
        withContext(Dispatchers.IO) { SongHistory.countPastLimits(days, songs, mb) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        DebugLog.e("Couldn't count the songs past History's limits", e)
        message = "Couldn't read History. Try again, and share the debug log if it keeps happening."
        null
    }

    fun updateHistoryLimits(days: Int, songs: Int, mb: Int) {
        historyMaxDays = days
        historyMaxSongs = songs
        historyMaxMb = mb
        prefs.historyMaxDays = days
        prefs.historyMaxSongs = songs
        prefs.historyMaxMb = mb
        historyWork("Couldn't apply History's new limits") {
            withContext(Dispatchers.IO) { SongHistory.trim() }
            history = withContext(Dispatchers.IO) { SongHistory.all() }
            historyStats = withContext(Dispatchers.IO) { SongHistory.stats() }
        }
    }

    fun clearHistory() {
        historyWork("Couldn't clear History") {
            withContext(Dispatchers.IO) { SongHistory.clear() }
            history = emptyList()
            historyStats = withContext(Dispatchers.IO) { SongHistory.stats() }
            DebugLog.i("Cleared History")
        }
    }

    fun loadHistory() {
        historyWork("Couldn't open History") {
            history = withContext(Dispatchers.IO) { SongHistory.all() }
            lookUpExplicit()
        }
    }

    /** Loads History again after listening adds a song or takes one back, while History is open. */
    fun refreshHistory() {
        historyWork("Couldn't refresh History") { history = withContext(Dispatchers.IO) { SongHistory.all() } }
    }

    /**
     * Songs saved to History before version 0.2.13 don't say whether they're explicit. Asks
     * Spotify about the newest 50 of them each time History opens, until all are filled in.
     * It's one request of 50, because Spotify counts every song asked about against what it
     * allows the app. A song Spotify doesn't know any more is saved as not explicit, so it isn't
     * asked about again.
     */
    private suspend fun lookUpExplicit() {
        val uris = history.asSequence()
            .filter { it.explicit == null && it.trackUri.startsWith(TRACK_URI) }
            .map { it.trackUri }
            .distinct()
            .take(EXPLICIT_LOOKUPS_PER_OPEN)
            .toList()
        if (uris.isEmpty()) return
        try {
            val found = client.tracksExplicit(uris.map { it.removePrefix(TRACK_URI) }).mapKeys { TRACK_URI + it.key }
            withContext(Dispatchers.IO) { SongHistory.fillExplicit(uris.associateWith { found[it] ?: false }) }
            DebugLog.i("Looked up ${uris.size} History songs: ${found.count { it.value }} explicit, ${uris.size - found.size} unknown")
            history = withContext(Dispatchers.IO) { SongHistory.all() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Only the badges are missing, so there's nothing to tell the person. Try again next time.
            DebugLog.e("Couldn't look up which History songs are explicit", e)
        }
    }

    // ---------- Stats ----------

    var statsPeriod by mutableStateOf(StatsPeriod.fromName(prefs.statsPeriod))
        private set
    var statsTab by mutableStateOf(prefs.statsTab)
        private set
    var statsReport by mutableStateOf<StatsReport?>(null)
        private set
    /** StatKey names hidden on the Stats page. */
    var hiddenStats by mutableStateOf(prefs.hiddenStats)
        private set
    /** Why genres couldn't be looked up, if they couldn't. */
    var genreNote by mutableStateOf<String?>(null)
        private set
    var statsBytes by mutableStateOf(0L)
        private set
    /** True while genres are being looked up. */
    var findingGenres by mutableStateOf(false)
        private set
    private var genreJob: Job? = null

    fun updateStatsPeriod(period: StatsPeriod) {
        statsPeriod = period
        prefs.statsPeriod = period.name
        loadStats()
    }

    fun updateStatsTab(name: String) {
        statsTab = name
        prefs.statsTab = name
    }

    fun setStatShown(key: String, shown: Boolean) {
        hiddenStats = if (shown) hiddenStats - key else hiddenStats + key
        prefs.hiddenStats = hiddenStats
    }

    /** Works out the Stats page for the chosen time span, then looks up any missing genres. */
    fun loadStats() {
        val period = statsPeriod
        viewModelScope.launch {
            try {
                statsReport = buildStats(period)
                statsBytes = withContext(Dispatchers.IO) { ListenStats.bytes() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e("Couldn't work out stats", e)
                message = "Couldn't work out your stats: ${e.message}"
                return@launch
            }
            if (genreJob?.isActive != true && "GENRES" !in hiddenStats) genreJob = viewModelScope.launch { lookUpGenres() }
        }
    }

    private suspend fun buildStats(period: StatsPeriod): StatsReport = withContext(Dispatchers.Default) {
        val now = System.currentTimeMillis()
        val from = if (period.days > 0) now - period.days * 86_400_000L else 0L
        val rows = withContext(Dispatchers.IO) { ListenStats.since(from) }
        val times = withContext(Dispatchers.IO) { ListenStats.times() }
        val genres = withContext(Dispatchers.IO) { ListenStats.genres() }
        StatsReport.build(period, rows, times, genres, now)
    }

    /**
     * Looks up the genres of songs that don't have them yet, a few songs at a time, since
     * MusicBrainz only allows one request a second. The page fills in after each batch.
     */
    private suspend fun lookUpGenres() {
        findingGenres = true
        try {
            // Up to 1,000 songs a go. Any left over are picked up the next time Stats opens. Songs
            // from before version 0.2.20 go more slowly: see ListenStats.fetchGenres.
            for (round in 1..50) {
                if (withContext(Dispatchers.IO) { ListenStats.fetchGenres(client) } == 0) break
                genreNote = null
                val period = statsPeriod
                val report = buildStats(period)
                if (period == statsPeriod) statsReport = report
            }
            genreNote = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.e("Couldn't look up genres", e)
            genreNote = "Genres can't be looked up right now. ${e.message}"
        } finally {
            findingGenres = false
        }
    }

    fun clearStats() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { ListenStats.clear() }
            DebugLog.i("Cleared stats")
            loadStats()
        }
    }

    /** Runs one History change at a time, then reloads the list. Errors become a note. */
    private fun historyChange(item: HistoryItem, failure: String, work: suspend () -> HistoryNotice?) {
        if (restoring != null) return
        restoring = item.time
        viewModelScope.launch {
            try {
                work()?.let { historyNotice = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e(failure, e)
                historyNotice = HistoryNotice(e.message ?: "$failure.")
            } finally {
                try {
                    history = withContext(Dispatchers.IO) { SongHistory.all() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    DebugLog.e("Couldn't reload History", e)
                } finally {
                    restoring = null
                }
            }
        }
    }

    /** Puts a removed song back into the playlist it came from, where it was if possible. */
    fun putBack(item: HistoryItem) {
        if (!item.removed || item.restored) return
        historyChange(item, "Couldn't put the song back") {
            // A session that took the song out puts it back itself, and keeps its saved copy right.
            if (!Session.putBack(item)) {
                try {
                    client.addToPlaylist(item.sourceId, item.trackUri, item.position)
                } catch (e: SpotifyException) {
                    // The playlist may be shorter now than when the song was taken out. Add it at the end.
                    if (item.position == null || e.status != 400) throw e
                    client.addToPlaylist(item.sourceId, item.trackUri)
                }
                // The saved copy of that playlist doesn't have this song, so load it fresh next time.
                playlistCache.delete(item.sourceId)
            }
            withContext(Dispatchers.IO) { SongHistory.markRestored(item.time) }
            DebugLog.i("Put a song back from History")
            HistoryNotice("Put “${item.trackName}” back in ${item.sourceName}")
        }
    }

    /**
     * Keeps a skipped song after all: adds it to the playlist chosen in Settings for kept songs
     * (or Liked Songs). Comes with an Undo that takes it back out.
     */
    fun keepAfterAll(item: HistoryItem) {
        if (item.kept) return
        val target = keepers
        if (target == null) {
            historyNotice = HistoryNotice("Pick where kept songs go in Settings first.")
            return
        }
        if (target.id == item.sourceId) {
            historyNotice = HistoryNotice("Kept songs go to ${target.name}, which this song came from. Pick another place for them in Settings.")
            return
        }
        historyChange(item, "Couldn't keep the song") {
            val added = addToKeepers(target.id, item.trackUri)
            withContext(Dispatchers.IO) {
                SongHistory.update(item.time) {
                    it.copy(kept = true, keepersName = target.name, keepersId = target.id, keepAdded = added)
                }
            }
            Session.send(Command.HistoryKept(item.time, kept = true, addedTo = target.id.takeIf { added }))
            DebugLog.i("Kept a song after all from History")
            HistoryNotice("Kept “${item.trackName}” in ${target.name}") {
                historyChange(item, "Couldn't undo that") {
                    if (added) removeFromKeepers(target.id, item.trackUri)
                    withContext(Dispatchers.IO) { SongHistory.update(item.time) { item } }
                    Session.send(Command.HistoryKept(item.time, kept = false, addedTo = null))
                    null
                }
            }
        }
    }

    /**
     * Takes a kept song back out of the playlist it was kept in (or Liked Songs). If clean-up moved
     * it out of its playlist, it stays out, and History offers Put back for it.
     */
    fun undoKeep(item: HistoryItem) {
        if (!item.kept || item.keepersName == null) return
        val id = item.keepersId ?: keepersIdFor(item.keepersName)
        if (id == null) {
            historyNotice = HistoryNotice("Couldn't find ${item.keepersName} in your playlists.")
            return
        }
        // The song was in the kept-songs playlist before it was kept, so the keep added nothing
        // and there's nothing to take out. Taking it out anyway would remove that earlier copy.
        val thereBefore = item.keepAdded == false
        historyChange(item, "Couldn't undo the keep") {
            if (!thereBefore) removeFromKeepers(id, item.trackUri)
            withContext(Dispatchers.IO) {
                SongHistory.update(item.time) { it.copy(kept = false, keepersName = null, keepersId = null, keepAdded = null) }
            }
            Session.send(Command.HistoryKept(item.time, kept = false, addedTo = null))
            DebugLog.i("Undid a keep from History")
            val text = if (thereBefore) {
                "“${item.trackName}” was already in ${item.keepersName} before you kept it, so it stays there"
            } else {
                "Took “${item.trackName}” out of ${item.keepersName}"
            }
            HistoryNotice(text) {
                historyChange(item, "Couldn't undo that") {
                    val added = !thereBefore && addToKeepers(id, item.trackUri)
                    withContext(Dispatchers.IO) { SongHistory.update(item.time) { item.copy(keepAdded = added) } }
                    Session.send(Command.HistoryKept(item.time, kept = true, addedTo = id.takeIf { added }))
                    null
                }
            }
        }
    }

    /** Plays the song again in Spotify on this phone, or opens it in Spotify if no phone is ready. */
    fun playAgain(context: Context, item: HistoryItem) {
        if (Session.ui.value.running) {
            historyNotice = HistoryNotice("Stop listening first, then play a song from History.")
            return
        }
        historyChange(item, "Couldn't play the song") {
            val devices = client.devices().filter { !it.isRestricted }
            val phone = devices.filter { it.type.equals("Smartphone", ignoreCase = true) }
            val device = phone.firstOrNull { it.isActive } ?: phone.firstOrNull() ?: devices.firstOrNull { it.isActive }
            if (device != null) {
                client.playTracks(device.id, listOf(item.trackUri))
                DebugLog.i("Played a song again from History")
                HistoryNotice("Playing “${item.trackName}” in Spotify")
            } else {
                // Spotify isn't running anywhere yet. Opening the song in the Spotify app starts it.
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(item.trackUri))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(intent)
                    DebugLog.i("Opened a song from History in Spotify")
                    null
                } catch (_: ActivityNotFoundException) {
                    HistoryNotice("Spotify isn't installed on this phone.")
                }
            }
        }
    }

    /**
     * Adds a song to a keepers playlist or Liked Songs. False if it was there already, so nothing
     * was added. Spotify takes out every copy of a song at once, so a second copy would mean a
     * later Undo also removes the first.
     */
    private suspend fun addToKeepers(playlistId: String, trackUri: String): Boolean {
        if (playlistId == Playlist.LIKED_SONGS_ID) {
            if (client.isInLibrary(trackUri)) return false
            client.saveToLibrary(trackUri)
        } else {
            val playlist = playlists.firstOrNull { it.id == playlistId }
                ?: Playlist(id = playlistId, uri = "spotify:playlist:$playlistId", name = "your kept songs")
            if (PlaylistContents(client, playlistLoader, playlist).has(trackUri)) return false
            // The saved copy of that playlist stays. Its version tag no longer matches, so the next
            // load fetches the songs added since.
            client.addToPlaylist(playlistId, trackUri)
        }
        return true
    }

    private suspend fun removeFromKeepers(playlistId: String, trackUri: String) {
        if (playlistId == Playlist.LIKED_SONGS_ID) {
            client.removeFromLibrary(trackUri)
        } else {
            client.removeFromPlaylist(playlistId, trackUri)
            playlistCache.delete(playlistId)
        }
    }

    /** For History items saved before their keepers playlist's id was kept: finds it by name. */
    private fun keepersIdFor(name: String): String? = when {
        name == Playlist.LikedSongs.name -> Playlist.LIKED_SONGS_ID
        else -> playlists.firstOrNull { it.name == name }?.id
    }

    /** True when the songs of [playlist] are saved on the phone from an earlier session. */
    fun hasSavedSongs(playlist: Playlist) = playlistCache.has(playlist.id)

    fun logOut() {
        prefs.clearTokens()
        playlistCache.clearAll()
        historyWork("Couldn't clear History") { withContext(Dispatchers.IO) { SongHistory.clear() } }
        history = emptyList()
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

    // ---------- App updates ----------

    // An update found earlier shows again at once. It's dropped once this build has caught up with it.
    var update by mutableStateOf(prefs.savedUpdate?.let { UpdateInfo.fromSavedText(it) })
        private set
    /** Download progress from 0 to 1 while an update downloads, otherwise null. */
    var updateProgress by mutableStateOf<Float?>(null)
        private set
    /** Why the last download didn't finish, shown where the Update button is. */
    var updateProblem by mutableStateOf<String?>(null)
        private set
    var checkingForUpdate by mutableStateOf(false)
        private set
    /** The answer to the last tap on Check for updates in Settings. */
    var updateCheck by mutableStateOf(UpdateCheck.NONE)
        private set
    var updateCheckProblem by mutableStateOf("")
        private set

    fun clearUpdateCheck() {
        updateCheck = UpdateCheck.NONE
    }

    /**
     * Looks for an update when the app opens, at most once an hour. The answer is remembered, so
     * an update found earlier keeps showing in between. [force] (the Check for updates button)
     * always checks.
     */
    fun checkForUpdate(force: Boolean = false) {
        val now = System.currentTimeMillis()
        val sinceLast = now - prefs.lastUpdateCheck
        // A clock set back would otherwise put the next check far off.
        val checkedLately = sinceLast in 0 until UPDATE_CHECK_EVERY_MS
        if (checkingForUpdate || updateProgress != null || (!force && checkedLately)) return
        viewModelScope.launch {
            checkingForUpdate = true
            try {
                val found = Updater.check()
                update = found
                prefs.savedUpdate = found?.toSavedText()
                updateProblem = null
                prefs.lastUpdateCheck = now
                updateCheck = if (force && update == null) UpdateCheck.UP_TO_DATE else UpdateCheck.NONE
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.i("Checking for updates failed: ${e.javaClass.simpleName}")
                if (force) {
                    updateCheckProblem = updateProblemText(e)
                    updateCheck = UpdateCheck.FAILED
                }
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
            updateProblem = null
            try {
                val apk = Updater.download(context, info) { updateProgress = it }
                Updater.install(context, apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.i("The update to build ${info.build} failed: ${e.javaClass.simpleName}")
                updateProblem = updateProblemText(e)
            } finally {
                updateProgress = null
            }
        }
    }

    /** The updater's own messages are written to be read; anything else is almost always the connection. */
    private fun updateProblemText(e: Exception): String =
        (e as? IllegalStateException)?.message ?: "Check your connection."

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
private const val TRACK_URI = "spotify:track:"
/** One "Get Several Tracks" request holds this many songs. */
private const val EXPLICIT_LOOKUPS_PER_OPEN = 50
private const val UPDATE_CHECK_EVERY_MS = 60 * 60 * 1000L

/** A note at the bottom of History. [undo], when set, takes the change back. */
data class HistoryNotice(val text: String, val undo: (() -> Unit)? = null)
