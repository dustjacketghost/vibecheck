package app.vibecheck.data

import kotlin.test.Test
import kotlin.test.assertEquals

/** Who the artists in Stats are in Spotify, for their Follow buttons. */
class KeptArtistsTest {
    private fun heard(uri: String, artists: String, outcome: Outcome = Outcome.KEPT) = Listen(
        startedAt = 1_000, endedAt = 2_000, sessionId = 1, trackUri = uri, trackName = uri, artists = artists,
        album = null, releaseYear = null, durationMs = null, addedAt = null, playlistId = "p", playlistName = "P",
        playedMs = null, decidedMs = null, outcome = outcome.name,
    )

    private fun report(listens: List<Listen>, saved: Map<String, List<String>>) =
        StatsReport.build(StatsPeriod.ALL, listens, listens.map { it.startedAt }, saved, now = 5_000)

    @Test fun usesSavedIdsAndKeepsNamesWithCommasWhole() {
        val r = report(
            listOf(heard("spotify:track:1", "Tyler, The Creator"), heard("spotify:track:2", "Ann, Bo")),
            mapOf("artists-of:spotify:track:1" to listOf("t"), "artists-of:spotify:track:2" to listOf("a", "b")),
        )
        assertEquals(setOf("Tyler, The Creator", "Ann", "Bo"), r.topKept.map { it.name }.toSet())
        assertEquals(ArtistLink("t", "spotify:track:1"), r.keptArtists["Tyler, The Creator"])
        assertEquals(ArtistLink("b", "spotify:track:2"), r.keptArtists["Bo"])
    }

    @Test fun findsTheIdInAnotherSongIfOneHasNone() {
        val r = report(
            listOf(heard("spotify:track:1", "Ann"), heard("spotify:track:2", "Ann"), heard("spotify:track:3", "Cy")),
            mapOf("artists-of:spotify:track:2" to listOf("a")),
        )
        assertEquals(ArtistLink("a", "spotify:track:2"), r.keptArtists["Ann"])
        assertEquals(ArtistLink(null, "spotify:track:3"), r.keptArtists["Cy"])
    }

    @Test fun leavesOutPodcastsAndSkippedArtists() {
        val r = report(listOf(heard("spotify:episode:1", "Show"), heard("spotify:track:2", "Ann", Outcome.SKIPPED)), emptyMap())
        assertEquals(emptyMap(), r.keptArtists)
    }
}
