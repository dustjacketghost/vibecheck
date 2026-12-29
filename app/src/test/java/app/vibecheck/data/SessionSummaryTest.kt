package app.vibecheck.data

import app.vibecheck.ui.listenedFor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The summary of a session that has ended: saving it until VibeCheck is opened, and its wording. */
class SessionSummaryTest {
    @Test fun comesBackAsItWasSaved() {
        val summary = SessionSummary(
            playlistName = "Rock \u201clive\u201d & \"more\"", heard = 1204, kept = 9, skipped = 1190, undecided = 3,
            unfinished = 2, stillToHear = 7413, listenedMs = 24_080_000, cleanUp = true,
        )
        assertEquals(summary, SessionSummary.fromJson(summary.toJson()))
    }

    @Test fun somethingElseSavedInItsPlaceIsNoSummary() {
        assertNull(SessionSummary.fromJson(""))
        assertNull(SessionSummary.fromJson("{\"heard\":3}"))
    }

    @Test fun saysHowLongTheMusicPlayed() {
        assertEquals("35 sec", listenedFor(35_900))
        assertEquals("19 min", listenedFor(19 * 60_000L + 59_000))
        assertEquals("1 hr", listenedFor(60 * 60_000L))
        assertEquals("2 hr 5 min", listenedFor(125 * 60_000L))
    }
}
