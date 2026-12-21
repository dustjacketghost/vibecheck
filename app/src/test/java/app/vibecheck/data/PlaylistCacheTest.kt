package app.vibecheck.data

import app.vibecheck.spotify.PlaylistEntry
import app.vibecheck.spotify.Track
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** The copy of a playlist's songs saved on the phone, and the small note of removals beside it. */
class PlaylistCacheTest {
    private val folder: File = Files.createTempDirectory("vibecheck-cache-test").toFile()
    private val cache = PlaylistCache(folder)
    private fun file(name: String) = File(folder, name)

    private fun entries(n: Int) = (0 until n).map {
        val artists = if (it % 2 == 0) listOf("x$it", "y$it") else emptyList()
        PlaylistEntry(Track("s$it", "spotify:track:s$it", "Song $it", "Artist", 1000, artistIds = artists), it, "2026", "Album", "2020")
    }

    @AfterTest fun tearDown() {
        folder.deleteRecursively()
    }

    @Test fun savesAndReadsEverySongWithItsArtists() = runBlocking {
        cache.save("p", "v1", 6, entries(6))
        val saved = cache.load("p")!!
        assertEquals("v1", saved.snapshot)
        assertEquals(6, saved.total)
        assertEquals(entries(6), saved.entries)
    }

    @Test fun removalsAreFoldedInOnce() = runBlocking {
        cache.save("p", "v1", 6, entries(6))
        cache.saveRemovals("p", base = "v1", snapshot = "v2", total = 5, removed = intArrayOf(1))
        cache.saveRemovals("p", base = "v1", snapshot = "v3", total = 4, removed = intArrayOf(1, 4))
        val saved = cache.load("p")!!
        assertEquals("v3", saved.snapshot)
        assertEquals(4, saved.total)
        assertEquals(listOf("s0" to 0, "s2" to 1, "s3" to 2, "s5" to 3), saved.entries.map { it.track.id to it.position })
        assertFalse(file("p.removed.json").exists())
        // Reading again changes nothing.
        val again = cache.load("p")!!
        assertEquals(saved.entries, again.entries)
        assertEquals("v3", again.snapshot)
    }

    @Test fun removalsForAnOlderCopyAreIgnored() = runBlocking {
        cache.save("p", "v1", 6, entries(6))
        cache.saveRemovals("p", base = "v1", snapshot = "v2", total = 5, removed = intArrayOf(0))
        val note = file("p.removed.json").readText()
        cache.save("p", "v9", 6, entries(6))
        assertFalse(file("p.removed.json").exists(), "a new copy drops the old note")
        // As if the app had been closed between writing the new copy and dropping the note.
        file("p.removed.json").writeText(note)
        val saved = cache.load("p")!!
        assertEquals("v9", saved.snapshot)
        assertEquals(6, saved.entries.size)
        assertFalse(file("p.removed.json").exists())
    }

    @Test fun aNoteThatCantBeReadDropsTheCopy() = runBlocking {
        cache.save("p", "v1", 6, entries(6))
        file("p.removed.json").writeText("{ not json")
        assertNull(cache.load("p"))
        assertFalse(cache.has("p"))
    }

    @Test fun deleteRemovesBoth() = runBlocking {
        cache.save("p", "v1", 6, entries(6))
        cache.saveRemovals("p", "v1", "v2", 5, intArrayOf(2))
        cache.delete("p")
        assertFalse(file("p.json").exists())
        assertFalse(file("p.removed.json").exists())
    }

    @Test fun takingOutMovesLaterSongsUp() {
        val left = PlaylistCache.without(entries(5), intArrayOf(0, 3))
        assertEquals(listOf("s1" to 0, "s2" to 1, "s4" to 2), left.map { it.track.id to it.position })
        assertEquals(entries(5), PlaylistCache.without(entries(5), intArrayOf()))
    }
}
