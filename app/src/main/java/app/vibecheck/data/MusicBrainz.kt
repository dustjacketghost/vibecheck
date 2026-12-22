package app.vibecheck.data

import app.vibecheck.spotify.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import app.vibecheck.Http
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class MusicBrainzException(message: String) : Exception(message)

/**
 * Looks up artists' genres on MusicBrainz, a free, open music database. Spotify no longer shares
 * genres. Only Spotify artist ids are sent, and no account or key is needed.
 */
object MusicBrainz {
    private const val API = "https://musicbrainz.org/ws/2"
    private const val SPOTIFY_ARTIST = "https://open.spotify.com/artist/"

    /** MusicBrainz turns apps away that ask more than once a second. */
    private const val GAP_MS = 1_100L
    private const val TRIES_OFFLINE = 3

    /**
     * MusicBrainz often turns away a share of everyone's requests (error 503) when it's busy, and
     * answers the same request a moment later. So it's asked several times, waiting longer each time.
     */
    internal const val TRIES_BUSY = 8
    private const val BUSY_WAIT_MS = 1_500L
    private const val MAX_WAIT_MS = 15_000L

    /** How many of an artist's genres to keep, most agreed-on first. */
    private const val MAX_GENRES = 5

    /** MusicBrainz asks every app to send a name and version. */
    private const val USER_AGENT = "AndroidGenreLookup/1.0"

    private val http = Http.shared.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .build()
    private val turn = Mutex()
    private var lastCallAt = 0L

    /**
     * MusicBrainz's own id for each Spotify artist, by Spotify artist id. Matched by the artist's
     * Spotify link, never by name. Artists MusicBrainz has no Spotify link for are left out.
     */
    suspend fun artistIds(spotifyIds: List<String>): Map<String, String> {
        val out = mutableMapOf<String, String>()
        for (chunk in spotifyIds.distinct().chunked(50)) {
            val url = "$API/url".toHttpUrl().newBuilder().apply {
                chunk.forEach { addQueryParameter("resource", SPOTIFY_ARTIST + it) }
                addQueryParameter("inc", "artist-rels")
                addQueryParameter("fmt", "json")
            }.build()
            val json = get(url) ?: continue
            // Several links come back as a list. A single one comes back on its own.
            val list = json.optJSONArray("urls")
            val links = if (list == null) listOf(json) else (0 until list.length()).mapNotNull { list.optJSONObject(it) }
            for (link in links) {
                val spotifyId = link.str("resource")?.substringAfterLast('/')?.substringBefore('?') ?: continue
                val relations = link.optJSONArray("relations") ?: continue
                val artistId = (0 until relations.length()).firstNotNullOfOrNull {
                    relations.optJSONObject(it)?.optJSONObject("artist")?.str("id")
                } ?: continue
                out[spotifyId] = artistId
            }
        }
        return out
    }

    /** The genres listed for an artist, by MusicBrainz id, most agreed-on first. Empty if there are none. */
    suspend fun genres(artistId: String): List<String> {
        val url = "$API/artist".toHttpUrl().newBuilder()
            .addPathSegment(artistId)
            .addQueryParameter("inc", "genres")
            .addQueryParameter("fmt", "json")
            .build()
        val list = get(url)?.optJSONArray("genres") ?: return emptyList()
        return (0 until list.length())
            .mapNotNull { list.optJSONObject(it) }
            .mapNotNull { g -> g.str("name")?.let { it to g.optInt("count") } }
            // People vote genres up and down. Leave out the ones voted away.
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(MAX_GENRES)
            .map { it.first }
    }

    /** One request at a time, spaced out. Returns null if MusicBrainz doesn't have what was asked for. */
    private suspend fun get(url: HttpUrl): JSONObject? = turn.withLock { ask(url) }

    private suspend fun ask(url: HttpUrl): JSONObject? {
        var attempt = 0
        while (true) {
            attempt++
            val wait = lastCallAt + GAP_MS - System.currentTimeMillis()
            if (wait > 0) delay(wait.coerceAtMost(GAP_MS))
            val answer = try {
                send(url)
            } catch (e: IOException) {
                DebugLog.e("MusicBrainz ${url.encodedPath} failed", e)
                if (attempt < TRIES_OFFLINE) {
                    delay(2_000L * attempt)
                    continue
                }
                throw MusicBrainzException("Couldn't reach MusicBrainz. Check your connection, then open Stats again.")
            } finally {
                lastCallAt = System.currentTimeMillis()
            }
            val code = answer.code
            when {
                code in 200..299 -> {
                    if (attempt > 1) DebugLog.i("MusicBrainz ${url.encodedPath} answered on try $attempt")
                    return runCatching { JSONObject(answer.text) }.getOrElse {
                        DebugLog.e("MusicBrainz ${url.encodedPath} sent something that isn't JSON: ${answer.text.take(200)}")
                        throw MusicBrainzException("MusicBrainz sent an answer VibeCheck couldn't read.")
                    }
                }
                code == 404 -> return null
                code == 429 || code >= 500 -> {
                    if (attempt >= TRIES_BUSY) {
                        // The zone says whether it's MusicBrainz as a whole that's busy ("global") or just this phone or app.
                        DebugLog.e("MusicBrainz ${url.encodedPath} -> $code after $attempt tries, limit: ${answer.limitZone ?: "not given"}: ${answer.text.take(200)}")
                        throw MusicBrainzException("MusicBrainz is very busy. Anything found so far is saved. Open Stats again later to carry on.")
                    }
                    delay(maxOf(BUSY_WAIT_MS * attempt, (answer.retryAfterSeconds ?: 0L) * 1_000L).coerceAtMost(MAX_WAIT_MS))
                }
                else -> {
                    DebugLog.e("MusicBrainz ${url.encodedPath} -> $code: ${answer.text.take(200)}")
                    throw MusicBrainzException("MusicBrainz turned the request down ($code). Open Stats again later.")
                }
            }
        }
    }

    internal class Answer(val code: Int, val text: String, val retryAfterSeconds: Long? = null, val limitZone: String? = null)

    /** Sends one request. The automatic tests put a pretend MusicBrainz here. */
    internal var send: suspend (HttpUrl) -> Answer = ::sendForReal

    private suspend fun sendForReal(url: HttpUrl): Answer = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
        http.newCall(request).execute().use {
            Answer(it.code, it.body.string(), it.header("Retry-After")?.toLongOrNull(), it.header("X-RateLimit-Zone"))
        }
    }
}
