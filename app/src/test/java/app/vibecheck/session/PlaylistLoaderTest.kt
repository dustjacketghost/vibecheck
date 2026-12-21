package app.vibecheck.session

import app.vibecheck.spotify.Playlist
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** When the songs saved on the phone are used, topped up or loaded again. */
class PlaylistLoaderTest {
    private val host = PretendHost()
    private val spotify = host.spotify
    private val loader = PlaylistLoader(spotify, host.songs)
    private val list = Playlist("p", "spotify:playlist:p", "P")
    private fun songsNumbered(range: IntRange) = range.map { song("s$it") }.toMutableList()
    private fun saved() = runBlocking { host.songs.load("p") }

    @AfterTest fun tearDown() {
        host.folder.deleteRecursively()
    }

    @Test fun anUnchangedPlaylistUsesTheSavedCopy() = runBlocking {
        spotify.playlists["p"] = songsNumbered(1..450)
        loader.load(list)
        spotify.calls.clear()
        val again = loader.load(list)
        assertEquals(450, again.entries.size)
        assertEquals(listOf("playlistVersion"), spotify.calls.toList())
    }

    @Test fun sameVersionButMoreSongsLoadsOnlyTheNewOnes() = runBlocking {
        spotify.playlists["p"] = songsNumbered(1..450)
        loader.load(list)
        // Songs added in Spotify under a version tag the saved copy already carries.
        spotify.changeBehindTheScenes("p") { it.addAll(songsNumbered(451..460)) }
        spotify.calls.clear()
        val again = loader.load(list)
        assertEquals(460, again.entries.size)
        assertEquals(460, again.total)
        assertEquals(song("s460"), again.entries.last().track.uri)
        assertEquals(460, saved()!!.total)
        assertEquals(4, spotify.calls.count { it == "playlistPage" }, "three pages to check and one page of new songs: ${spotify.calls}")
    }

    @Test fun sameVersionButFewerSongsLoadsEverything() = runBlocking {
        spotify.playlists["p"] = songsNumbered(1..450)
        loader.load(list)
        spotify.changeBehindTheScenes("p") { it.removeAt(200) }
        val again = loader.load(list)
        assertEquals(449, again.entries.size)
        assertEquals(449, saved()!!.total)
        assertFalse(again.entries.any { it.track.uri == song("s201") })
    }

    @Test fun aFailedVersionCheckKeepsTheSavedCopy() = runBlocking {
        spotify.playlists["p"] = songsNumbered(1..120)
        loader.load(list)
        spotify.failNext["playlistVersion"] = 1
        val again = loader.load(list)
        assertEquals(120, again.entries.size)
        assertNull(again.snapshot)
        assertNotNull(saved(), "the saved copy is still there")
        // Next time the check works, and the copy is used.
        spotify.calls.clear()
        loader.load(list)
        assertEquals(listOf("playlistVersion"), spotify.calls.toList())
    }

    @Test fun reloadReplacesTheSavedCopy() = runBlocking {
        spotify.playlists["p"] = songsNumbered(1..120)
        loader.load(list)
        spotify.changeBehindTheScenes("p") { it[5] = song("other") }
        val again = loader.load(list, reload = true)
        assertEquals(song("other"), again.entries[5].track.uri)
        assertEquals(song("other"), saved()!!.entries[5].track.uri)
    }

    @Test fun contentsKnowWhatAPlaylistHolds() = runBlocking {
        spotify.playlists["p"] = mutableListOf(song("a"), song("b"))
        val contents = PlaylistContents(spotify, loader, list)
        assertTrue(contents.has(song("a")))
        assertFalse(contents.has(song("z")))
        // Taken out in the Spotify app meanwhile: checked again before trusting the list.
        spotify.changeBehindTheScenes("p") { it.remove(song("a")) }
        assertFalse(contents.has(song("a")))
        // Places have moved, so a song added since isn't where the list expects. It's still found.
        spotify.addToPlaylist("p", song("z"))
        contents.added(song("z"))
        assertTrue(contents.has(song("z")))
        assertTrue(contents.has(song("b")))
        contents.removed(song("b"))
        spotify.removeFromPlaylist("p", song("b"))
        assertFalse(contents.has(song("b")))
    }
}
