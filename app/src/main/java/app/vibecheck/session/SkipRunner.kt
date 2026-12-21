package app.vibecheck.session

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import app.vibecheck.data.DebugLog
import app.vibecheck.data.HistoryItem
import app.vibecheck.data.SongHistory
import app.vibecheck.data.ListenStats
import app.vibecheck.data.Outcome
import app.vibecheck.data.PlaylistCache
import app.vibecheck.data.Prefs
import app.vibecheck.spotify.Device
import app.vibecheck.spotify.NotLoggedInException
import app.vibecheck.spotify.PlaybackState
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.PlaylistEntry
import app.vibecheck.spotify.SpotifyClient
import app.vibecheck.spotify.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

/**
 * Runs one listening session. It loads the playlist, sorts it, and hands Spotify the songs
 * in that order, a batch at a time. For each song it counts down and skips unless the user
 * keeps, likes or adds it.
 *
 * With clean-up on, skipped songs are removed from the playlist and kept songs are moved to
 * the keepers playlist. A kept song is only removed once it's safely in the keepers playlist.
 * That happens in the background (see [TidyQueue]), so the next song doesn't wait for it.
 *
 * The next song goes on the card as soon as the last one is done, before Spotify has started it.
 *
 * It checks Spotify every few seconds instead of every second, to stay well inside Spotify's
 * request limits, and keeps the countdown itself on the phone.
 */
