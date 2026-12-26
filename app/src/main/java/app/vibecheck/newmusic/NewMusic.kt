package app.vibecheck.newmusic

import android.content.Context
import app.vibecheck.data.DebugLog
import app.vibecheck.data.ListenBrainz
import app.vibecheck.data.MusicBrainz
import app.vibecheck.data.Prefs
import app.vibecheck.spotify.Artist
import app.vibecheck.spotify.NotLoggedInException
import app.vibecheck.spotify.SCOPE_REFUSED
import app.vibecheck.spotify.SpotifyClient
import app.vibecheck.spotify.SpotifyException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

/**
 * New music from the artists you follow: what was found, and the checking itself. It belongs to
 * the app rather than to a page, so a check carries on when you go somewhere else, and
 * [app.vibecheck.background.BackgroundChecks] can run one while VibeCheck is closed. Call it from
 * the main thread.
 */
object NewMusic {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var checking: Job? = null
    private var store: NewMusicStore? = null

    private val found = MutableStateFlow(NewMusicState())
    val state: StateFlow<NewMusicState> = found

    private val doing = MutableStateFlow<String?>(null)
    /** What the check going on now is doing. Null when there's none. */
    val progress: StateFlow<String?> = doing

    private val wrong = MutableStateFlow<String?>(null)
    /** Why the last check stopped early, if it did. */
    val problem: StateFlow<String?> = wrong

    /**
     * Artists followed or unfollowed in VibeCheck since the check going on now began. The check works
     * from an older list, so these are put on top of whatever it finds. By artist id.
     */
    private val changedMeanwhile = LinkedHashMap<String, Pair<Artist, Boolean>>()

    private fun NewMusicState.withChanges() =
        changedMeanwhile.values.fold(this) { state, (artist, follow) -> state.withFollow(artist, follow) }

    private suspend fun open(context: Context): NewMusicStore = store ?: run {
        val opened = NewMusicStore(File(context.applicationContext.filesDir, "new-music.json"))
        val saved = withContext(Dispatchers.IO) { opened.load() }
        // Someone else may have opened it meanwhile.
        store ?: opened.also {
            store = it
            found.value = saved
        }
    }

    /** Shows what was found before, without checking for more. */
    fun showSaved(context: Context) {
        scope.launch { open(context) }
    }

    /**
     * Checks for new releases, unless a check is going on or the last one was a short while ago.
     * With [now], it checks whatever the time. Returns the check, to wait for.
     */
    fun check(context: Context, now: Boolean = false): Job? {
        checking?.takeIf { it.isActive }?.let { return it }
        val prefs = Prefs(context)
        if (!prefs.isLoggedIn || !prefs.canSeeFollowed) return null
        val client = SpotifyClient.get(context)
        return scope.launch {
            val store = open(context)
            if (!now && System.currentTimeMillis() - found.value.checkedAt < CHECK_EVERY_MS) return@launch
            doing.value = "Checking for new music…"
            wrong.value = null
            changedMeanwhile.clear()
            try {
                val finder = NewMusicFinder(RealSources(client), found.value) { state, save ->
                    val latest = state.withChanges()
                    found.value = latest
                    if (save) withContext(Dispatchers.IO) { store.save(latest) }
                }
                finder.run(refresh = now) { doing.value = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: NotLoggedInException) {
                wrong.value = e.message
            } catch (e: Exception) {
                DebugLog.e("New music: the check stopped", e)
                if (e is SpotifyException && e.reason == SCOPE_REFUSED) prefs.canSeeFollowed = false
                wrong.value = e.message ?: "Couldn't check for new music."
            } finally {
                doing.value = null
            }
        }.also { checking = it }
    }

    /**
     * The check while VibeCheck is closed. Spotify only answers so many questions a day, so with many
     * artists it takes a few days to get around to all of them, and this keeps that going.
     */
    suspend fun checkInBackground(context: Context) {
        withContext(Dispatchers.Main.immediate) { check(context) }?.join()
    }

    /** Call after following [artist] in Spotify, or unfollowing them, so the list here is right without loading it again. */
    suspend fun noteFollow(context: Context, artist: Artist, follow: Boolean) {
        withContext(Dispatchers.Main.immediate) {
            val store = open(context)
            // A check going on now saves this along with what it finds.
            val saveHere = checking?.isActive != true
            if (!saveHere) changedMeanwhile[artist.id] = artist to follow
            val latest = found.value.withFollow(artist, follow)
            found.value = latest
            if (saveHere) withContext(Dispatchers.IO) { store.save(latest) }
        }
    }

    /** Forgets everything, for logging out. */
    fun clear(context: Context) {
        checking?.cancel()
        changedMeanwhile.clear()
        found.value = NewMusicState()
        wrong.value = null
        scope.launch {
            checking?.join()
            val store = open(context)
            withContext(Dispatchers.IO) { store.clear() }
            found.value = NewMusicState()
        }
    }

    /** A little less than the time between the background checks, so one that comes early still counts. */
    private const val CHECK_EVERY_MS = 5 * 3_600_000L
}

private class RealSources(private val spotify: SpotifyClient) : NewMusicSources {
    override suspend fun followedArtists() = spotify.followedArtists()
    override suspend fun artistReleases(artistId: String, groups: String) = spotify.artistReleases(artistId, groups)
    override suspend fun release(id: String) = spotify.release(id)
    override suspend fun musicBrainzIds(spotifyIds: List<String>) = MusicBrainz.artistIds(spotifyIds)
    override suspend fun listedReleases(until: LocalDate, days: Int) = ListenBrainz.releases(until, days)
}
