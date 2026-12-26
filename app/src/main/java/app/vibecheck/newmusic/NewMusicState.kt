package app.vibecheck.newmusic

import app.vibecheck.data.DebugLog
import app.vibecheck.spotify.Artist
import app.vibecheck.spotify.Release
import app.vibecheck.spotify.Track
import app.vibecheck.spotify.str
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

/** An artist followed in Spotify, and what's known about when to check for new releases. Times are milliseconds since 1970. */
data class FollowedArtist(
    val id: String,
    val name: String,
    /** MusicBrainz's own id for the artist. Null if it isn't known there, or wasn't looked up yet. */
    val musicBrainzId: String? = null,
    val lookedUpAt: Long = 0L,
    /** When Spotify was last asked for this artist's releases. 0 if never. */
    val checkedAt: Long = 0L,
)

/** A release that MusicBrainz lists for a followed artist, still to be looked up in Spotify. */
data class Lead(val key: String, val artistId: String, val date: String, val single: Boolean?)

/** Everything New music remembers between checks. It stays on the phone. */
data class NewMusicState(
    val artists: List<FollowedArtist> = emptyList(),
    /** When the list of followed artists last came from Spotify. */
    val followedAt: Long = 0L,
    /** When MusicBrainz's list of recent releases was last read. */
    val listedAt: Long = 0L,
    val leads: List<Lead> = emptyList(),
    /** The keys of leads that were looked up already, so they aren't looked up again. */
    val doneLeads: Set<String> = emptySet(),
    /** Releases of the last [NewMusicFinder.KEEP_DAYS] days, newest first. */
    val releases: List<Release> = emptyList(),
    /** When Spotify was asked for an artist's releases in the last 24 hours. It only allows so many. */
    val asked: List<Long> = emptyList(),
    /** Spotify said to stop asking until then. */
    val pausedUntil: Long = 0L,
    /** When the last check finished. */
    val checkedAt: Long = 0L,
)

/** The same, after following [artist] or, without [follow], unfollowing them. */
internal fun NewMusicState.withFollow(artist: Artist, follow: Boolean): NewMusicState {
    if (follow) {
        return if (artists.any { it.id == artist.id }) this else copy(artists = artists + FollowedArtist(artist.id, artist.name))
    }
    val left = artists.filter { it.id != artist.id }
    val ids = left.mapTo(HashSet()) { it.id }
    return copy(
        artists = left,
        // Their releases go too, unless another followed artist is on them.
        leads = leads.filter { it.artistId in ids },
        releases = releases.filter { r -> r.artistIds.any { it in ids } },
    )
}

/** Keeps [NewMusicState] in a file on the phone. */
class NewMusicStore(private val file: File) {

    /** The saved state, or an empty one if there's none or it can't be read. */
    fun load(): NewMusicState {
        if (!file.exists()) return NewMusicState()
        return try {
            read(JSONObject(file.readText()))
        } catch (e: Exception) {
            DebugLog.e("The saved new music couldn't be read; starting fresh", e)
            file.delete()
            NewMusicState()
        }
    }

    fun save(state: NewMusicState) {
        try {
            // Written beside the real file and then swapped in, so a half-written file never replaces a good one.
            val draft = File(file.path + ".tmp")
            draft.writeText(write(state).toString())
            if (!draft.renameTo(file)) draft.delete()
        } catch (e: Exception) {
            DebugLog.e("Couldn't save the new music that was found", e)
        }
    }

    fun clear() {
        file.delete()
    }

    private fun write(s: NewMusicState) = JSONObject()
        .put("format", FORMAT)
        .put("followedAt", s.followedAt)
        .put("listedAt", s.listedAt)
        .put("pausedUntil", s.pausedUntil)
        .put("checkedAt", s.checkedAt)
        .put("asked", JSONArray(s.asked))
        .put("doneLeads", JSONArray(s.doneLeads))
        .put("artists", array(s.artists) { a ->
            JSONObject().put("id", a.id).put("name", a.name).putOpt("mb", a.musicBrainzId)
                .put("lookedUpAt", a.lookedUpAt).put("checkedAt", a.checkedAt)
        })
        .put("leads", array(s.leads) { l ->
            JSONObject().put("key", l.key).put("artist", l.artistId).put("date", l.date).putOpt("single", l.single)
        })
        .put("releases", array(s.releases) { r ->
            JSONObject().put("id", r.id).put("name", r.name).put("artists", r.artists).put("artistIds", JSONArray(r.artistIds))
                .put("type", r.type).put("date", r.date).putOpt("image", r.imageUrl)
                .put("songs", array(r.songs) { t ->
                    // The cover is the release's, so it isn't written again for every song.
                    JSONObject().put("id", t.id).put("uri", t.uri).put("name", t.name).put("artists", t.artists)
                        .put("ms", t.durationMs).putOpt("explicit", t.explicit).put("artistIds", JSONArray(t.artistIds))
                })
        })

