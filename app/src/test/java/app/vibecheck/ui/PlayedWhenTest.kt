package app.vibecheck.ui

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

/** When a playlist was last played, as the list on Home says it. */
class PlayedWhenTest {
    private val zone = ZoneId.of("America/Chicago")
    private val today = LocalDate.of(2026, 12, 23)

    private fun said(time: LocalDateTime) = playedWhen(time.atZone(zone).toInstant().toEpochMilli(), today, zone)

    @Test fun goesByTheDayNotByHours() {
        assertEquals("today", said(LocalDateTime.of(2026, 12, 23, 0, 5)))
        assertEquals("yesterday", said(LocalDateTime.of(2026, 12, 22, 23, 55)))
        assertEquals("6 days ago", said(LocalDateTime.of(2026, 12, 17, 12, 0)))
    }

    @Test fun aClockThatWasAheadStillReadsAsToday() {
        assertEquals("today", said(LocalDateTime.of(2026, 12, 24, 9, 0)))
    }

    @Test fun olderDaysAreDates() {
        assertEquals("Dec 16", said(LocalDateTime.of(2026, 12, 16, 12, 0)))
        assertEquals("Dec 30, 2025", said(LocalDateTime.of(2025, 12, 30, 12, 0)))
    }
}
