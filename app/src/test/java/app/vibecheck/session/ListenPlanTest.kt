package app.vibecheck.session

import app.vibecheck.spotify.Playlist
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** What Listen starts, from the app or the car. */
class ListenPlanTest {
    private val mine = Playlist("mine", "spotify:playlist:mine", "Mine", ownerId = "me")
    private val keepers = Playlist("keepers", "spotify:playlist:keepers", "Keepers", ownerId = "me")
    private val theirs = Playlist("theirs", "spotify:playlist:theirs", "Theirs", ownerId = "them")
    private val shared = theirs.copy(id = "shared", collaborative = true)
    private val all = listOf(mine, keepers, theirs, shared)

    private fun plan(playlistId: String?, cleanUp: Boolean = true, keepersId: String? = "keepers") =
        planListen(all, "me", playlistId, cleanUp, keepersId, SortOrder.ARTIST)

    private fun ready(plan: ListenPlan) = assertIs<ListenPlan.Ready>(plan).config
    private fun problem(plan: ListenPlan) = assertIs<ListenPlan.NotYet>(plan).problem

    @Test fun playsThePickedPlaylistInThePickedOrder() {
        val config = ready(plan("mine"))
        assertEquals(mine, config.playlist)
        assertEquals(SortOrder.ARTIST, config.sort)
        assertEquals(keepers, config.keepers)
    }

    @Test fun cleanUpStaysOffUnlessItsTurnedOn() {
        assertNull(ready(plan("mine", cleanUp = false)).keepers)
        assertNull(ready(plan("mine", cleanUp = false, keepersId = null)).keepers)
    }

    @Test fun cleanUpOnlyAppliesToPlaylistsYouCanEdit() {
        assertNull(ready(plan("theirs")).keepers)
        assertEquals(keepers, ready(plan("shared")).keepers)
    }

    @Test fun keptSongsCanGoToLikedSongs() {
        assertEquals(Playlist.LikedSongs, ready(plan("mine", keepersId = Playlist.LIKED_SONGS_ID)).keepers)
    }

    @Test fun likedSongsHasItsOwnSwitch() {
        // Clean-up is on, and kept songs even go to Liked Songs. Neither says anything about listening to it.
        val config = ready(plan(Playlist.LIKED_SONGS_ID, cleanUp = true, keepersId = Playlist.LIKED_SONGS_ID))
        assertEquals(Playlist.LikedSongs, config.playlist)
        assertNull(config.keepers)
        assertEquals(false, config.unlikeSkipped)
        val on = planListen(all, "me", Playlist.LIKED_SONGS_ID, cleanUp = false, keepersId = null, SortOrder.ARTIST, unlikeSkipped = true)
        assertEquals(true, ready(on).unlikeSkipped)
        // The switch is only about Liked Songs.
        assertEquals(false, ready(planListen(all, "me", "mine", cleanUp = false, keepersId = null, SortOrder.ARTIST, unlikeSkipped = true)).unlikeSkipped)
    }

    @Test fun saysWhyItCantStart() {
        assertEquals(ListenProblem.NO_PLAYLIST_PICKED, problem(plan(null)))
        assertEquals(ListenProblem.NO_PLAYLIST_PICKED, problem(plan("deleted")))
        assertEquals(ListenProblem.NO_KEEPERS_PICKED, problem(plan("mine", keepersId = null)))
        assertEquals(ListenProblem.NO_KEEPERS_PICKED, problem(plan("mine", keepersId = "deleted")))
        assertEquals(ListenProblem.KEEPERS_IS_PLAYLIST, problem(plan("mine", keepersId = "mine")))
    }
}
