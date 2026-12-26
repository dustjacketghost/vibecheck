package app.vibecheck.newmusic

import app.vibecheck.data.DebugLog
import app.vibecheck.spotify.Artist
import app.vibecheck.spotify.NotLoggedInException
import app.vibecheck.spotify.Release
import app.vibecheck.spotify.ReleasePage
import app.vibecheck.spotify.SpotifyException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.time.LocalDate

/** Where New music gets its answers: Spotify and MusicBrainz. Tests hand in pretend ones. */
interface NewMusicSources {
    /** Every artist you follow in Spotify. */
    suspend fun followedArtists(): List<Artist>

    /** An artist's newest releases in Spotify, at most ten. [groups] is "album", "single" or both. */
    suspend fun artistReleases(artistId: String, groups: String): ReleasePage

    /** One release with its songs. */
    suspend fun release(id: String): Release

    /** MusicBrainz's own ids for these Spotify artists, by Spotify id. Artists it doesn't have are left out. */
    suspend fun musicBrainzIds(spotifyIds: List<String>): Map<String, String>

    /** Everything MusicBrainz lists as released in the [days] days up to [until], by anyone. */
    suspend fun listedReleases(until: LocalDate, days: Int): List<ListedRelease>
}

/** A release in MusicBrainz's list. [single] is null when it doesn't say what kind it is. */
data class ListedRelease(val id: String, val artistIds: List<String>, val date: String, val single: Boolean?)

/**
 * Finds what the artists you follow have released lately.
 *
 * Spotify has no list of new releases for apps, so each artist has to be checked, and it only
 * answers about a hundred of those questions a day. So MusicBrainz, a free music database, is
 * asked first: it gives one list of everything released lately. An artist on that list is
 * checked in Spotify right away. After that come the rest, the longest waiting first, with
 * artists MusicBrainz doesn't have going more often, because only Spotify knows about those.
 */
