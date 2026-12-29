package app.vibecheck.session

import app.vibecheck.data.DebugLog
import app.vibecheck.data.HistoryItem
import app.vibecheck.data.KeptPlace
import app.vibecheck.data.inWords
import app.vibecheck.data.withKeptPlaces
import app.vibecheck.spotify.LikedList
import app.vibecheck.spotify.NotLoggedInException
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.PlaylistEntry
import app.vibecheck.spotify.SpotifyException
import app.vibecheck.spotify.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A keep or skip. The clean-up for it runs in the background and fills in the last few fields. */
internal class Decision(
    val index: Int,
    val entry: PlaylistEntry,
    var kept: Boolean,
    /** Also the id of the History list item for this decision, so Undo can take it back out. */
    val time: Long,
    val explicit: Boolean?,
    /** The song's Stats record, so Undo can mark it. */
    val listen: ListenTracker?,
    /** Where a kept song goes. Empty for a skip, and for a plain keep with clean-up off. */
    val places: List<Playlist> = emptyList(),
    /** True if [places] were picked for this song, instead of being the usual place. */
    val picked: Boolean = false,
) {
    /** Set by Undo, so clean-up that hasn't happened yet doesn't. */
    var undone = false
    /** The ids of the playlists (or Liked Songs) this keep added the song to. Not the ones it was in already. */
    var addedTo: List<String> = emptyList()
    var removedFromPlaylist = false
    /** True if clean-up went wrong, so the song may still be in the playlist. */
    var unfinished = false
    /** True once the song has been put back in the playlist from History. */
    var putBack = false
}

/**
 * The clean-up side of a session: saves each keep or skip to History and, when [keepers] is set,
 * takes skipped songs out of [playlist] and moves kept ones to [keepers]. A song kept in places
 * picked for it goes there instead, and with clean-up off it's only added. It also takes all of
 * that back for Undo, and keeps the copy of the playlist saved on the phone in step. With [songs],
 * there's no playlist to change: kept songs are added to [keepers], and that's all.
 *
 * When [playlist] is Liked Songs, a kept song always stays liked, and a skipped one is only unliked
 * with [unlikeSkipped]. Undo likes it again, but Spotify then counts it as newly liked: the date it
 * was first liked can't be given back.
 *
 * Changes to a playlist can't be undone in Spotify, so this is the part of VibeCheck with the
 * most care in it: a song is saved to History before it's touched, a kept song only leaves the
 * playlist once it's safely everywhere it should go, and nothing is ever added twice.
 *
 * [tidy], [reverse] and [putBack] run one at a time, in [TidyQueue].
 */
