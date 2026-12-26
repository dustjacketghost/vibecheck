package app.vibecheck.data

import app.vibecheck.Http
import app.vibecheck.newmusic.ListedRelease
import app.vibecheck.spotify.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/**
 * MusicBrainz's list of recent releases, by every artist it knows. It comes from ListenBrainz, a
 * free service by the same people. Nothing about you or the artists you follow is sent: the whole
 * list is read, and the phone picks out what it needs.
 */
object ListenBrainz {
    private const val LIST = "https://api.listenbrainz.org/1/explore/fresh-releases/"
    /** It asks apps not to send more than one request a second. */
    private const val GAP_MS = 1_100L
    private const val TRIES = 3

    /** It asks every app to send a name and version. */
    private const val USER_AGENT = "AndroidNewReleases/1.0"

    private val http = Http.shared.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()
    private val turn = Mutex()

    /** Everything released in the [days] days up to [until]. */
    suspend fun releases(until: LocalDate, days: Int): List<ListedRelease> = turn.withLock {
        val url = LIST.toHttpUrl().newBuilder()
            .addQueryParameter("release_date", until.toString())
            .addQueryParameter("days", days.toString())
            .addQueryParameter("past", "true")
            .addQueryParameter("future", "false")
            .build()
        read(Request.Builder().url(url).header("User-Agent", USER_AGENT).build())
    }

    private suspend fun read(request: Request): List<ListedRelease> {
        var attempt = 0
        while (true) {
            attempt++
            delay(GAP_MS * attempt)
            try {
                // A week of releases is a long list, so it's read away from the thread that draws the screen.
                return withContext(Dispatchers.IO) {
                    http.newCall(request).execute().use { r ->
                        if (r.code !in 200..299) throw IOException("ListenBrainz answered ${r.code}")
                        parse(r.body.string())
                    }
                }
            } catch (e: IOException) {
                if (attempt >= TRIES) throw e
                DebugLog.i("ListenBrainz didn't answer on try $attempt: ${e.message}")
            }
        }
    }

    internal fun parse(text: String): List<ListedRelease> {
        val items = JSONObject(text).getJSONObject("payload").getJSONArray("releases")
        return (0 until items.length()).mapNotNull { i ->
            val o = items.optJSONObject(i) ?: return@mapNotNull null
            val artists = o.optJSONArray("artist_mbids") ?: return@mapNotNull null
            ListedRelease(
                // Copies of one release for different countries or shops share a group.
                id = o.str("release_group_mbid") ?: o.str("release_mbid") ?: return@mapNotNull null,
                artistIds = (0 until artists.length()).map { artists.optString(it) },
                date = o.str("release_date") ?: return@mapNotNull null,
                single = when (o.str("release_group_primary_type")) {
                    "Album" -> false
                    "Single" -> true
                    // An EP can be either in Spotify, so both are looked at.
                    else -> null
                },
            )
        }
    }
}