class NewMusicFinder(
    private val sources: NewMusicSources,
    private var state: NewMusicState,
    private val now: () -> Long = System::currentTimeMillis,
    private val today: () -> LocalDate = LocalDate::now,
    /** The pause between questions to Spotify. */
    private val gapMs: Long = 400L,
    /** Called whenever something new is known, with whether it should be saved right away. */
    private val onChange: suspend (state: NewMusicState, save: Boolean) -> Unit,
) {
    /** One round of checks. [say] gets progress to show. Throws if Spotify can't be reached or says no. */
    suspend fun run(refresh: Boolean = false, say: (String) -> Unit = {}) {
        tidyUp()
        if (refresh || state.artists.isEmpty() || now() - state.followedAt > LISTS_AGE_MS) refreshFollowed(say)
        if (state.artists.isEmpty()) {
            change(save = true) { it.copy(checkedAt = now()) }
            return
        }
        // Without MusicBrainz it still works, only slower, so a problem there isn't one for the person.
        try {
            matchArtists(say)
            if (refresh || now() - state.listedAt > LISTS_AGE_MS) readList(say)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.e("New music: carrying on without MusicBrainz", e)
        }
        checkArtists(say)
        change(save = true) { it.copy(checkedAt = now()) }
    }

    private suspend fun change(save: Boolean = false, edit: (NewMusicState) -> NewMusicState) {
        state = edit(state)
        onChange(state, save)
    }

    /** Forgets what's too old to show. */
    private suspend fun tidyUp() {
        val oldest = today().minusDays(KEEP_DAYS.toLong())
        change { s ->
            s.copy(
                releases = s.releases.filter { r -> releaseDay(r.date)?.let { it >= oldest } == true },
                leads = s.leads.filter { l -> releaseDay(l.date)?.let { it >= oldest } == true },
                asked = s.asked.filter { now() - it < DAY_MS },
            )
        }
    }

    private suspend fun refreshFollowed(say: (String) -> Unit) {
        say("Getting the artists you follow…")
        val followed = sources.followedArtists().distinctBy { it.id }
        val known = state.artists.associateBy { it.id }
        val ids = followed.mapTo(HashSet()) { it.id }
        DebugLog.i("New music: ${followed.size} followed artists, ${followed.count { it.id !in known }} new to VibeCheck")
        change(save = true) { s ->
            s.copy(
                artists = followed.map { known[it.id]?.copy(name = it.name) ?: FollowedArtist(it.id, it.name) },
                followedAt = now(),
                // An artist that's no longer followed takes their releases along, unless another followed artist is on them.
                leads = s.leads.filter { it.artistId in ids },
                releases = s.releases.filter { r -> r.artistIds.any { it in ids } },
            )
        }
    }

    /** Finds out which followed artists MusicBrainz has. Ones it didn't have are asked about again after a month. */
    private suspend fun matchArtists(say: (String) -> Unit) {
        val open = state.artists.filter { it.musicBrainzId == null && now() - it.lookedUpAt > ASK_AGAIN_MS }
        for ((n, chunk) in open.chunked(MATCH_AT_ONCE).withIndex()) {
            say("Matching artists… ${n * MATCH_AT_ONCE} of ${open.size}")
            val found = sources.musicBrainzIds(chunk.map { it.id })
            val asked = chunk.mapTo(HashSet()) { it.id }
            change(save = true) { s ->
                s.copy(artists = s.artists.map { if (it.id in asked) it.copy(musicBrainzId = found[it.id], lookedUpAt = now()) else it })
            }
        }
        if (open.isNotEmpty()) DebugLog.i("New music: MusicBrainz has ${state.artists.count { it.musicBrainzId != null }} of ${state.artists.size} artists")
    }

    /** Reads MusicBrainz's list of recent releases, a week or so at a time, and notes the ones by followed artists. */
    private suspend fun readList(say: (String) -> Unit) {
        val bySpotify = state.artists.filter { it.musicBrainzId != null }.groupBy { it.musicBrainzId }
        if (bySpotify.isEmpty()) return
        say("Reading the list of new releases…")
        val today = today()
        val leads = LinkedHashMap<String, Lead>()
        var listed = 0
        for (back in 0..KEEP_DAYS step LIST_DAYS) {
            val releases = sources.listedReleases(today.minusDays(back.toLong()), LIST_DAYS)
            listed += releases.size
            for (release in releases) {
                val day = releaseDay(release.date) ?: continue
                if (day > today || day < today.minusDays(KEEP_DAYS.toLong())) continue
                for (artist in release.artistIds.flatMap { bySpotify[it].orEmpty() }) {
                    val key = "${release.id}/${artist.id}"
                    leads[key] = Lead(key, artist.id, release.date, release.single)
                }
            }
        }
        DebugLog.i("New music: $listed releases listed, ${leads.size} by followed artists")
        change(save = true) { s ->
            s.copy(
                listedAt = now(),
                leads = leads.values.filter { it.key !in s.doneLeads },
                // Only the ones still listed need remembering.
                doneLeads = s.doneLeads.filterTo(LinkedHashSet()) { it in leads },
            )
        }
    }

    private suspend fun checkArtists(say: (String) -> Unit) {
        if (now() < state.pausedUntil) {
            DebugLog.i("New music: Spotify said to wait; not checking artists yet")
            return
        }
        val plan = planChecks(state, now())
        var checked = 0
        try {
            for (check in plan) {
                // A check takes one or two questions, so there has to be room for two.
                if (state.asked.count { now() - it < DAY_MS } + 2 > QUESTIONS_A_DAY) break
                say("Checking ${check.artist.name}…")
                if (check.leads.isNotEmpty()) followLeads(check) else checkFully(check.artist)
                checked++
            }
        } catch (e: SpotifyException) {
            if (e.status != 429) throw e
            val wait = (e.retryAfterSeconds ?: DEFAULT_PAUSE_S).coerceIn(60L, MAX_PAUSE_S)
            DebugLog.e("New music: Spotify limits these checks, waiting $wait s (${e.reason ?: "rate limit"}), ${state.asked.size} asked in 24 hours")
            change(save = true) { it.copy(pausedUntil = now() + wait * 1000L) }
        } finally {
            DebugLog.i("New music: checked $checked of ${plan.size} artists waiting, ${state.releases.size} releases known")
        }
    }

    /** Looks up what MusicBrainz said is new. If it's clear what kind of release it is, one question is enough. */
    private suspend fun followLeads(check: ArtistCheck) {
        val kinds = check.leads.map { it.single }.distinct()
        if (kinds.size == 1 && kinds[0] != null) {
            collect(ask(check.artist, if (kinds[0] == true) "single" else "album"))
        } else {
            checkFully(check.artist)
        }
        val done = check.leads.mapTo(HashSet()) { it.key }
        change(save = true) { s -> s.copy(leads = s.leads.filter { it.key !in done }, doneLeads = s.doneLeads + done) }
    }

    /**
     * Spotify gives ten releases at a time, albums before singles. When there are more than ten in
     * all, the newest single may not be among them, so singles are asked for by themselves too.
     */
    private suspend fun checkFully(artist: FollowedArtist) {
        val first = ask(artist, "album,single")
        collect(first)
        if (first.total > first.releases.size) collect(ask(artist, "single"))
        change(save = true) { s -> s.copy(artists = s.artists.map { if (it.id == artist.id) it.copy(checkedAt = now()) else it }) }
    }

    private suspend fun ask(artist: FollowedArtist, groups: String): ReleasePage {
        if (gapMs > 0) delay(gapMs)
        // Counted before asking: a question Spotify turns away counts for it as well.
        change { it.copy(asked = it.asked + now()) }
        return sources.artistReleases(artist.id, groups)
    }

    /** Loads the songs of the releases on [page] that are new enough and not known yet. */
    private suspend fun collect(page: ReleasePage) {
        val oldest = today().minusDays(KEEP_DAYS.toLong())
        for (info in page.releases) {
            val day = releaseDay(info.date) ?: continue
            if (day < oldest || state.releases.any { it.id == info.id }) continue
            if (gapMs > 0) delay(gapMs)
            val release = sources.release(info.id)
            if (release.songs.isEmpty()) continue
            change(save = true) { s -> s.copy(releases = addRelease(s.releases, release)) }
        }
    }

    companion object {
        /** The longest time the page can show. */
        const val KEEP_DAYS = 30
        /** Spotify doesn't say how many it allows. Other people's apps were cut off after about 100 in a day. */
        const val QUESTIONS_A_DAY = 80
        /** Most artists take two questions. */
        const val ARTISTS_A_DAY = QUESTIONS_A_DAY / 2
        internal const val DAY_MS = 24 * 3_600_000L
        /** An artist isn't checked again within this time, however few there are. */
        internal const val CHECK_AGAIN_MS = 20 * 3_600_000L
        private const val LISTS_AGE_MS = 12 * 3_600_000L
        private const val ASK_AGAIN_MS = 30 * DAY_MS
        private const val MATCH_AT_ONCE = 50
        private const val LIST_DAYS = 8
        private const val DEFAULT_PAUSE_S = 3_600L
        private const val MAX_PAUSE_S = 48 * 3_600L
    }
}

