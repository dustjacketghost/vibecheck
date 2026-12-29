package app.vibecheck.session

import android.content.Context
import app.vibecheck.data.Prefs
import app.vibecheck.data.SavedPlaylists
import app.vibecheck.spotify.Playlist

/** What pressing Listen leads to: a session ready to start, or the reason there can't be one yet. */
sealed interface ListenPlan {
    class Ready(val config: SessionConfig) : ListenPlan
    class NotYet(val problem: ListenProblem) : ListenPlan
}

/** Why Listen can't start. [message] is for the phone, and [carMessage] for the car's screen. */
enum class ListenProblem(val message: String, val carMessage: String) {
    NOT_CONNECTED(
        "Connect Spotify first.",
        "Connect Spotify in VibeCheck on your phone first.",
    ),
    NO_PLAYLISTS(
        "Your playlists haven't loaded yet.",
        "Open VibeCheck on your phone first, so it can load your playlists.",
    ),
    NO_PLAYLIST_PICKED(
        "Pick a playlist in Settings first.",
        "Pick a playlist in VibeCheck's settings on your phone first.",
    ),
    NO_KEEPERS_PICKED(
        "Pick where kept songs go in Settings first.",
        "Pick where kept songs go in VibeCheck's settings on your phone first.",
    ),
    KEEPERS_IS_PLAYLIST(
        "Kept songs can't move to the playlist you're listening to. Pick another place for them in Settings.",
        "Kept songs can't move to the playlist you're listening to. Pick another place for them on your phone.",
    ),
}

/** True if songs can be added to and taken out of this playlist by [userId]. */
fun Playlist.canBeEditedBy(userId: String?) = ownerId == userId || collaborative

/** The place for kept songs saved under [id], if it still exists. */
fun List<Playlist>.keepersNamed(id: String?): Playlist? = when (id) {
    null -> null
    Playlist.LIKED_SONGS_ID -> Playlist.LikedSongs
    else -> firstOrNull { it.id == id }
}

/** The playlist Listen plays, saved under [id]: one of these, or Liked Songs. Null if it's gone. */
fun List<Playlist>.listenNamed(id: String?): Playlist? =
    if (id == Playlist.LIKED_SONGS_ID) Playlist.LikedSongs else firstOrNull { it.id == id }

/**
 * Works out what Listen starts from the settings. The app and the car both use this, so Listen
 * does the same thing in both. Clean-up only applies to playlists you can edit. Liked Songs has a
 * switch of its own, [unlikeSkipped], so picking it never starts unliking songs by surprise.
 */
fun planListen(
    playlists: List<Playlist>,
    userId: String?,
    playlistId: String?,
    cleanUp: Boolean,
    keepersId: String?,
    sort: SortOrder,
    reloadSongs: Boolean = false,
    unlikeSkipped: Boolean = false,
): ListenPlan {
    val playlist = playlists.listenNamed(playlistId)
        ?: return ListenPlan.NotYet(ListenProblem.NO_PLAYLIST_PICKED)
    if (playlist.isLikedSongs) {
        return ListenPlan.Ready(SessionConfig(playlist, sort, keepers = null, reloadSongs, unlikeSkipped = unlikeSkipped))
    }
    if (!cleanUp || !playlist.canBeEditedBy(userId)) {
        return ListenPlan.Ready(SessionConfig(playlist, sort, keepers = null, reloadSongs))
    }
    val keepers = playlists.keepersNamed(keepersId)
        ?: return ListenPlan.NotYet(ListenProblem.NO_KEEPERS_PICKED)
    // A kept song is added there and then taken out of the playlist being played, which would
    // remove the copy just added too.
    if (keepers.id == playlist.id) return ListenPlan.NotYet(ListenProblem.KEEPERS_IS_PLAYLIST)
    return ListenPlan.Ready(SessionConfig(playlist, sort, keepers, reloadSongs))
}

/** What Listen starts when the app's screen isn't open: worked out from what's saved on the phone. */
fun planListenFromSaved(context: Context): ListenPlan {
    val prefs = Prefs(context)
    if (prefs.clientId == null || !prefs.isLoggedIn) return ListenPlan.NotYet(ListenProblem.NOT_CONNECTED)
    val saved = SavedPlaylists(context).load() ?: return ListenPlan.NotYet(ListenProblem.NO_PLAYLISTS)
    return planListen(
        playlists = saved.playlists,
        userId = saved.userId,
        playlistId = prefs.defaultPlaylistId,
        cleanUp = prefs.cleanUp,
        keepersId = prefs.keepersId,
        sort = SortOrder.fromName(prefs.sortOrder),
        unlikeSkipped = prefs.unlikeSkipped,
    )
}
