package app.vibecheck.session

import app.vibecheck.data.KeptPlace
import app.vibecheck.data.keptPlaces
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.PlaylistEntry
import app.vibecheck.spotify.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Whole listening sessions, run against a pretend Spotify: what ends up in the playlists, in
 * History and in the copy saved on the phone after keeping, skipping and Undo.
 *
 * These use real time, because a session does: it waits for Spotify, counts down and retries.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val host = PretendHost()
    private val spotify = host.spotify
    private val source = Playlist("src", "spotify:playlist:src", "Source", trackCount = 4)
    private val keepersList = Playlist("keep", "spotify:playlist:keep", "Keepers")

    @BeforeTest fun setUp() {
        Dispatchers.setMain(main)
        Session.update { SessionUi(running = true) }
    }

    @AfterTest fun tearDown() {
        Session.runner = null
        byAlbumWorkedLast = false
        // The clean-up queue is shared by every test. If a test fails partway, its clean-up has to
        // finish while there's still a main thread, or the queue stays stuck and the rest fail too.
        runBlocking(main) { TidyQueue.waitUntilDone(10_000) }
        Dispatchers.resetMain()
        main.close()
        host.folder.deleteRecursively()
    }

    // ---------- Helpers ----------

    private fun songs(id: String): List<String> = spotify.playlists.getValue(id).toList()

    private fun saved(id: String) = runBlocking { host.songs.load(id) ?: fail("There's no saved copy of $id") }

    private fun savedPlaces(id: String) = saved(id).entries.map { it.track.uri to it.position }

    private suspend fun eventually(what: String, timeoutMs: Long = 15_000, check: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (withContext(main) { check() }) return
            delay(50)
        }
        fail("Timed out waiting for: $what\nSpotify calls: ${spotify.calls}\nScreen: ${Session.ui.value}")
    }

    /** Starts a session on [source]. With [keepers], clean-up is on. */
    private fun CoroutineScope.start(keepers: Playlist?, listenMs: Long = 600_000): Pair<SkipRunner, Deferred<String>> {
        Session.update { SessionUi(running = true) }
        val runner = SkipRunner(host, SessionConfig(source, SortOrder.PLAYLIST, keepers), listenMs, 0)
        Session.runner = runner
        return runner to async(main) { runner.run() }
    }

    private suspend fun playing(name: String) =
        eventually("song $name to play") { Session.ui.value.track?.uri == song(name) && !Session.ui.value.starting }

    private suspend fun cleanUpDone() = eventually("clean-up to finish") { !TidyQueue.busy }

    private suspend fun stop(runner: SkipRunner, result: Deferred<String>) {
        runner.send(Command.Stop)
        assertEquals("Session stopped.", result.await())
    }

    // ---------- A song that's in the playlist more than once ----------

    @Test fun skippingOneCopyLeavesTheOtherInItsPlace() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("a"), song("c"))
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a")
        runner.send(Command.SkipNow)
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("b"), song("a"), song("c")), songs("src"))
        assertEquals(0, host.history.items.values.single().position)
        // The copy saved on the phone matches Spotify.
        assertEquals(listOf(song("b") to 0, song("a") to 1, song("c") to 2), savedPlaces("src"))
        assertEquals(spotify.version("src"), saved("src").snapshot)
        assertEquals(3, saved("src").total)

        runner.send(Command.Undo)
        playing("a"); cleanUpDone()
        assertEquals(listOf(song("a"), song("b"), song("a"), song("c")), songs("src"), "Undo puts the first copy back")
        assertTrue(host.history.items.isEmpty())
        stop(runner, result)
    }

    @Test fun skippingALaterCopyLeavesTheEarlierOnes() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("a"), song("a"), song("c"))
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a"); runner.send(Command.SkipNow) // the copy in first place
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("b"), song("a"), song("a"), song("c")), songs("src"))
        runner.send(Command.SkipNow) // b
        playing("a"); cleanUpDone()
        assertEquals(listOf(song("a"), song("a"), song("c")), songs("src"))
        runner.send(Command.SkipNow) // the copy that was in third place
        eventually("the third skip to be cleaned up") { host.history.items.size == 3 && !TidyQueue.busy }
        assertEquals(listOf(song("a"), song("c")), songs("src"))
        assertEquals(listOf(song("a") to 0, song("c") to 1), savedPlaces("src"))
        assertEquals(spotify.version("src"), saved("src").snapshot)
        stop(runner, result)
    }

    @Test fun ifSpotifyTakesOutOnlyOneCopyNothingIsAddedBack() = runBlocking {
        spotify.removeEveryCopy = false
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("a"), song("c"))
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a"); runner.send(Command.SkipNow)
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("b"), song("a"), song("c")), songs("src"))
        assertEquals(0, spotify.calls.count { it == "addToPlaylist" })
        stop(runner, result)
    }

    @Test fun aCopyThatCantBePutBackIsListedInHistory() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("a"), song("c"))
        spotify.failNext["addToPlaylist"] = 1
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a"); runner.send(Command.SkipNow)
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("b"), song("c")), songs("src"))
        val lost = host.history.items.values.filter { it.removed && it.position == 1 }
        assertEquals(1, lost.size, "the lost copy is in History with its place: ${host.history.items.values}")
        assertTrue(Session.ui.value.lastAction.orEmpty().contains("History"))
        assertEquals(listOf(song("b") to 0, song("c") to 1), savedPlaces("src"))
        stop(runner, result)
    }

    // ---------- Kept songs ----------

    @Test fun keepingASongAlreadyInTheKeptPlaylistAddsNothingAndUndoLeavesItThere() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        spotify.playlists["keep"] = mutableListOf(song("x"), song("a"))
        val (runner, result) = start(keepersList)
        playing("a"); runner.send(Command.Keep)
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("x"), song("a")), songs("keep"), "no second copy")
        assertEquals(listOf(song("b")), songs("src"))
        assertEquals(false, host.history.items.values.single().keepAdded)
        runner.send(Command.Undo)
        playing("a"); cleanUpDone()
        assertEquals(listOf(song("x"), song("a")), songs("keep"), "the copy that was there before stays")
        assertEquals(listOf(song("a"), song("b")), songs("src"))
        stop(runner, result)
    }

    @Test fun keepingMovesTheSongAndUndoMovesItBack() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        spotify.playlists["keep"] = mutableListOf(song("x"))
        val (runner, result) = start(keepersList)
        playing("a"); runner.send(Command.Keep)
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("x"), song("a")), songs("keep"))
        assertEquals(listOf(song("b"), song("c")), songs("src"))
        assertEquals(true, host.history.items.values.single().keepAdded)
        runner.send(Command.Undo)
        playing("a"); cleanUpDone()
        assertEquals(listOf(song("x")), songs("keep"))
        assertEquals(listOf(song("a"), song("b"), song("c")), songs("src"))
        // Kept again, it's added again: the session knows it took the song back out.
        runner.send(Command.Keep)
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("x"), song("a")), songs("keep"))
        stop(runner, result)
    }

    @Test fun keepingToLikedSongsSavesItAndUndoTakesItBack() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a"); runner.send(Command.Keep)
        playing("b"); cleanUpDone()
        assertEquals(setOf(song("a")), spotify.library.toSet())
        assertEquals(listOf(song("b")), songs("src"))
        runner.send(Command.Undo)
        playing("a"); cleanUpDone()
        assertTrue(spotify.library.isEmpty())
        assertEquals(listOf(song("a"), song("b")), songs("src"))
        stop(runner, result)
    }

    @Test fun aSongAlreadyLikedStaysLikedAfterUndo() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        spotify.library += song("a")
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a"); runner.send(Command.Keep)
        playing("b"); cleanUpDone()
        runner.send(Command.Undo)
        playing("a"); cleanUpDone()
        assertEquals(setOf(song("a")), spotify.library.toSet())
        stop(runner, result)
    }

    @Test fun aSongTakenOutOfTheKeptPlaylistElsewhereIsAddedAgain() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        spotify.playlists["keep"] = mutableListOf(song("x"), song("b"))
        val (runner, result) = start(keepersList)
        playing("a"); runner.send(Command.Keep) // reads the kept playlist: x, b
        playing("b"); cleanUpDone()
        spotify.changeBehindTheScenes("keep") { it.remove(song("b")) }
        runner.send(Command.Keep)
        playing("c"); cleanUpDone()
        assertEquals(listOf(song("x"), song("a"), song("b")), songs("keep"), "b isn't lost")
        assertEquals(listOf(song("c")), songs("src"))
        stop(runner, result)
    }

    @Test fun keptSongsCantGoToThePlaylistBeingPlayed() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (_, result) = start(source)
        assertTrue(result.await().startsWith("Kept songs can't move to the playlist"))
        assertEquals(listOf(song("a"), song("b")), songs("src"))
    }

    // ---------- Listening to Liked Songs ----------

    /** Starts a session on Liked Songs, which holds a, b and c, with c liked last. */
    private fun CoroutineScope.startLiked(unlike: Boolean, listenMs: Long = 600_000): Pair<SkipRunner, Deferred<String>> {
        if (spotify.library.isEmpty()) spotify.library += listOf(song("a"), song("b"), song("c"))
        Session.update { SessionUi(running = true) }
        val runner = SkipRunner(host, SessionConfig(Playlist.LikedSongs, SortOrder.PLAYLIST, null, unlikeSkipped = unlike), listenMs, 0)
        Session.runner = runner
        return runner to async(main) { runner.run() }
    }

    private fun liked() = spotify.library.toList()

    @Test fun likedSongsPlayNewestFirstAndStayLikedWithTheSwitchOff() = runBlocking {
        val (runner, result) = startLiked(unlike = false)
        playing("c"); runner.send(Command.SkipNow)
        playing("b"); runner.send(Command.Keep)
        playing("a"); cleanUpDone()
        assertEquals(listOf(song("a"), song("b"), song("c")), liked())
        assertFalse("removeFromLibrary" in spotify.calls)
        assertFalse("saveToLibrary" in spotify.calls)
        assertTrue(host.history.items.values.none { it.removed })
        stop(runner, result)
        // Both are left out next time.
        val (next, nextResult) = startLiked(unlike = false)
        playing("a")
        assertEquals(1, Session.ui.value.total)
        stop(next, nextResult)
    }

    @Test fun withTheSwitchOnSkippedSongsAreUnlikedAndKeptOnesStay() = runBlocking {
        val (runner, result) = startLiked(unlike = true)
        playing("c"); runner.send(Command.Keep)
        playing("b"); runner.send(Command.SkipNow)
        playing("a"); cleanUpDone()
        assertEquals(listOf(song("a"), song("c")), liked())
        assertEquals(listOf(song("b")), host.history.items.values.filter { it.removed }.map { it.trackUri })
        assertEquals(1, runner.summary()!!.kept)
        assertEquals(1, runner.summary()!!.skipped)
        stop(runner, result)
        // The songs saved on the phone were kept in step, so the next session only asks once.
        spotify.calls.clear()
        val (next, nextResult) = startLiked(unlike = true)
        playing("a")
        assertEquals(1, spotify.calls.count { it == "likedPage" })
        stop(next, nextResult)
    }

    @Test fun undoLikesTheSongAgainAsTheNewest() = runBlocking {
        val (runner, result) = startLiked(unlike = true)
        playing("c"); runner.send(Command.Keep)
        playing("b"); runner.send(Command.SkipNow)
        playing("a"); cleanUpDone()
        runner.send(Command.Undo)
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("a"), song("c"), song("b")), liked())
        assertEquals(listOf(song("c")), host.history.items.values.map { it.trackUri })
        stop(runner, result)
        // The next session finds out about the new order.
        val (next, nextResult) = startLiked(unlike = true)
        playing("b")
        assertEquals(listOf(song("a") to 0, song("c") to 1, song("b") to 2), savedPlaces(Playlist.LIKED_SONGS_ID))
        stop(next, nextResult)
    }

    @Test fun undoOfASkipWithTheSwitchOffChangesNothing() = runBlocking {
        val (runner, result) = startLiked(unlike = false)
        playing("c"); runner.send(Command.SkipNow)
        playing("b"); cleanUpDone()
        runner.send(Command.Undo)
        playing("c"); cleanUpDone()
        assertEquals(listOf(song("a"), song("b"), song("c")), liked())
        assertFalse("saveToLibrary" in spotify.calls)
        stop(runner, result)
    }

    @Test fun aLikedSongKeptInAnotherPlaylistStaysLikedToo() = runBlocking {
        spotify.playlists["keep"] = mutableListOf()
        val (runner, result) = startLiked(unlike = true)
        playing("c"); runner.send(Command.KeepIn(1, listOf(keepersList)))
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("c")), songs("keep"))
        assertEquals(listOf(song("a"), song("b"), song("c")), liked())
        runner.send(Command.Undo)
        playing("c"); cleanUpDone()
        assertTrue(songs("keep").isEmpty())
        assertEquals(listOf(song("a"), song("b"), song("c")), liked())
        stop(runner, result)
    }

    @Test fun putBackFromHistoryLikesTheSongAgainOnlyOnce() = runBlocking {
        val (runner, result) = startLiked(unlike = true)
        playing("c"); runner.send(Command.SkipNow)
        playing("b"); cleanUpDone()
        assertTrue(Session.putBack(host.history.items.values.single()))
        assertEquals(listOf(song("a"), song("b"), song("c")), liked())
        runner.send(Command.Undo)
        playing("c"); cleanUpDone()
        assertEquals(1, spotify.calls.count { it == "saveToLibrary" })
        assertEquals(listOf(song("a"), song("b"), song("c")), liked())
        stop(runner, result)
    }

    @Test fun anUnlikeSpotifyDidntAnswerIsReported() = runBlocking {
        spotify.failNext["removeFromLibrary"] = 1
        val (runner, result) = startLiked(unlike = true)
        playing("c"); runner.send(Command.SkipNow)
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("a"), song("b"), song("c")), liked())
        assertFalse(host.history.items.values.single().removed)
        assertTrue("Couldn't update" in Session.ui.value.lastAction.orEmpty())
        assertEquals(1, runner.summary()!!.unfinished)
        stop(runner, result)
    }

    // ---------- Kept in places picked for one song ----------

    private val gym = Playlist("gym", "spotify:playlist:gym", "Gym")

    /** The places the only song in History was kept in. */
    private fun keptIn() = host.history.items.values.single().keptPlaces

    @Test fun keepingInSeveralPlacesMovesTheSongToAllOfThemAndUndoTakesItBack() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        spotify.playlists["keep"] = mutableListOf(song("x"))
        spotify.playlists["gym"] = mutableListOf(song("a"), song("y"))
        val (runner, result) = start(keepersList)
        playing("a"); runner.send(Command.KeepIn(1, listOf(keepersList, gym, Playlist.LikedSongs)))
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("x"), song("a")), songs("keep"))
        assertEquals(listOf(song("a"), song("y")), songs("gym"), "it was in there already")
        assertEquals(setOf(song("a")), spotify.library.toSet())
        assertEquals(listOf(song("b")), songs("src"))
        assertEquals(
            listOf(KeptPlace("keep", "Keepers", true), KeptPlace("gym", "Gym", false), KeptPlace(Playlist.LIKED_SONGS_ID, "Liked Songs", true)),
            keptIn(),
        )
        assertEquals("“Song a” added to Keepers and Liked Songs. It was already in Gym.", Session.ui.value.lastAction)
        assertEquals(1, Session.ui.value.keptCount)

        runner.send(Command.Undo)
        playing("a"); cleanUpDone()
        assertEquals(listOf(song("x")), songs("keep"))
        assertEquals(listOf(song("a"), song("y")), songs("gym"), "the copy that was there before stays")
        assertTrue(spotify.library.isEmpty())
        assertEquals(listOf(song("a"), song("b")), songs("src"))
        assertTrue(host.history.items.isEmpty())
        stop(runner, result)
    }

    @Test fun aPickedPlaceReplacesTheUsualOneForThatSongOnly() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        spotify.playlists["keep"] = mutableListOf()
        spotify.playlists["gym"] = mutableListOf()
        val (runner, result) = start(keepersList)
        playing("a"); runner.send(Command.KeepIn(1, listOf(gym)))
        playing("b"); cleanUpDone()
        runner.send(Command.Keep)
        playing("c"); cleanUpDone()
        assertEquals(listOf(song("a")), songs("gym"))
        assertEquals(listOf(song("b")), songs("keep"))
        assertEquals(listOf(song("c")), songs("src"))
        stop(runner, result)
    }

    @Test fun withCleanUpOffAPickedPlaceOnlyGetsTheSongAdded() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        spotify.playlists["gym"] = mutableListOf(song("y"))
        val (runner, result) = start(null)
        playing("a"); runner.send(Command.KeepIn(1, listOf(gym)))
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("y"), song("a")), songs("gym"))
        assertEquals(listOf(song("a"), song("b")), songs("src"), "nothing leaves the playlist")
        assertEquals("“Song a” added to Gym", Session.ui.value.lastAction)
        assertFalse(host.history.items.values.single().removed)
        runner.send(Command.Undo)
        playing("a"); cleanUpDone()
        assertEquals(listOf(song("y")), songs("gym"))
        assertEquals(listOf(song("a"), song("b")), songs("src"))
        stop(runner, result)
    }

    @Test fun aSongThatDidntReachEveryPlaceStaysInThePlaylist() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        spotify.playlists["keep"] = mutableListOf()
        spotify.playlists["gym"] = mutableListOf()
        spotify.locked += "gym"
        val (runner, result) = start(keepersList)
        playing("a"); runner.send(Command.KeepIn(1, listOf(gym, keepersList)))
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("a")), songs("keep"), "one place refusing doesn't hold up the other")
        assertEquals(listOf(song("a"), song("b")), songs("src"))
        assertEquals(listOf(KeptPlace("keep", "Keepers", true)), keptIn())
        val said = Session.ui.value.lastAction.orEmpty()
        assertTrue("couldn't be added to Gym" in said && "still in Source" in said, said)
        runner.send(Command.Undo)
        playing("a"); cleanUpDone()
        assertTrue(songs("keep").isEmpty())
        assertEquals(listOf(song("a"), song("b")), songs("src"), "no second copy")
        stop(runner, result)
    }

    @Test fun aSkipSpotifyRefusesSaysTheSongIsStillThere() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        spotify.locked += "src"
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a"); runner.send(Command.SkipNow)
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("a"), song("b")), songs("src"))
        assertEquals(
            "Couldn't update your playlists for Song a: You can't change that playlist. It's still in Source.",
            Session.ui.value.lastAction,
        )
        stop(runner, result)
    }

    @Test fun aSkipLostWithTheConnectionDoesntClaimToKnowWhereTheSongIs() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        spotify.failNext["removeFromPlaylist"] = 1
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a"); runner.send(Command.SkipNow)
        playing("b"); cleanUpDone()
        val said = Session.ui.value.lastAction.orEmpty()
        assertTrue("Couldn't reach Spotify" in said && "still in" !in said, said)
        stop(runner, result)
    }

    @Test fun undoTakesTheSongOutOfTheOtherPlacesWhenOneRefuses() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        spotify.playlists["keep"] = mutableListOf()
        spotify.playlists["gym"] = mutableListOf()
        val (runner, result) = start(keepersList)
        playing("a"); runner.send(Command.KeepIn(1, listOf(gym, keepersList)))
        playing("b"); cleanUpDone()
        spotify.locked += "gym"
        runner.send(Command.Undo)
        playing("a"); cleanUpDone()
        assertTrue(songs("keep").isEmpty())
        assertEquals(listOf(song("a")), songs("gym"))
        assertEquals(listOf(song("a"), song("b")), songs("src"))
        assertEquals(listOf(KeptPlace("gym", "Gym", true)), keptIn(), "History still says where it is")
        assertTrue("out of Gym" in Session.ui.value.lastAction.orEmpty())
        stop(runner, result)
    }

    @Test fun aPickThatComesTooLateOrLeadsNowhereDoesNothing() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        spotify.playlists["gym"] = mutableListOf()
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a"); runner.send(Command.SkipNow)
        playing("b"); cleanUpDone()
        runner.send(Command.KeepIn(1, listOf(gym))) // meant for song a
        runner.send(Command.KeepIn(2, emptyList()))
        runner.send(Command.KeepIn(2, listOf(source)))
        delay(1_500)
        playing("b"); cleanUpDone()
        assertTrue(songs("gym").isEmpty())
        assertEquals(listOf(song("b"), song("c")), songs("src"))
        stop(runner, result)
    }

    @Test fun theCountdownWaitsWhileTheListIsOpen() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(null, listenMs = 4_000)
        playing("a")
        runner.send(Command.Choosing(true))
        delay(7_000)
        assertEquals(song("a"), Session.ui.value.track?.uri, "it wasn't skipped")
        assertTrue(spotify.isPlaying, "the music plays on")
        assertTrue((Session.ui.value.secondsLeft ?: 0) in 2..4, "left: ${Session.ui.value.secondsLeft}")
        runner.send(Command.Choosing(false))
        playing("b")
        stop(runner, result)
    }

    // ---------- Voice commands ----------

    @Test fun aSongAboutToBeSkippedWaitsForTheCommand() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(null, listenMs = 4_000)
        playing("a")
        eventually("nearly out of time") { (Session.ui.value.secondsLeft ?: 9) <= 1 }
        runner.send(Command.WaitForVoice)
        delay(2_500)
        assertEquals(song("a"), Session.ui.value.track?.uri, "it wasn't skipped yet")
        runner.send(Command.Keep)
        playing("b")
        assertEquals(listOf(song("a") to true), recent(), "a was kept, not skipped")
        assertEquals(1, Session.ui.value.keptCount)
        stop(runner, result)
    }

    @Test fun waitingForACommandNeverTakesTimeAway() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(null, listenMs = 60_000)
        playing("a")
        runner.send(Command.WaitForVoice)
        delay(1_500)
        assertTrue((Session.ui.value.secondsLeft ?: 0) > 50, "left: ${Session.ui.value.secondsLeft}")
        stop(runner, result)
    }

    // ---------- Clean-up off ----------

    @Test fun withCleanUpOffNoPlaylistChanges() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        val (runner, result) = start(null)
        playing("a"); runner.send(Command.Keep)
        playing("b"); runner.send(Command.SkipNow)
        playing("c"); cleanUpDone()
        assertEquals(listOf(song("a"), song("b"), song("c")), songs("src"))
        assertTrue(spotify.library.isEmpty())
        assertEquals(0, spotify.calls.count { it == "removeFromPlaylist" || it == "addToPlaylist" || it == "saveToLibrary" })
        // Both still go in History, as not taken out.
        assertEquals(listOf(false, false), host.history.items.values.map { it.removed })
        stop(runner, result)
    }

    // ---------- The copy saved on the phone ----------

    @Test fun removalsAreNotedWithoutWritingEverySongAgain() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"), song("d"))
        host.watched["src"] = 0L
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a")
        val before = host.savedSongsFile("src.json").readText()
        runner.send(Command.SkipNow); playing("b"); cleanUpDone()
        runner.send(Command.Keep); playing("c"); cleanUpDone()
        assertEquals(before, host.savedSongsFile("src.json").readText(), "the saved songs weren't written again")
        assertTrue(host.savedSongsFile("src.removed.json").exists(), "the removals are in their own small file")
        stop(runner, result)

        // The next time the songs are read, the removals are folded in.
        assertEquals(listOf(song("c") to 0, song("d") to 1), savedPlaces("src"))
        assertEquals(spotify.version("src"), saved("src").snapshot)
        assertEquals(2, saved("src").total)
        assertFalse(host.savedSongsFile("src.removed.json").exists())
        assertNotEquals(before, host.savedSongsFile("src.json").readText())

        // A second session starts from that copy, without loading the songs from Spotify.
        spotify.calls.clear()
        val (runner2, result2) = start(Playlist.LikedSongs)
        playing("c")
        assertEquals(0, spotify.calls.count { it == "playlistPage" }, "calls: ${spotify.calls}")
        assertTrue(host.missing.all().isEmpty(), "songs clean-up took out aren't missing")
        runner2.send(Command.SkipNow); playing("d"); cleanUpDone()
        assertEquals(listOf(song("d") to 0), savedPlaces("src"))
        stop(runner2, result2)
    }

    @Test fun undoIsNotedInTheSavedCopyToo() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a"); runner.send(Command.SkipNow)
        playing("b"); cleanUpDone()
        runner.send(Command.Undo); playing("a"); cleanUpDone()
        stop(runner, result)
        assertEquals(listOf(song("a") to 0, song("b") to 1, song("c") to 2), savedPlaces("src"))
        assertEquals(spotify.version("src"), saved("src").snapshot)
        assertEquals(3, saved("src").total)
    }

    // ---------- Only songs still to hear ----------

    private fun heard() = runBlocking { host.heard.load("src") }

    @Test fun songsKeptOrSkippedAreLeftOutOfTheNextSession() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"), song("d"))
        val (runner, result) = start(null)
        playing("a"); runner.send(Command.SkipNow)
        playing("b"); runner.send(Command.Keep)
        playing("c"); cleanUpDone()
        stop(runner, result)
        assertEquals(setOf(song("a"), song("b")), heard())
        assertEquals(listOf(song("a"), song("b"), song("c"), song("d")), songs("src"), "clean-up is off, so the playlist is untouched")

        val (runner2, result2) = start(null)
        playing("c")
        assertEquals(2, Session.ui.value.total)
        stop(runner2, result2)
    }

    @Test fun undoLetsTheSongPlayAgainNextTime() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        val (runner, result) = start(null)
        playing("a"); runner.send(Command.SkipNow)
        playing("b"); cleanUpDone()
        assertEquals(setOf(song("a")), heard())
        runner.send(Command.Undo); playing("a"); cleanUpDone()
        assertEquals(emptySet(), heard())
        stop(runner, result)

        val (runner2, result2) = start(null)
        playing("a")
        stop(runner2, result2)
    }

    @Test fun aSongCleanUpTookOutIsntRememberedButItsOtherCopyIs() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("a"), song("c"))
        val (runner, result) = start(keepersList)
        playing("a"); runner.send(Command.SkipNow)
        playing("b"); cleanUpDone()
        // The first copy of a is gone, but the second is still in the playlist, so a stays left out.
        assertEquals(listOf(song("b"), song("a"), song("c")), songs("src"))
        assertEquals(setOf(song("a")), heard())
        runner.send(Command.SkipNow)
        playing("a"); cleanUpDone()
        // b has left the playlist altogether, so there's nothing to leave out.
        assertEquals(setOf(song("a")), heard())
        stop(runner, result)

        val (runner2, result2) = start(keepersList)
        playing("c")
        stop(runner2, result2)
    }

    @Test fun whenEverySongHasBeenJudgedTheSessionSaysSo() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        host.heard.add("src", song("a"))
        host.heard.add("src", song("b"))
        host.heard.add("src", song("gone"))
        val (_, result) = start(null)
        assertEquals(
            "You've already kept or skipped every song in Source. Hold Listen and tap Start over to hear them again.",
            result.await(),
        )
        assertEquals(setOf(song("a"), song("b")), heard(), "a song that left the playlist is forgotten")

        // Start over.
        host.heard.clear("src")
        val (runner2, result2) = start(null)
        playing("a")
        stop(runner2, result2)
    }

    // ---------- Undo's list of the last few songs ----------

    private fun recent() = Session.ui.value.recent.map { it.track.uri to it.kept }

    private fun timeOf(name: String) = Session.ui.value.recent.first { it.track.uri == song(name) }.time

    @Test fun anEarlierSkipCanBeTakenBackWhileTheMusicStaysWhereItIs() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"), song("d"))
        val (runner, result) = start(keepersList)
        playing("a"); runner.send(Command.SkipNow)
        playing("b"); runner.send(Command.SkipNow)
        playing("c"); cleanUpDone()
        assertEquals(listOf(song("c"), song("d")), songs("src"))
        assertEquals(listOf(song("b") to false, song("a") to false), recent())

        val plays = spotify.calls.count { it.startsWith("play") }
        runner.send(Command.UndoOne(timeOf("a")))
        eventually("a to leave Undo's list") { recent() == listOf(song("b") to false) }
        // It leaves the list a moment before it's put back.
        eventually("a to be put back") { song("a") in songs("src") }
        cleanUpDone()
        // a is back in its old place, b is still out, and c never stopped playing.
        assertEquals(listOf(song("a"), song("c"), song("d")), songs("src"))
        assertEquals(listOf(song("a") to 0, song("c") to 1, song("d") to 2), savedPlaces("src"))
        assertEquals(listOf(song("b")), host.history.items.values.map { it.trackUri })
        assertEquals(song("c"), Session.ui.value.track?.uri)
        assertEquals(plays, spotify.calls.count { it.startsWith("play") })

        // A tap on Undo still takes back the last one, b, and plays it again.
        runner.send(Command.Undo)
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("a"), song("b"), song("c"), song("d")), songs("src"))
        assertEquals(emptyList(), recent())
        assertNull(Session.ui.value.undoLabel)
        stop(runner, result)
    }

    @Test fun takingBackTheLastOneFromTheListLeavesTheMusicAloneToo() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        spotify.playlists["keep"] = mutableListOf(song("x"))
        val (runner, result) = start(keepersList)
        playing("a"); runner.send(Command.SkipNow)
        playing("b"); runner.send(Command.Keep)
        playing("c"); cleanUpDone()
        assertEquals(listOf(song("x"), song("b")), songs("keep"))
        assertEquals(1, Session.ui.value.keptCount)

        runner.send(Command.UndoOne(timeOf("b")))
        eventually("b to leave Undo's list") { recent() == listOf(song("a") to false) }
        // As above, it leaves the list a moment before it's put back.
        eventually("b to be put back") { song("b") in songs("src") }
        cleanUpDone()
        assertEquals(listOf(song("x")), songs("keep"))
        assertEquals(listOf(song("b"), song("c")), songs("src"))
        assertEquals(0, Session.ui.value.keptCount)
        assertEquals(song("c"), Session.ui.value.track?.uri)
        // Nothing is left for a tap on Undo, but a is still in the list.
        assertNull(Session.ui.value.undoLabel)
        runner.send(Command.UndoOne(timeOf("a")))
        eventually("a to leave Undo's list") { recent().isEmpty() }
        eventually("a to be put back") { song("a") in songs("src") }
        cleanUpDone()
        assertEquals(listOf(song("a"), song("b"), song("c")), songs("src"))
        assertEquals(emptyList(), host.history.items.values.map { it.trackUri })
        assertEquals(emptySet(), heard())
        stop(runner, result)
    }

    @Test fun theListRemembersTheLastTenSongs() = runBlocking {
        spotify.playlists["src"] = "abcdefghijklm".map { song(it.toString()) }.toMutableList()
        val (runner, result) = start(null)
        for (name in "abcdefghijkl") {
            playing(name.toString()); runner.send(Command.SkipNow)
        }
        playing("m")
        assertEquals("lkjihgfedc".map { song(it.toString()) to false }, recent())
        // A tap meant for a song that has dropped off the list does nothing.
        runner.send(Command.UndoOne(0))
        cleanUpDone()
        assertEquals(10, recent().size)
        stop(runner, result)
    }

    // ---------- Spotify plays another copy, or another song ----------

    @Test fun anotherCopyWithADifferentTitleIsRecognizedStraightAway() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        spotify.swaps[song("b")] = Track("b2", song("b2"), "Song b - Remastered 2011", "Artist, Guest", 231_000)
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a"); runner.send(Command.SkipNow)
        playing("b")
        assertEquals(1, spotify.calls.count { it == "playTracks" }, "nothing had to be asked for again")
        // Clean-up works on the playlist's own copy.
        runner.send(Command.SkipNow); playing("c"); cleanUpDone()
        assertEquals(listOf(song("c")), songs("src"))
        // Undo goes back to it.
        runner.send(Command.Undo); playing("b"); cleanUpDone()
        assertEquals(listOf(song("b"), song("c")), songs("src"))
        stop(runner, result)
    }

    @Test fun aCopyThatLooksNothingAlikeIsAcceptedOnceSpotifyWasAskedForThatSong() = runBlocking {
        spotify.realProgress = true
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        spotify.swaps[song("b")] = Track("zz", song("zz"), "Other title", "Someone else", 90_000)
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a"); runner.send(Command.SkipNow)
        playing("b")
        assertEquals(2, spotify.calls.count { it == "playTracks" }, "asked for the song once more")
        runner.send(Command.SkipNow); playing("c"); cleanUpDone()
        assertEquals(listOf(song("c")), songs("src"))
        assertFalse(result.isCompleted)
        stop(runner, result)
    }

    @Test fun theFirstSongCanBeAnotherCopyToo() = runBlocking {
        spotify.realProgress = true
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        spotify.swaps[song("a")] = Track("zz", song("zz"), "Other title", "Someone else", 90_000)
        val (runner, result) = start(null)
        playing("a")
        stop(runner, result)
    }

    @Test fun aSongFromUpNextIsntMistakenForTheNextSong() = runBlocking {
        spotify.realProgress = true
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        spotify.upNext += Track("zz", song("zz"), "Other title", "Someone else", 90_000)
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a"); runner.send(Command.SkipNow)
        delay(1_500)
        assertTrue(Session.ui.value.starting, "the stranger isn't shown as song b")
        playing("b"); cleanUpDone()
        assertEquals(2, spotify.calls.count { it == "playTracks" })
        assertEquals(listOf(song("b"), song("c")), songs("src"), "only song a was taken out")
        stop(runner, result)
    }

    @Test fun aSongThatKeepsPlayingWhenSpotifyIgnoresARequestIsntAccepted() = runBlocking {
        spotify.realProgress = true
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        spotify.upNext += Track("zz", song("zz"), "Other title", "Someone else", 90_000)
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a")
        spotify.ignorePlays = 1
        runner.send(Command.SkipNow)
        eventually("the first request to be ignored") { spotify.calls.count { it == "playTracks" } == 2 }
        delay(4_000)
        assertTrue(Session.ui.value.starting, "the stranger isn't shown as song b")
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("b"), song("c")), songs("src"), "only song a was taken out")
        stop(runner, result)
    }

    // ---------- Spotify goes quiet ----------

    @Test fun whenSpotifyGoesQuietOnASkipTheNextSongIsStarted() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        val (runner, result) = start(Playlist.LikedSongs, listenMs = 2_000)
        playing("a")
        spotify.quietOnNext = 1
        // The timer runs out, and Spotify answers "Not found" and plays nothing.
        playing("b"); runner.send(Command.ChangeListen(600)); cleanUpDone()
        assertEquals(2, asked("playTracks"))
        assertEquals(1, asked("next"), "asking to skip again could skip a song nobody heard")
        assertEquals(listOf(song("b"), song("c")), songs("src"), "only song a was taken out")
        // Undo still works afterwards.
        runner.send(Command.Undo); playing("a"); cleanUpDone()
        assertEquals(listOf(song("a"), song("b"), song("c")), songs("src"))
        stop(runner, result)
    }

    @Test fun startingAgainIsTriedUntilSpotifyAnswers() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a")
        spotify.quietOnNext = 1
        spotify.failNext["playTracks"] = 2
        runner.send(Command.SkipNow)
        eventually("song b", timeoutMs = 30_000) { Session.ui.value.track?.uri == song("b") && !Session.ui.value.starting }
        cleanUpDone()
        assertEquals(4, asked("playTracks"), "the start, two that failed and one that worked")
        assertEquals(listOf(song("b"), song("c")), songs("src"), "only song a was taken out")
        stop(runner, result)
    }

    @Test fun whenSpotifyStaysQuietTheSessionEndsWithoutTouchingMoreSongs() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a")
        spotify.quietOnNext = 1
        spotify.failNext["playTracks"] = 1_000
        runner.send(Command.SkipNow)
        assertTrue(result.await().startsWith("Spotify didn't start playing."))
        assertTrue(asked("playTracks") <= 7, "${asked("playTracks")} requests")
        assertEquals(listOf(song("b"), song("c")), songs("src"), "only song a was taken out")
    }

    @Test fun whenSpotifyGoesQuietOnAJumpTheSameSongIsStarted() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        spotify.quietOnSeek = 1
        Session.update { SessionUi(running = true) }
        val runner = SkipRunner(host, SessionConfig(source, SortOrder.PLAYLIST, Playlist.LikedSongs), 600_000, 50)
        val result = async(main) { runner.run() }
        eventually("the song to start again", timeoutMs = 30_000) { asked("playTracks") == 2 && Session.ui.value.track != null && !Session.ui.value.starting }
        assertEquals(song("a"), Session.ui.value.track?.uri)
        assertEquals(listOf(song("a"), song("b")), songs("src"))
        stop(runner, result)
    }

    @Test fun whenSpotifyIsClosedInTheMiddleOfASongItStaysClosed() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (_, result) = start(Playlist.LikedSongs)
        playing("a")
        spotify.goQuiet()
        assertEquals("Spotify stopped playing, so VibeCheck stopped too.", withTimeout(30_000) { result.await() })
        assertEquals(1, asked("playTracks"))
        assertEquals(listOf(song("a"), song("b")), songs("src"))
    }

    @Test fun whenSpotifyGoesQuietDuringACallNothingIsStarted() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(null)
        playing("a")
        host.onACall = true
        spotify.quietOnNext = 1
        runner.send(Command.SkipNow)
        withTimeout(30_000) { result.await() }
        assertEquals(1, asked("playTracks"))
    }

    // ---------- Spotify says yes to a list of songs and plays nothing ----------

    private fun asked(way: String) = spotify.calls.count { it == way }

    @Test fun whenListsAreIgnoredSongsAreAskedForOneByOneOnTheirAlbums() = runBlocking {
        spotify.ignoresLists = true
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"), song("d"))
        spotify.playlists["keep"] = mutableListOf()
        val (runner, result) = start(keepersList)
        playing("a")
        assertEquals(1, asked("playTracks"))
        runner.send(Command.SkipNow)
        playing("b"); cleanUpDone()
        runner.send(Command.Keep)
        playing("c"); cleanUpDone()
        assertEquals(listOf(song("c"), song("d")), songs("src"))
        assertEquals(listOf(song("b")), songs("keep"))
        runner.send(Command.Undo)
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("b"), song("c"), song("d")), songs("src"))
        assertTrue(songs("keep").isEmpty())
        assertEquals(0, asked("next"), "next would play the rest of the album")
        assertEquals(1, asked("playTracks"), "a list isn't tried again")
        stop(runner, result)

        // The next session doesn't wait for a list to be ignored first.
        val (again, ended) = start(keepersList)
        playing("b")
        assertEquals(1, asked("playTracks"))
        stop(again, ended)
    }

    @Test fun aSongThatEndsOnItsAlbumIsFollowedByTheNextOneOfThePlaylist() = runBlocking {
        spotify.ignoresLists = true
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = startHandsOn(Playlist.LikedSongs)
        playing("a")
        spotify.songEnds()
        playing("b"); cleanUpDone()
        assertTrue(Session.ui.value.lastUndecided)
        assertEquals(listOf(song("a"), song("b")), songs("src"), "nothing was decided, so nothing was taken out")
        stop(runner, result)
    }

    @Test fun otherMusicDoesntCountAsTheEndOfASongOnItsAlbum() = runBlocking {
        spotify.ignoresLists = true
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a")
        val before = asked("playInAlbum")
        spotify.someoneElsePlays(song("zz"))
        eventually("a song to be asked for again", timeoutMs = 40_000) { asked("playInAlbum") > before }
        playing("a"); cleanUpDone()
        assertEquals(listOf(song("a"), song("b")), songs("src"))
        stop(runner, result)
    }

    @Test fun anotherCopyOnTheAlbumIsKnownAsTheSongOfThePlaylist() = runBlocking {
        spotify.ignoresLists = true
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        spotify.swaps[song("a")] = Track("zz", song("zz"), "Other title", "Someone else", 90_000)
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a"); runner.send(Command.SkipNow)
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("b")), songs("src"))
        stop(runner, result)
    }

    @Test fun whenAlbumsAreIgnoredAListIsTriedAgain() = runBlocking {
        byAlbumWorkedLast = true
        spotify.ignoresAlbums = true
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(null)
        playing("a"); runner.send(Command.SkipNow)
        playing("b")
        assertEquals(1, asked("next"), "the rest of the list is with Spotify")
        assertFalse(byAlbumWorkedLast)
        stop(runner, result)
    }

    @Test fun aSongWhoseAlbumCantBeLookedUpIsAskedForByItself() = runBlocking {
        byAlbumWorkedLast = true
        spotify.failNext["albumSpot"] = 1
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(null)
        playing("a")
        assertEquals(1, asked("playTracks")); assertEquals(0, asked("playInAlbum"))
        runner.send(Command.SkipNow)
        playing("b")
        assertEquals(1, asked("playInAlbum"))
        stop(runner, result)
    }

    // ---------- Phone calls and other interruptions ----------

    @Test fun anInterruptionPausesTheCountdownStraightAwayAndItCarriesOnAfterwards() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a")
        delay(1_500)
        spotify.isPlaying = false
        eventually("the countdown to pause", timeoutMs = 3_000) { Session.ui.value.paused }
        val left = Session.ui.value.secondsLeft
        delay(2_000)
        assertEquals(left, Session.ui.value.secondsLeft)
        spotify.isPlaying = true
        eventually("the countdown to carry on", timeoutMs = 3_000) { !Session.ui.value.paused }
        cleanUpDone()
        assertEquals(listOf(song("a"), song("b")), songs("src"), "nothing was skipped")
        stop(runner, result)
    }

    /** A call comes in, and Spotify stops for it. */
    private fun callStarts() { host.onACall = true; spotify.isPlaying = false }

    /** The call ends, and Spotify starts the music again by itself. */
    private suspend fun callEnds() { host.onACall = false; delay(500); spotify.isPlaying = true }

    @Test fun afterACallNothingPlaysOrIsSkippedUntilPlayIsPressed() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(Playlist.LikedSongs, listenMs = 6_000)
        playing("a")
        delay(1_500)
        callStarts()
        eventually("the countdown to pause", timeoutMs = 2_500) { Session.ui.value.paused }
        val left = Session.ui.value.secondsLeft
        delay(2_000)
        callEnds()
        eventually("Spotify to be paused again", timeoutMs = 3_000) { !spotify.isPlaying }
        delay(7_000) // longer than the song had left
        assertTrue(Session.ui.value.paused)
        assertEquals(left, Session.ui.value.secondsLeft)
        assertEquals("", Session.ui.value.status)
        assertEquals(listOf(song("a"), song("b")), songs("src"), "nothing was taken out")

        runner.send(Command.TogglePause)
        eventually("the song to carry on", timeoutMs = 2_000) { !Session.ui.value.paused && spotify.isPlaying }
        assertEquals("", Session.ui.value.status)
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("b")), songs("src"), "the countdown finished as usual")
        stop(runner, result)
    }

    @Test fun pressingPlayInSpotifyAWhileAfterACallCarriesOn() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(null)
        playing("a")
        callStarts()
        eventually("the countdown to pause", timeoutMs = 2_500) { Session.ui.value.paused }
        host.onACall = false
        delay(12_000)
        assertTrue(Session.ui.value.paused)
        spotify.isPlaying = true
        eventually("the countdown to carry on", timeoutMs = 3_000) { !Session.ui.value.paused }
        delay(2_000)
        assertTrue(spotify.isPlaying, "VibeCheck leaves the music on")
        assertEquals("", Session.ui.value.status)
        stop(runner, result)
    }

    @Test fun skippingDuringACallKeepsTheNextSongWaiting() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        val (runner, result) = start(null)
        playing("a")
        callStarts()
        eventually("the countdown to pause", timeoutMs = 2_500) { Session.ui.value.paused }
        runner.send(Command.SkipNow)
        playing("b")
        eventually("the next song to wait", timeoutMs = 2_500) { Session.ui.value.paused }
        callEnds()
        eventually("Spotify to be paused again", timeoutMs = 3_000) { !spotify.isPlaying }
        delay(1_000)
        assertTrue(Session.ui.value.paused)
        assertEquals(song("b"), Session.ui.value.track?.uri)
        // Once the call is over, skipping carries on like Play does.
        runner.send(Command.SkipNow)
        playing("c")
        delay(2_000)
        assertFalse(Session.ui.value.paused)
        assertTrue(spotify.isPlaying)
        stop(runner, result)
    }

    @Test fun aPauseFromBeforeACallIsLeftAsItWas() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(null)
        playing("a")
        runner.send(Command.TogglePause)
        eventually("the pause", timeoutMs = 2_000) { Session.ui.value.paused }
        host.onACall = true
        delay(2_000)
        host.onACall = false
        delay(1_500)
        assertTrue(Session.ui.value.paused)
        assertEquals("", Session.ui.value.status)
        stop(runner, result)
    }

    @Test fun pauseWorksWhenACallHasAlreadyPausedSpotify() = runBlocking {
        host.hearsSpotify = false // so only the button can notice
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(null)
        playing("a")
        spotify.isPlaying = false
        assertFalse(Session.ui.value.paused)
        runner.send(Command.TogglePause)
        eventually("the countdown to pause", timeoutMs = 2_000) { Session.ui.value.paused }
        assertEquals("", Session.ui.value.status, "no error is shown")
        // And Play works afterwards.
        runner.send(Command.TogglePause)
        eventually("the song to carry on", timeoutMs = 2_000) { !Session.ui.value.paused && spotify.isPlaying }
        assertEquals("", Session.ui.value.status)
        stop(runner, result)
    }

    @Test fun pausingAndPlayingWithoutACallStillWork() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(null)
        playing("a")
        runner.send(Command.TogglePause)
        eventually("the pause", timeoutMs = 2_000) { Session.ui.value.paused && !spotify.isPlaying }
        delay(2_500)
        assertTrue(Session.ui.value.paused)
        runner.send(Command.TogglePause)
        eventually("the song to carry on", timeoutMs = 2_000) { !Session.ui.value.paused && spotify.isPlaying }
        delay(2_500)
        assertFalse(Session.ui.value.paused)
        assertEquals(1, spotify.calls.count { it == "pause" })
        assertEquals(1, spotify.calls.count { it == "resume" })
        stop(runner, result)
    }

    @Test fun aSilentPhoneOnlyGetsAFewExtraChecks() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(null)
        playing("a")
        delay(1_500)
        val before = spotify.playbackChecks
        host.hearsSpotify = false // Spotify still says it's playing
        delay(7_000)
        val checks = spotify.playbackChecks - before
        assertTrue(checks in 3..4, "Spotify was checked $checks times")
        assertFalse(Session.ui.value.paused)
        stop(runner, result)
    }

    // ---------- Timing ----------

    @Test fun aSongIsSkippedWhenItsTimeRunsOut() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(Playlist.LikedSongs, listenMs = 2_000)
        playing("a")
        playing("b")
        cleanUpDone()
        assertEquals(listOf(song("b")), songs("src"), "the song that timed out was taken out")
        runner.send(Command.Keep)
        assertEquals("That's every song. You kept 1.", result.await())
    }

    @Test fun aFailedPlayRequestIsTriedAgain() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        val (runner, result) = start(null)
        playing("a"); runner.send(Command.SkipNow)
        playing("b")
        spotify.failNext["playTracks"] = 1
        runner.send(Command.Undo)
        // The first try fails. The session carries on and asks again by itself.
        eventually("the song to play again", timeoutMs = 30_000) {
            Session.ui.value.track?.uri == song("a") && !Session.ui.value.starting && spotify.calls.count { it == "playTracks" } >= 3
        }
        assertFalse(result.isCompleted, "the session is still running")
        stop(runner, result)
    }

    @Test fun aSongPlayingIsCheckedOnRarelyButItsEndIsCaughtQuickly() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        val (runner, result) = start(null)
        playing("a"); runner.send(Command.Keep)
        delay(1_000)
        val checksBefore = spotify.playbackChecks
        delay(10_500)
        val checks = spotify.playbackChecks - checksBefore
        assertTrue(checks in 1..3, "Spotify was checked $checks times in 10 seconds")

        // Two seconds from the end: the next check comes just after the end, not ten seconds later.
        spotify.progressMs = 198_000
        val seen = spotify.playbackChecks
        eventually("the next check") { spotify.playbackChecks > seen }
        delay(2_000)
        spotify.songEnds()
        val ended = System.currentTimeMillis()
        eventually("the next song to show", timeoutMs = 8_000) { Session.ui.value.track?.uri == song("b") }
        assertTrue(System.currentTimeMillis() - ended < 5_000, "took ${System.currentTimeMillis() - ended} ms")
        // The song's artists go to Stats, for its genres.
        assertEquals(listOf("artist-a"), host.stats.lastArtistIds)
        stop(runner, result)
    }

    // ---------- Hands-on mode ----------

    private fun CoroutineScope.startHandsOn(keepers: Playlist?, listenMs: Long = 2_000): Pair<SkipRunner, Deferred<String>> {
        Session.update { SessionUi(running = true, handsOn = true) }
        val runner = SkipRunner(host, SessionConfig(source, SortOrder.PLAYLIST, keepers), listenMs, 0, handsOn = true)
        Session.runner = runner
        return runner to async(main) { runner.run() }
    }

    @Test fun handsOnNothingIsSkippedUntilYouDoIt() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = startHandsOn(Playlist.LikedSongs)
        playing("a")
        delay(4_000) // twice the listening time
        val ui = Session.ui.value
        assertEquals(song("a"), ui.track?.uri)
        assertEquals(null, ui.secondsLeft, "there's no countdown")
        assertEquals(200, ui.songLength)
        assertTrue((ui.songSeconds ?: -1) in 5..12, "the bar says ${ui.songSeconds} s")
        assertEquals(0, host.nudges)
        runner.send(Command.SkipNow)
        playing("b")
        cleanUpDone()
        assertEquals(listOf(song("b")), songs("src"), "a skip by hand still cleans up")
        stop(runner, result)
    }

    @Test fun handsOnASongThatEndsIsLeftUndecided() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = startHandsOn(Playlist.LikedSongs)
        playing("a")
        spotify.songEnds()
        playing("b")
        assertTrue(Session.ui.value.lastUndecided)
        assertEquals(null, Session.ui.value.undoLabel)
        cleanUpDone()
        assertEquals(listOf(song("a"), song("b")), songs("src"), "it stays in the playlist, even with clean-up on")
        assertTrue(host.history.items.isEmpty(), "it isn't in History")
        // The last song ends too. Spotify stops, and so does the session.
        spotify.songEnds()
        assertEquals("That's every song. You kept 0.", result.await())
        assertEquals(listOf(song("a"), song("b")), songs("src"))
        assertTrue(runBlocking { host.heard.load("src") }.isEmpty(), "both play again next time")
        runner.send(Command.Stop)
        Unit
    }

    @Test fun handsOnTheNextBatchFollowsSongsThatEnded() = runBlocking {
        val names = (1..52).map { "s$it" }
        spotify.playlists["src"] = names.map { song(it) }.toMutableList()
        val (runner, result) = startHandsOn(null)
        playing("s1")
        spotify.songEnds()
        playing("s2")
        // On to the last song of the first batch.
        for (i in 2..49) { runner.send(Command.SkipNow); playing("s${i + 1}") }
        // It ends, and Spotify goes back to the first song and stops there. That one was never decided.
        spotify.batchEndsAtFirstSong()
        playing("s51")
        stop(runner, result)
    }

    @Test fun handsOnJumpingMovesTheBarAndCanWaitForPlay() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = startHandsOn(null)
        playing("a")
        runner.send(Command.TogglePause)
        eventually("the pause") { Session.ui.value.paused }
        runner.send(Command.JumpTo(position = 2, seconds = 50)) // not the song playing
        runner.send(Command.JumpTo(position = 1, seconds = 120))
        eventually("the bar to move") { Session.ui.value.songSeconds == 120 }
        assertEquals(1, spotify.calls.count { it == "seek" })
        delay(2_000)
        assertEquals(120, Session.ui.value.songSeconds, "it stands still while paused")
        runner.send(Command.TogglePause)
        eventually("the bar to move on", timeoutMs = 4_000) { (Session.ui.value.songSeconds ?: 0) in 121..125 }
        stop(runner, result)
    }

    @Test fun turningHandsOnOffStartsAFreshCountdown() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = startHandsOn(null, listenMs = 3_000)
        playing("a")
        delay(4_000)
        runner.send(Command.HandsOn(false))
        eventually("the countdown") { Session.ui.value.secondsLeft == 3 }
        assertEquals(null, Session.ui.value.songSeconds)
        playing("b")
        runner.send(Command.HandsOn(true))
        eventually("the countdown to go") { Session.ui.value.secondsLeft == null && Session.ui.value.songSeconds != null }
        delay(4_000)
        assertEquals(song("b"), Session.ui.value.track?.uri)
        stop(runner, result)
    }

    // ---------- Playing one song to its end ----------

    @Test fun aSongPlayedToItsEndIsNotSkippedAndStaysUndecided() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(Playlist.LikedSongs, listenMs = 4_000)
        playing("a")
        runner.send(Command.PlayToEnd(true))
        eventually("the countdown to go") { Session.ui.value.toEnd }
        delay(6_000) // longer than the listening time
        val ui = Session.ui.value
        assertEquals(song("a"), ui.track?.uri, "it wasn't skipped")
        assertEquals(null, ui.secondsLeft)
        assertEquals(200, ui.songLength)
        assertTrue((ui.songSeconds ?: -1) in 6..14, "${ui.songSeconds} s in")
        assertEquals(0, host.nudges)
        spotify.songEnds()
        playing("b")
        assertTrue(Session.ui.value.lastUndecided)
        assertEquals(null, Session.ui.value.undoLabel)
        assertTrue(!Session.ui.value.toEnd, "only that one song")
        assertTrue(song("a") in songs("src"), "it stays in the playlist, even with clean-up on")
        eventually("the next song's countdown") { Session.ui.value.secondsLeft != null }
        // The next one is skipped as usual, and it was the last.
        assertEquals("That's every song. You kept 0.", result.await())
        assertEquals(listOf(song("a")), songs("src"))
        assertTrue(!runner.send(Command.Stop))
    }

    @Test fun theCountdownCanComeBackAlsoWhilePaused() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(null, listenMs = 4_000)
        playing("a")
        runner.send(Command.PlayToEnd(true))
        delay(5_000)
        runner.send(Command.AddTime(30)) // there's no countdown to add to
        runner.send(Command.TogglePause)
        eventually("the pause") { Session.ui.value.paused }
        assertTrue(Session.ui.value.toEnd)
        runner.send(Command.PlayToEnd(false))
        eventually("a fresh countdown") { Session.ui.value.secondsLeft == 4 }
        assertEquals(null, Session.ui.value.songSeconds)
        runner.send(Command.TogglePause)
        playing("b")
        stop(runner, result)
    }

    @Test fun aSongPlayedToItsEndCanStillBeKept() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(null, listenMs = 60_000)
        playing("a")
        runner.send(Command.PlayToEnd(true))
        eventually("the countdown to go") { Session.ui.value.toEnd }
        runner.send(Command.Keep)
        playing("b")
        assertEquals(listOf(song("a") to true), recent())
        assertEquals(1, Session.ui.value.keptCount)
        eventually("the next song's countdown") { Session.ui.value.secondsLeft != null && !Session.ui.value.toEnd }
        stop(runner, result)
    }

    @Test fun theLongButtonAddsTimeOrPlaysToTheEnd() {
        val counting = SessionUi(running = true, track = spotify.track(song("a")), secondsLeft = 12)
        val toEnd = counting.copy(secondsLeft = null, toEnd = true)
        assertEquals(Command.AddTime(45), longTimeCommand(45, counting))
        assertEquals(null, longTimeCommand(0, counting), "the button is off")
        assertEquals(Command.PlayToEnd(true), longTimeCommand(PLAY_TO_END, counting))
        assertEquals(Command.PlayToEnd(false), longTimeCommand(PLAY_TO_END, toEnd))
        assertEquals(null, longTimeCommand(PLAY_TO_END, counting.copy(secondsLeft = null)), "the song hasn't started yet")
    }

    // ---------- New music: songs that aren't in a playlist ----------

    private fun CoroutineScope.startNewMusic(vararg names: String, keepers: Playlist = keepersList): Pair<SkipRunner, Deferred<String>> {
        Session.update { SessionUi(running = true) }
        val songs = names.mapIndexed { i, name -> PlaylistEntry(spotify.track(song(name)), i, "", "", "") }
        val runner = SkipRunner(host, SessionConfig(NEW_MUSIC.copy(trackCount = songs.size), SortOrder.PLAYLIST, keepers, songs = songs), 600_000, 0)
        Session.runner = runner
        return runner to async(main) { runner.run() }
    }

    private fun heard(id: String) = runBlocking { host.heard.load(id) }

    @Test fun newMusicAddsKeepsAndSkipsWithoutTouchingAPlaylist() = runBlocking {
        spotify.playlists["keep"] = mutableListOf(song("old"))
        // Heard before, and not among the songs of this session. It has to stay remembered.
        host.heard.add(NEW_MUSIC.id, song("earlier"))
        val (runner, result) = startNewMusic("a", "b", "c")
        playing("a"); runner.send(Command.SkipNow)
        playing("b"); runner.send(Command.Keep)
        playing("c"); cleanUpDone()
        assertEquals(listOf(song("old"), song("b")), songs("keep"))
        assertEquals(setOf(song("earlier"), song("a"), song("b")), heard(NEW_MUSIC.id))
        assertEquals(0, spotify.calls.count { it == "removeFromPlaylist" })
        assertTrue(host.history.items.values.none { it.removed })

        runner.send(Command.Undo)
        playing("b"); cleanUpDone()
        assertEquals(listOf(song("old")), songs("keep"), "Undo takes the kept song back out")
        assertEquals(setOf(song("earlier"), song("a")), heard(NEW_MUSIC.id))
        stop(runner, result)
    }

    @Test fun aNewSongThatCouldNotBeAddedStaysOnThePage() = runBlocking {
        spotify.playlists["keep"] = mutableListOf()
        spotify.locked += "keep"
        val (runner, result) = startNewMusic("a", "b")
        playing("a"); runner.send(Command.Keep)
        playing("b"); cleanUpDone()
        assertTrue(heard(NEW_MUSIC.id).isEmpty())
        stop(runner, result)
    }

    @Test fun newMusicSaysWhenNothingIsLeft() = runBlocking {
        host.heard.add(NEW_MUSIC.id, song("a"))
        val (_, result) = startNewMusic("a")
        assertEquals("There's no new music left to go through.", result.await())
    }

    // ---------- The summary at the end ----------

    /** Heard, kept, skipped, undecided, unfinished and still to hear. */
    private fun SkipRunner.counts() = summary()!!.run { listOf(heard, kept, skipped, undecided, unfinished, stillToHear) }

    @Test fun theSummaryCountsWhatHappenedToEachSong() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"), song("d"), song("e"))
        val (runner, result) = start(Playlist.LikedSongs)
        assertNull(runner.summary(), "nothing has played yet")
        playing("a"); runner.send(Command.Keep)
        playing("b"); runner.send(Command.SkipNow)
        playing("c"); runner.send(Command.SkipNow)
        playing("d"); cleanUpDone()
        stop(runner, result)
        assertEquals(listOf(4, 1, 2, 1, 0, 2), runner.counts(), "d was playing at Stop, and e never played")
        val summary = runner.summary()!!
        assertEquals("Source", summary.playlistName)
        assertTrue(summary.cleanUp)
        assertEquals(host.stats.turns.sumOf { it.playedMs ?: 0L }, summary.listenedMs)
        assertFalse(runner.playedEverySong)
    }

    @Test fun choicesTakenBackArentInTheSummary() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"), song("d"))
        val (runner, result) = start(null)
        playing("a"); runner.send(Command.SkipNow)
        playing("b"); runner.send(Command.Keep)
        playing("c"); cleanUpDone()
        runner.send(Command.UndoOne(timeOf("a")))
        eventually("the skip to be taken back") { runner.counts() == listOf(3, 1, 0, 2, 0, 3) }
        runner.send(Command.Undo)
        playing("b"); cleanUpDone()
        // Heard again and kept again, it still counts once.
        runner.send(Command.Keep)
        playing("c"); cleanUpDone()
        stop(runner, result)
        assertEquals(listOf(3, 1, 0, 2, 0, 3), runner.counts())
        assertFalse(runner.summary()!!.cleanUp)
    }

    @Test fun changesMadeInHistoryAreInTheSummary() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a"); runner.send(Command.SkipNow)
        playing("b"); runner.send(Command.SkipNow)
        playing("c"); cleanUpDone()
        assertEquals(listOf(3, 0, 2, 1, 0, 1), runner.counts())
        // Kept after all.
        runner.send(Command.HistoryKept(timeOf("a"), kept = true, addedTo = listOf(Playlist.LIKED_SONGS_ID)))
        // Put back in the playlist, so it hasn't been removed and plays again next time.
        assertTrue(Session.putBack(host.history.items.getValue(timeOf("b"))))
        eventually("both to be counted") { runner.counts() == listOf(3, 1, 0, 2, 0, 2) }
        stop(runner, result)
    }

    @Test fun aSongSpotifyWouldntRemoveIsntCountedAsRemoved() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"), song("c"))
        val (runner, result) = start(Playlist.LikedSongs)
        playing("a")
        spotify.locked += "src"
        runner.send(Command.SkipNow)
        playing("b"); cleanUpDone()
        spotify.locked -= "src"
        runner.send(Command.SkipNow)
        playing("c"); cleanUpDone()
        stop(runner, result)
        assertEquals(listOf(3, 0, 1, 1, 1, 1), runner.counts())
        assertEquals(listOf(song("a"), song("c")), songs("src"))
    }

    @Test fun theLastSongEndsWithASummaryToo() = runBlocking {
        spotify.playlists["src"] = mutableListOf(song("a"), song("b"))
        val (runner, result) = start(null)
        playing("a"); runner.send(Command.Keep)
        playing("b"); runner.send(Command.SkipNow)
        assertEquals("That's every song. You kept 1.", result.await())
        assertTrue(runner.playedEverySong)
        assertEquals(listOf(2, 1, 1, 0, 0, 0), runner.counts())
    }
}
