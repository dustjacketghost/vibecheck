package app.vibecheck

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.vibecheck.data.DebugLog
import app.vibecheck.data.Prefs
import app.vibecheck.newmusic.NewMusic
import app.vibecheck.spotify.Artist
import app.vibecheck.spotify.SCOPE_REFUSED
import app.vibecheck.spotify.SpotifyAuth
import app.vibecheck.spotify.SpotifyClient
import app.vibecheck.spotify.SpotifyException
import app.vibecheck.spotify.TRACK_URI
import app.vibecheck.spotify.Track
import app.vibecheck.spotify.pairArtists
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Following or unfollowing an artist. */
class FollowChange(val artist: Artist, val follow: Boolean)

/**
 * The Follow buttons on the song card and in Stats. Which artists you follow already is
 * [NewMusic]'s list, so a song coming up costs no extra request to Spotify.
 */
class Follows internal constructor(
    private val app: Application,
    private val scope: CoroutineScope,
    private val prefs: Prefs,
    private val client: SpotifyClient,
    private val say: (String) -> Unit,
) {
    /** The ids of artists being followed or unfollowed right now. */
    var busy by mutableStateOf<Set<String>>(emptySet())
        private set

    /** What was tapped before Spotify gave its OK for following. While it's set, VibeCheck asks for that. */
    var needsOk by mutableStateOf<FollowChange?>(null)
        private set

    /** What to do once you're back from Spotify's page. */
    private var afterOk: FollowChange? = null

    /** The artists of songs that had to be looked up, by the song's address. */
    private val lookedUp = mutableStateMapOf<String, List<Artist>>()

    /** Who the song is by. Null if that has to be looked up first, with [lookUp]. */
    fun artistsOf(track: Track): List<Artist>? = pairArtists(track.artists, track.artistIds) ?: lookedUp[track.uri]

    /** The same, for a song that Stats only knows the address of. */
    fun artistsOf(trackUri: String): List<Artist>? = lookedUp[trackUri]

    /** Asks Spotify who a song is by. */
    fun lookUp(trackUri: String, onFound: (List<Artist>) -> Unit) {
        scope.launch {
            try {
                val artists = client.songArtists(trackUri.removePrefix(TRACK_URI))
                lookedUp[trackUri] = artists
                onFound(artists)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e("Couldn't look up a song's artists", e)
                say("Couldn't look up the artist: ${e.message}")
            }
        }
    }

    /** Follows [artist] in Spotify, or stops following them. */
    fun change(artist: Artist, follow: Boolean) {
        if (artist.id in busy) return
        if (!prefs.canSeeFollowed) {
            needsOk = FollowChange(artist, follow)
            return
        }
        busy = busy + artist.id
        scope.launch {
            try {
                // Following an artist is the same request as saving a song, with the artist's address.
                val uri = ARTIST_URI + artist.id
                if (follow) client.saveToLibrary(uri) else client.removeFromLibrary(uri)
                NewMusic.noteFollow(app, artist, follow)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e("Couldn't ${if (follow) "follow" else "unfollow"} an artist", e)
                if (e is SpotifyException && e.reason == SCOPE_REFUSED) {
                    needsOk = FollowChange(artist, follow)
                } else {
                    say("Couldn't ${if (follow) "follow" else "unfollow"} ${artist.name}: ${e.message}")
                }
            } finally {
                busy = busy - artist.id
            }
        }
    }

    /** Opens Spotify's page to give the OK. */
    fun askSpotify(context: Context) {
        afterOk = needsOk
        needsOk = null
        SpotifyAuth.startLogin(context)
    }

    fun dontAsk() {
        needsOk = null
    }

    /** Back from Spotify's page. Does what was tapped before, if Spotify said yes. */
    internal fun backFromSpotify(connected: Boolean) {
        val change = afterOk ?: return
        afterOk = null
        when {
            !connected -> Unit // The reason is already on the screen.
            prefs.canSeeFollowed -> change(change.artist, change.follow)
            else -> say("Spotify didn't give VibeCheck permission to follow artists.")
        }
    }

    private companion object {
        const val ARTIST_URI = "spotify:artist:"
    }
}
