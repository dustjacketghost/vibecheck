package app.vibecheck

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.vibecheck.data.DebugLog
import app.vibecheck.data.HistoryItem
import app.vibecheck.data.HistoryStats
import app.vibecheck.data.PlaylistCache
import app.vibecheck.data.Prefs
import app.vibecheck.data.SongHistory
import app.vibecheck.data.inWords
import app.vibecheck.data.keptPlaces
import app.vibecheck.data.withKeptPlaces
import app.vibecheck.session.Command
import app.vibecheck.session.PlaylistContents
import app.vibecheck.session.PlaylistLoader
import app.vibecheck.session.Session
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.SpotifyClient
import app.vibecheck.spotify.SpotifyException
import app.vibecheck.spotify.TRACK_URI
import app.vibecheck.spotify.pickDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A note at the bottom of History. [undo], when set, takes the change back. */
data class HistoryNotice(val text: String, val undo: (() -> Unit)? = null)

/** One "Get Several Tracks" request holds this many songs. */
private const val EXPLICIT_LOOKUPS_PER_OPEN = 50

/**
 * The History page and History's part of Settings: the list of kept and skipped songs, its
 * limits, and putting a song back, keeping it after all, or playing it again.
 * [say] shows a message on whatever page is open.
 */
class HistoryPage internal constructor(
    private val scope: CoroutineScope,
    private val prefs: Prefs,
    private val client: SpotifyClient,
    private val playlistCache: PlaylistCache,
    private val playlistLoader: PlaylistLoader,
    private val playlists: () -> List<Playlist>,
    private val keepers: () -> Playlist?,
    private val say: (String) -> Unit,
) {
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
        scope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e(failure, e)
                say("$failure. Try again, and share the debug log if it keeps happening.")
            }
        }
    }

    /** Shows what a restored backup put in place: its settings for History and its songs. */
    internal fun settingsRestored() {
        historyView = prefs.historyView
        historyMaxDays = prefs.historyMaxDays
        historyMaxSongs = prefs.historyMaxSongs
        historyMaxMb = prefs.historyMaxMb
        historyNotice = null
        loadHistory()
        loadHistoryStats()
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
        say("Couldn't read History. Try again, and share the debug log if it keeps happening.")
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

    /** Runs one History change at a time, then reloads the list. Errors become a note. */
    private fun historyChange(item: HistoryItem, failure: String, work: suspend () -> HistoryNotice?) {
        if (restoring != null) return
        restoring = item.time
        scope.launch {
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
        val target = keepers()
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
            Session.send(Command.HistoryKept(item.time, kept = true, addedTo = listOfNotNull(target.id.takeIf { added })))
            DebugLog.i("Kept a song after all from History")
            HistoryNotice("Kept “${item.trackName}” in ${target.name}") {
                historyChange(item, "Couldn't undo that") {
                    if (added) removeFromKeepers(target.id, item.trackUri)
                    withContext(Dispatchers.IO) { SongHistory.update(item.time) { item } }
                    Session.send(Command.HistoryKept(item.time, kept = false, addedTo = emptyList()))
                    null
                }
            }
        }
    }

    /**
     * Takes a kept song back out of every place it was kept in: playlists, Liked Songs or both. If
     * clean-up moved it out of its playlist, it stays out, and History offers Put back for it.
     */
    fun undoKeep(item: HistoryItem) {
        val places = item.keptPlaces.map { it.copy(id = it.id ?: keepersIdFor(it.name)) }
        if (!item.kept || places.isEmpty()) return
        val lost = places.filter { it.id == null }
        if (lost.isNotEmpty()) {
            historyNotice = HistoryNotice("Couldn't find ${lost.map { it.name }.inWords()} in your playlists.")
            return
        }
        // Where the song was before it was kept, the keep added nothing and there's nothing to
        // take out. Taking it out anyway would remove that earlier copy.
        val (there, added) = places.partition { it.added == false }
        historyChange(item, "Couldn't undo the keep") {
            var left = places
            for (place in added) {
                place.id?.let { removeFromKeepers(it, item.trackUri) }
                left = left - place
                // Noted one at a time, so if Spotify refuses the next, History still lists where the song is.
                if (left.isNotEmpty()) withContext(Dispatchers.IO) { SongHistory.update(item.time) { it.withKeptPlaces(left) } }
            }
            withContext(Dispatchers.IO) {
                SongHistory.update(item.time) { it.copy(kept = false).withKeptPlaces(emptyList()) }
            }
            Session.send(Command.HistoryKept(item.time, kept = false, addedTo = emptyList()))
            DebugLog.i("Undid a keep from History")
            val out = added.map { it.name }.inWords()
            val stays = there.map { it.name }.inWords()
            val text = when {
                there.isEmpty() -> "Took “${item.trackName}” out of $out"
                added.isEmpty() -> "“${item.trackName}” was already in $stays before you kept it, so it stays there"
                else -> "Took “${item.trackName}” out of $out. It was already in $stays, so it stays there."
            }
            HistoryNotice(text) {
                historyChange(item, "Couldn't undo that") {
                    val back = places.map { place ->
                        val id = place.id
                        place.copy(added = place.added != false && id != null && addToKeepers(id, item.trackUri))
                    }
                    withContext(Dispatchers.IO) { SongHistory.update(item.time) { item.withKeptPlaces(back) } }
                    Session.send(Command.HistoryKept(item.time, kept = true, addedTo = back.filter { it.added == true }.mapNotNull { it.id }))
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
            val device = pickDevice(client.devices())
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
            val playlist = playlists().firstOrNull { it.id == playlistId }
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
        else -> playlists().firstOrNull { it.name == name }?.id
    }

    /** Deletes all of History, for logging out. */
    fun deleteAll() {
        historyWork("Couldn't clear History") { withContext(Dispatchers.IO) { SongHistory.clear() } }
        history = emptyList()
    }
}