    private fun read(o: JSONObject): NewMusicState {
        if (o.optInt("format") != FORMAT) return NewMusicState()
        return NewMusicState(
            artists = o.objects("artists") {
                FollowedArtist(it.getString("id"), it.optString("name"), it.str("mb"), it.optLong("lookedUpAt"), it.optLong("checkedAt"))
            },
            followedAt = o.optLong("followedAt"),
            listedAt = o.optLong("listedAt"),
            leads = o.objects("leads") { Lead(it.getString("key"), it.getString("artist"), it.getString("date"), it.flag("single")) },
            doneLeads = o.strings("doneLeads").toSet(),
            releases = o.objects("releases") { r ->
                val image = r.str("image")
                Release(
                    r.getString("id"), r.optString("name"), r.optString("artists"), r.strings("artistIds"), r.optString("type"), r.getString("date"), image,
                    r.objects("songs") { t ->
                        Track(t.getString("id"), t.getString("uri"), t.optString("name"), t.optString("artists"), t.optLong("ms"), image, t.flag("explicit"), t.strings("artistIds"))
                    },
                )
            },
            asked = o.optJSONArray("asked")?.let { a -> (0 until a.length()).map { a.optLong(it) } }.orEmpty(),
            pausedUntil = o.optLong("pausedUntil"),
            checkedAt = o.optLong("checkedAt"),
        )
    }

    private fun <T> array(items: List<T>, write: (T) -> JSONObject) = JSONArray().apply { items.forEach { put(write(it)) } }

    private fun JSONObject.flag(key: String): Boolean? = if (isNull(key)) null else optBoolean(key)

    private fun JSONObject.strings(key: String): List<String> =
        optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()

    private fun <T> JSONObject.objects(key: String, read: (JSONObject) -> T): List<T> =
        optJSONArray(key)?.let { a -> (0 until a.length()).map { read(a.getJSONObject(it)) } }.orEmpty()

    private companion object {
        const val FORMAT = 1
    }
}

/** Spotify's release day, or null if it only gives a month or a year, as for old music. */
internal fun releaseDay(date: String): LocalDate? = runCatching { LocalDate.parse(date) }.getOrNull()

/** The releases that came out in the last [days] days. One that's due tomorrow isn't out yet. */
fun List<Release>.fromLast(days: Int, today: LocalDate): List<Release> {
    val first = today.minusDays(days.toLong())
    return filter { r -> releaseDay(r.date)?.let { it >= first && it <= today } == true }
}

/**
 * How far the checks have come, in words. Null if there's nothing to tell yet. Artists MusicBrainz
 * has don't have to wait for their turn: what's new by them is on its list, and is looked up first.
 */
internal fun checkedSoFar(state: NewMusicState): String? {
    val total = state.artists.size
    if (total == 0) return null
    val (listed, others) = state.artists.partition { it.musicBrainzId != null }
    val pace = "about ${NewMusicFinder.ARTISTS_A_DAY} a day"
    val checked = others.count { it.checkedAt > 0L }
    val rest = when {
        checked == others.size -> "They've all been checked in Spotify, and are checked again in turn."
        else -> "Those are checked in Spotify one by one, $pace: %,d of %,d so far.".format(checked, others.size)
    }
    // Until its list has been read, MusicBrainz can't tell anything.
    if (state.listedAt == 0L || listed.isEmpty()) {
        val all = state.artists.count { it.checkedAt > 0L }
        return "Checked %,d of the %,d artists you follow so far, $pace.".format(all, total)
    }
    val known = "MusicBrainz's list of new releases covers %,d of the %,d artists you follow.".format(listed.size, total)
    val waiting = state.leads.distinctBy { it.artistId }.size
    val queue = when (waiting) {
        0 -> ""
        1 -> " One of them has something new that's still to be looked up."
        else -> " %,d of them have something new that's still to be looked up.".format(waiting)
    }
    return if (others.isEmpty()) known + queue else "$known$queue It doesn't have the other %,d. $rest".format(others.size)
}
