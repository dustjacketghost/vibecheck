package app.vibecheck.spotify

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PairArtistsTest {
    @Test fun oneArtistKeepsTheWholeName() =
        assertEquals(listOf(Artist("t", "Tyler, The Creator")), pairArtists("Tyler, The Creator", listOf("t")))

    @Test fun severalArtistsGetTheirOwnIds() =
        assertEquals(listOf(Artist("a", "Ann"), Artist("b", "Bo")), pairArtists("Ann, Bo", listOf("a", "b")))

    @Test fun saysNothingWhenItIsNotClear() {
        assertNull(pairArtists("Ann, Tyler, The Creator", listOf("a", "t")))
        assertNull(pairArtists("Ann", emptyList()))
    }
}