internal class PlaylistTidier(
    private val host: SessionHost,
    private val playlist: Playlist,
    private val keepers: Playlist?,
    /** The songs of a session that isn't about a playlist in Spotify. See [SessionConfig.songs]. */
    private val songs: List<PlaylistEntry>? = null,
    private val unlikeSkipped: Boolean = false,
) {
    private val spotify = host.spotify

    /** Whether songs are taken out of [playlist]. There has to be one in Spotify for that. */
    val cleansUp = songs == null && if (playlist.isLikedSongs) unlikeSkipped else keepers != null

    /** Whether [d]'s song leaves the playlist. */
    private fun takesOut(d: Decision) = cleansUp && !(d.kept && playlist.isLikedSongs)

    /** Playlist positions (as loaded) of songs VibeCheck has taken out, so Undo can put them back in place. */
    private val removedPositions = sortedSetOf<Int>()

    /** Every song as loaded, in playlist order, and the version tag of the copy saved on the phone. */
    private val cache = host.songs
    private val loader = PlaylistLoader(spotify, cache, host.watch)
    /** What each playlist songs were kept in already holds, so a song is never added twice. Not used for Liked Songs. */
    private val contents = HashMap<String, PlaylistContents>()
    private var allEntries: List<PlaylistEntry> = emptyList()
    private var savedSnapshot: String? = null
    /** The version tag the saved copy on the phone was written with. Removals are noted against it. */
    private var baseSnapshot: String? = null
    /** How many items the playlist held as loaded, counting songs Spotify can't play. */
    private var loadedTotal = 0

    /** The playlist's songs, from the copy saved on the phone where that's still right. See [PlaylistLoader]. */
    suspend fun loadSongs(reload: Boolean, say: (String) -> Unit): List<PlaylistEntry> {
        if (songs != null) return songs.also { allEntries = it }
        val loaded = loader.load(playlist, reload, say)
        allEntries = loaded.entries
        loadedTotal = loaded.total
        savedSnapshot = loaded.snapshot
        baseSnapshot = loaded.snapshot
        return loaded.entries
    }

    /**
     * The songs of [all] that haven't been kept or skipped yet: the ones a session plays.
     * Kept or skipped songs that have since left the playlist are forgotten on the way.
     */
    suspend fun stillToHear(all: List<PlaylistEntry>): List<PlaylistEntry> {
        // New music's page may be showing only its newest songs, so the others aren't gone.
        val heard = if (songs != null) host.heard.load(playlist.id) else host.heard.keepOnly(playlist.id, all.mapTo(HashSet()) { it.track.uri })
        return if (heard.isEmpty()) all else all.filter { it.track.uri !in heard }
    }

    /** True while the playlist still holds [uri], counting what this session has taken out. */
    private fun stillInPlaylist(uri: String) = allEntries.any { it.track.uri == uri && it.position !in removedPositions }

    /**
     * After VibeCheck removes or puts back a song, updates the saved copy to match, under the
     * playlist's new version tag. Without a new tag the saved copy is dropped, so the next
     * session loads fresh.
     */
    private suspend fun updateSavedSongs(newSnapshot: String?) {
        val base = baseSnapshot
        if (savedSnapshot == null || base == null) return
        @Suppress("NAME_SHADOWING")
        val newSnapshot = if (playlist.isLikedSongs) likedVersion() else newSnapshot
        if (newSnapshot == null) {
            savedSnapshot = null
            cache.delete(playlist.id)
            return
        }
        savedSnapshot = newSnapshot
        // Only the places of the removed songs are written. The saved songs themselves are
        // brought up to date once, the next time they're read.
        val removed = removedPositions.toIntArray()
        cache.saveRemovals(playlist.id, base, newSnapshot, loadedTotal - removed.size, removed)
    }

    /**
     * The version tag Liked Songs has now, if nothing but this session's skips changed it. If something
     * did, such as an Undo that liked a song again, Spotify's won't match, and the next load finds
     * out what changed.
     */
    private fun likedVersion() =
        LikedList.versionTag(loadedTotal - removedPositions.size, allEntries.lastOrNull { it.position !in removedPositions })

    /**
     * Saves [d] to History, adds a kept song to its places and, with clean-up on, takes the song
     * out of the playlist. Runs in [TidyQueue].
     */
    suspend fun tidy(d: Decision) {
        if (d.undone) return
        // Saved before anything is removed, so a song never leaves the playlist without a trace.
        saveToHistory(d)
        // Listen leaves the song out from now on. It comes off this list again below if
        // clean-up takes it out of the playlist, because then there's nothing to leave out.
        val uri = d.entry.track.uri
        host.heard.add(playlist.id, uri)
        if (d.places.isEmpty() && !takesOut(d)) return
        try {
            val note = if (d.kept && d.places.isNotEmpty()) addToPlaces(d) ?: return stillToKeep(d).also { d.unfinished = takesOut(d) } else null
            if (d.undone) return
            if (takesOut(d)) {
                removeFromPlaylist(d)
                // Another copy of the song may still be in the playlist. That one stays left out.
                if (!stillInPlaylist(uri)) host.heard.remove(playlist.id, uri)
            }
            // The usual place needs no announcement. One picked for this song does.
            if (d.picked && !d.undone) Session.update { it.copy(lastAction = note) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.e("Clean-up after song ${d.index + 1} failed", e)
            d.unfinished = takesOut(d) && !d.removedFromPlaylist
            // An Undo that came in meanwhile has its own message.
            if (d.undone) return
            stillToKeep(d)
            val problem = when {
                d.removedFromPlaylist -> return
                d.addedTo.isNotEmpty() ->
                    "Added ${d.entry.track.name} to ${names(d, d.addedTo)}, but couldn't remove it from ${playlist.name}: ${e.message}"
                else -> {
                    // After a lost connection nobody knows whether the change went through. After a no from Spotify, it didn't.
                    val stays = if (cleansUp && e is SpotifyException && e.status in 400..499) " It's still in ${playlist.name}." else ""
                    "Couldn't update your playlists for ${d.entry.track.name}: ${e.message?.trimEnd('.')}.$stays"
                }
            }
            Session.update { it.copy(lastAction = problem) }
        }
    }

    /** A kept song that didn't get where it should go stays on New music's page, so it isn't lost. */
    private suspend fun stillToKeep(d: Decision) {
        if (songs != null && d.kept && !d.undone) host.heard.remove(playlist.id, d.entry.track.uri)
    }

    /**
     * Adds a kept song to each of its places, and returns a line that says where it went. Null if
     * some of them didn't take it, or it was undone meanwhile: then it stays in the playlist too.
     */
    private suspend fun addToPlaces(d: Decision): String? {
        val uri = d.entry.track.uri
        val song = d.entry.track.name
        val done = ArrayList<KeptPlace>()
        val failed = ArrayList<String>()
        var problem: Exception? = null
        for (place in d.places) {
            if (d.undone) return null
            try {
                val added = addTo(place, uri)
                if (added) d.addedTo += place.id
                done += KeptPlace(place.id, place.name, added)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e("Couldn't add song ${d.index + 1} to one of its places", e)
                failed += place.name
                problem = e
            }
        }
        // Undo keep in History goes by this, so it never takes out a copy that was there before.
        if (done.isNotEmpty()) withContext(Dispatchers.IO) { host.history.setKeptIn(d.time, done) }
        problem?.let { e ->
            if (done.isEmpty()) throw e
            if (d.undone) return null
            val stays = if (cleansUp) " It's still in ${playlist.name}." else ""
            Session.update {
                it.copy(lastAction = "$song is in ${done.map { p -> p.name }.inWords()}, but couldn't be added to ${failed.inWords()}: ${e.message}$stays")
            }
            return null
        }
        val (new, before) = done.partition { it.added == true }
        return when {
            before.isEmpty() -> "“$song” added to ${new.map { it.name }.inWords()}"
            new.isEmpty() -> "“$song” was already in ${before.map { it.name }.inWords()}"
            else -> "“$song” added to ${new.map { it.name }.inWords()}. It was already in ${before.map { it.name }.inWords()}."
        }
    }

    /**
     * Puts a kept song in [place], a playlist or Liked Songs. False if it was there already, so
     * nothing was added, and Undo has nothing to take back out.
     */
    private suspend fun addTo(place: Playlist, uri: String): Boolean {
        if (place.isLikedSongs) {
            if (spotify.isInLibrary(uri)) return false
            spotify.saveToLibrary(uri)
            return true
        }
        val songs = contents.getOrPut(place.id) { PlaylistContents(spotify, loader, place) }
        if (songs.has(uri)) {
            DebugLog.i("Kept song is already in the playlist it goes to; not adding it again")
            return false
        }
        spotify.addToPlaylist(place.id, uri)
        songs.added(uri)
        return true
    }

    /** The names of the places with these [ids], for a message about [d]. */
    private fun names(d: Decision, ids: List<String>): String =
        ids.map { id -> (d.places + listOfNotNull(keepers)).firstOrNull { it.id == id }?.name ?: "your kept songs" }.inWords()

    /**
     * Takes [d]'s song out of the playlist. Spotify takes out every copy of a song at once, so if
     * the playlist holds it more than once, the other copies are put back where they were.
     */
    private suspend fun removeFromPlaylist(d: Decision) {
        val uri = d.entry.track.uri
        if (playlist.isLikedSongs) {
            // A song can only be liked once, so there are no other copies to look after.
            spotify.removeFromLibrary(uri)
            d.removedFromPlaylist = true
            removedPositions += d.entry.position
            // Its place says nothing in Liked Songs. It's only noted because that marks the song as taken out.
            withContext(Dispatchers.IO) { host.history.setRemoved(d.time, 0) }
            updateSavedSongs(null)
            return
        }
        val others = allEntries.filter {
            it.track.uri == uri && it.position != d.entry.position && it.position !in removedPositions
        }
        val itemsBefore = loadedTotal - removedPositions.size
        var snapshot = spotify.removeFromPlaylist(playlist.id, uri)
        d.removedFromPlaylist = true
        val position = d.entry.position - removedPositions.count { it < d.entry.position }
        removedPositions += d.entry.position
        withContext(Dispatchers.IO) { host.history.setRemoved(d.time, position) }
        if (others.isNotEmpty()) snapshot = putCopiesBack(d, others, itemsBefore, snapshot)
        updateSavedSongs(snapshot)
    }

    /**
     * After a removal that may have taken [others], the other copies of the same song, out too:
     * checks how many items left the playlist and puts those copies back in their places.
     * Returns the playlist's newest version tag.
     */
    private suspend fun putCopiesBack(d: Decision, others: List<PlaylistEntry>, itemsBefore: Int, afterRemoval: String?): String? {
        val uri = d.entry.track.uri
        val itemsNow = quietly { spotify.playlistVersion(playlist.id) }?.total
        if (itemsNow == itemsBefore - 1) {
            DebugLog.i("Song ${d.index + 1} is in the playlist ${others.size + 1} times; Spotify took out one copy")
            return afterRemoval
        }
        if (itemsNow != itemsBefore - 1 - others.size) {
            // The count doesn't fit either way, so the playlist was changed elsewhere too. Putting
            // the copies back is the safe side: at worst the song is in once too often. The saved
            // copy can't be kept in step any more, so the next session checks what changed.
            DebugLog.e("Playlist holds ${itemsNow ?: "an unknown number of"} items after a removal, expected ${itemsBefore - 1 - others.size}; the next session checks what changed")
            savedSnapshot = null
        }
        DebugLog.i("Song ${d.index + 1} is in the playlist ${others.size + 1} times; putting the other ${others.size} back")
        var snapshot = afterRemoval
        removedPositions += others.map { it.position }
        for ((n, copy) in others.sortedBy { it.position }.withIndex()) {
            val place = copy.position - removedPositions.count { it < copy.position }
            try {
                snapshot = spotify.addToPlaylist(playlist.id, uri, place)
                removedPositions -= copy.position
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e("Couldn't put another copy of song ${d.index + 1} back", e)
                // Listed in History as taken out, so it can be put back from there.
                val lost = historyItem(copy.track, time = System.currentTimeMillis() + n, kept = false, explicit = d.explicit)
                    .copy(removed = true, position = place)
                withContext(Dispatchers.IO) { host.history.add(lost) }
                Session.update {
                    it.copy(lastAction = "Spotify took every copy of ${copy.track.name} out of ${playlist.name}. One couldn't be put back, but you can put it back from History.")
                }
            }
        }
        return snapshot
    }

    /** The song isn't marked as taken out until it has been. See [tidy]. */
    private suspend fun saveToHistory(d: Decision) {
        val item = historyItem(d.entry.track, d.time, d.kept, d.explicit)
            .withKeptPlaces(d.places.map { KeptPlace(it.id, it.name, added = null) })
        withContext(Dispatchers.IO) { host.history.add(item) }
    }

    private fun historyItem(track: Track, time: Long, kept: Boolean, explicit: Boolean?) = HistoryItem(
        time = time,
        trackUri = track.uri,
        trackName = track.name,
        artists = track.artists,
        imageUrl = track.imageUrl,
        sourceId = playlist.id,
        sourceName = playlist.name,
        kept = kept,
        keepersName = null,
        removed = false,
        position = null,
        explicit = explicit,
    )

    /** Puts [entry]'s song back in the playlist, where it was. In Liked Songs it becomes the newest one instead. */
    private suspend fun returnSong(entry: PlaylistEntry): String? {
        if (playlist.isLikedSongs) {
            spotify.saveToLibrary(entry.track.uri)
            return null
        }
        return spotify.addToPlaylist(playlist.id, entry.track.uri, entry.position - removedPositions.count { it < entry.position })
    }

    /** Puts a song this session took out back where it was, when it's asked for in History. True if it did. Runs in [TidyQueue]. */
    suspend fun putBack(command: Command.PutBack): Boolean {
        val item = command.item
        try {
            val entry = if (item.sourceId == playlist.id) {
                allEntries.firstOrNull { it.track.uri == item.trackUri && it.position in removedPositions }
            } else {
                null
            }
            if (entry == null) {
                if (item.sourceId == playlist.id) {
                    // The song was taken out in an earlier session, so the saved copy can't be kept in
                    // step. The next load finds out what changed.
                    savedSnapshot = null
                }
                command.done.complete(false)
                return false
            }
            val snapshot = returnSong(entry)
            removedPositions -= entry.position
            updateSavedSongs(snapshot)
            command.done.complete(true)
            return true
        } catch (e: Exception) {
            // History shows what went wrong. The session carries on.
            val problem = if (e is CancellationException) {
                IllegalStateException("The session ended before the song was put back. Check ${playlist.name}, then try again.")
            } else {
                e
            }
            command.done.completeExceptionally(problem)
            if (e is CancellationException || e is NotLoggedInException) throw e
            return false
        }
    }

    /**
     * Reverses whatever [tidy] did for [d]. Runs in [TidyQueue]. The song leaves History last, so if
     * Spotify refuses to take it back, it can still be put back from there.
     */
    suspend fun reverse(d: Decision) {
        val uri = d.entry.track.uri
        // Taken back, so the song counts as not heard yet, whatever Spotify says below.
        host.heard.remove(playlist.id, uri)
        try {
            // It may already be back in the playlist, through Put back in History.
            if (d.removedFromPlaylist && d.entry.position in removedPositions) {
                val snapshot = returnSong(d.entry)
                d.removedFromPlaylist = false
                removedPositions -= d.entry.position
                updateSavedSongs(snapshot)
            }
            // Each place is tried, so one that Spotify refuses doesn't hold up the others.
            var problem: Exception? = null
            for (id in d.addedTo) {
                try {
                    if (id == Playlist.LIKED_SONGS_ID) {
                        spotify.removeFromLibrary(uri)
                    } else {
                        spotify.removeFromPlaylist(id, uri)
                        contents[id]?.removed(uri)
                    }
                    d.addedTo -= id
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    problem = e
                }
            }
            problem?.let { throw it }
            withContext(Dispatchers.IO) { host.history.remove(d.time) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.e("Undo of song ${d.index + 1} failed", e)
            val problem = when {
                d.removedFromPlaylist && d.entry.position in removedPositions ->
                    "Couldn't put ${d.entry.track.name} back in ${playlist.name}. You can put it back from History."
                d.addedTo.isNotEmpty() -> {
                    val left = d.addedTo
                    withContext(Dispatchers.IO) {
                        // Back in the playlist, so History mustn't offer to add it a second time.
                        host.history.setRemoved(d.time, null)
                        // It lists only the places the song is still in, so Undo keep there can finish the job.
                        host.history.setKeptIn(d.time, left.map { KeptPlace(it, names(d, listOf(it)), added = true) })
                    }
                    "Couldn't take ${d.entry.track.name} out of ${names(d, left)}: ${e.message}"
                }
                else -> return
            }
            Session.update { it.copy(lastAction = problem) }
        }
    }
}
