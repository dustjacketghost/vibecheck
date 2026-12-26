package app.vibecheck.session

import app.vibecheck.data.PlaylistWatch
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.PlaylistEntry
import app.vibecheck.spotify.Track
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Which songs count as missing from a watched playlist, and putting them back. */
class MissingSongsTest {
    private val host = PretendHost()
    private val spotify = host.spotify
    private val loader = PlaylistLoader(spotify, host.songs, host.watch)
    private val list = Playlist("p", "spotify:playlist:p", "P")
    private val original = (1..1000).map { song("s$it") }

    private suspend fun missing() = host.missing.all().map { it.entry.track.uri }

    /** A watched playlist of 1,000 songs, saved on the phone. */
    private suspend fun watchedPlaylist() {
        spotify.playlists["p"] = original.toMutableList()
        host.watched["p"] = 0L
        loader.load(list)
    }

    @AfterTest fun tearDown() {
        host.folder.deleteRecursively()
    }

    @Test fun songsTakenOutInSpotifyAreMissing() = runBlocking {
        watchedPlaylist()
        assertEquals(emptyList(), missing())
        spotify.changeInSpotify("p") { it.removeAt(700); it.removeAt(20) }
        loader.load(list)
        assertEquals(listOf(song("s21"), song("s701")), missing())
        // Looking again finds nothing new, and keeps what was found.
        loader.load(list)
        assertEquals(2, missing().size)
    }

    @Test fun songsVibeCheckTookOutAreNot() = runBlocking {
        watchedPlaylist()
        // As when the connection dropped, so the saved copy never heard about it.
        host.ownRemovals.add("p", song("s21"))
        spotify.changeInSpotify("p") { it.removeAt(700); it.removeAt(20) }
        loader.load(list)
        assertEquals(listOf(song("s701")), missing())
        assertEquals(emptySet(), host.ownRemovals.load("p"), "the note has done its work")
    }

    @Test fun onlyWatchedPlaylistsCount() = runBlocking {
        watchedPlaylist()
        host.watched.clear()
        spotify.changeInSpotify("p") { it.removeAt(20) }
        loader.load(list)
        assertEquals(emptyList(), missing())
    }

    @Test fun changesFromBeforeTheBellDoNotCount() = runBlocking {
        watchedPlaylist()
        spotify.changeInSpotify("p") { it.removeAt(20) }
        host.watched["p"] = System.currentTimeMillis() + 5_000
        loader.load(list)
        assertEquals(emptyList(), missing())
        // From here on they do.
        host.watched["p"] = 0L
        spotify.changeInSpotify("p") { it.removeAt(30) }
        loader.load(list)
        assertEquals(listOf(song("s32")), missing())
    }

    @Test fun aSongThatComesBackIsNotMissingAnyMore() = runBlocking {
        watchedPlaylist()
        spotify.changeInSpotify("p") { it.removeAt(20) }
        loader.load(list)
        spotify.changeInSpotify("p") { it += song("s21") }
        loader.load(list)
        assertEquals(emptyList(), missing())
    }

    @Test fun putBackReturnsSongsToTheirPlaces() = runBlocking {
        watchedPlaylist()
        spotify.changeInSpotify("p") { it.removeAt(999); it.removeAt(501); it.removeAt(500); it.removeAt(0) }
        loader.load(list)
        assertEquals(4, missing().size)
        // In an order that moves the others' places.
        for (name in listOf("s501", "s1", "s1000", "s502")) {
            val song = host.missing.all().first { it.entry.track.uri == song(name) }
            loader.putBack(song)
            host.missing.putBack(song)
        }
        assertEquals(original, spotify.playlists["p"]!!.toList())
        assertEquals(emptyList(), missing())
        // The saved copy was kept in step, so nothing needs loading.
        spotify.calls.clear()
        assertEquals(original, loader.load(list).entries.map { it.track.uri })
        assertEquals(listOf("playlistVersion"), spotify.calls.toList())
    }

    @Test fun putBackWorksWhenThePlaylistHasChangedSince() = runBlocking {
        watchedPlaylist()
        spotify.changeInSpotify("p") { it.removeAt(900) }
        loader.load(list)
        spotify.changeInSpotify("p") { songs -> repeat(600) { songs.removeAt(0) } }
        loader.putBack(host.missing.all().single())
        assertTrue(song("s901") in spotify.playlists["p"]!!)
        assertEquals(spotify.playlists["p"]!!.toList(), loader.load(list).entries.map { it.track.uri })
    }

    @Test fun anotherCopyOfTheSameSongDoesNotCount() {
        fun entry(id: String, name: String, position: Int) =
            PlaylistEntry(Track(id, song(id), name, "Artist", 200_000), position, "", "", "")
        val saved = listOf(entry("1", "One", 0), entry("2", "Two", 1), entry("3", "Three", 2))
        // Spotify swapped its copy of Two for another one.
        val now = listOf(entry("1", "One", 0), entry("2b", "Two", 1))
        assertEquals(listOf("3" to 1), PlaylistWatch.missingFrom(saved, now, own = emptySet()).map { (e, place) -> e.track.id to place })
    }

    @Test fun theNotificationNamesTheSongs() = runBlocking {
        watchedPlaylist()
        spotify.changeInSpotify("p") { songs -> repeat(6) { songs.removeAt(20) } }
        loader.load(list)
        val songs = host.missing.all()
        assertEquals("6 songs left P", app.vibecheck.background.headline(songs))
        assertEquals(listOf("Song s21, Song s22, Song s23, Song s24 and 2 more"), app.vibecheck.background.lines(songs))
        val two = listOf(songs[0], songs[1].copy(playlistId = "q", playlistName = "Q"))
        assertEquals("2 songs went missing", app.vibecheck.background.headline(two))
        assertEquals(listOf("P: Song s21", "Q: Song s22"), app.vibecheck.background.lines(two))
    }
}
