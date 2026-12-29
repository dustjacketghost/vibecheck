package app.vibecheck.spotify

import android.content.Context
import app.vibecheck.data.DebugLog
import app.vibecheck.data.HeardSongs
import app.vibecheck.data.PlaylistWatch
import app.vibecheck.data.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import app.vibecheck.Http
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.concurrent.TimeUnit

/** A small Spotify Web API client. One shared instance, so token refreshes never overlap. */
class SpotifyClient private constructor(
    private val prefs: Prefs,
    /** Which songs VibeCheck took out of which playlist, so they're never taken for missing. */
    private val ownRemovals: HeardSongs,
) : Spotify {

    private val http = Http.shared.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        // A whole request, start to finish, so a stalled connection can't hang a session.
        .callTimeout(45, TimeUnit.SECONDS)
        .build()
    private val tokenLock = Mutex()

    // ---------- Login tokens ----------

    suspend fun exchangeCode(code: String, verifier: String) {
        val clientId = prefs.clientId ?: throw NotLoggedInException()
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("redirect_uri", SpotifyAuth.REDIRECT_URI)
            .add("client_id", clientId)
            .add("code_verifier", verifier)
            .build()
        tokenLock.withLock { saveTokens(postToken(form)) }
    }

    private suspend fun accessToken(forceRefresh: Boolean): String = tokenLock.withLock {
        val current = prefs.accessToken
        if (!forceRefresh && current != null && System.currentTimeMillis() < prefs.expiresAtMs - 60_000) {
            return@withLock current
        }
        val refresh = prefs.refreshToken ?: throw NotLoggedInException()
        val clientId = prefs.clientId ?: throw NotLoggedInException()
        val form = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", refresh)
            .add("client_id", clientId)
            .build()
        try {
            saveTokens(postToken(form))
        } catch (e: NotLoggedInException) {
            prefs.clearTokens()
            throw e
        }
        prefs.accessToken ?: throw NotLoggedInException()
    }

    private suspend fun postToken(form: FormBody): JSONObject {
        val request = Request.Builder().url(TOKEN_URL).post(form).build()
        val (code, text) = try {
            withContext(Dispatchers.IO) {
                http.newCall(request).execute().use { it.code to it.body.string() }
            }
        } catch (e: java.io.IOException) {
            DebugLog.e("Couldn't reach Spotify's login service", e)
            throw SpotifyException(0, "NETWORK", "Couldn't reach Spotify. Check your connection and try again.")
        }
        val json = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
        if (code !in 200..299) {
            when (json.str("error")) {
                "invalid_grant" -> throw NotLoggedInException()
                "invalid_client" -> throw SpotifyException(
                    code, "invalid_client",
                    "Spotify didn't recognize this app. Check the Client ID and that the Redirect URI is exactly ${SpotifyAuth.REDIRECT_URI}."
                )
            }
            throw SpotifyException(code, json.str("error"), json.str("error_description") ?: "Spotify login failed ($code).")
        }
        return json
    }

    private fun saveTokens(json: JSONObject) {
        prefs.accessToken = json.getString("access_token")
        // Spotify doesn't always send a new refresh token. When it does, the old one stops working.
        json.str("refresh_token")?.let { prefs.refreshToken = it }
        prefs.expiresAtMs = System.currentTimeMillis() + json.optLong("expires_in", 3600) * 1000
        // Only the names of the permissions, to tell a missing one from a refusal by mistake.
        json.str("scope")?.let {
            DebugLog.i("Spotify access renewed, with permissions: $it")
            prefs.canSeeFollowed = it.split(' ').containsAll(SpotifyAuth.FOLLOWED_ARTISTS)
        }
    }

    // ---------- Library and playlists ----------

    suspend fun currentUserId(): String = JSONObject(call("GET", "/me").orEmpty()).getString("id")

    suspend fun playlists(): List<Playlist> {
        val result = mutableListOf<Playlist>()
        var next: String? = "$API/me/playlists?limit=50"
        while (next != null) {
            val page = JSONObject(call("GET", next).orEmpty())
            val items = page.optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) {
                val p = items.optJSONObject(i) ?: continue
                val id = p.str("id") ?: continue
                val owner = p.optJSONObject("owner")
                val count = (p.optJSONObject("items") ?: p.optJSONObject("tracks"))?.optInt("total") ?: 0
                result += Playlist(
                    id = id,
                    uri = p.str("uri") ?: "spotify:playlist:$id",
                    name = p.str("name") ?: "Untitled playlist",
                    ownerId = owner?.str("id").orEmpty(),
                    ownerName = owner?.str("display_name").orEmpty(),
                    collaborative = p.optBoolean("collaborative"),
                    trackCount = count,
                    imageUrl = smallCover(p.optJSONArray("images")),
                )
            }
            next = page.str("next")
        }
        return result
    }

    /** Set once Spotify ignores the short field list, so later pages ask for everything. */
    @Volatile
    private var skipItemFields = false

    /**
     * The items of a playlist from [offset], at most [limit] (100 is the most Spotify gives). Asks
     * Spotify for only the details VibeCheck uses, which makes a long playlist load much faster.
     */
    override suspend fun playlistPage(playlistId: String, offset: Int, limit: Int): PlaylistPage {
        if (playlistId == Playlist.LIKED_SONGS_ID) return liked.page(offset, limit)
        val query = mutableMapOf("limit" to limit.toString(), "offset" to offset.toString(), "additional_types" to "track")
        if (!skipItemFields) query["fields"] = ITEM_FIELDS
        val text = call("GET", "/playlists/$playlistId/items", query).orEmpty()
        // Reading a long answer takes a moment, so it's kept off the thread that draws the screen.
        val parsed = withContext(Dispatchers.Default) { parsePage(text, offset) }
        if (parsed == null) {
            // Every item came back without its song: Spotify didn't take the field list. Ask again without it.
            DebugLog.e("Spotify ignored the short field list; loading full song details instead")
            skipItemFields = true
            return playlistPage(playlistId, offset, limit)
        }
        return parsed
    }

    /** Liked Songs, read as if it were a playlist with the oldest song first. */
    private val liked = LikedList { offset, limit ->
        val text = call("GET", "/me/tracks", mapOf("limit" to limit.toString(), "offset" to offset.toString())).orEmpty()
        withContext(Dispatchers.Default) { parsePage(text, offset) }
            ?: throw SpotifyException(0, "NO_SONGS", "Spotify sent your Liked Songs without their details. Try again.")
    }

    /** Null if the short field list was asked for and every item came back without its song. */
    private fun parsePage(text: String, offset: Int): PlaylistPage? {
        val page = JSONObject(text)
        val items = page.optJSONArray("items") ?: JSONArray()
        if (!skipItemFields && items.length() > 0 &&
            (0 until items.length()).none { items.optJSONObject(it)?.let { e -> e.has("item") || e.has("track") } == true }
        ) {
            return null
        }
        val entries = mutableListOf<PlaylistEntry>()
        for (i in 0 until items.length()) {
            val entry = items.optJSONObject(i)
            if (entry == null || entry.optBoolean("is_local")) continue
            val obj = entry.optJSONObject("item") ?: entry.optJSONObject("track") ?: continue
            val track = parseTrack(obj) ?: continue
            val album = obj.optJSONObject("album")
            entries += PlaylistEntry(
                track = track,
                position = offset + i,
                addedAt = entry.str("added_at").orEmpty(),
                album = album?.str("name").orEmpty(),
                releaseDate = album?.str("release_date").orEmpty(),
            )
        }
        return PlaylistPage(entries, items.length(), page.optInt("total"))
    }

    /**
     * The playlist's current version tag, which changes whenever the playlist does, and its size,
     * in one request. Null if Spotify sent no version tag.
     */
    override suspend fun playlistVersion(playlistId: String): PlaylistVersion? {
        if (playlistId == Playlist.LIKED_SONGS_ID) return liked.version()
        val json = JSONObject(call("GET", "/playlists/$playlistId", mapOf("fields" to "snapshot_id,items(total)")).orEmpty())
        val snapshot = json.str("snapshot_id") ?: return null
        val items = json.optJSONObject("items")
        return PlaylistVersion(snapshot, if (items != null && items.has("total")) items.optInt("total") else null)
    }

    /**
     * Adds a song to a playlist, at [position] if given, otherwise at the end.
     * Returns the playlist's new version tag, if Spotify sent one.
     */
    override suspend fun addToPlaylist(playlistId: String, trackUri: String, position: Int?): String? {
        val body = JSONObject().put("uris", JSONArray().put(trackUri))
        if (position != null) body.put("position", position)
        return snapshotOf(call("POST", "/playlists/$playlistId/items", body = body))
            // Back in the playlist, so if it ever leaves again, that's news.
            .also { ownRemovals.remove(playlistId, trackUri) }
    }

    override suspend fun addAllToPlaylist(playlistId: String, trackUris: List<String>) {
        call("POST", "/playlists/$playlistId/items", body = JSONObject().put("uris", JSONArray(trackUris)))
        trackUris.forEach { ownRemovals.remove(playlistId, it) }
    }

    /**
     * Removes a song from a playlist. Only works on playlists you own or collaborate on.
     * Returns the playlist's new version tag, if Spotify sent one.
     */
    override suspend fun removeFromPlaylist(playlistId: String, trackUri: String): String? {
        val body = JSONObject().put("items", JSONArray().put(JSONObject().put("uri", trackUri)))
        // Noted first: if the connection drops, Spotify may have taken the song out all the same.
        ownRemovals.add(playlistId, trackUri)
        try {
            return snapshotOf(call("DELETE", "/playlists/$playlistId/items", body = body))
        } catch (e: SpotifyException) {
            if (e.status in 400..499) ownRemovals.remove(playlistId, trackUri)
            throw e
        }
    }

    private fun snapshotOf(text: String?): String? = runCatching { JSONObject(text.orEmpty()).str("snapshot_id") }.getOrNull()

    /** The smallest cover that's still sharp in a list. Spotify doesn't give the size of every cover. */
    private fun smallCover(images: JSONArray?): String? {
        val all = (0 until (images?.length() ?: 0)).mapNotNull { images?.optJSONObject(it) }
        val best = all.filter { it.optInt("width") >= 150 }.minByOrNull { it.optInt("width") } ?: all.firstOrNull()
        return best?.str("url")
    }

    /** Creates a private playlist for the current user. */
    suspend fun createPlaylist(name: String, ownerId: String): Playlist {
        val body = JSONObject()
            .put("name", name)
            .put("public", false)
            .put("description", "Songs kept in VibeCheck")
        val json = JSONObject(call("POST", "/me/playlists", body = body).orEmpty())
        val id = json.getString("id")
        return Playlist(id, json.str("uri") ?: "spotify:playlist:$id", json.str("name") ?: name, ownerId = ownerId)
    }

    /** Saves a song to Liked Songs. With an artist's address instead of a song's, it follows them. */
    override suspend fun saveToLibrary(trackUri: String) {
        call("PUT", "/me/library", mapOf("uris" to trackUri))
    }

    /** Takes a song out of Liked Songs, or unfollows an artist. */
    override suspend fun removeFromLibrary(trackUri: String) {
        call("DELETE", "/me/library", mapOf("uris" to trackUri))
    }

    override suspend fun isInLibrary(trackUri: String): Boolean =
        JSONArray(call("GET", "/me/library/contains", mapOf("uris" to trackUri)).orEmpty()).optBoolean(0)

    /** Whether Spotify marks each song explicit, by song id. Songs Spotify doesn't return are left out. */
    suspend fun tracksExplicit(trackIds: List<String>): Map<String, Boolean> {
        val out = mutableMapOf<String, Boolean>()
        several("/tracks", "tracks", trackIds) { o ->
            val id = o.str("id")
            val explicit = o.explicitFlag()
            if (id != null && explicit != null) out[id] = explicit
        }
        return out
    }

    // ---------- New music ----------

    /** Every artist you follow. Needs the permissions in [SpotifyAuth.FOLLOWED_ARTISTS], see [Prefs.canSeeFollowed]. */
    suspend fun followedArtists(): List<Artist> {
        val result = mutableListOf<Artist>()
        var next: String? = "$API/me/following?type=artist&limit=50"
        while (next != null) {
            val page = JSONObject(call("GET", next).orEmpty()).optJSONObject("artists") ?: break
            val items = page.optJSONArray("items") ?: break
            for (i in 0 until items.length()) {
                val o = items.optJSONObject(i) ?: continue
                result += Artist(o.str("id") ?: continue, o.str("name") ?: "Unknown artist")
            }
            next = page.str("next")
        }
        return result
    }

    /** Who a song is by, in the order Spotify lists them. */
    suspend fun songArtists(trackId: String): List<Artist> {
        val artists = JSONObject(call("GET", "/tracks/$trackId").orEmpty()).optJSONArray("artists") ?: return emptyList()
        return (0 until artists.length()).mapNotNull { i ->
            val o = artists.optJSONObject(i) ?: return@mapNotNull null
            Artist(o.str("id") ?: return@mapNotNull null, o.str("name") ?: return@mapNotNull null)
        }
    }

    /** An artist's newest releases, at most ten, which is all Spotify gives at once. [groups] is "album", "single" or both. */
    suspend fun artistReleases(artistId: String, groups: String): ReleasePage {
        val json = JSONObject(call("GET", "/artists/$artistId/albums", mapOf("include_groups" to groups, "limit" to "10")).orEmpty())
        val items = json.optJSONArray("items") ?: JSONArray()
        val releases = (0 until items.length()).mapNotNull { i ->
            val o = items.optJSONObject(i) ?: return@mapNotNull null
            ReleaseInfo(o.str("id") ?: return@mapNotNull null, o.str("release_date").orEmpty())
        }
        return ReleasePage(releases, json.optInt("total", releases.size))
    }

    /** One album, EP or single with its playable songs. */
    suspend fun release(id: String): Release {
        val album = JSONObject(call("GET", "/albums/$id").orEmpty())
        val artists = album.optJSONArray("artists") ?: JSONArray()
        val image = album.optJSONArray("images")?.optJSONObject(0)?.str("url")
        val songs = mutableListOf<Track>()
        var page = album.optJSONObject("tracks")
        while (page != null) {
            val items = page.optJSONArray("items") ?: break
            for (i in 0 until items.length()) {
                val o = items.optJSONObject(i) ?: continue
                if (!o.optBoolean("is_playable", true)) continue
                // The songs of an album come without its cover.
                parseTrack(o)?.let { songs += it.copy(imageUrl = image) }
            }
            page = page.str("next")?.let { JSONObject(call("GET", it).orEmpty()) }
        }
        return Release(
            id = id,
            name = album.str("name") ?: "Untitled",
            artists = (0 until artists.length()).mapNotNull { artists.optJSONObject(it)?.str("name") }.joinToString(", "),
            artistIds = (0 until artists.length()).mapNotNull { artists.optJSONObject(it)?.str("id") },
            type = album.str("album_type").orEmpty(),
            date = album.str("release_date").orEmpty(),
            imageUrl = image,
            songs = songs,
        )
    }

    // ---------- Artists, for the genres in Stats ----------

    /** The artist ids of each song, by song id. Songs Spotify doesn't return are left out. */
    suspend fun trackArtistIds(trackIds: List<String>): Map<String, List<String>> {
        val out = mutableMapOf<String, List<String>>()
        fun read(o: JSONObject) {
            val id = o.str("id") ?: return
            val arr = o.optJSONArray("artists") ?: return
            out[id] = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.str("id") }
        }
        several("/tracks", "tracks", trackIds, ::read)
        return out
    }

    /**
     * Reads [ids] 50 at a time with one of Spotify's "Get Several" calls. If Spotify refuses
     * those (it has turned them off for some apps before), falls back to one call per id.
     *
     * Spotify counts every id against the app's allowance, not every call. Once it says stop,
     * nothing more is asked until the time it gives, even if VibeCheck is closed and reopened.
     */
    private suspend fun several(path: String, key: String, ids: List<String>, read: (JSONObject) -> Unit) {
        val until = prefs.songLookupsPausedUntil
        if (System.currentTimeMillis() < until) throw lookupsPaused(until)
        try {
            readSeveral(path, key, ids, read)
        } catch (e: SpotifyException) {
            if (e.status != 429) throw e
            val wait = (e.retryAfterSeconds ?: DEFAULT_LOOKUP_PAUSE_S).coerceIn(60L, MAX_LOOKUP_PAUSE_S)
            val resume = System.currentTimeMillis() + wait * 1000L
            prefs.songLookupsPausedUntil = resume
            DebugLog.e("Song lookups paused for $wait s (${e.reason ?: "rate limit"})")
            throw lookupsPaused(resume)
        }
    }

    private fun lookupsPaused(until: Long): SpotifyException {
        val at = Instant.ofEpochMilli(until).atZone(ZoneId.systemDefault())
        val day = at.format(DateTimeFormatter.ofPattern("EEEE"))
        val time = at.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
        return SpotifyException(429, "LOOKUPS_PAUSED", "Spotify is limiting song lookups until $day at $time. Open Stats after that to carry on.")
    }

    private suspend fun readSeveral(path: String, key: String, ids: List<String>, read: (JSONObject) -> Unit) {
        for (chunk in ids.chunked(50)) {
            try {
                val arr = JSONObject(call("GET", path, mapOf("ids" to chunk.joinToString(","))).orEmpty()).optJSONArray(key) ?: continue
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let(read)
            } catch (e: SpotifyException) {
                if (e.status != 403 && e.status != 404) throw e
                for (id in chunk) {
                    try {
                        read(JSONObject(call("GET", "$path/$id").orEmpty()))
                    } catch (single: SpotifyException) {
                        if (single.status != 404) throw single
                    }
                }
            }
        }
    }

    // ---------- Playback (needs Spotify Premium) ----------

    override suspend fun devices(): List<Device> {
        val list = JSONObject(call("GET", "/me/player/devices").orEmpty()).optJSONArray("devices") ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val d = list.optJSONObject(i) ?: return@mapNotNull null
            val id = d.str("id") ?: return@mapNotNull null
            Device(id, d.optString("name"), d.optString("type"), d.optBoolean("is_active"), d.optBoolean("is_restricted"))
        }
    }

    /** Makes [deviceId] the device Spotify plays on. Wakes up a phone that's been sitting idle. */
    override suspend fun transferPlayback(deviceId: String) {
        val body = JSONObject().put("device_ids", JSONArray().put(deviceId)).put("play", false)
        call("PUT", "/me/player", body = body)
    }

    /** Plays these songs in this order. */
    override suspend fun playTracks(deviceId: String, trackUris: List<String>) {
        val body = JSONObject()
            .put("uris", JSONArray(trackUris))
            .put("position_ms", 0)
        call("PUT", "/me/player/play", mapOf("device_id" to deviceId), body)
    }

    override suspend fun albumSpot(trackId: String): AlbumSpot? {
        val json = JSONObject(call("GET", "/tracks/$trackId", mapOf("market" to "from_token")).orEmpty())
        val album = json.optJSONObject("album")?.str("uri") ?: return null
        return AlbumSpot(album, json.str("uri") ?: return null)
    }

    override suspend fun playInAlbum(deviceId: String, spot: AlbumSpot) {
        val body = JSONObject()
            .put("context_uri", spot.albumUri)
            .put("offset", JSONObject().put("uri", spot.trackUri))
            .put("position_ms", 0)
        call("PUT", "/me/player/play", mapOf("device_id" to deviceId), body)
    }

    /** Carries on playing whatever is paused on [deviceId]. */
    override suspend fun resume(deviceId: String) {
        call("PUT", "/me/player/play", mapOf("device_id" to deviceId))
    }

    override suspend fun pause() {
        call("PUT", "/me/player/pause")
    }

    override suspend fun seek(positionMs: Long) {
        call("PUT", "/me/player/seek", mapOf("position_ms" to positionMs.toString()))
    }

    override suspend fun next() {
        call("POST", "/me/player/next")
    }

    /** Returns null when nothing is playing anywhere. */
    override suspend fun playback(): PlaybackState? {
        // With a market, Spotify can say which playlist song it swapped a regional copy in for
        // (linked_from). It stopped doing that for personal apps in February 2026, so SkipRunner
        // also works it out for itself.
        val text = call("GET", "/me/player", mapOf("market" to "from_token"))
        if (text.isNullOrBlank()) return null
        val json = JSONObject(text)
        return PlaybackState(
            isPlaying = json.optBoolean("is_playing"),
            progressMs = json.optLong("progress_ms"),
            track = json.optJSONObject("item")?.let { parseTrack(it) },
            contextUri = json.optJSONObject("context")?.str("uri"),
        )
    }

    private fun parseTrack(o: JSONObject): Track? {
        val id = o.str("id") ?: return null // local files have no id
        val artists = o.optJSONArray("artists")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.str("name") }.joinToString(", ")
        } ?: o.optJSONObject("show")?.str("name").orEmpty()
        val artistIds = o.optJSONArray("artists")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.str("id") }
        }.orEmpty()
        val images = o.optJSONObject("album")?.optJSONArray("images") ?: o.optJSONArray("images")
        val imageUrl = images?.optJSONObject(0)?.str("url")
        val name = o.str("name") ?: "Unknown song"
        val explicit = o.explicitFlag()
        // When Spotify swaps in another copy of a song (for example, a regional version), "linked_from"
        // names the copy that's actually in the playlist. Use that, so VibeCheck recognizes the song.
        val linked = o.optJSONObject("linked_from")
        linked?.str("uri")?.let { uri ->
            return Track(linked.str("id") ?: id, uri, name, artists, o.optLong("duration_ms"), imageUrl, explicit, artistIds)
        }
        return Track(id, o.str("uri") ?: "spotify:track:$id", name, artists, o.optLong("duration_ms"), imageUrl, explicit, artistIds)
    }

    // ---------- Plumbing ----------

    private suspend fun call(
        method: String,
        path: String,
        query: Map<String, String> = emptyMap(),
        body: JSONObject? = null,
    ): String? {
        val url = (if (path.startsWith("https://")) path else API + path).toHttpUrl().newBuilder()
            .apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }
            .build()
        // Spotify's replies name the address of the next page. The login token goes with every
        // request, so it's only ever sent to Spotify's own address, whatever a reply says.
        if (!url.isHttps || url.host != API_HOST) {
            DebugLog.e("Refused to send a request to ${url.host}")
            throw SpotifyException(0, "BAD_ADDRESS", "Spotify sent back an address VibeCheck doesn't know, so it wasn't opened.")
        }
        var forceRefresh = false
        var attempt = 0
        while (true) {
            attempt++
            val token = accessToken(forceRefresh)
            val requestBody = when {
                body != null -> body.toString().toRequestBody(JSON_TYPE)
                method == "GET" -> null
                else -> ByteArray(0).toRequestBody(null)
            }
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .method(method, requestBody)
                .build()
            val started = System.currentTimeMillis()
            val (code, text, retryAfter) = try {
                withContext(Dispatchers.IO) {
                    http.newCall(request).execute().use { r ->
                        Triple(r.code, r.body.string(), r.header("Retry-After")?.toLongOrNull())
                    }
                }
            } catch (e: java.io.IOException) {
                DebugLog.e("$method ${url.encodedPath} failed after ${System.currentTimeMillis() - started} ms", e)
                if (attempt < 3) {
                    delay(1000L * attempt)
                    continue
                }
                throw SpotifyException(0, "NETWORK", "Couldn't reach Spotify. Check your connection and try again.")
            }
            val took = System.currentTimeMillis() - started
            if (code in 200..299) {
                if (method != "GET" || took > 3_000) DebugLog.i("$method ${url.encodedPath} -> $code in $took ms")
                return text
            }
            DebugLog.e("$method ${url.encodedPath} -> $code in $took ms" + (retryAfter?.let { ", Retry-After $it s" } ?: "") + ": ${text?.take(300)}")

            val error = parseError(code, text, retryAfter)
            when {
                code == 401 && !forceRefresh -> forceRefresh = true
                // Spotify asks us to slow down. A daily quota error is not worth retrying.
                code == 429 && error.reason != "QUOTA_EXCEEDED" && attempt < 3 && (retryAfter ?: 0L) <= 30L ->
                    delay((retryAfter ?: 2L) * 1000L)
                code >= 500 && attempt < 3 -> delay(1000L * attempt)
                // Now and then Spotify says a permission is missing when it isn't, and takes the same
                // request seconds later. The last try also gets a new access token, in case it's that.
                error.reason == SCOPE_REFUSED && attempt < 3 -> {
                    delay(1000L * attempt)
                    if (attempt == 2) forceRefresh = true
                }
                else -> throw error
            }
        }
    }

    private fun parseError(code: Int, text: String?, retryAfter: Long?): SpotifyException {
        val json = runCatching { JSONObject(text.orEmpty()) }.getOrNull()
        val err = json?.optJSONObject("error")
        val reason = err?.str("reason")
        val raw = err?.str("message") ?: json?.str("error_description") ?: json?.str("error")
        val message = when {
            reason == "PREMIUM_REQUIRED" -> "Spotify Premium is needed so VibeCheck can control playback."
            reason == "NO_ACTIVE_DEVICE" -> "Spotify isn't open on your phone. Open Spotify, then try again."
            code == 429 -> "Spotify says VibeCheck is making too many requests. Wait a bit and try again."
            // Spotify's words for "not possible right now", such as during a phone call.
            code == 403 && raw?.contains("Restriction violated") == true -> "Spotify can't do that right now. Try again in a moment."
            code == 403 -> "Spotify refused that request" + (raw?.let { ": $it" } ?: ".")
            else -> raw ?: "Spotify error ($code)."
        }
        return SpotifyException(code, if (isScopeRefusal(code, raw)) SCOPE_REFUSED else reason, message, retryAfter)
    }

    companion object {
        private const val API_HOST = "api.spotify.com"
        private const val API = "https://$API_HOST/v1"
        /** How long song lookups wait when Spotify says stop without saying for how long. */
        private const val DEFAULT_LOOKUP_PAUSE_S = 3_600L
        private const val MAX_LOOKUP_PAUSE_S = 48 * 3_600L
        private const val TOKEN_URL = "https://accounts.spotify.com/api/token"
        /** Only the parts of each playlist item that parseTrack and the sort options use. */
        private const val ITEM_FIELDS = "total,items(added_at,is_local," +
            "item(id,uri,name,duration_ms,explicit,artists(id,name),album(name,release_date,images),images,show(name),linked_from(id,uri)))"
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

        @Volatile
        private var instance: SpotifyClient? = null

        fun get(context: Context): SpotifyClient =
            instance ?: synchronized(this) {
                instance ?: SpotifyClient(Prefs(context), PlaylistWatch.ownRemovals(context)).also { instance = it }
            }
    }
}

/** The [SpotifyException.reason] of a request refused because a permission is missing, or so Spotify says. */
internal const val SCOPE_REFUSED = "SCOPE_REFUSED"

internal fun isScopeRefusal(status: Int, message: String?) =
    status == 403 && message?.contains("client scope", ignoreCase = true) == true

/** Like optString, but gives null instead of "" or "null" for missing values. */
internal fun JSONObject.str(key: String): String? =
    if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

/** Spotify's "explicit" mark on a song, or null if it didn't send one. */
private fun JSONObject.explicitFlag(): Boolean? = if (isNull("explicit")) null else optBoolean("explicit")
