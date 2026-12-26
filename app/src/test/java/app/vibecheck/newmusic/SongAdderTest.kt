package app.vibecheck.newmusic

import app.vibecheck.session.PlaylistLoader
import app.vibecheck.session.PretendHost
import app.vibecheck.session.song
import app.vibecheck.spotify.Playlist
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Adding songs from the New music page to a pretend Spotify's playlists. */
class SongAdderTest {
    private val host = PretendHost()
    private val spotify = host.spotify
    private val adder = SongAdder(spotify, PlaylistLoader(spotify, host.songs))
    private val mix = Playlist("mix", "spotify:playlist:mix", "Mix")
    private val other = Playlist("other", "spotify:playlist:other", "Other")

    @AfterTest fun tearDown() {
        host.folder.deleteRecursively()
    }

    private fun tracks(vararg names: String) = names.map { spotify.track(song(it)) }
    private fun songs(id: String) = spotify.playlists.getValue(id).toList()

    @Test fun onlyWhatIsMissingIsAdded() = runTest {
        spotify.playlists["mix"] = mutableListOf(song("b"), song("x"))
        val outcome = adder.add(tracks("a", "b", "c", "a"), listOf(mix))
        assertEquals(listOf(song("b"), song("x"), song("a"), song("c")), songs("mix"))
        assertEquals(listOf(song("a"), song("c")), outcome.added.map { it.second.uri })
        assertEquals(4, outcome.done.size, "All of them are in the playlist now")
        assertNull(outcome.problem)

        adder.takeBack(outcome.added)
        assertEquals(listOf(song("b"), song("x")), songs("mix"), "Undo leaves the ones that were there before")
    }

    @Test fun addingTwiceAddsNothing() = runTest {
        spotify.playlists["mix"] = mutableListOf()
        adder.add(tracks("a", "b"), listOf(mix))
        assertTrue(adder.add(tracks("a", "b"), listOf(mix)).added.isEmpty())
        assertEquals(listOf(song("a"), song("b")), songs("mix"))
    }

    @Test fun theSameSongFromAnotherReleaseIsADuplicate() = runTest {
        spotify.playlists["mix"] = mutableListOf(song("a"))
        val there = spotify.track(song("a"))
        val onAlbum = there.copy(id = "a2", uri = song("a2"), name = there.name.uppercase(), durationMs = there.durationMs + 1_000)
        val otherIntro = there.copy(id = "a3", uri = song("a3"), durationMs = there.durationMs + 60_000)
        val outcome = adder.add(listOf(onAlbum, otherIntro), listOf(mix))
        assertEquals(listOf(song("a"), song("a3")), songs("mix"))
        assertEquals(2, outcome.done.size)
    }

    @Test fun manySongsGoInSeveralRequests() = runTest {
        spotify.playlists["mix"] = mutableListOf()
        val many = tracks(*(1..230).map { "s$it" }.toTypedArray())
        assertEquals(230, adder.add(many, listOf(mix)).added.size)
        assertEquals(many.map { it.uri }, songs("mix"))
        assertEquals(3, spotify.calls.count { it == "addAllToPlaylist" })
    }

    @Test fun nothingIsAddedIfThePlaylistCantBeChecked() = runTest {
        spotify.playlists["mix"] = mutableListOf(song("a"))
        spotify.failNext["playlistPage"] = 100
        val outcome = adder.add(tracks("a", "b"), listOf(mix))
        assertNotNull(outcome.problem)
        assertEquals(listOf(song("a")), songs("mix"))
        assertTrue(outcome.done.isEmpty())
    }

    @Test fun aSongIsOnlyDoneOnceItsInEveryPlace() = runTest {
        spotify.playlists["mix"] = mutableListOf()
        spotify.playlists["other"] = mutableListOf(song("a"))
        spotify.locked += "other"
        val outcome = adder.add(tracks("a", "b"), listOf(mix, other))
        assertNotNull(outcome.problem)
        assertEquals(listOf(song("a")), outcome.done.map { it.uri })
        assertEquals(2, outcome.added.size)
    }

    @Test fun likedSongsAreCheckedToo() = runTest {
        spotify.library += song("a")
        val outcome = adder.add(tracks("a", "b"), listOf(Playlist.LikedSongs))
        assertEquals(setOf(song("a"), song("b")), spotify.library.toSet())
        assertEquals(listOf(song("b")), outcome.added.map { it.second.uri })
        adder.takeBack(outcome.added)
        assertEquals(setOf(song("a")), spotify.library.toSet())
    }

    @Test fun theNoteSaysWhatHappened() {
        val one = tracks("a")
        val five = tracks("a", "b", "c", "d", "e")
        assertEquals("Added “A” to Mix", addedNote(one, "A", listOf("Mix"), 1))
        assertEquals("“A” is already in Mix", addedNote(one, "A", listOf("Mix"), 0))
        assertEquals("Added 5 songs to Mix", addedNote(five, null, listOf("Mix"), 5))
        assertEquals("Added 3 songs to Mix. 2 duplicates left out.", addedNote(five, null, listOf("Mix"), 3))
        assertEquals("Added 4 songs from “LP” to Mix. 1 duplicate left out.", addedNote(five, "LP", listOf("Mix"), 4))
        assertEquals("All 5 songs are already in Mix", addedNote(five, null, listOf("Mix"), 0))
        assertEquals("Added 5 songs to Mix and Other. 2 duplicates left out.", addedNote(five, null, listOf("Mix", "Other"), 8))
    }
}