class SkipRunner(
    private val context: Context,
    private val client: SpotifyClient,
    private val config: SessionConfig,
    private var listenMs: Long,
    private var startPercent: Int,
) {
    private val playlist = config.playlist
    private val keepers = config.keepers
    private val commands = Channel<Command>(Channel.UNLIMITED)

    /** The songs in the order they'll play. */
    private var queue: List<PlaylistEntry> = emptyList()
    /** Index in [queue] of the song playing now, or -1 before the first one starts. */
    private var index = -1
    /** The slice of [queue] Spotify was last given: [batchStart] until [batchEnd]. */
    private var batchStart = 0
    private var batchEnd = 0
    private var deviceId = ""

    /** Playlist positions (as loaded) of songs VibeCheck has taken out, so Undo can put them back in place. */
    private val removedPositions = sortedSetOf<Int>()

    /** Every song as loaded, in playlist order, and the version tag of the copy saved on the phone. */
    private val cache = PlaylistCache(context)
    private val loader = PlaylistLoader(client, cache)
    /** What the kept-songs playlist already holds, so a song is never added to it twice. Not used for Liked Songs. */
    private val keepersSongs = keepers?.takeIf { !it.isLikedSongs }?.let { PlaylistContents(client, loader, it) }
    private var allEntries: List<PlaylistEntry> = emptyList()
    private var savedSnapshot: String? = null
    /** The version tag the saved copy on the phone was written with. Removals are noted against it. */
    private var baseSnapshot: String? = null
    /** How many items the playlist held as loaded, counting songs Spotify can't play. */
    private var loadedTotal = 0

    /** A keep or skip. The clean-up for it runs in the background and fills in the last few fields. */
    private class Decision(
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
    private var lastDecision: Decision? = null
    private val decided = mutableSetOf<Int>()

    private var kept = false
    private var deadline = 0L
    private var pausedRemaining: Long? = null
    private var pausedSince = 0L
    private var lastPoll = 0L
    /** When the song playing now should end, by this phone's clock. 0 when that isn't known. */
    private var songEndsAt = 0L
    private var skipRequestedAt = 0L
    /** When Spotify was last asked to change songs. It's checked more often just after. */
    private var askedAt = 0L
    /** Songs Spotify may still report for a moment after [playFrom] asked for a different one. */
    private var leftover: Set<Int> = emptySet()
    /** True while the song playing now still has its nudge to come. */
    private var nudgeDue = false
    private val prefs = Prefs(context)
    private val haptics = Haptics(context)
    private var lostSince = 0L
    private var failures = 0
    /** True once VibeCheck has taken back over from Spotify during the current song. */
    private var recoveredThisSong = false
    private var batchStartedAt = 0L
    private var retriedStart = false

    private val current: PlaylistEntry? get() = queue.getOrNull(index)

    /** Stats for the song playing now. Saved when the next song starts or the session ends. */
    private var listen: ListenTracker? = null
    /** When this session started. History items from it have a later time. */
    private val sessionId = System.currentTimeMillis()

    /** True once VibeCheck has asked Spotify to play, so Stop knows to pause the music. */
    @Volatile
    var startedPlayback = false
        private set

    /** False if the session has already ended. */
    fun send(command: Command): Boolean = commands.trySend(command).isSuccess

    /** Runs until the session ends and returns a message saying why. */
    suspend fun run(): String {
        val message = playThrough()
        TidyQueue.waitUntilDone(TIDY_ON_STOP_MS)
        return message
    }

    private suspend fun playThrough(): String {
        try {
            if (TidyQueue.busy) {
                status("Finishing the last clean-up…")
                TidyQueue.waitUntilDone(TIDY_ON_START_MS)
            }
            // A kept song is added to the kept-songs playlist and then taken out of this one. If
            // they were the same playlist, taking it out would remove the copy just added too.
            if (keepers != null && keepers.id == playlist.id) {
                return "Kept songs can't move to the playlist you're listening to. Pick another place for them in Settings."
            }
            withContext(Dispatchers.IO) { runCatching { ListenStats.prepare() } }
            DebugLog.i("Session starting: ${playlist.trackCount} songs, sort ${config.sort}, start at ${config.startAt}, keepers ${keepers?.let { if (it.isLikedSongs) "Liked Songs" else "playlist" } ?: "off"}")
            val all = loadSongs()
            queue = withContext(Dispatchers.Default) { config.sort.sort(all).drop((config.startAt - 1).coerceAtLeast(0)) }
            if (queue.isEmpty()) {
                return if (all.isEmpty() && playlist.trackCount > 0) {
                    "Spotify didn't send the songs in ${playlist.name}. It only shares the songs of playlists you own."
                } else {
                    "There are no playable songs in ${playlist.name} to go through."
                }
            }
            val skippedAhead = (config.startAt - 1).coerceAtLeast(0)
            Session.update { it.copy(total = queue.size + skippedAhead, keepersName = keepers?.name) }

            val device = findDevice()
                ?: return "Couldn't find Spotify on your phone. Open Spotify, play any song for a moment, then try again."
            deviceId = device.id
            DebugLog.i("Playing on a ${device.type} (active: ${device.isActive})")
            if (!device.isActive) {
                // An idle phone often accepts a play request and then ignores it. Waking it first helps.
                status("Waking up Spotify…")
                attempt { client.transferPlayback(deviceId) }
                delay(1_500)
            }
            status("Starting ${playlist.name}…")
            playFrom(0)

            while (true) {
                val command = nextCommand(untilNextTick())
                if (command != null) handle(command)?.let { return it }
                tick()?.let { return it }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.e("Session failed", e)
            return e.message ?: "Something went wrong."
        } finally {
            // Nobody handles commands after this, so let History know about any it's waiting on.
            commands.close()
            while (true) {
                val left = commands.tryReceive().getOrNull() ?: break
                if (left is Command.PutBack) left.done.complete(false)
            }
            withContext(NonCancellable) { saveListen() }
        }
    }

    /**
     * The next button press, or null after [waitMs]. Uses select, because wrapping receive in
     * withTimeoutOrNull can lose a press that comes in just as the time runs out.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun nextCommand(waitMs: Long): Command? = select {
        commands.onReceive { it }
        onTimeout(waitMs) { null }
    }

    /** Saves the Stats record of the song that just finished its turn. */
    private suspend fun saveListen() {
        val l = listen ?: return
        listen = null
        val row = l.toListen(now(), sessionId, playlist)
        l.savedId = withContext(Dispatchers.IO) { ListenStats.add(row, l.artistIds) }
    }

    /** The playlist's songs, from the copy saved on the phone where that's still right. See [PlaylistLoader]. */
    private suspend fun loadSongs(): List<PlaylistEntry> {
        val loaded = loader.load(playlist, config.reloadSongs) { status(it) }
        allEntries = loaded.entries
        loadedTotal = loaded.total
        savedSnapshot = loaded.snapshot
        baseSnapshot = loaded.snapshot
        return loaded.entries
    }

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

    /** Hands Spotify the next batch of songs, starting at queue index [from]. */
    private suspend fun playFrom(from: Int) {
        leftover = setOf(index, if (skipRequestedAt != 0L) index + 1 else index) - from
        batchStart = from
        batchEnd = minOf(queue.size, from + BATCH_SIZE)
        index = -1
        skipRequestedAt = 0L
        lostSince = 0L
        startedPlayback = true
        showComing(from)
        // Set before asking, so that if the request fails, the usual wait and second try still follow.
        batchStartedAt = now()
        askedAt = batchStartedAt
        retriedStart = false
        client.playTracks(deviceId, queue.subList(batchStart, batchEnd).map { it.track.uri })
        batchStartedAt = now()
        askedAt = batchStartedAt
        lastPoll = batchStartedAt
    }

    /** Puts song [i] on the card before Spotify plays it. The first song of a session waits for Spotify. */
    private fun showComing(i: Int) {
        if (Session.ui.value.track == null) return
        show(i, starting = true)
    }

    /** Puts song [i] on the card and the one after it behind, and gets the next few covers ready. */
    private fun show(i: Int, starting: Boolean, track: Track = queue[i].track) {
        val skippedAhead = (config.startAt - 1).coerceAtLeast(0)
        Session.update {
            // Already on the card when Spotify catches up, so what's known about the last song stays.
            val lastWasKept = if (it.starting) it.lastWasKept else it.kept
            it.copy(
                track = track,
                nextTrack = queue.getOrNull(i + 1)?.track,
                starting = starting,
                lastWasKept = lastWasKept,
                kept = false, liked = false, addedTo = emptyList(),
                position = i + 1 + skippedAhead,
                total = queue.size + skippedAhead,
                secondsLeft = null,
                paused = false,
            )
        }
        Covers.preload(context, (i..i + COVERS_AHEAD).mapNotNull { queue.getOrNull(it)?.track?.imageUrl })
    }

    /** Spotify is still on the current song, so its card comes back. */
    private fun showCurrentAgain() {
        if (index < 0) return
        show(index, starting = false)
        Session.update { it.copy(kept = kept) }
    }

    // ---------- User actions ----------

    private suspend fun handle(command: Command): String? {
        if (command == Command.Stop) return "Session stopped."
        if (command == Command.Undo) {
            guarded { undo() }
            return null
        }
        if (command is Command.ChangeListen) {
            changeListen(command.seconds * 1000L)
            return null
        }
        // Spotify is changing songs. Whatever was pressed was meant for the song that's leaving.
        if (command.needsSong && skipRequestedAt != 0L) return null
        if (command == Command.TogglePause) {
            guarded { togglePause() }
            return null
        }
        if (command is Command.AddTime) {
            addTime(command.seconds * 1000L)
            return null
        }
        if (command is Command.ChangeStart) {
            guarded { changeStart(command.percent) }
            return null
        }
        if (command is Command.PutBack) {
            // Waits its turn, so a removal that's still going on is finished first.
            TidyQueue.add { putBack(command) }
            return null
        }
        if (command is Command.HistoryKept) {
            historyKept(command)
            return null
        }
        val entry = current ?: return null
        var finished: String? = null
        guarded {
            when (command) {
                // Keep moves the song to the keepers playlist and goes straight on to the next one.
                Command.Keep -> {
                    keep()
                    finished = skip()
                }
                Command.Like -> {
                    client.saveToLibrary(entry.track.uri)
                    Session.update { it.copy(liked = true) }
                    keep()
                }
                is Command.AddTo -> {
                    client.addToPlaylist(command.playlist.id, entry.track.uri)
                    Session.update { it.copy(addedTo = it.addedTo + command.playlist.name) }
                    keep()
                }
                Command.SkipNow -> finished = skip()
                Command.Undo, Command.Stop, is Command.ChangeListen, is Command.ChangeStart, is Command.AddTime,
                Command.TogglePause, is Command.PutBack, is Command.HistoryKept -> Unit
            }
            Unit
        }
        return finished
    }

    /** Changes how long each song plays. The song playing now gets more or less time to match. */
    private fun changeListen(newMs: Long) {
        val delta = newMs - listenMs
        listenMs = newMs
        Session.update { it.copy(listenSeconds = (newMs / 1000).toInt()) }
        DebugLog.i("Listen time changed to ${newMs / 1000} s")
        if (current == null || kept || skipRequestedAt != 0L) return
        val paused = pausedRemaining
        if (paused != null) {
            pausedRemaining = (paused + delta).coerceAtLeast(MIN_AFTER_RESUME_MS)
        } else {
            deadline = maxOf(deadline + delta, now() + MIN_AFTER_RESUME_MS)
        }
        publishCountdown()
    }

    /** Pauses or carries on. The countdown pauses with the music. */
    private suspend fun togglePause() {
        if (current == null) return
        val paused = pausedRemaining
        if (paused == null) {
            client.pause()
            pausedRemaining = (deadline - now()).coerceAtLeast(MIN_AFTER_RESUME_MS)
            pausedSince = now()
            listen?.observe(false, now())
            DebugLog.i("Paused")
        } else {
            client.resume(deviceId)
            deadline = now() + paused
            pausedRemaining = null
            listen?.observe(true, now())
            DebugLog.i("Resumed")
        }
        publishCountdown()
    }

    /** Gives the song playing now more time before it's skipped. */
    private fun addTime(ms: Long) {
        if (current == null || kept || skipRequestedAt != 0L) return
        val paused = pausedRemaining
        if (paused != null) pausedRemaining = paused + ms else deadline = maxOf(deadline, now()) + ms
        listen?.addTimes = (listen?.addTimes ?: 0) + 1
        DebugLog.i("Added ${ms / 1000} s to song ${index + 1}")
        publishCountdown()
    }

    /** Changes where songs start. The song playing now jumps there and its countdown starts over. */
    private suspend fun changeStart(percent: Int) {
        startPercent = percent
        DebugLog.i("Start point changed to $percent%")
        val entry = current ?: return
        if (kept || skipRequestedAt != 0L) return
        val duration = entry.track.durationMs
        if (duration <= 0) return
        client.seek(duration * percent / 100)
        if (pausedRemaining != null) {
            pausedRemaining = listenMs
        } else {
            deadline = now() + listenMs
        }
        publishCountdown()
    }

    private suspend fun keep() {
        val entry = current ?: return
        if (kept) return
        kept = true
        Session.update { it.copy(kept = true, keptCount = it.keptCount + 1, secondsLeft = null, status = "") }
        decide(entry, kept = true)
    }

    /** Skips the current song. Returns a message if that was the last one. */
    private suspend fun skip(): String? {
        val entry = current ?: return null
        if (!kept) decide(entry, kept = false)
        Session.update { it.copy(secondsLeft = null) }
        val next = index + 1
        if (next >= queue.size) return "That's every song. You kept ${Session.ui.value.keptCount}."
        if (next >= batchEnd) {
            playFrom(next)
        } else {
            skipRequestedAt = now()
            askedAt = skipRequestedAt
            status("")
            showComing(next)
            try {
                client.next()
            } catch (e: Exception) {
                showCurrentAgain()
                throw e
            }
            askedAt = now()
            lastPoll = askedAt
        }
        return null
    }

    /** Records a keep or skip. With clean-up on, the playlists are tidied in the background. */
    private fun decide(entry: PlaylistEntry, kept: Boolean) {
        if (!decided.add(index)) return
        val timer = !kept && current == entry && isCountingDown() && now() >= deadline
        DebugLog.i("Song ${index + 1}: " + if (kept) "kept" else if (timer) "skipped when the timer ran out" else "skipped by you")
        val tracker = listen?.takeIf { current == entry }
        tracker?.decide(if (kept) Outcome.KEPT else if (timer) Outcome.TIMER else Outcome.SKIPPED, now())
        val d = Decision(
            index = index,
            entry = entry,
            kept = kept,
            time = System.currentTimeMillis(),
            explicit = entry.track.explicit
                ?: Session.ui.value.track?.takeIf { it.uri == entry.track.uri }?.explicit,
            listen = tracker,
        )
        lastDecision = d
        Session.update {
            it.copy(
                lastAction = null,
                undoLabel = undoLabel(kept, entry),
            )
        }
        TidyQueue.add { tidy(d) }
    }

    /** Saves [d] to History and, with clean-up on, moves or removes the song. Runs in [TidyQueue]. */
    private suspend fun tidy(d: Decision) {
        if (d.undone) return
        // Saved before anything is removed, so a song never leaves the playlist without a trace.
        saveToHistory(d)
        if (keepers == null) return
        try {
            if (d.kept) {
                val added = addToKeepers(d.entry.track.uri)
                if (added) d.addedTo = keepers.id
                // Undo keep in History goes by this, so it never takes out a copy that was there before.
                withContext(Dispatchers.IO) { SongHistory.setKeepAdded(d.time, added) }
            }
            if (d.undone) return
            // A kept song only leaves the playlist once it's safely in the keepers playlist.
            removeFromPlaylist(d)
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
            if (client.isInLibrary(uri)) return false
            client.saveToLibrary(uri)
            return true
        }
        if (keepersSongs?.has(uri) == true) {
            DebugLog.i("Kept song is already in the kept-songs playlist; not adding it again")
            return false
        }
        client.addToPlaylist(keepers.id, uri)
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
        var snapshot = client.removeFromPlaylist(playlist.id, uri)
        d.removedFromPlaylist = true
        val position = d.entry.position - removedPositions.count { it < d.entry.position }
        removedPositions += d.entry.position
        withContext(Dispatchers.IO) { SongHistory.setRemoved(d.time, position) }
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
        val itemsNow = attempt { client.playlistVersion(playlist.id) }?.total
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
                snapshot = client.addToPlaylist(playlist.id, uri, place)
                removedPositions -= copy.position
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e("Couldn't put another copy of song ${d.index + 1} back", e)
                // Listed in History as taken out, so it can be put back from there.
                val lost = historyItem(copy.track, time = System.currentTimeMillis() + n, kept = false, explicit = d.explicit)
                    .copy(removed = true, position = place)
                withContext(Dispatchers.IO) { SongHistory.add(lost) }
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
        withContext(Dispatchers.IO) { SongHistory.add(item) }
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

    private fun undoLabel(kept: Boolean, entry: PlaylistEntry) = "Undo ${if (kept) "keep" else "skip"}: ${entry.track.name}"

    /** Puts a song this session took out back where it was, when it's asked for in History. Runs in [TidyQueue]. */
    private suspend fun putBack(command: Command.PutBack) {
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
            val snapshot = client.addToPlaylist(playlist.id, entry.track.uri, position)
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

    /** Keeps the kept count and Undo right after a song from this session is kept or unkept in History. */
    private fun historyKept(command: Command.HistoryKept) {
        if (command.time < sessionId) return
        val change = if (command.kept) 1 else -1
        Session.update { it.copy(keptCount = (it.keptCount + change).coerceAtLeast(0)) }
        val d = lastDecision?.takeIf { it.time == command.time } ?: return
        d.kept = command.kept
        d.addedTo = command.addedTo
        Session.update { it.copy(undoLabel = undoLabel(d.kept, d.entry)) }
    }

    /** Takes back the last keep or skip: plays the song again and puts it back where it was. */
    private suspend fun undo() {
        val d = lastDecision ?: return
        lastDecision = null
        d.undone = true
        decided -= d.index
        Session.update {
            it.copy(
                undoLabel = null,
                lastAction = null,
                keptCount = if (d.kept) (it.keptCount - 1).coerceAtLeast(0) else it.keptCount,
            )
        }
        d.listen?.let { l ->
            l.undone = true
            l.savedId?.let { id -> withContext(Dispatchers.IO) { ListenStats.markUndone(id) } }
        }
        // Waits its turn behind the clean-up it takes back.
        TidyQueue.add { reverse(d) }
        status("Playing ${d.entry.track.name} again")
        playFrom(d.index)
    }

    /**
     * Reverses whatever [tidy] did for [d]. Runs in [TidyQueue]. The song leaves History last, so if
     * Spotify refuses to take it back, it can still be put back from there.
     */
    private suspend fun reverse(d: Decision) {
        val uri = d.entry.track.uri
        try {
            // It may already be back in the playlist, through Put back in History.
            if (d.removedFromPlaylist && d.entry.position in removedPositions) {
                val position = d.entry.position - removedPositions.count { it < d.entry.position }
                val snapshot = client.addToPlaylist(playlist.id, uri, position)
                d.removedFromPlaylist = false
                removedPositions -= d.entry.position
                updateSavedSongs(snapshot)
            }
            d.addedTo?.let { id ->
                if (id == Playlist.LIKED_SONGS_ID) {
                    client.removeFromLibrary(uri)
                } else {
                    client.removeFromPlaylist(id, uri)
                    if (id == keepers?.id) keepersSongs?.removed(uri)
                }
                d.addedTo = null
            }
            withContext(Dispatchers.IO) { SongHistory.remove(d.time) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.e("Undo of song ${d.index + 1} failed", e)
            val problem = when {
                d.removedFromPlaylist && d.entry.position in removedPositions ->
                    "Couldn't put ${d.entry.track.name} back in ${playlist.name}. You can put it back from History."
                d.addedTo != null -> {
                    // Back in the playlist, so History mustn't offer to add it a second time.
                    withContext(Dispatchers.IO) { SongHistory.setRemoved(d.time, null) }
                    "Couldn't take ${d.entry.track.name} out of ${keepers?.name}: ${e.message}"
                }
                else -> return
            }
            Session.update { it.copy(lastAction = problem) }
        }
    }

    // ---------- The once-a-second loop ----------

    /** A second, or less if the nudge or a check for the next song is due sooner. */
    private fun untilNextTick(): Long {
        val n = now()
        return when {
            waitingForSong() -> (lastPoll + pollInterval() - n).coerceIn(1, 1_000)
            nudgeDue && isCountingDown() -> (deadline - NUDGE_MS - n).coerceIn(1, 1_000)
            else -> 1_000
        }
    }

    private fun waitingForSong() = index < 0 || skipRequestedAt != 0L

    /**
     * How often to check on Spotify: quickly right after asking for a song, and rarely while one
     * plays. A song that plays through gets a check just after it should end, so the next one
     * shows up at once without checking often all the way through.
     */
    private fun pollInterval(): Long = when {
        waitingForSong() -> if (now() - askedAt < QUICK_POLL_FOR_MS) QUICK_POLL_MS else FAST_POLL_MS
        // While paused there's nothing to time, but pressing play in Spotify should be noticed soon.
        pausedRemaining != null -> PAUSED_POLL_MS
        songEndsAt == 0L -> POLL_MS
        else -> (songEndsAt + AFTER_END_MS - lastPoll).coerceIn(MIN_POLL_MS, POLL_MS)
    }

    /**
     * Buzzes once when the countdown drops to [NUDGE_MS]. Adding time makes it due again. A song that
     * starts with no more than that gets no nudge, because it would only mark the start of the song.
     */
    private fun nudgeIfDue() {
        if (!isCountingDown()) return
        val left = deadline - now()
        if (left > NUDGE_MS) {
            nudgeDue = true
        } else if (nudgeDue) {
            nudgeDue = false
            if (left > 0 && prefs.nudgeBeforeSkip) haptics.play(Haptic.NUDGE)
        }
    }

    private suspend fun tick(): String? {
        nudgeIfDue()
        val n = now()
        val due = isCountingDown() && n >= deadline
        if (due || n - lastPoll >= pollInterval()) {
            try {
                val state = client.playback()
                lastPoll = now()
                failures = 0
                process(state)?.let { return it }
                // Only skip once Spotify confirms the same song is still playing.
                if (isCountingDown() && now() >= deadline) skip()?.let { return it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: NotLoggedInException) {
                throw e
            } catch (e: Exception) {
                lastPoll = now()
                failures++
                if (failures >= MAX_FAILURES) return "Lost touch with Spotify: ${e.message}"
                status("Having trouble reaching Spotify. Retrying…")
            }
        }
        publishCountdown()
        return null
    }

    private fun isCountingDown() = current != null && !kept && pausedRemaining == null && skipRequestedAt == 0L

    /** Finds which of our songs Spotify is playing. Prefers the current one or later. */
    private fun queueIndexOf(track: Track): Int? {
        val range = batchStart until batchEnd
        return range.firstOrNull { it >= index && queue[it].track.uri == track.uri }
            ?: range.firstOrNull { queue[it].track.uri == track.uri }
            // Spotify sometimes plays another copy of a song (a different id for the same
            // recording). Match those by title and artists, nearest first.
            ?: range.firstOrNull { it >= index && sameSong(queue[it].track, track) }
            ?: range.firstOrNull { sameSong(queue[it].track, track) }
    }

    private fun sameSong(a: Track, b: Track) =
        a.name.equals(b.name, ignoreCase = true) && a.artists.equals(b.artists, ignoreCase = true)

    /** Reacts to what Spotify says is playing. Returns a message if the session should end. */
    private suspend fun process(state: PlaybackState?): String? {
        val n = now()
        val playing = state?.track?.let { queueIndexOf(it) }

        // Just after an Undo, Spotify can still report the song it was on. Give it a moment.
        if (index < 0 && playing != null && playing in leftover && n - askedAt < SETTLE_MS) return null

        if (state == null || playing == null) {
            // Still waiting for Spotify to start this batch.
            if (index < 0) {
                val waited = n - batchStartedAt
                if (!retriedStart && waited > START_RETRY_MS) {
                    // Spotify said yes but isn't playing. Wake the phone and ask once more.
                    retriedStart = true
                    DebugLog.e("Nothing playing ${waited / 1000} s after play (Spotify reports: ${describe(state)}); asking again")
                    status("Nudging Spotify…")
                    attempt { client.transferPlayback(deviceId) }
                    client.playTracks(deviceId, queue.subList(batchStart, batchEnd).map { it.track.uri })
                    return null
                }
                if (waited > START_TIMEOUT_MS) {
                    DebugLog.e("Gave up waiting for Spotify to play (Spotify reports: ${describe(state)})")
                    return "Spotify didn't start playing. Open Spotify, play any song for a moment, then try again."
                }
                return null
            }
            // The last song of this batch ended: hand Spotify the next batch.
            if (index == batchEnd - 1 && batchEnd < queue.size) {
                playFrom(batchEnd)
                return null
            }
            if (lostSince == 0L) lostSince = n
            if (n - lostSince < LOST_GRACE_MS) return null
            // Spotify moved on to a song that isn't ours, for example one from its own Up Next
            // queue. Take back over once per song before giving up.
            val other = state?.track
            if (other != null && !recoveredThisSong) {
                recoveredThisSong = true
                val target = if (skipRequestedAt != 0L || index in decided) index + 1 else index
                DebugLog.e("Spotify is playing ${other.uri} (context ${state?.contextUri ?: "none"}), not a song from this session; going back to song ${target + 1}")
                if (target >= queue.size) return "That's every song. You kept ${Session.ui.value.keptCount}."
                status("Spotify wandered off. Getting back on track…")
                playFrom(target)
                return null
            }
            DebugLog.e("Ending: Spotify reports ${other?.uri ?: "no song"} (context ${state?.contextUri ?: "none"})")
            return when {
                index == queue.size - 1 -> "That's every song. You kept ${Session.ui.value.keptCount}."
                state == null || state.track == null -> "Spotify stopped playing, so VibeCheck stopped too."
                else -> "Spotify started playing something else, so VibeCheck stopped."
            }
        }
        lostSince = 0L

        // When Spotify runs out of songs in a batch it may stop on, or jump back to, a song
        // we've already been through. Either way, it's time for the next batch.
        val batchFinished = index == batchEnd - 1 && !state.isPlaying &&
            ((playing == index && state.progressMs < 1_000) || (playing < index && playing in decided))
        if (batchFinished) {
            if (batchEnd < queue.size) {
                playFrom(batchEnd)
                return null
            }
            return "That's every song. You kept ${Session.ui.value.keptCount}."
        }

        if (playing != index) {
            onNewSong(playing, state)
            return null
        }

        if (skipRequestedAt != 0L) {
            if (n - skipRequestedAt > SKIP_TIMEOUT_MS) {
                skipRequestedAt = 0L // The skip didn't take, so the countdown will try again.
                showCurrentAgain()
            }
            return null
        }

        listen?.observe(state.isPlaying, n)
        noteSongEnd(state, n)

        // Pause the countdown while Spotify is paused.
        val paused = pausedRemaining
        if (!state.isPlaying && paused == null) {
            pausedRemaining = (deadline - n).coerceAtLeast(MIN_AFTER_RESUME_MS)
            pausedSince = n
        } else if (state.isPlaying && paused != null) {
            deadline = n + paused
            pausedRemaining = null
        }
        if (pausedRemaining != null && n - pausedSince > MAX_PAUSE_MS) {
            return "Spotify was paused for 30 minutes, so VibeCheck stopped."
        }
        return null
    }

    /** Works out when the song playing now should end, from how far in Spotify says it is. */
    private fun noteSongEnd(state: PlaybackState, n: Long) {
        val length = state.track?.durationMs?.takeIf { it > 0 } ?: current?.track?.durationMs ?: 0L
        songEndsAt = if (state.isPlaying && length > 0) n + (length - state.progressMs).coerceAtLeast(0) else 0L
    }

    private suspend fun onNewSong(newIndex: Int, state: PlaybackState) {
        saveListen()
        listen = ListenTracker(
            queue[newIndex],
            songsLeft = queue.size - newIndex - 1,
            clock = now(),
            playing = state.isPlaying,
            // For the genres in Stats. Spotify's "now playing" names the artists; the playlist does too.
            artistIds = state.track?.artistIds.orEmpty().ifEmpty { queue[newIndex].track.artistIds },
        )
        index = newIndex
        recoveredThisSong = false
        kept = false
        skipRequestedAt = 0L
        nudgeDue = false
        // Songs saved before version 0.2.13 don't say whether they're explicit, but what Spotify
        // sends about the song playing now does.
        val track = queue[newIndex].track.let { it.copy(explicit = it.explicit ?: state.track?.explicit) }
        show(newIndex, starting = false, track = track)
        status("")

        // Not known yet for this song. If it's told to start part-way in, its end moves too, so
        // the next check works it out.
        songEndsAt = 0L
        if (startPercent > 0 && track.durationMs > 0) {
            val target = track.durationMs * startPercent / 100
            if (state.progressMs < target - 3_000) attempt { client.seek(target) }
        }

        val n = now()
        deadline = n + listenMs
        if (state.isPlaying) {
            pausedRemaining = null
        } else {
            pausedRemaining = listenMs
            pausedSince = n
        }
    }

    private fun publishCountdown() {
        val paused = pausedRemaining
        val leftMs = when {
            current == null || kept || skipRequestedAt != 0L -> null
            paused != null -> paused
            else -> (deadline - now()).coerceAtLeast(0)
        }
        Session.update { it.copy(secondsLeft = leftMs?.let { ms -> ((ms + 999) / 1000).toInt() }, paused = paused != null && !it.starting) }
    }

    // ---------- Finding the phone ----------

    private suspend fun findDevice(): Device? {
        var openedSpotify = false
        repeat(DEVICE_ATTEMPTS) {
            val devices = client.devices().filter { !it.isRestricted }
            val phone = devices.filter { it.type.equals("Smartphone", ignoreCase = true) }
            val pick = phone.firstOrNull { it.isActive } ?: phone.firstOrNull() ?: devices.firstOrNull { it.isActive }
            if (pick != null) return pick
            if (!openedSpotify) {
                openedSpotify = true
                status("Opening Spotify…")
                openSpotify()
            }
            delay(2_000)
        }
        return null
    }

    private fun openSpotify() {
        val intent = context.packageManager.getLaunchIntentForPackage(SPOTIFY_PACKAGE) ?: return
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            // Android may block this if VibeCheck is in the background. The user can open Spotify themselves.
        }
    }

    // ---------- Helpers ----------

    /** What Spotify says is playing, for the debug log. Song names are left out. */
    private fun describe(state: PlaybackState?): String = when {
        state == null -> "nothing"
        state.track == null -> "no song, playing=${state.isPlaying}"
        else -> "a song not in this session, playing=${state.isPlaying}, context=${state.contextUri ?: "none"}"
    }

    private fun status(text: String) = Session.update { it.copy(status = text) }

    private fun now() = SystemClock.elapsedRealtime()

    /** Runs [block], showing any error as the status instead of ending the session. */
    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: NotLoggedInException) {
            throw e
        } catch (e: Exception) {
            status(e.message ?: "That didn't work. Try again.")
        }
    }

    private suspend fun <T> attempt(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: NotLoggedInException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val SPOTIFY_PACKAGE = "com.spotify.music"
        /** How many songs Spotify gets at once. Spotify doesn't publish a limit, so this stays modest. */
        const val BATCH_SIZE = 50
        const val POLL_MS = 10_000L
        const val PAUSED_POLL_MS = 5_000L
        /** A song that should have ended is checked on this soon after, and no more often than [MIN_POLL_MS]. */
        const val AFTER_END_MS = 500L
        const val MIN_POLL_MS = 1_000L
        const val FAST_POLL_MS = 1_500L
        /** Right after asking for a song, Spotify is checked this often, for this long. */
        const val QUICK_POLL_MS = 500L
        const val QUICK_POLL_FOR_MS = 3_000L
        /** How long Spotify may keep reporting the old song after being asked for another. */
        const val SETTLE_MS = 4_000L
        /** How many covers after the current one to load ahead of time. */
        const val COVERS_AHEAD = 3
        /** How long a session waits for clean-up before it ends. Less than Stop's own limit in SessionService. */
        const val TIDY_ON_STOP_MS = 2_000L
        const val TIDY_ON_START_MS = 10_000L
        const val START_RETRY_MS = 8_000L
        const val START_TIMEOUT_MS = 30_000L
        const val LOST_GRACE_MS = 6_000L
        const val SKIP_TIMEOUT_MS = 8_000L
        const val MIN_AFTER_RESUME_MS = 3_000L
        /** How long before a skip the nudge comes. */
        const val NUDGE_MS = 5_000L
        const val MAX_PAUSE_MS = 30 * 60_000L
        const val MAX_FAILURES = 5
        const val DEVICE_ATTEMPTS = 10
    }
}
