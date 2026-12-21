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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs one listening session. It loads the playlist, sorts it, and hands Spotify the songs
 * in that order, a batch at a time. For each song it counts down and skips unless the user
 * keeps, likes or adds it.
 *
 * With clean-up on, skipped songs are removed from the playlist and kept songs are moved to
 * the keepers playlist. A kept song is only removed once it's safely in the keepers playlist.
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
    private var allEntries: List<PlaylistEntry> = emptyList()
    private var savedSnapshot: String? = null
    /** How many items the playlist held as loaded, counting songs Spotify can't play. */
    private var loadedTotal = 0

    private class Decision(
        val index: Int,
        val entry: PlaylistEntry,
        var kept: Boolean,
        val removedFromPlaylist: Boolean,
        /** The id of the playlist (or Liked Songs) this keep added the song to. Null if it added nothing. */
        var addedTo: String?,
        /** The History list item for this decision, so Undo can take it back out. */
        val historyTime: Long,
        /** The song's Stats record, so Undo can mark it. */
        val listen: ListenTracker?,
    )
    private var lastDecision: Decision? = null
    private val decided = mutableSetOf<Int>()

    private var kept = false
    private var deadline = 0L
    private var pausedRemaining: Long? = null
    private var pausedSince = 0L
    private var lastPoll = 0L
    private var skipRequestedAt = 0L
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
        try {
            withContext(Dispatchers.IO) { runCatching { ListenStats.prepare() } }
            DebugLog.i("Session starting: ${playlist.trackCount} songs, sort ${config.sort}, start at ${config.startAt}, keepers ${keepers?.let { if (it.isLikedSongs) "Liked Songs" else "playlist" } ?: "off"}")
            val all = loadSongs()
            queue = config.sort.sort(all).drop((config.startAt - 1).coerceAtLeast(0))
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
                val command = withTimeoutOrNull(untilNextTick()) { commands.receive() }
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

    /** Saves the Stats record of the song that just finished its turn. */
    private suspend fun saveListen() {
        val l = listen ?: return
        listen = null
        val row = l.toListen(now(), sessionId, playlist)
        l.savedId = withContext(Dispatchers.IO) { ListenStats.add(row) }
    }

    /**
     * The playlist's songs: the copy saved on the phone if the playlist hasn't changed since.
     * If it has only grown, just the new songs at the end are loaded and added to the copy.
     * Otherwise everything is loaded from Spotify and saved for next time.
     */
    private suspend fun loadSongs(): List<PlaylistEntry> {
        status("Checking ${playlist.name}…")
        val snapshot = attempt { client.playlistSnapshot(playlist.id) }
        val saved = if (config.reloadSongs) null else cache.load(playlist.id)
        var total = 0
        val all = when {
            saved != null && snapshot != null && saved.snapshot == snapshot -> {
                DebugLog.i("Using ${saved.entries.size} saved songs; the playlist hasn't changed")
                total = savedTotal(saved)
                saved.entries
            }
            else -> {
                val topped = if (saved != null && snapshot != null) attempt { topUp(saved) } else null
                val entries = if (topped != null) {
                    total = topped.second
                    topped.first
                } else {
                    DebugLog.i(
                        when {
                            config.reloadSongs -> "Reloading songs, as asked"
                            snapshot == null -> "Couldn't get the playlist's version; loading songs"
                            saved != null -> "The playlist changed since songs were saved; loading songs"
                            else -> "No saved songs yet; loading songs"
                        }
                    )
                    status("Loading songs…")
                    val (loaded, count) = client.playlistEntries(playlist.id) { done, of ->
                        if (of > 0) status("Loading songs… $done of $of")
                    }
                    total = count
                    loaded
                }
                if (snapshot != null && entries.isNotEmpty()) cache.save(playlist.id, snapshot, total, entries)
                else cache.delete(playlist.id)
                entries
            }
        }
        allEntries = all
        loadedTotal = total
        savedSnapshot = snapshot.takeIf { all.isNotEmpty() }
        return all
    }

    /** How many items the playlist held when [saved] was made. Older copies didn't keep it. */
    private fun savedTotal(saved: PlaylistCache.Saved): Int =
        if (saved.total >= 0) saved.total else (saved.entries.maxOfOrNull { it.position } ?: -1) + 1

    /**
     * When a playlist changed only by songs being added at the end, loads just those and adds
     * them to [saved]. Returns null, so everything gets loaded, if anything else might have
     * changed. To check, it compares the first, a middle, and the last saved page with Spotify:
     * if a song was removed or moved before the end, the songs after it sit in other places.
     */
    private suspend fun topUp(saved: PlaylistCache.Saved): Pair<List<PlaylistEntry>, Int>? {
        val oldTotal = savedTotal(saved)
        if (oldTotal < 300 || saved.entries.isEmpty()) return null
        status("Checking for new songs…")
        val savedUris = saved.entries.associate { it.position to it.track.uri }
        val lastOffset = ((oldTotal - 1) / 100) * 100
        var newTotal = 0
        for (offset in listOf(0, (oldTotal / 200) * 100, lastOffset).distinct()) {
            val page = client.playlistPage(playlist.id, offset)
            if (offset == lastOffset) newTotal = page.total
            val end = minOf(offset + page.itemCount, oldTotal)
            val expected = savedUris.filterKeys { it in offset until end }
            val actual = page.entries.filter { it.position < end }.associate { it.position to it.track.uri }
            if (page.itemCount < minOf(100, oldTotal - offset) || expected != actual) {
                DebugLog.i("Songs were removed or moved in the playlist, not just added at the end")
                return null
            }
        }
        if (newTotal < oldTotal) return null
        val added = newTotal - oldTotal
        DebugLog.i("The playlist grew from $oldTotal to $newTotal items; loading only the new ones")
        if (added == 0) return saved.entries to oldTotal
        status("Adding $added new songs…")
        val (fresh, total) = client.playlistEntries(playlist.id, from = oldTotal) { done, of ->
            if (of > 0) status("Adding new songs… $done of $of")
        }
        return (saved.entries + fresh) to total
    }

    /**
     * After VibeCheck removes or puts back a song, updates the saved copy to match, under the
     * playlist's new version tag. Without a new tag the saved copy is dropped, so the next
     * session loads fresh.
     */
    private suspend fun updateSavedSongs(newSnapshot: String?) {
        if (savedSnapshot == null) return
        if (newSnapshot == null) {
            savedSnapshot = null
            cache.delete(playlist.id)
            return
        }
        savedSnapshot = newSnapshot
        val removed = removedPositions.toList()
        val remaining = allEntries
            .filter { it.position !in removedPositions }
            .map { e -> e.copy(position = e.position - removed.count { it < e.position }) }
        cache.save(playlist.id, newSnapshot, loadedTotal - removed.size, remaining)
    }

    /** Hands Spotify the next batch of songs, starting at queue index [from]. */
    private suspend fun playFrom(from: Int) {
        batchStart = from
        batchEnd = minOf(queue.size, from + BATCH_SIZE)
        index = -1
        skipRequestedAt = 0L
        lostSince = 0L
        startedPlayback = true
        client.playTracks(deviceId, queue.subList(batchStart, batchEnd).map { it.track.uri })
        batchStartedAt = now()
        lastPoll = batchStartedAt
        retriedStart = false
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
            putBack(command)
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
                    if (skipRequestedAt == 0L) finished = skip()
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
                Command.SkipNow -> {
                    if (skipRequestedAt == 0L) finished = skip()
                }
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
            status("Skipping…")
            client.next()
        }
        return null
    }

    /** Records a keep or skip and, with clean-up on, tidies the playlists. */
    private suspend fun decide(entry: PlaylistEntry, kept: Boolean) {
        if (!decided.add(index)) return
        val timer = !kept && current == entry && isCountingDown() && now() >= deadline
        DebugLog.i("Song ${index + 1}: " + if (kept) "kept" else if (timer) "skipped when the timer ran out" else "skipped by you")
        var addedToKeepers = false
        var removed = false
        var action: String? = null
        if (keepers != null) {
            try {
                if (kept) {
                    if (keepers.isLikedSongs) {
                        // A song that was already liked stays liked if this keep is undone.
                        if (!client.isInLibrary(entry.track.uri)) {
                            client.saveToLibrary(entry.track.uri)
                            addedToKeepers = true
                        }
                        Session.update { it.copy(liked = true) }
                    } else {
                        client.addToPlaylist(keepers.id, entry.track.uri)
                        addedToKeepers = true
                    }
                }
                // A kept song only leaves the playlist once it's safely in the keepers playlist.
                val snapshot = client.removeFromPlaylist(playlist.id, entry.track.uri)
                removed = true
                removedPositions += entry.position
                updateSavedSongs(snapshot)
            } catch (e: CancellationException) {
                throw e
            } catch (e: NotLoggedInException) {
                throw e
            } catch (e: Exception) {
                action = if (addedToKeepers) {
                    "Added to ${keepers.name}, but couldn't remove it from ${playlist.name}: ${e.message}"
                } else {
                    "Couldn't update your playlists: ${e.message}"
                }
            }
        }
        val tracker = listen?.takeIf { current == entry }
        tracker?.decide(if (kept) Outcome.KEPT else if (timer) Outcome.TIMER else Outcome.SKIPPED, now())
        val historyTime = System.currentTimeMillis()
        val item = HistoryItem(
            time = historyTime,
            trackUri = entry.track.uri,
            trackName = entry.track.name,
            artists = entry.track.artists,
            imageUrl = entry.track.imageUrl,
            sourceId = playlist.id,
            sourceName = playlist.name,
            kept = kept,
            keepersName = if (kept) keepers?.name else null,
            keepersId = if (kept) keepers?.id else null,
            removed = removed,
            position = if (removed) entry.position - removedPositions.count { it < entry.position } else null,
            explicit = entry.track.explicit
                ?: Session.ui.value.track?.takeIf { it.uri == entry.track.uri }?.explicit,
        )
        withContext(Dispatchers.IO) { SongHistory.add(item) }
        lastDecision = Decision(index, entry, kept, removed, keepers?.id.takeIf { addedToKeepers }, historyTime, tracker)
        Session.update {
            it.copy(
                lastAction = action,
                undoLabel = undoLabel(kept, entry),
            )
        }
    }

    private fun undoLabel(kept: Boolean, entry: PlaylistEntry) = "Undo ${if (kept) "keep" else "skip"}: ${entry.track.name}"

    /** Puts a song this session took out back where it was, when it's asked for in History. */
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
        val d = lastDecision?.takeIf { it.historyTime == command.time } ?: return
        d.kept = command.kept
        d.addedTo = command.addedTo
        Session.update { it.copy(undoLabel = undoLabel(d.kept, d.entry)) }
    }

    /** Takes back the last keep or skip: puts the song back where it was and plays it again. */
    private suspend fun undo() {
        val d = lastDecision ?: return
        lastDecision = null
        Session.update { it.copy(undoLabel = null, lastAction = null) }
        withContext(Dispatchers.IO) { SongHistory.remove(d.historyTime) }
        d.listen?.let { l ->
            l.undone = true
            l.savedId?.let { id -> withContext(Dispatchers.IO) { ListenStats.markUndone(id) } }
        }
        // It may already be back in the playlist, through Put back in History.
        if (d.removedFromPlaylist && d.entry.position in removedPositions) {
            removedPositions -= d.entry.position
            val position = d.entry.position - removedPositions.count { it < d.entry.position }
            updateSavedSongs(client.addToPlaylist(playlist.id, d.entry.track.uri, position))
        }
        d.addedTo?.let { id ->
            if (id == Playlist.LIKED_SONGS_ID) {
                client.removeFromLibrary(d.entry.track.uri)
            } else {
                client.removeFromPlaylist(id, d.entry.track.uri)
            }
        }
        if (d.kept) Session.update { it.copy(keptCount = (it.keptCount - 1).coerceAtLeast(0)) }
        decided -= d.index
        status("Playing ${d.entry.track.name} again")
        playFrom(d.index)
    }

    // ---------- The once-a-second loop ----------

    /** A second, or less if the nudge is due sooner, so it lands right on time. */
    private fun untilNextTick(): Long =
        if (nudgeDue && isCountingDown()) (deadline - NUDGE_MS - now()).coerceIn(1, 1_000) else 1_000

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
        val interval = if (index < 0 || skipRequestedAt != 0L) FAST_POLL_MS else POLL_MS
        if (due || n - lastPoll >= interval) {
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
            }
            return null
        }

        listen?.observe(state.isPlaying, n)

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

    private suspend fun onNewSong(newIndex: Int, state: PlaybackState) {
        saveListen()
        listen = ListenTracker(queue[newIndex], songsLeft = queue.size - newIndex - 1, clock = now(), playing = state.isPlaying)
        index = newIndex
        recoveredThisSong = false
        kept = false
        skipRequestedAt = 0L
        nudgeDue = false
        // Songs saved before version 0.2.13 don't say whether they're explicit, but what Spotify
        // sends about the song playing now does.
        val track = queue[newIndex].track.let { it.copy(explicit = it.explicit ?: state.track?.explicit) }
        Session.update {
            it.copy(
                track = track, kept = false, liked = false, addedTo = emptyList(),
                position = newIndex + 1 + (config.startAt - 1).coerceAtLeast(0),
                total = queue.size + (config.startAt - 1).coerceAtLeast(0),
                status = "",
            )
        }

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

        val liked = attempt { client.isInLibrary(track.uri) } ?: false
        Session.update { it.copy(liked = liked) }
    }

    private fun publishCountdown() {
        val paused = pausedRemaining
        val leftMs = when {
            current == null || kept || skipRequestedAt != 0L -> null
            paused != null -> paused
            else -> (deadline - now()).coerceAtLeast(0)
        }
        Session.update { it.copy(secondsLeft = leftMs?.let { ms -> ((ms + 999) / 1000).toInt() }, paused = paused != null) }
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
        const val POLL_MS = 5_000L
        const val FAST_POLL_MS = 1_500L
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
