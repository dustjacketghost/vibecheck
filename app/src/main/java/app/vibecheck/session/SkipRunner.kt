package app.vibecheck.session

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import app.vibecheck.spotify.Device
import app.vibecheck.spotify.NotLoggedInException
import app.vibecheck.spotify.PlaybackState
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.SpotifyClient
import app.vibecheck.spotify.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs one listening session: starts the playlist, then for each song counts down
 * [listenMs] and skips unless the user keeps, likes or adds it.
 *
 * It checks Spotify every few seconds instead of every second, to stay well inside
 * Spotify's request limits, and keeps the countdown itself on the phone.
 */
class SkipRunner(
    private val context: Context,
    private val client: SpotifyClient,
    private val playlist: Playlist,
    private val listenMs: Long,
    private val startPercent: Int,
) {
    private val commands = Channel<Command>(Channel.UNLIMITED)

    private var track: Track? = null
    private var kept = false
    private var deadline = 0L
    private var pausedRemaining: Long? = null
    private var pausedSince = 0L
    private var lastPoll = 0L
    private var skipRequestedAt = 0L
    private var offPlaylistSince = 0L
    private var failures = 0
    private var startedAt = 0L
    private var reachedPlaylist = false

    fun send(command: Command) {
        commands.trySend(command)
    }

    /** Runs until the session ends and returns a message saying why. */
    suspend fun run(): String {
        try {
            val device = findDevice()
                ?: return "Couldn't find Spotify on your phone. Open Spotify, play any song for a moment, then try again."
            status("Starting ${playlist.name}…")
            client.play(device.id, playlist.uri)
            startedAt = now()
            lastPoll = startedAt
            while (true) {
                val command = withTimeoutOrNull(1_000) { commands.receive() }
                if (command != null) handle(command)?.let { return it }
                tick()?.let { return it }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return e.message ?: "Something went wrong."
        }
    }

    // ---------- User actions ----------

    private suspend fun handle(command: Command): String? {
        if (command == Command.Stop) return "Session stopped."
        val current = track ?: return null
        try {
            when (command) {
                Command.Keep -> keep()
                Command.Like -> {
                    client.saveToLibrary(current.uri)
                    Session.update { it.copy(liked = true) }
                    keep()
                }
                is Command.AddTo -> {
                    client.addToPlaylist(command.playlist.id, current.uri)
                    Session.update { it.copy(addedTo = it.addedTo + command.playlist.name) }
                    keep()
                }
                Command.SkipNow -> if (skipRequestedAt == 0L) skip()
                Command.Stop -> Unit
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NotLoggedInException) {
            throw e
        } catch (e: Exception) {
            status(e.message ?: "That didn't work. Try again.")
        }
        return null
    }

    private fun keep() {
        if (kept) return
        kept = true
        Session.update { it.copy(kept = true, keptCount = it.keptCount + 1, secondsLeft = null, status = "") }
    }

    private suspend fun skip() {
        skipRequestedAt = now()
        Session.update { it.copy(secondsLeft = null) }
        status("Skipping…")
        client.next()
    }

    // ---------- The once-a-second loop ----------

    private suspend fun tick(): String? {
        val n = now()
        val due = isCountingDown() && n >= deadline
        val interval = if (track == null || skipRequestedAt != 0L) FAST_POLL_MS else POLL_MS
        if (due || n - lastPoll >= interval) {
            try {
                val state = client.playback()
                lastPoll = now()
                failures = 0
                process(state)?.let { return it }
                // Only skip once Spotify confirms the same song is still playing.
                if (isCountingDown() && now() >= deadline) skip()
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

    private fun isCountingDown() = track != null && !kept && pausedRemaining == null && skipRequestedAt == 0L

    /** Reacts to what Spotify says is playing. Returns a message if the session should end. */
    private suspend fun process(state: PlaybackState?): String? {
        val n = now()
        val current = state?.track
        val inPlaylist = state?.contextUri?.endsWith(playlist.id) == true

        if (state == null || current == null || !inPlaylist) {
            if (!reachedPlaylist) {
                return if (n - startedAt > START_TIMEOUT_MS) "Spotify didn't start ${playlist.name}. Try again." else null
            }
            if (offPlaylistSince == 0L) offPlaylistSince = n
            if (n - offPlaylistSince < OFF_PLAYLIST_GRACE_MS) return null
            return if (state == null || current == null) {
                "Spotify stopped playing, so VibeCheck stopped too."
            } else {
                "Spotify moved on from ${playlist.name} (it may have finished), so VibeCheck stopped."
            }
        }
        offPlaylistSince = 0L
        reachedPlaylist = true

        if (current.id != track?.id) {
            onNewTrack(state, current)
            return null
        }

        if (skipRequestedAt != 0L) {
            if (n - skipRequestedAt > SKIP_TIMEOUT_MS) {
                if (!state.isPlaying) return "That's the end of ${playlist.name}."
                skipRequestedAt = 0L // The skip didn't take, so try again.
            }
            return null
        }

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

    private suspend fun onNewTrack(state: PlaybackState, newTrack: Track) {
        track = newTrack
        kept = false
        skipRequestedAt = 0L
        Session.update {
            it.copy(
                track = newTrack, kept = false, liked = false, addedTo = emptyList(),
                heard = it.heard + 1, status = "",
            )
        }

        if (startPercent > 0 && newTrack.durationMs > 0) {
            val target = newTrack.durationMs * startPercent / 100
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

        val liked = attempt { client.isInLibrary(newTrack.uri) } ?: false
        Session.update { it.copy(liked = liked) }
    }

    private fun publishCountdown() {
        val paused = pausedRemaining
        val leftMs = when {
            track == null || kept || skipRequestedAt != 0L -> null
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

    private fun status(text: String) = Session.update { it.copy(status = text) }

    private fun now() = SystemClock.elapsedRealtime()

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
        const val POLL_MS = 5_000L
        const val FAST_POLL_MS = 1_500L
        const val START_TIMEOUT_MS = 20_000L
        const val OFF_PLAYLIST_GRACE_MS = 6_000L
        const val SKIP_TIMEOUT_MS = 8_000L
        const val MIN_AFTER_RESUME_MS = 3_000L
        const val MAX_PAUSE_MS = 30 * 60_000L
        const val MAX_FAILURES = 5
        const val DEVICE_ATTEMPTS = 10
    }
}
