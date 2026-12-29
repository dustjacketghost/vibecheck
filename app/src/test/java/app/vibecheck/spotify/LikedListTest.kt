package app.vibecheck.spotify

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** Liked Songs turned around, so the oldest comes first. */
class LikedListTest {
    /** Newest first, as Spotify has them. */
    private var songs = (130 downTo 1).map { "s$it" }
    private var asked = 0
    /** Runs before each answer, to change the songs meanwhile. */
    private var meanwhile: () -> Unit = {}

    private val list = LikedList { offset, limit ->
        asked++
        meanwhile()
        val slice = songs.drop(offset).take(limit)
        PlaylistPage(slice.mapIndexed { i, n -> PlaylistEntry(Track(n, TRACK_URI + n, n, "Artist", 1_000), offset + i, "day $n", "", "") }, slice.size, songs.size)
    }

    private fun PlaylistPage.names() = entries.map { it.track.name }

    @Test fun readsFromTheOldestOn() = runBlocking {
        val first = list.page(0, 100)
        assertEquals((1..100).map { "s$it" }, first.names())
        assertEquals((0..99).toList(), first.entries.map { it.position })
        assertEquals(130, first.total)
        val rest = list.page(100, 100)
        assertEquals((101..130).map { "s$it" }, rest.names())
        assertEquals(30, rest.itemCount)
        assertEquals(0, list.page(130, 100).itemCount)
        assertEquals(4, asked, "one to learn how many there are, two for the first hundred, one for the rest")
    }

    @Test fun aSongLikedMeanwhileMovesNothing() = runBlocking {
        list.version()
        meanwhile = { if (asked == 3) songs = listOf("new") + songs }
        val page = list.page(0, 100)
        assertEquals((1..100).map { "s$it" }, page.names())
        assertEquals(131, page.total)
        assertEquals("new", list.page(130, 100).names().single())
    }

    @Test fun theTagChangesWithEveryLikeAndUnlike() = runBlocking {
        val before = list.version()
        assertEquals(130, before.total)
        assertEquals(before.snapshot, list.version().snapshot)
        songs = songs - "s50"
        val unliked = list.version()
        assertNotEquals(before.snapshot, unliked.snapshot)
        songs = listOf("new") + songs
        assertNotEquals(before.snapshot, list.version().snapshot, "as many songs as at first, but another one is the newest")
    }

    @Test fun noLikedSongsAtAll() = runBlocking {
        songs = emptyList()
        assertEquals(0, list.version().total)
        assertEquals(0, list.page(0, 100).itemCount)
    }
}
