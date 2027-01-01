package app.vibecheck.session

import app.vibecheck.data.DebugLog
import app.vibecheck.data.Outcome
import app.vibecheck.data.SessionSummary
import app.vibecheck.spotify.AlbumSpot
import app.vibecheck.spotify.Device
import app.vibecheck.spotify.NotLoggedInException
import app.vibecheck.spotify.PlaybackState
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.PlaylistEntry
import app.vibecheck.spotify.SpotifyException
import app.vibecheck.spotify.Track
import app.vibecheck.spotify.pickDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlin.math.abs

/**
 * True if Spotify last started a song that was asked for as part of its album, after ignoring a list
 * of songs. The next session starts that way, until VibeCheck is closed.
 */
@Volatile
internal var byAlbumWorkedLast = false

/**
 * Runs one listening session. It loads the playlist, sorts it, and hands Spotify the songs
 * in that order, a batch at a time. For each song it counts down and skips unless the user
 * keeps it.
 *
 * With clean-up on, skipped songs are removed from the playlist and kept songs are moved to
 * the keepers playlist (see [PlaylistTidier]). That happens in the background (see [TidyQueue]),
 * so the next song doesn't wait for it.
 *
 * Everything it needs from the phone and from Spotify comes through [host], so a test can run
 * a whole session against a pretend Spotify.
 *
 * The next song goes on the card as soon as the last one is done, before Spotify has started it.
 *
 * It checks Spotify every few seconds instead of every second, to stay well inside Spotify's
 * request limits, and keeps the countdown itself on the phone. When the phone goes quiet or
 * starts playing again, it checks straight away (see [soundCheckDue]).
 *
 * In hands-on mode there's no countdown: a song plays until it's kept or skipped. One that plays to
 * its end is left undecided. It stays in the playlist and comes up again in the next session.
 *
 * Now and then Spotify says yes to a list of songs and then plays nothing. Then VibeCheck asks for one
 * song at a time instead, each as part of its album (see [askForSongs]).
 *
 * A phone call pauses the session until Play is pressed, so no song is skipped, or taken out of
 * the playlist, while nobody is listening (see [watchForCalls]).
 */
