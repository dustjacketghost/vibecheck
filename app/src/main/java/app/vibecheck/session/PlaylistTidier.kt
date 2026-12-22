package app.vibecheck.session

import app.vibecheck.data.DebugLog
import app.vibecheck.data.HistoryItem
import app.vibecheck.spotify.NotLoggedInException
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.PlaylistEntry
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
) {
    /** Set by Undo, so clean-up that hasn't happened yet doesn't. */
    var undone = false
    /** The id of the playlist (or Liked Songs) this keep added the song to. Null if it added nothing. */
    var addedTo: String? = null
    var removedFromPlaylist = false
}

/**
 * The clean-up side of a session: saves each keep or skip to History and, when [keepers] is set,
 * takes skipped songs out of [playlist] and moves kept ones to [keepers]. It also takes all of
 * that back for Undo, and keeps the copy of the playlist saved on the phone in step.
 *
 * Changes to a playlist can't be undone in Spotify, so this is the part of VibeCheck with the
 * most care in it: a song is saved to History before it's touched, a kept song only leaves the
 * playlist once it's safely in the other one, and nothing is ever added twice.
 *
 * [tidy], [reverse] and [putBack] run one at a time, in [TidyQueue].
 */
internal class PlaylistTidier(
    private val host: SessionHost,
    private val playlist: Playlist,
    private val keepers: Playlist?,
) {
    private val spotify = host.spotify

    /** Playlist positions (as loaded) of songs VibeCheck has taken out, so Undo can put them back in place. */
    private val removedPositions = sortedSetOf<Int>()

    /** Every song as loaded, in playlist order, and the version tag of the copy saved on the phone. */
    private val cache = host.songs
    private val loader = PlaylistLoader(spotify, cache)
    /** What the kept-songs playlist already holds, so a song is never added to it twice. Not used for Liked Songs. */
    private val keepersSongs = keepers?.takeIf { !it.isLikedSongs }?.let { PlaylistContents(spotify, loader, it) }
    private var allEntries: List<PlaylistEntry> = emptyList()
    private var savedSnapshot: String? = null
    /** The version tag the saved copy on the phone was written with. Removals are noted against it. */
    private var baseSnapshot: String? = null
    /** How many items the playlist held as loaded, counting songs Spotify can't play. */
    private var loadedTotal = 0

    /** The playlist's songs, from the copy saved on the phone where that's still right. See [PlaylistLoader]. */
    suspend fun loadSongs(reload: Boolean, say: (String) -> Unit): List<PlaylistEntry> {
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
        val heard = host.heard.keepOnly(playlist.id, all.mapTo(HashSet()) { it.track.uri })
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

    /** Saves [d] to History and, with clean-up on, moves or removes the song. Runs in [TidyQueue]. */
    suspend fun tidy(d: Decision) {
        if (d.undone) return
        // Saved before anything is removed, so a song never leaves the playlist without a trace.
        saveToHistory(d)
        // Listen leaves the song out from now on. It comes off this list again below if
        // clean-up takes it out of the playlist, because then there's nothing to leave out.
        val uri = d.entry.track.uri
        host.heard.add(playlist.id, uri)
        if (keepers == null) return
        try {
            if (d.kept) {
                val added = addToKeepers(uri)
                if (added) d.addedTo = keepers.id
                // Undo keep in History goes by this, so it never takes out a copy that was there before.
                withContext(Dispatchers.IO) { host.history.setKeepAdded(d.time, added) }
            }
            if (d.undone) return
            // A kept song only leaves the playlist once it's safely in the keepers playlist.
            removeFromPlaylist(d)
            // Another copy of the song may still be in the playlist. That one stays left out.
            if (!stillInPlaylist(uri)) host.heard.remove(playlist.id, uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.e("Clean-up after song ${d.index + 1} failed", e)
            // An Undo that came in meanwhile has its own message.
            if (d.undone) return
            val problem = when {
                d.removedFromPlaylist -> return
                d.addedTo != null -> "Added ${d.entry.track.name} to ${keepers.name}, but couldn't remove it from ${playlist.name}: ${e.message}"
                else -> "Couldn't update your playlists for ${d.entry.track.name}: ${e.message}"
            }
            Session.update { it.copy(lastAction = problem) }
        }
    }

    /**
     * Puts a kept song in the keepers playlist or Liked Songs. False if it was there already, so
     * nothing was added, and Undo has nothing to take back out.
     */
    private suspend fun addToKeepers(uri: String): Boolean {
        val keepers = keepers ?: return false
        if (keepers.isLikedSongs) {
            if (spotify.isInLibrary(uri)) return false
            spotify.saveToLibrary(uri)
            return true
        }
        if (keepersSongs?.has(uri) == true) {
            DebugLog.i("Kept song is already in the kept-songs playlist; not adding it again")
            return false
        }
        spotify.addToPlaylist(keepers.id, uri)
        keepersSongs?.added(uri)
        return true
    }

    /**
     * Takes [d]'s song out of the playlist. Spotify takes out every copy of a song at once, so if
     * the playlist holds it more than once, the other copies are put back where they were.
     */
    private suspend fun removeFromPlaylist(d: Decision) {
        val uri = d.entry.track.uri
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
            // copy can't be trusted any more, so the next session loads the songs fresh.
            DebugLog.e("Playlist holds ${itemsNow ?: "an unknown number of"} items after a removal, expected ${itemsBefore - 1 - others.size}; dropping the saved songs")
            savedSnapshot = null
            cache.delete(playlist.id)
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
        keepersName = if (kept) keepers?.name else null,
        keepersId = if (kept) keepers?.id else null,
        removed = false,
        position = null,
        explicit = explicit,
    )

    /** Puts a song this session took out back where it was, when it's asked for in History. Runs in [TidyQueue]. */
    suspend fun putBack(command: Command.PutBack) {
        val item = command.item
        try {
            val entry = if (item.sourceId == playlist.id) {
                allEntries.firstOrNull { it.track.uri == item.trackUri && it.position in removedPositions }
            } else {
                null
            }
            if (entry == null) {
                if (item.sourceId == playlist.id) {
                    // The song was taken out in an earlier session, so the saved copy can't be kept in step.
                    savedSnapshot = null
                    cache.delete(playlist.id)
                }
                command.done.complete(false)
                return
            }
            val position = entry.position - removedPositions.count { it < entry.position }
            val snapshot = spotify.addToPlaylist(playlist.id, entry.track.uri, position)
            removedPositions -= entry.position
            updateSavedSongs(snapshot)
            command.done.complete(true)
        } catch (e: Exception) {
            // History shows what went wrong. The session carries on.
            val problem = if (e is CancellationException) {
                IllegalStateException("The session ended before the song was put back. Check ${playlist.name}, then try again.")
            } else {
                e
            }
            command.done.completeExceptionally(problem)
            if (e is CancellationException || e is NotLoggedInException) throw e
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
                val position = d.entry.position - removedPositions.count { it < d.entry.position }
                val snapshot = spotify.addToPlaylist(playlist.id, uri, position)
                d.removedFromPlaylist = false
                removedPositions -= d.entry.position
                updateSavedSongs(snapshot)
            }
            d.addedTo?.let { id ->
                if (id == Playlist.LIKED_SONGS_ID) {
                    spotify.removeFromLibrary(uri)
                } else {
                    spotify.removeFromPlaylist(id, uri)
                    if (id == keepers?.id) keepersSongs?.removed(uri)
                }
                d.addedTo = null
            }
            withContext(Dispatchers.IO) { host.history.remove(d.time) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.e("Undo of song ${d.index + 1} failed", e)
            val problem = when {
                d.removedFromPlaylist && d.entry.position in removedPositions ->
                    "Couldn't put ${d.entry.track.name} back in ${playlist.name}. You can put it back from History."
                d.addedTo != null -> {
                    // Back in the playlist, so History mustn't offer to add it a second time.
                    withContext(Dispatchers.IO) { host.history.setRemoved(d.time, null) }
                    "Couldn't take ${d.entry.track.name} out of ${keepers?.name}: ${e.message}"
                }
                else -> return
            }
            Session.update { it.copy(lastAction = problem) }
        }
    }
}
