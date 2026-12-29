package app.vibecheck.session

import app.vibecheck.data.Listen
import app.vibecheck.data.Outcome
import app.vibecheck.spotify.PlaylistEntry
import app.vibecheck.spotify.Playlist
import java.time.Instant

/**
 * Times one song's turn for Stats: how long it really played (pauses left out), when it was kept
 * or skipped, and how often Pause and Add time were used. Times come from the phone's clock that
 * doesn't jump when the time zone or clock changes.
 */
internal class ListenTracker(
    private val entry: PlaylistEntry,
    private val songsLeft: Int,
    clock: Long,
    private var playing: Boolean,
    /** From what Spotify says is playing, so genres don't need another request for it. */
    val artistIds: List<String> = emptyList(),
) {
    private val startedAt = System.currentTimeMillis()
    private var lastAt = clock
    private var playedMs = 0L
    private var decidedMs: Long? = null
    private var outcome = Outcome.NONE
    private var pauses = 0
    var addTimes = 0
    var undone = false
    /** The row's id once saved, so Undo can mark it. */
    var savedId: Long? = null

    /** Called whenever VibeCheck learns whether the song is playing. */
    fun observe(isPlaying: Boolean, clock: Long) {
        if (playing) playedMs += (clock - lastAt).coerceAtLeast(0)
        if (playing && !isPlaying) pauses++
        playing = isPlaying
        lastAt = clock
    }

    /** How long the song has really played by now. */
    fun playedBy(clock: Long): Long {
        observe(playing, clock)
        return playedMs
    }

    fun decide(how: Outcome, clock: Long) {
        observe(playing, clock)
        if (decidedMs == null) {
            decidedMs = playedMs
            outcome = how
        }
    }

    fun toListen(clock: Long, sessionId: Long, playlist: Playlist): Listen {
        observe(playing, clock)
        val track = entry.track
        return Listen(
            startedAt = startedAt,
            endedAt = System.currentTimeMillis(),
            sessionId = sessionId,
            trackUri = track.uri,
            trackName = track.name,
            artists = track.artists,
            album = entry.album.ifBlank { null },
            releaseYear = entry.releaseDate.take(4).toIntOrNull(),
            durationMs = track.durationMs.takeIf { it > 0 },
            addedAt = runCatching { Instant.parse(entry.addedAt).toEpochMilli() }.getOrNull(),
            playlistId = playlist.id,
            playlistName = playlist.name,
            playedMs = playedMs,
            decidedMs = decidedMs,
            outcome = outcome.name,
            undone = undone,
            pauses = pauses,
            addTimes = addTimes,
            songsLeft = songsLeft,
        )
    }
}