class SkipRunner(
    private val host: SessionHost,
    private val config: SessionConfig,
    private var listenMs: Long,
    private var startPercent: Int,
    private var handsOn: Boolean = false,
) {
    private val playlist = config.playlist
    private val keepers = config.keepers
    private val client = host.spotify
    /** Moves and removes songs for clean-up, and takes that back for Undo. */
    private val tidier = PlaylistTidier(host, playlist, keepers, config.songs, config.unlikeSkipped)
    private val commands = Channel<Command>(Channel.UNLIMITED)

    /** The songs in the order they'll play. */
    private var queue: List<PlaylistEntry> = emptyList()
    /** Index in [queue] of the song playing now, or -1 before the first one starts. */
    private var index = -1
    /** The slice of [queue] Spotify was last given: [batchStart] until [batchEnd]. */
    private var batchStart = 0
    private var batchEnd = 0
    private var deviceId = ""
    /** True while songs are asked for one at a time, each as part of its album. See [askForSongs]. */
    private var byAlbum = byAlbumWorkedLast
    /** The album the song playing now was asked for in. Null if it was asked for in a list. */
    private var albumUri: String? = null

    private var lastDecision: Decision? = null
    /** The last few keeps and skips that haven't been taken back, oldest first, for Undo's list. */
    private val recent = ArrayDeque<Decision>()
    private val decided = mutableSetOf<Int>()
    /** Every keep and skip of the session, and the places in [queue] of the songs that played, for [summary]. */
    private val decisions = ArrayList<Decision>()
    private val heard = mutableSetOf<Int>()
    /** How long the songs before this one played. */
    private var listenedMs = 0L
    /** Songs that gave way to the next one without being kept or skipped. */
    private val leftUndecided = mutableSetOf<Int>()

    private var kept = false
    private var deadline = 0L
    private var pausedRemaining: Long? = null
    private var pausedSince = 0L
    private var lastPoll = 0L
    /** When the song playing now should end, by this phone's clock. 0 when that isn't known. */
    private var songEndsAt = 0L
    /** How far into the song Spotify was at [placeAt], and the song's length. Null when that isn't known. */
    private var placeMs: Long? = null
    private var placeAt = 0L
    private var songLengthMs = 0L
    private var skipRequestedAt = 0L
    /** Whether music was playing on this phone at the last look. */
    private var musicWasPlaying = false
    /** How many early checks on Spotify are left since the music last stopped or started. */
    private var soundChecksLeft = 0
    private var nextSoundCheck = 0L
    /** Whether there was a phone call at the last look, and when the last one ended (0 before that). */
    private var wasInCall = false
    private var callEndedAt = 0L
    /** True from the start of a phone call until Play is pressed. */
    private var heldByCall = false
    /** True once Spotify has been seen paused since the call ended. */
    private var quietAfterCall = false
    /** True while the pause is one asked for in VibeCheck. */
    private var pausedByYou = false
    /**
     * While the list behind a long press on Keep is open: when the countdown was last held back for
     * it. Otherwise 0. See [holdWhileChoosing].
     */
    private var choosingSince = 0L
    /** When Spotify was last asked to change songs. It's checked more often just after. */
    private var askedAt = 0L
    /** Songs Spotify may still report for a moment after [playFrom] asked for a different one. */
    private var leftover: Set<Int> = emptySet()
    /** True while the song playing now still has its nudge to come. */
    private var nudgeDue = false
    /** The place in [queue] of the song that was asked to play to its end, or -1. */
    private var toEndAt = -1
    private var lostSince = 0L
    /** What Spotify last said it was playing. */
    private var lastSeen: PlaybackState? = null
    /** What Spotify was playing just before it was last asked to play a song. */
    private var beforeAsking: PlaybackState? = null
    /**
     * Songs Spotify plays under a different link from the one in the playlist: its link, then the
     * playlist's. See [standInFor].
     */
    private val standIns = mutableMapOf<String, String>()
    private var failures = 0
    /** True once VibeCheck has taken back over from Spotify during the current song. */
    private var recoveredThisSong = false
    /** True from when Spotify fails to jump within the song playing now, until it reports that song again. */
    private var jumpFailed = false
    private var batchStartedAt = 0L
    private var retriedStart = false
    /** True once Spotify has said yes to the last request for songs. */
    private var askedOk = false

    private val current: PlaylistEntry? get() = queue.getOrNull(index)
    /** True while the song playing now plays to its end, without a countdown. */
    private val toEnd: Boolean get() = index >= 0 && index == toEndAt

    /** Stats for the song playing now. Saved when the next song starts or the session ends. */
    private var listen: ListenTracker? = null
    /** When this session started. History items from it have a later time. */
    private val sessionId = System.currentTimeMillis()

    /** True once VibeCheck has asked Spotify to play, so Stop knows to pause the music. */
    @Volatile
    var startedPlayback = false
        private set

    /** True once the session has got to the end of its songs. */
    var playedEverySong = false
        private set

    /** False if the session has already ended. */
    fun send(command: Command): Boolean = commands.trySend(command).isSuccess

    /** Runs until the session ends and returns a message saying why. */
    suspend fun run(): String {
        val message = playThrough()
        TidyQueue.waitUntilDone(TIDY_ON_STOP_MS)
        return message
    }

    /** What the session has come to so far. Null if no song has played. */
    fun summary(): SessionSummary? {
        if (heard.isEmpty()) return null
        val made = decisions.filter { !it.undone && (it.kept || !it.putBack) }
        // Another copy of a song that's been kept or skipped is left out next time too.
        val done = made.mapTo(HashSet()) { it.entry.track.uri }
        return SessionSummary(
            playlistName = playlist.name,
            heard = heard.size,
            kept = made.count { it.kept },
            skipped = made.count { !it.kept && !it.unfinished },
            undecided = (heard.size - made.size).coerceAtLeast(0),
            unfinished = made.count { it.unfinished },
            stillToHear = queue.count { it.track.uri !in done },
            listenedMs = listenedMs + (listen?.playedBy(now()) ?: 0L),
            cleanUp = tidier.cleansUp,
        )
    }

    private fun everySong(): String {
        playedEverySong = true
        return "That's every song. You kept ${Session.ui.value.keptCount}."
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
            withContext(Dispatchers.IO) { runCatching { host.stats.prepare() } }
            DebugLog.i("Session starting: ${playlist.trackCount} songs, sort ${config.sort}, keepers ${keepers?.let { if (it.isLikedSongs) "Liked Songs" else "playlist" } ?: "off"}" +
                if (playlist.isLikedSongs) ", playing Liked Songs, unlike skipped ${if (config.unlikeSkipped) "on" else "off"}" else "")
            val all = tidier.loadSongs(config.reloadSongs) { status(it) }
            // Songs kept or skipped in an earlier session aren't played again, whatever the order.
            val toHear = tidier.stillToHear(all)
            if (toHear.size < all.size) DebugLog.i("Leaving out ${all.size - toHear.size} songs already kept or skipped")
            queue = withContext(Dispatchers.Default) {
                // Spotify shows Liked Songs with the newest first, and they're loaded the other way around.
                if (playlist.isLikedSongs && config.sort == SortOrder.PLAYLIST) toHear.sortedByDescending { it.position } else config.sort.sort(toHear)
            }
            if (queue.isEmpty()) {
                return if (config.songs != null) {
                    "There's no new music left to go through."
                } else if (all.isEmpty() && playlist.trackCount > 0) {
                    "Spotify didn't send the songs in ${playlist.name}. It only shares the songs of playlists you own."
                } else if (all.isNotEmpty()) {
                    "You've already kept or skipped every song in ${playlist.name}. Hold Listen and tap Start over to hear them again."
                } else {
                    "There are no playable songs in ${playlist.name} to go through."
                }
            }
            Session.update { it.copy(total = queue.size, keepers = keepers) }

            val device = findDevice()
                ?: return "Couldn't find Spotify on your phone. Open Spotify, play any song for a moment, then try again."
            deviceId = device.id
            DebugLog.i("Playing on a ${device.type} (active: ${device.isActive})")
            if (!device.isActive) {
                // An idle phone often accepts a play request and then ignores it. Waking it first helps.
                status("Waking up Spotify…")
                quietly { client.transferPlayback(deviceId) }
                delay(1_500)
            }
            status("Starting ${playlist.name}…")
            // Listen pressed during a call means play now, so only a call that starts later counts.
            wasInCall = host.inCall()
            playFrom(0)

            while (true) {
                val command = nextCommand(untilNextTick())
                holdWhileChoosing()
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
        listenedMs += row.playedMs ?: 0L
        l.savedId = withContext(Dispatchers.IO) { host.stats.add(row, l.artistIds) }
    }

    /** Hands Spotify the next batch of songs, starting at queue index [from]. */
    private suspend fun playFrom(from: Int) {
        val undecided = from > index && leaveUndecided()
        leftover = setOf(index, if (skipRequestedAt != 0L) index + 1 else index) - from
        choosingSince = 0L
        batchStart = from
        index = -1
        skipRequestedAt = 0L
        lostSince = 0L
        beforeAsking = lastSeen
        startedPlayback = true
        showComing(from, undecided)
        // Set before asking, so that if the request fails, the usual wait and second try still follow.
        batchStartedAt = now()
        askedAt = batchStartedAt
        retriedStart = false
        askForSongs()
        batchStartedAt = now()
        askedAt = batchStartedAt
        lastPoll = batchStartedAt
    }

    /**
     * Asks Spotify to play the songs from [batchStart] on.
     *
     * Usually that's a list of songs. Some versions of Spotify's Android app say yes to a list and then
     * play nothing, but do play the same song when it's asked for as part of its album. That way there's
     * only one song at a time, because Spotify carries on with the album after it, and each song
     * costs one request more. So it's only used once a list has been ignored.
     */
    private suspend fun askForSongs() {
        askedOk = false
        batchEnd = if (byAlbum) batchStart + 1 else minOf(queue.size, batchStart + BATCH_SIZE)
        val spot = if (byAlbum) albumSpot(queue[batchStart].track) else null
        albumUri = spot?.albumUri
        if (spot == null) {
            client.playTracks(deviceId, queue.subList(batchStart, batchEnd).map { it.track.uri })
        } else {
            client.playInAlbum(deviceId, spot)
        }
        askedOk = true
    }

    /** Looks up which album [track] is on. Null if that can't be found out. */
    private suspend fun albumSpot(track: Track): AlbumSpot? {
        val spot = try {
            client.albumSpot(track.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: NotLoggedInException) {
            throw e
        } catch (e: Exception) {
            DebugLog.e("Couldn't look up a song's album", e)
            null
        }
        if (spot != null && spot.trackUri != track.uri) standIns[spot.trackUri] = track.uri
        return spot
    }

    /** Puts song [i] on the card before Spotify plays it. The first song of a session waits for Spotify. */
    private fun showComing(i: Int, lastUndecided: Boolean = false) {
        if (Session.ui.value.track == null) return
        show(i, starting = true, lastUndecided = lastUndecided)
    }

    /** Notes it if the song playing until now was neither kept nor skipped. True if so. */
    private fun leaveUndecided(): Boolean {
        if (index < 0 || index in decided) return false
        leftUndecided += index
        return true
    }

    /** Puts song [i] on the card and the one after it behind, and gets the next few covers ready. */
    private fun show(i: Int, starting: Boolean, track: Track = queue[i].track, lastUndecided: Boolean = false) {
        Session.update {
            // Already on the card when Spotify catches up, so what's known about the last song stays.
            val lastWasKept = if (it.starting) it.lastWasKept else it.kept
            it.copy(
                track = track,
                nextTrack = queue.getOrNull(i + 1)?.track,
                starting = starting,
                lastWasKept = lastWasKept,
                lastUndecided = if (it.starting) it.lastUndecided else lastUndecided,
                kept = false,
                position = i + 1,
                total = queue.size,
                secondsLeft = null,
                songSeconds = null,
                toEnd = false,
                paused = false,
            )
        }
        host.preloadCovers((i..i + COVERS_AHEAD).mapNotNull { queue.getOrNull(it)?.track?.imageUrl })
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
            if (!host.inCall()) heldByCall = false
            guarded { undo() }
            return null
        }
        if (command is Command.UndoOne) {
            guarded { undoOne(command.time) }
            return null
        }
        if (command is Command.ChangeListen) {
            changeListen(command.seconds * 1000L)
            return null
        }
        if (command is Command.HandsOn) {
            changeHandsOn(command.on)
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
        if (command is Command.PlayToEnd) {
            playToEnd(command.on)
            return null
        }
        if (command is Command.ChangeStart) {
            guarded { changeStart(command.percent) }
            return null
        }
        if (command is Command.JumpTo) {
            // Meant for a song that has ended by itself meanwhile.
            if (command.position == index + 1) guarded { jumpTo(command.seconds * 1000L) }
            return null
        }
        if (command is Command.Choosing) {
            choosing(command.on)
            return null
        }
        if (command is Command.WaitForVoice) {
            if (isCountingDown()) deadline = maxOf(deadline, now() + VOICE_WAIT_MS)
            return null
        }
        if (command is Command.KeepIn) {
            // Picked for a song that has ended by itself meanwhile.
            if (command.position != index + 1) return null
            // With nowhere to go, clean-up would take the song out of the playlist and leave it nowhere.
            if (command.places.none { it.id != playlist.id }) return null
        }
        if (command is Command.PutBack) {
            // Waits its turn, so a removal that's still going on is finished first.
            TidyQueue.add {
                if (tidier.putBack(command)) decisions.firstOrNull { it.time == command.item.time }?.putBack = true
            }
            return null
        }
        if (command is Command.HistoryKept) {
            historyKept(command)
            return null
        }
        if (current == null) return null
        // Choosing something once the call is over is as good as Play.
        if (!host.inCall()) heldByCall = false
        var finished: String? = null
        guarded {
            when (command) {
                // Keep moves the song to the keepers playlist and goes straight on to the next one.
                Command.Keep -> {
                    keep()
                    finished = skip()
                }
                is Command.KeepIn -> {
                    keep(command.places)
                    finished = skip()
                }
                Command.SkipNow -> finished = skip()
                Command.Undo, is Command.UndoOne, Command.Stop, is Command.ChangeListen, is Command.ChangeStart, is Command.AddTime, is Command.PlayToEnd,
                is Command.HandsOn, is Command.JumpTo, is Command.Choosing, Command.WaitForVoice, Command.TogglePause, is Command.PutBack, is Command.HistoryKept -> Unit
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

    /** Switches hands-on mode on or off. Without it, the song playing now gets a fresh countdown. */
    private fun changeHandsOn(on: Boolean) {
        if (on == handsOn) return
        handsOn = on
        toEndAt = -1
        nudgeDue = false
        if (pausedRemaining != null) pausedRemaining = listenMs else deadline = now() + listenMs
        Session.update { it.copy(handsOn = on) }
        DebugLog.i("Hands-on mode ${if (on) "on" else "off"}")
        publishCountdown()
    }

    /** Goes to another part of the song playing now. */
    private suspend fun jumpTo(ms: Long) {
        if (current == null || kept || songLengthMs <= 0) return
        // Landing on the very end would start the next song straight away.
        val target = ms.coerceIn(0, (songLengthMs - JUMP_BEFORE_END_MS).coerceAtLeast(0))
        client.seek(target)
        nowAt(target)
        // Spotify can report the old place for a moment, so the next check isn't due right away.
        lastPoll = now()
        DebugLog.i("Jumped to ${target / 1000} s in song ${index + 1}")
        status("")
        publishCountdown()
    }

    /** Notes that the song playing now is [ms] in, and so when it should end. */
    private fun nowAt(ms: Long) {
        placeMs = ms
        placeAt = now()
        songEndsAt = if (pausedRemaining == null && songLengthMs > 0) placeAt + (songLengthMs - ms).coerceAtLeast(0) else 0L
    }

    /** How far in the song is by now: it moves with the clock, except while paused. */
    private fun placeNow(): Long? {
        val place = placeMs ?: return null
        val moved = if (pausedRemaining == null) now() - placeAt else 0L
        return (place + moved).coerceIn(0, songLengthMs.coerceAtLeast(0))
    }

    /** Call this just before noting that the music has paused, so [placeNow] stays where it is now. */
    private fun holdPlace() {
        placeMs = placeNow()
        placeAt = now()
    }

    /** Pauses or carries on. The countdown pauses with the music. */
    private suspend fun togglePause() {
        if (current == null) return
        val paused = pausedRemaining
        if (paused == null) {
            unlessAlready(playing = false) { client.pause() }
            holdPlace()
            pausedRemaining = (deadline - now()).coerceAtLeast(MIN_AFTER_RESUME_MS)
            pausedSince = now()
            pausedByYou = true
            listen?.observe(false, now())
            DebugLog.i("Paused")
        } else {
            unlessAlready(playing = true) { client.resume(deviceId) }
            deadline = now() + paused
            pausedRemaining = null
            placeMs?.let { nowAt(it) }
            pausedByYou = false
            heldByCall = false
            // Spotify can say yes and stay silent, as during a call. If no music follows, check.
            soundChecksLeft = SOUND_CHECKS
            nextSoundCheck = now() + SOUND_AFTER_RESUME_MS
            listen?.observe(true, now())
            DebugLog.i("Resumed")
        }
        // Clears away an error from an earlier try.
        status("")
        publishCountdown()
    }

    /**
     * Runs [request], a pause or a play. Spotify refuses to pause what's already paused, as when a
     * phone call has just stopped the music, and to play what's already playing. Then there's
     * nothing left to do, so that isn't an error.
     */
    private suspend fun unlessAlready(playing: Boolean, request: suspend () -> Unit) {
        try {
            request()
        } catch (e: SpotifyException) {
            if (e.status != 403) throw e
            val state = client.playback()
            if ((state?.isPlaying ?: false) != playing) throw e
            DebugLog.i("Spotify was already ${if (playing) "playing" else "paused"}")
        }
    }

    /** Gives the song playing now more time before it's skipped. */
    private fun addTime(ms: Long) {
        if (current == null || kept || handsOn || toEnd || skipRequestedAt != 0L) return
        val paused = pausedRemaining
        if (paused != null) pausedRemaining = paused + ms else deadline = maxOf(deadline, now()) + ms
        listen?.addTimes = (listen?.addTimes ?: 0) + 1
        DebugLog.i("Added ${ms / 1000} s to song ${index + 1}")
        publishCountdown()
    }

    /**
     * Lets the song playing now play to its end, or gives it a fresh countdown again. If it ends
     * without being kept or skipped, it's left undecided, like one that ends before its countdown.
     */
    private fun playToEnd(on: Boolean) {
        if (current == null || kept || handsOn || skipRequestedAt != 0L || on == toEnd) return
        toEndAt = if (on) index else -1
        nudgeDue = false
        if (on) {
            listen?.addTimes = (listen?.addTimes ?: 0) + 1
        } else if (pausedRemaining != null) {
            pausedRemaining = listenMs
        } else {
            deadline = now() + listenMs
        }
        DebugLog.i("Song ${index + 1} ${if (on) "plays to its end" else "counts down again"}")
        publishCountdown()
    }

    /**
     * The list behind a long press on Keep was opened or closed. A song about to be skipped gets
     * a few seconds more, so there's still time to do something once the list is closed.
     */
    private fun choosing(on: Boolean) {
        val n = now()
        choosingSince = if (on) n else 0L
        if (on && isCountingDown()) deadline = maxOf(deadline, n + MIN_AFTER_RESUME_MS)
    }

    /** Moves the end of the countdown along with the clock, so it stands still while the list is open. */
    private fun holdWhileChoosing() {
        if (choosingSince == 0L) return
        val n = now()
        deadline += n - choosingSince
        choosingSince = n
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
        nowAt(duration * percent / 100)
        lastPoll = now()
        if (pausedRemaining != null) {
            pausedRemaining = listenMs
        } else {
            deadline = now() + listenMs
        }
        publishCountdown()
    }

    /** Keeps the song playing now: in [places] if they were picked for it, otherwise in the usual place. */
    private fun keep(places: List<Playlist>? = null) {
        val entry = current ?: return
        if (kept) return
        kept = true
        Session.update { it.copy(kept = true, keptCount = it.keptCount + 1, secondsLeft = null, toEnd = false, status = "") }
        decide(entry, kept = true, places)
    }

    /** Skips the current song. Returns a message if that was the last one. */
    private suspend fun skip(): String? {
        val entry = current ?: return null
        if (!kept) decide(entry, kept = false)
        Session.update { it.copy(secondsLeft = null) }
        val next = index + 1
        if (next >= queue.size) return everySong()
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

    /** Records a keep or skip. Changes to playlists are made in the background. */
    private fun decide(entry: PlaylistEntry, kept: Boolean, picked: List<Playlist>? = null) {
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
            // The song is in the playlist being played already, and clean-up is about to take it out of there.
            places = if (kept) (picked ?: listOfNotNull(keepers)).filter { it.id != playlist.id } else emptyList(),
            picked = picked != null,
        )
        lastDecision = d
        decisions += d
        recent.addLast(d)
        if (recent.size > RECENT_CHOICES) recent.removeFirst()
        Session.update {
            it.copy(
                lastAction = null,
                undoLabel = undoLabel(kept, entry),
                recent = recentChoices(),
            )
        }
        TidyQueue.add { tidier.tidy(d) }
    }

    private fun recentChoices() = recent.reversed().map { RecentChoice(it.time, it.entry.track, it.kept) }

    private fun undoLabel(kept: Boolean, entry: PlaylistEntry) = "Undo ${if (kept) "keep" else "skip"}: ${entry.track.name}"

    /** Keeps the kept count and Undo right after a song from this session is kept or unkept in History. */
    private fun historyKept(command: Command.HistoryKept) {
        if (command.time < sessionId) return
        val change = if (command.kept) 1 else -1
        Session.update { it.copy(keptCount = (it.keptCount + change).coerceAtLeast(0)) }
        val d = decisions.firstOrNull { it.time == command.time } ?: return
        d.kept = command.kept
        d.addedTo = command.addedTo
        Session.update {
            it.copy(
                undoLabel = if (d === lastDecision) undoLabel(d.kept, d.entry) else it.undoLabel,
                recent = recentChoices(),
            )
        }
    }

    /** Takes back the last keep or skip: plays the song again and puts it back where it was. */
    private suspend fun undo() {
        takeBack(lastDecision ?: return, playAgain = true)
    }

    /**
     * Takes back one of the last few keeps or skips, picked from Undo's list: the song goes back
     * where it was, like [undo], but the music stays where it is. Only the song on the card now
     * (one that was kept and is still playing) starts again, as it does after a tap on Undo.
     */
    private suspend fun undoOne(time: Long) {
        val d = recent.firstOrNull { it.time == time } ?: return
        takeBack(d, playAgain = d.index == index)
    }

    private suspend fun takeBack(d: Decision, playAgain: Boolean) {
        recent.remove(d)
        if (d === lastDecision) lastDecision = null
        d.undone = true
        // A song that isn't played again stays one the session has been through: Spotify jumping
        // back to it at the end of a batch still means the batch is over.
        if (playAgain) decided -= d.index
        val choice = if (d.kept) "keep" else "skip"
        if (!playAgain) DebugLog.i("Song ${d.index + 1}: $choice taken back from Undo's list")
        Session.update {
            it.copy(
                undoLabel = if (lastDecision == null) null else it.undoLabel,
                recent = recentChoices(),
                lastAction = null,
                keptCount = if (d.kept) (it.keptCount - 1).coerceAtLeast(0) else it.keptCount,
            )
        }
        d.listen?.let { l ->
            l.undone = true
            l.savedId?.let { id -> withContext(Dispatchers.IO) { host.stats.markUndone(id) } }
        }
        // Waits its turn behind the clean-up it takes back.
        TidyQueue.add { tidier.reverse(d) }
        if (!playAgain) return
        status("Playing ${d.entry.track.name} again")
        playFrom(d.index)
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
     * Notices a phone call starting and ending. When one starts, the countdown stops at once, and
     * from then on the session waits for Play: Spotify often starts the music again by itself after
     * a call, and [holdMusic] pauses it when it does. A session already paused in VibeCheck stays so.
     */
    private fun watchForCalls(n: Long) {
        val inCall = host.inCall()
        if (inCall == wasInCall) return
        wasInCall = inCall
        if (!inCall) {
            callEndedAt = n
            quietAfterCall = false
            if (heldByCall) DebugLog.i("Call ended; waiting for Play")
            return
        }
        if (pausedRemaining != null && pausedByYou) return
        DebugLog.i("Call started; pausing")
        heldByCall = true
        // Between songs, the next one is put on hold when it arrives (see onNewSong).
        if (current == null || skipRequestedAt != 0L) return
        if (pausedRemaining == null) {
            holdPlace()
            pausedRemaining = (deadline - n).coerceAtLeast(MIN_AFTER_RESUME_MS)
            pausedSince = n
            listen?.observe(false, n)
        }
    }

    /**
     * Spotify is playing while a call has the session on hold. Around the call that's Spotify's own
     * doing, so it's paused again. Returns false if it's someone pressing play in Spotify instead:
     * it had been quiet since the call, and the call is a while ago.
     */
    private suspend fun holdMusic(n: Long): Boolean {
        if (!wasInCall && quietAfterCall && n - callEndedAt > AFTER_CALL_MS) return false
        DebugLog.i("Spotify is playing during or after a call; pausing it")
        quietly { client.pause() }
        return true
    }

    /**
     * True if the phone's sound says Spotify was interrupted, or has carried on, and VibeCheck
     * doesn't know yet. Spotify itself is only asked every [POLL_MS], so without this the countdown
     * could run on for that long into a phone call.
     *
     * The sound is only a hint, so it never pauses anything itself. It gets a few early checks each
     * time it changes, because Spotify can take a moment to report a pause.
     */
    private fun soundCheckDue(n: Long): Boolean {
        val playing = host.musicPlaying()
        if (playing != musicWasPlaying) {
            musicWasPlaying = playing
            soundChecksLeft = SOUND_CHECKS
            nextSoundCheck = n
        }
        if (current == null || waitingForSong() || playing == (pausedRemaining == null)) return false
        if (soundChecksLeft == 0 || n < nextSoundCheck) return false
        soundChecksLeft--
        nextSoundCheck = n + SOUND_CHECK_MS
        return true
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
            if (left > 0) host.nudge()
        }
    }

    private suspend fun tick(): String? {
        val n = now()
        watchForCalls(n)
        nudgeIfDue()
        val due = isCountingDown() && n >= deadline
        val interrupted = soundCheckDue(n)
        if (due || interrupted || n - lastPoll >= pollInterval()) {
            try {
                val state = client.playback()
                lastPoll = now()
                failures = 0
                lastSeen = state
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

    private fun isCountingDown() = current != null && !handsOn && !toEnd && !kept && pausedRemaining == null && skipRequestedAt == 0L

    /** Finds which of our songs Spotify is playing. Prefers the current one or later. */
    private fun queueIndexOf(track: Track): Int? {
        val range = batchStart until batchEnd
        val uri = standIns[track.uri] ?: track.uri
        return range.firstOrNull { it >= index && queue[it].track.uri == uri }
            ?: range.firstOrNull { queue[it].track.uri == uri }
            // Spotify sometimes plays another copy of a song (a different id for the same
            // recording). Match those by title and artists, nearest first.
            ?: range.firstOrNull { it >= index && sameSong(queue[it].track, track) }
            ?: range.firstOrNull { sameSong(queue[it].track, track) }
    }

    private fun sameSong(a: Track, b: Track) =
        a.name.equals(b.name, ignoreCase = true) && a.artists.equals(b.artists, ignoreCase = true)

    /**
     * Spotify often has several copies of a song, and plays a different one from the playlist's when
     * that one isn't available. It no longer tells apps like this one that it did (the "linked_from"
     * field went away in February 2026), and the copy's title or artists can be written differently.
     *
     * So when Spotify plays a song [queueIndexOf] doesn't know, this works out whether it's standing
     * in for the song that should be playing, and returns that song's place. It is if:
     * - it shares an artist with that song, and its title or its length matches too, or
     * - Spotify was just asked to play that very song, and this one started from the beginning then.
     */
    private fun standInFor(state: PlaybackState, n: Long): Int? {
        val track = state.track ?: return null
        // Songs handed over by VibeCheck have no context. With one, someone chose a playlist or album.
        if (state.contextUri != null) return null
        val expected = if (index < 0) batchStart else index + 1
        if (expected >= batchEnd) return null
        val wanted = queue[expected].track
        val why = when {
            looksLike(wanted, track) -> "it looks like the same song"
            index < 0 && startedWhenAsked(state, n) -> "it started when that song was asked for"
            else -> return null
        }
        standIns[track.uri] = wanted.uri
        DebugLog.i("Spotify is playing ${track.uri} for song ${expected + 1}, ${wanted.uri}: $why (${compare(wanted, track)})")
        return expected
    }

    private fun looksLike(wanted: Track, track: Track): Boolean =
        shareAnArtist(wanted, track) && (sameTitle(wanted, track) || sameLength(wanted, track))

    private fun shareAnArtist(a: Track, b: Track): Boolean {
        fun names(t: Track) = t.artists.lowercase().split(", ").filter { it.isNotBlank() }.toSet()
        return names(a).any { it in names(b) }
    }

    /** Compares titles without extras like "(feat. …)" or "- Remastered 2011", or punctuation. */
    private fun sameTitle(a: Track, b: Track): Boolean {
        fun plain(t: Track) = t.name.lowercase().replace(TITLE_EXTRAS, "").filter { it.isLetterOrDigit() }
        return plain(a).isNotEmpty() && plain(a) == plain(b)
    }

    private fun sameLength(a: Track, b: Track) =
        a.durationMs > 0 && b.durationMs > 0 && abs(a.durationMs - b.durationMs) <= SAME_LENGTH_MS

    /**
     * True if the song Spotify is playing began when Spotify was last asked to play one. A song that
     * was already playing is further in than that, or no earlier than it was before asking.
     */
    private fun startedWhenAsked(state: PlaybackState, n: Long): Boolean {
        val sinceAsked = n - askedAt
        if (!state.isPlaying || sinceAsked < STAND_IN_AFTER_MS) return false
        if (state.progressMs > sinceAsked + STAND_IN_SLACK_MS) return false
        val before = beforeAsking ?: return true
        return before.track?.uri != state.track?.uri || state.progressMs < before.progressMs
    }

    /** How alike two songs are, for the debug log. Song names are left out. */
    private fun compare(wanted: Track, track: Track) =
        "same artist: ${shareAnArtist(wanted, track)}, same title: ${sameTitle(wanted, track)}, " +
            "lengths ${wanted.durationMs / 1000} s and ${track.durationMs / 1000} s"

    /** Reacts to what Spotify says is playing. Returns a message if the session should end. */
    private suspend fun process(state: PlaybackState?): String? {
        val n = now()
        val playing = state?.track?.let { queueIndexOf(it) } ?: state?.let { standInFor(it, n) }

        // Just after an Undo, Spotify can still report the song it was on. Give it a moment.
        if (index < 0 && playing != null && playing in leftover && n - askedAt < SETTLE_MS) return null

        if (state == null || playing == null) {
            // Still waiting for Spotify to start this batch.
            if (index < 0) {
                val waited = n - batchStartedAt
                // A request that Spotify turned down is made again until it takes one. One it said yes
                // to is made only once more.
                if ((!retriedStart || !askedOk) && n - askedAt > START_RETRY_MS && waited <= START_TIMEOUT_MS) {
                    // Spotify said yes but isn't playing. Wake the phone and ask once more.
                    retriedStart = true
                    // If Spotify said yes, the same request again would most likely be ignored too, so ask
                    // the other way. If the request never got through, nothing was wrong with it.
                    if (askedOk) byAlbum = !byAlbum
                    DebugLog.e("Nothing playing ${waited / 1000} s after play (Spotify reports: ${describe(state)}); asking again, ${if (byAlbum) "for one song in its album" else "for a list of songs"}")
                    status("Nudging Spotify…")
                    beforeAsking = state
                    // Set here too, so that if this fails as well, the next try waits its turn.
                    askedAt = n
                    quietly { client.transferPlayback(deviceId) }
                    askForSongs()
                    askedAt = now()
                    return null
                }
                if (waited > START_TIMEOUT_MS) {
                    DebugLog.e("Gave up waiting for Spotify to play (Spotify reports: ${describe(state)})")
                    return "Spotify didn't start playing. Open Spotify, play any song for a moment, then try again."
                }
                return null
            }
            // The last song of this batch ended: hand Spotify the next batch. With one song at a time
            // every song is the last one, so then it has to have really ended, or given way to the next
            // on its album. Otherwise someone chose other music.
            val over = albumUri == null || state?.contextUri == albumUri || (songEndsAt != 0L && n >= songEndsAt)
            if (index == batchEnd - 1 && batchEnd < queue.size && over) {
                playFrom(batchEnd)
                return null
            }
            if (lostSince == 0L) lostSince = n
            // Right after a skip, a song that isn't ours can't be a late report of the old one.
            val grace = if (skipRequestedAt != 0L && state?.track != null) LOST_AFTER_SKIP_MS else LOST_GRACE_MS
            if (n - lostSince < grace) return null
            // Spotify moved on to a song that isn't ours, for example one from its own Up Next
            // queue. Or it went quiet on a request from VibeCheck. Take back over once per song before
            // giving up. If it stopped by itself in the middle of a song, someone probably closed it.
            val other = state?.track
            val wentQuiet = other == null && !heldByCall && !host.inCall() &&
                (skipRequestedAt != 0L || (jumpFailed && pausedRemaining == null))
            if ((other != null || wentQuiet) && !recoveredThisSong) {
                recoveredThisSong = true
                // A song that played to its end is done, even if its countdown wasn't.
                val ended = songEndsAt != 0L && lostSince >= songEndsAt
                val target = if (skipRequestedAt != 0L || index in decided || ended) index + 1 else index
                if (other == null) {
                    DebugLog.e("Spotify went quiet after being asked to ${if (skipRequestedAt != 0L) "change songs" else "jump"}; starting song ${target + 1}")
                } else {
                    DebugLog.e("Spotify is playing ${other.uri} (context ${state.contextUri ?: "none"}), not a song from this session; going back to song ${target + 1}" +
                        (queue.getOrNull(target)?.track?.let { ", ${it.uri} (${compare(it, other)})" } ?: ""))
                }
                if (target >= queue.size) return everySong()
                status(if (other == null) "Nudging Spotify…" else "Spotify wandered off. Getting back on track…")
                playFrom(target)
                return null
            }
            DebugLog.e("Ending: Spotify reports ${other?.uri ?: "no song"} (context ${state?.contextUri ?: "none"})")
            return when {
                index == queue.size - 1 -> everySong()
                state == null || state.track == null -> "Spotify stopped playing, so VibeCheck stopped too."
                else -> "Spotify started playing something else, so VibeCheck stopped."
            }
        }
        lostSince = 0L

        // When Spotify runs out of songs in a batch it may stop on, or jump back to, a song
        // we've already been through. Either way, it's time for the next batch.
        val batchFinished = index == batchEnd - 1 && !state.isPlaying &&
            ((playing == index && state.progressMs < 1_000) || (playing < index && (playing in decided || playing in leftUndecided)))
        if (batchFinished) {
            if (batchEnd < queue.size) {
                playFrom(batchEnd)
                return null
            }
            return everySong()
        }

        if (playing != index) {
            onNewSong(playing, state)
            return null
        }
        jumpFailed = false

        if (skipRequestedAt != 0L) {
            if (n - skipRequestedAt > SKIP_TIMEOUT_MS) {
                skipRequestedAt = 0L // The skip didn't take, so the countdown will try again.
                showCurrentAgain()
            }
            return null
        }

        listen?.observe(state.isPlaying, n)
        noteSongEnd(state, n)

        if (heldByCall) {
            if (!state.isPlaying) {
                if (!wasInCall) quietAfterCall = true
            } else if (holdMusic(n)) {
                return null
            } else {
                heldByCall = false
            }
        }

        // Pause the countdown while Spotify is paused.
        val paused = pausedRemaining
        if (!state.isPlaying && paused == null) {
            pausedRemaining = (deadline - n).coerceAtLeast(MIN_AFTER_RESUME_MS)
            pausedSince = n
            pausedByYou = false
            DebugLog.i("Spotify paused without VibeCheck")
        } else if (state.isPlaying && paused != null) {
            deadline = n + paused
            pausedRemaining = null
            pausedByYou = false
            DebugLog.i("Spotify carried on without VibeCheck")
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
        songLengthMs = length
        placeMs = state.progressMs
        placeAt = n
    }

    private suspend fun onNewSong(newIndex: Int, state: PlaybackState) {
        saveListen()
        if (index < 0 && retriedStart) {
            DebugLog.i("Spotify started playing after the second request")
            retriedStart = false
        }
        byAlbumWorkedLast = byAlbum
        listen = ListenTracker(
            queue[newIndex],
            songsLeft = queue.size - newIndex - 1,
            clock = now(),
            playing = state.isPlaying,
            // For the genres in Stats. Spotify's "now playing" names the artists; the playlist does too.
            artistIds = state.track?.artistIds.orEmpty().ifEmpty { queue[newIndex].track.artistIds },
        )
        val undecided = newIndex > index && leaveUndecided()
        index = newIndex
        heard += newIndex
        recoveredThisSong = false
        jumpFailed = false
        kept = false
        skipRequestedAt = 0L
        choosingSince = 0L
        nudgeDue = false
        // Songs saved before version 0.2.13 don't say whether they're explicit, but what Spotify
        // sends about the song playing now does. Older ones don't have the artists' ids either.
        val track = queue[newIndex].track.let {
            it.copy(
                explicit = it.explicit ?: state.track?.explicit,
                artistIds = it.artistIds.ifEmpty { state.track?.artistIds.orEmpty() },
            )
        }
        show(newIndex, starting = false, track = track, lastUndecided = undecided)
        status("")

        // Not known yet for this song. If it's told to start part-way in, its end moves too, so
        // the next check works it out.
        songEndsAt = 0L
        songLengthMs = state.track?.durationMs?.takeIf { it > 0 } ?: track.durationMs
        placeMs = state.progressMs
        placeAt = now()
        if (startPercent > 0 && track.durationMs > 0) {
            val target = track.durationMs * startPercent / 100
            if (state.progressMs < target - 3_000) {
                jumpFailed = true
                quietly {
                    client.seek(target)
                    jumpFailed = false
                    placeMs = target
                    placeAt = now()
                }
            }
        }

        val n = now()
        deadline = n + listenMs
        pausedByYou = false
        if (heldByCall) {
            pausedRemaining = listenMs
            pausedSince = n
            if (state.isPlaying) holdMusic(n)
        } else if (state.isPlaying) {
            pausedRemaining = null
        } else {
            pausedRemaining = listenMs
            pausedSince = n
        }
    }

    private fun publishCountdown() {
        val paused = pausedRemaining
        val leftMs = when {
            current == null || kept || handsOn || toEnd || skipRequestedAt != 0L -> null
            paused != null -> paused
            else -> (deadline - now()).coerceAtLeast(0)
        }
        val playsOut = toEnd && !kept && skipRequestedAt == 0L
        val placeMs = if (current == null || !(handsOn || playsOut) || skipRequestedAt != 0L || songLengthMs <= 0) null else placeNow()
        Session.update {
            it.copy(
                secondsLeft = leftMs?.let { ms -> ((ms + 999) / 1000).toInt() },
                songSeconds = placeMs?.let { ms -> (ms / 1000).toInt() },
                songLength = (songLengthMs / 1000).toInt(),
                toEnd = playsOut,
                paused = paused != null && !it.starting,
            )
        }
    }

    // ---------- Finding the phone ----------

    private suspend fun findDevice(): Device? {
        var openedSpotify = false
        repeat(DEVICE_ATTEMPTS) {
            pickDevice(client.devices())?.let { return it }
            if (!openedSpotify) {
                openedSpotify = true
                status("Opening Spotify…")
                host.openSpotify()
            }
            delay(2_000)
        }
        return null
    }

    // ---------- Helpers ----------

    /** What Spotify says is playing, for the debug log. Song names are left out. */
    private fun describe(state: PlaybackState?): String = when {
        state == null -> "nothing"
        state.track == null -> "no song, playing=${state.isPlaying}"
        else -> "${state.track.uri}, not in this session, ${state.progressMs / 1000} s in, playing=${state.isPlaying}, context=${state.contextUri ?: "none"}"
    }

    private fun status(text: String) = Session.update { it.copy(status = text) }

    private fun now() = host.now()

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

    private companion object {
        /** How many keeps and skips Undo's list remembers. It shows the newest five of them. */
        const val RECENT_CHOICES = 10
        /** How many songs Spotify gets at once. Spotify doesn't publish a limit, so this stays modest. */
        const val BATCH_SIZE = 50
        const val POLL_MS = 10_000L
        const val PAUSED_POLL_MS = 5_000L
        /** How many early checks a change in the phone's sound gets, and how far apart. */
        const val SOUND_CHECKS = 3
        const val SOUND_CHECK_MS = 900L
        /** How long Spotify gets to start making sound after Play. */
        const val SOUND_AFTER_RESUME_MS = 1_500L
        /** How long after a call Spotify starting up is taken as its own doing, not yours. */
        const val AFTER_CALL_MS = 10_000L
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
        /** Spotify usually starts within 2 seconds. */
        const val START_RETRY_MS = 5_000L
        const val START_TIMEOUT_MS = 25_000L
        const val LOST_GRACE_MS = 6_000L
        const val LOST_AFTER_SKIP_MS = 3_500L
        /** Two copies of the same recording can differ in length by about this much. */
        const val SAME_LENGTH_MS = 2_000L
        /** How long after asking for a song an unknown one can be taken as standing in for it. */
        const val STAND_IN_AFTER_MS = 1_500L
        /** How much further in than expected a song that just started may be reported. */
        const val STAND_IN_SLACK_MS = 1_500L
        /** The parts of a title that differ between copies: "(feat. …)", "[Live]", "- Remastered 2011". */
        val TITLE_EXTRAS = Regex("""\s*[(\[].*?[)\]]|\s+-\s.*$""")
        const val SKIP_TIMEOUT_MS = 8_000L
        const val MIN_AFTER_RESUME_MS = 3_000L
        /** The least time a song has left after someone starts talking, in case it's a command. */
        const val VOICE_WAIT_MS = 4_000L
        /** How long before a skip the nudge comes. */
        const val NUDGE_MS = 5_000L
        /** Jumping to the end of a song stops this far before it. */
        const val JUMP_BEFORE_END_MS = 3_000L
        const val MAX_PAUSE_MS = 30 * 60_000L
        const val MAX_FAILURES = 5
        const val DEVICE_ATTEMPTS = 10
    }
}
