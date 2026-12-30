package app.vibecheck.data

import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The list of songs already kept or skipped in each playlist, which Listen leaves out. */
class HeardSongsTest {
    private val folder: File = Files.createTempDirectory("vibecheck-heard-test").toFile()
    private val heard = HeardSongs(folder)

    @AfterTest fun tearDown() {
        folder.deleteRecursively()
    }

    @Test fun remembersSongsPerPlaylist() = runBlocking {
        heard.add("p", "spotify:track:a")
        heard.add("p", "spotify:track:b")
        heard.add("q", "spotify:track:c")
        assertEquals(setOf("spotify:track:a", "spotify:track:b"), heard.load("p"))
        assertEquals(setOf("spotify:track:c"), heard.load("q"))
        assertEquals(0, heard.count("never-played"))
    }

    @Test fun aSongAddedTwiceCountsOnce() = runBlocking {
        heard.add("p", "spotify:track:a")
        heard.add("p", "spotify:track:a")
        assertEquals(1, heard.count("p"))
    }

    @Test fun undoLetsASongPlayAgain() = runBlocking {
        heard.add("p", "spotify:track:a")
        heard.add("p", "spotify:track:b")
        heard.remove("p", "spotify:track:a")
        heard.remove("p", "spotify:track:not-there")
        assertEquals(setOf("spotify:track:b"), heard.load("p"))
    }

    @Test fun undoingAnAlbumLeavesOutSongsThatWereAlreadyHeard() = runBlocking {
        heard.add("new", "spotify:track:a")
        val added = heard.addAll("new", listOf("spotify:track:a", "spotify:track:b", "spotify:track:c", "spotify:track:b"))
        assertEquals(setOf("spotify:track:b", "spotify:track:c"), added)
        assertEquals(setOf("spotify:track:a", "spotify:track:b", "spotify:track:c"), heard.load("new"))
        heard.removeAll("new", added)
        assertEquals(setOf("spotify:track:a"), heard.load("new"))
        assertEquals(emptySet(), heard.addAll("new", listOf("spotify:track:a")))
    }

    @Test fun songsThatLeftThePlaylistAreForgotten() = runBlocking {
        heard.add("p", "spotify:track:a")
        heard.add("p", "spotify:track:b")
        assertEquals(setOf("spotify:track:b"), heard.keepOnly("p", setOf("spotify:track:b", "spotify:track:z")))
        assertEquals(setOf("spotify:track:b"), heard.load("p"))
    }

    @Test fun startOverClearsOnePlaylistOnly() = runBlocking {
        heard.add("p", "spotify:track:a")
        heard.add("q", "spotify:track:c")
        heard.clear("p")
        assertEquals(emptySet(), heard.load("p"))
        assertEquals(1, heard.count("q"))
        heard.clearAll()
        assertEquals(0, heard.count("q"))
    }

    @Test fun anOddPlaylistIdStillGetsAFileOfItsOwn() = runBlocking {
        heard.add("liked/songs", "spotify:track:a")
        assertEquals(1, heard.count("liked/songs"))
        assertEquals(listOf("liked_songs.txt"), folder.list()!!.toList())
    }

    @Test fun aBackupTakesEveryListAndPutsThemBack() = runBlocking {
        heard.add("p", "spotify:track:a")
        heard.add("p", "spotify:track:b")
        heard.add("liked/songs", "spotify:track:c")
        val saved = heard.all()
        assertEquals(mapOf("liked_songs" to listOf("spotify:track:c"), "p" to listOf("spotify:track:a", "spotify:track:b")), saved)

        heard.clear("p")
        heard.add("q", "spotify:track:z")
        heard.replaceAll(saved)
        assertEquals(setOf("spotify:track:a", "spotify:track:b"), heard.load("p"))
        assertEquals(setOf("spotify:track:c"), heard.load("liked/songs"))
        // What the backup doesn't have is gone: a restore replaces, it doesn't add.
        assertEquals(emptySet(), heard.load("q"))
    }
}
