package app.vibecheck.session

import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.PlaylistEntry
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

    /** Changes a playlist of [size] saved songs, loads it again and checks the result. Returns how many requests that took. */
    private suspend fun reloadAfter(size: Int, change: (MutableList<String>) -> Unit): Int {
        spotify.playlists["p"] = songsNumbered(1..size)
        host.songs.delete("p")
        loader.load(list)
        spotify.changeInSpotify("p", change)
        spotify.calls.clear()
        val again = loader.load(list)
        val now = spotify.playlists.getValue("p")
        assertEquals(now.toList(), again.entries.map { it.track.uri })
        assertEquals(now.indices.toList(), again.entries.map { it.position })
        assertEquals(now.size, again.total)
        assertEquals(now.toList(), saved()!!.entries.map { it.track.uri })
        return spotify.calls.count { it == "playlistPage" }
    }

    @Test fun missingSongsAreFoundWithoutLoadingEverything() = runBlocking {
        val pages = reloadAfter(8698) { it.removeAt(6000); it.removeAt(1234) }
        assertTrue(pages <= 25, "took $pages requests, and loading everything takes 87")
    }

    @Test fun missingSongsAndNewSongsAreBothFollowed() = runBlocking {
        val pages = reloadAfter(8698) { songs ->
            repeat(40) { songs.removeAt(3000) }
            songs.addAll(songsNumbered(9001..9250))
        }
        assertTrue(pages <= 30, "took $pages requests")
    }

    @Test fun missingSongsAtTheStartAndEndAreFollowed() = runBlocking {
        reloadAfter(3000) { it.removeAt(0) }
        reloadAfter(3000) { songs -> repeat(70) { songs.removeAt(songs.lastIndex) } }
        reloadAfter(3000) { songs -> repeat(150) { songs.removeAt(0) } }
        // Moved to the end: gone from its place, and back as if it was new.
        reloadAfter(3000) { it.add(it.removeAt(700)) }
        Unit
    }

    @Test fun songsAddedInTheMiddleLoadEverything() = runBlocking {
        reloadAfter(3000) { it.add(1000, song("new")) }
        reloadAfter(3000) { it.add(0, song("new")) }
        reloadAfter(3000) { it.shuffle(java.util.Random(1)) }
        Unit
    }

    @Test fun manyKindsOfRemovalsAreFollowed() = runBlocking {
        val random = kotlin.random.Random(7)
        repeat(60) {
            reloadAfter(random.nextInt(250, 2500)) { songs ->
                // Some songs are in the playlist more than once.
                repeat(random.nextInt(4)) { songs.removeAt(random.nextInt(songs.size)) }
                repeat(random.nextInt(3)) { songs += songs[random.nextInt(songs.size)] }
                repeat(random.nextInt(120)) { songs += song("new$it") }
            }
        }
    }

    @Test fun removedCopiesOfTheSameSongAreFollowed() = runBlocking {
        spotify.playlists["p"] = (1..2000).map { song("s${it % 700}") }.toMutableList()
        loader.load(list)
        spotify.changeInSpotify("p") { it.removeAt(1500); it.removeAt(400) }
        assertEquals(spotify.playlists["p"]!!.toList(), loader.load(list).entries.map { it.track.uri })
    }

    @Test fun missingSongsAreNamedInTheDebugLog() = runBlocking {
        val notes = PlaylistLoader.missingNote("P", saved = listOf("a", "b", "c").mapIndexed { i, n -> entry(n, i) }, now = listOf(entry("b", 0)), unplayable = false)
        assertEquals("2 saved songs are no longer in P: Song a by Artist (was number 1, a); Song c by Artist (was number 3, c)", notes)
        assertNull(PlaylistLoader.missingNote("P", listOf(entry("a", 0)), listOf(entry("a", 0), entry("b", 1)), unplayable = false))
    }

    private fun entry(name: String, position: Int) = PlaylistEntry(spotify.track(song(name)), position, "", "", "")

    @Test fun sameVersionButFewerSongsLoadsAgain() = runBlocking {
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

    // ---------- Liked Songs ----------

    /** Loads Liked Songs again after [change] and checks the result. Returns how many requests that took. */
    private suspend fun likedAfter(size: Int, change: suspend (MutableSet<String>) -> Unit): Int {
        spotify.library.clear()
        spotify.library += songsNumbered(1..size)
        host.songs.delete(Playlist.LIKED_SONGS_ID)
        loader.load(Playlist.LikedSongs)
        change(spotify.library)
        spotify.calls.clear()
        val again = loader.load(Playlist.LikedSongs)
        assertEquals(spotify.library.toList(), again.entries.map { it.track.uri })
        assertEquals(spotify.library.indices.toList(), again.entries.map { it.position })
        return spotify.calls.count { it == "likedPage" }
    }

    @Test fun unchangedLikedSongsTakeOneRequest() = runBlocking {
        assertEquals(1, likedAfter(1234) {})
    }

    @Test fun newLikesAndUnlikesAreFollowedWithoutLoadingEverything() = runBlocking {
        val added = likedAfter(5000) { songs -> songs += songsNumbered(9001..9010) }
        assertTrue(added <= 10, "took $added requests, and loading everything takes 101")
        val both = likedAfter(5000) { songs -> songs -= song("s1234"); songs += song("new") }
        assertTrue(both <= 40, "took $both requests")
        likedAfter(5000) { songs -> songs -= song("s5000") }
        likedAfter(120) { songs -> songs -= song("s7"); songs += song("new") }
        Unit
    }

    @Test fun aSongLikedAgainIsTheNewestOne() = runBlocking {
        likedAfter(400) { spotify.removeFromLibrary(song("s400")); spotify.saveToLibrary(song("s400")) }
        likedAfter(400) { spotify.removeFromLibrary(song("s3")); spotify.saveToLibrary(song("s3")) }
        assertEquals(song("s3"), loader.load(Playlist.LikedSongs).entries.last().track.uri)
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
