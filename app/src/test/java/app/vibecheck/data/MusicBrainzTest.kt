package app.vibecheck.data

import app.vibecheck.data.MusicBrainz.Answer
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Genre lookups against a pretend MusicBrainz, including when it's busy. */
class MusicBrainzTest {
    private val real = MusicBrainz.send
    private val asked = mutableListOf<HttpUrl>()

    @AfterTest fun tearDown() {
        MusicBrainz.send = real
    }

    private fun answers(answer: (HttpUrl) -> Answer) {
        MusicBrainz.send = { url ->
            asked += url
            answer(url)
        }
    }

    private val busy = Answer(503, """{"error":"The MusicBrainz web server is currently busy."}""", retryAfterSeconds = 1, limitZone = "global")
    private val artist = Answer(
        200,
        """{"genres":[{"name":"pop","count":1},{"name":"indie folk","count":4},{"name":"polka","count":0}]}"""
    )

    @Test fun aBusyMusicBrainzIsAskedAgain() = runTest {
        answers { if (asked.size < 6) busy else artist }
        assertEquals(listOf("indie folk", "pop"), MusicBrainz.genres("a"))
        assertEquals(6, asked.size)
    }

    @Test fun itGivesUpInTheEnd() = runTest {
        answers { busy }
        assertFailsWith<MusicBrainzException> { MusicBrainz.genres("a") }
        assertEquals(MusicBrainz.TRIES_BUSY, asked.size)
    }

    @Test fun anArtistItDoesNotHaveHasNoGenres() = runTest {
        answers { Answer(404, "") }
        assertEquals(emptyList(), MusicBrainz.genres("a"))
        assertEquals(1, asked.size)
    }

    @Test fun artistsAreMatchedByTheirSpotifyLinks() = runTest {
        answers {
            Answer(
                200,
                """{"url-count":2,"url-offset":0,"urls":[
                {"resource":"https://open.spotify.com/artist/one","relations":[{"target-type":"artist","artist":{"id":"mb1","name":"One"}}]},
                {"resource":"https://open.spotify.com/artist/two","relations":[]}]}"""
            )
        }
        assertEquals(mapOf("one" to "mb1"), MusicBrainz.artistIds(listOf("one", "two", "three")))
        assertEquals(3, asked.single().queryParameterValues("resource").size)
    }

    @Test fun oneArtistAloneIsMatchedToo() = runTest {
        answers { Answer(200, """{"resource":"https://open.spotify.com/artist/one","relations":[{"artist":{"id":"mb1"}}]}""") }
        assertEquals(mapOf("one" to "mb1"), MusicBrainz.artistIds(listOf("one")))
    }
}