/** An artist to check in Spotify next, and what MusicBrainz says is new by them, if anything. */
internal class ArtistCheck(val artist: FollowedArtist, val leads: List<Lead>)

/**
 * Who to check in Spotify, most promising first: artists with something new in MusicBrainz's list,
 * newest first. Then the ones that MusicBrainz doesn't have and that were never checked, because
 * nothing at all is known about those. Then the rest, longest waiting first, two that MusicBrainz
 * doesn't have for every one that it does, so that both keep moving.
 */
internal fun planChecks(state: NewMusicState, now: Long): List<ArtistCheck> {
    val byId = state.artists.associateBy { it.id }
    val withLeads = state.leads.groupBy { it.artistId }
        .mapNotNull { (id, leads) -> byId[id]?.let { ArtistCheck(it, leads) } }
        .sortedByDescending { check -> check.leads.maxOf { it.date } }
    val (known, unknown) = state.artists
        .filter { it.id !in state.leads.mapTo(HashSet()) { l -> l.artistId } && now - it.checkedAt > NewMusicFinder.CHECK_AGAIN_MS }
        .sortedBy { it.checkedAt }
        .partition { it.musicBrainzId != null }
    val rest = ArrayList<FollowedArtist>(known.size + unknown.size)
    val (new, before) = unknown.partition { it.checkedAt == 0L }
    rest += new
    val a = ArrayDeque(before)
    val b = ArrayDeque(known)
    while (a.isNotEmpty() || b.isNotEmpty()) {
        repeat(2) { a.removeFirstOrNull()?.let(rest::add) }
        b.removeFirstOrNull()?.let(rest::add)
    }
    return withLeads + rest.map { ArtistCheck(it, emptyList()) }
}

/**
 * Adds [release], newest first. Spotify often has a clean and an explicit copy of the same
 * release. Only one of those is kept: the explicit one, which is the original.
 */
internal fun addRelease(all: List<Release>, release: Release): List<Release> {
    fun Release.sameAs(o: Release) = name.equals(o.name, ignoreCase = true) && date == o.date && artistIds == o.artistIds && songs.size == o.songs.size
    fun Release.explicitSongs() = songs.count { it.explicit == true }
    val twin = all.firstOrNull { it.sameAs(release) }
    if (twin != null && twin.explicitSongs() >= release.explicitSongs()) return all
    return (all - setOfNotNull(twin) + release).sortedByDescending { it.date }
}
