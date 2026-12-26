package app.vibecheck.newmusic

import app.vibecheck.spotify.Artist
import app.vibecheck.spotify.Release
import app.vibecheck.spotify.ReleaseInfo
import app.vibecheck.spotify.ReleasePage
import app.vibecheck.spotify.SpotifyException
import app.vibecheck.spotify.Track
import kotlinx.coroutines.test.runTest
import java.io.File
import java.io.IOException
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val TODAY: LocalDate = LocalDate.of(2026, 12, 26)
private const val HOUR = 3_600_000L
private const val DAY = 24 * HOUR

private fun release(id: String, date: String, artist: String, explicit: Boolean? = null, name: String = id, songs: Int = 1) = Release(
    id, name, "Artist $artist", listOf(artist), "single", date, "https://covers/$id",
    (1..songs).map { Track("$id-$it", "spotify:track:$id-$it", "Song $it", "Artist $artist", 200_000, "https://covers/$id", explicit, listOf(artist)) },
)

/** A pretend Spotify and MusicBrainz, which note every question. */
private class PretendSources : NewMusicSources {
    var followed = listOf<String>()
    /** What each artist has in Spotify, newest first. */
    val releases = mutableMapOf<String, List<Release>>()
    val inMusicBrainz = mutableMapOf<String, String>()
    var listed = listOf<ListedRelease>()
    var musicBrainzWorks = true
    /** Spotify turns away every artist question after this many. */
    var limit = Int.MAX_VALUE
    val asked = mutableListOf<String>()

    override suspend fun followedArtists() = followed.map { Artist(it, "Artist $it") }

    override suspend fun artistReleases(artistId: String, groups: String): ReleasePage {
        if (asked.size >= limit) throw SpotifyException(429, "QUOTA_EXCEEDED", "Too many requests", 7_200L)
        asked += "$artistId $groups"
        val all = releases[artistId].orEmpty().filter { it.type in groups.split(',') }.sortedBy { it.type }
        return ReleasePage(all.take(10).map { ReleaseInfo(it.id, it.date) }, all.size)
    }

    override suspend fun release(id: String) = releases.values.flatten().first { it.id == id }

    override suspend fun musicBrainzIds(spotifyIds: List<String>): Map<String, String> {
        if (!musicBrainzWorks) throw IOException("busy")
        return inMusicBrainz.filterKeys { it in spotifyIds }
    }

    override suspend fun listedReleases(until: LocalDate, days: Int): List<ListedRelease> {
        if (!musicBrainzWorks) throw IOException("busy")
        return listed.filter { LocalDate.parse(it.date).let { d -> d <= until && d >= until.minusDays(days.toLong()) } }
    }
}

/** Finding new music: who gets checked, in which order, and what's remembered. */
class NewMusicTest {
    private val sources = PretendSources()
    private var state = NewMusicState()
    private var clock = 1_000 * DAY
    private var today = TODAY

    private suspend fun check(refresh: Boolean = false) {
        NewMusicFinder(sources, state, { clock }, { today }, gapMs = 0) { s, _ -> state = s }.run(refresh)
    }

    @Test fun findsRecentReleasesOnly() = runTest {
        sources.followed = listOf("a", "b")
        sources.releases["a"] = listOf(release("new", "2026-12-24", "a"), release("old", "2026-11-01", "a"), release("ancient", "1999", "a"))
        sources.releases["b"] = listOf(release("newer", "2026-12-25", "b"))
        check()
        assertEquals(listOf("newer", "new"), state.releases.map { it.id })
        assertEquals(clock, state.checkedAt)
    }

    @Test fun artistsWithSomethingListedGoFirst() = runTest {
        sources.followed = listOf("a", "b", "c", "d")
        sources.inMusicBrainz += mapOf("c" to "mb-c", "d" to "mb-d")
        sources.listed = listOf(
            ListedRelease("g1", listOf("mb-stranger"), "2026-12-25", true),
            ListedRelease("g2", listOf("mb-d"), "2026-12-20", true),
        )
        sources.releases["d"] = listOf(release("hit", "2026-12-20", "d"))
        check()
        // The one that's listed, with one question. Then the two MusicBrainz lacks, then the other one it has.
        assertEquals(listOf("d single", "a album,single", "b album,single", "c album,single"), sources.asked)
        assertEquals(listOf("hit"), state.releases.map { it.id })
        assertTrue(state.leads.isEmpty())

        // The same listing isn't looked up a second time.
        sources.asked.clear()
        clock += 13 * HOUR
        check()
        assertEquals(listOf("d album,single"), sources.asked)
    }

    @Test fun artistsNobodyKnowsAnythingAboutGoBeforeTheOthers() {
        val artists = (1..3).map { FollowedArtist("known-$it", "", musicBrainzId = "mb-$it") } +
            (1..3).map { FollowedArtist("new-$it", "") } + FollowedArtist("seen", "", checkedAt = 1)
        val order = planChecks(NewMusicState(artists = artists), now = 100 * DAY).map { it.artist.id }
        assertEquals(listOf("new-1", "new-2", "new-3", "seen", "known-1", "known-2", "known-3"), order)
    }

    @Test fun saysHowFarTheChecksHaveCome() {
        val listed = (1..600).map { FollowedArtist("k$it", "", musicBrainzId = "mb$it") }
        val others = (1..217).map { FollowedArtist("u$it", "", checkedAt = if (it <= 20) 1 else 0) }
        assertNull(checkedSoFar(NewMusicState()))
        assertEquals("Checked 20 of the 817 artists you follow so far, about 40 a day.", checkedSoFar(NewMusicState(artists = listed + others)))
        val state = NewMusicState(artists = listed + others, listedAt = 1, leads = listOf(Lead("g/k1", "k1", "2026-12-20", true), Lead("g/k2", "k2", "2026-12-20", true)))
        assertEquals(
            "MusicBrainz's list of new releases covers 600 of the 817 artists you follow. 2 of them have something new that's still to be looked up. " +
                "It doesn't have the other 217. Those are checked in Spotify one by one, about 40 a day: 20 of 217 so far.",
            checkedSoFar(state),
        )
    }

    @Test fun worksWithoutMusicBrainz() = runTest {
        sources.followed = listOf("a")
        sources.musicBrainzWorks = false
        sources.releases["a"] = listOf(release("new", "2026-12-24", "a"))
        check()
        assertEquals(listOf("new"), state.releases.map { it.id })
    }

    @Test fun staysUnderTheDailyNumberAndCarriesOnTheNextDay() = runTest {
        sources.followed = (1..200).map { "artist-$it" }
        check()
        val first = sources.asked.toList()
        assertTrue(first.size in 70..NewMusicFinder.QUESTIONS_A_DAY, "${first.size} questions")
        clock += 6 * HOUR
        check()
        assertEquals(first, sources.asked, "Nothing more the same day")
        clock += DAY
        check()
        val second = sources.asked.drop(first.size)
        assertTrue(second.size >= 70)
        assertTrue(second.none { it in first }, "The next day goes on with artists that weren't checked yet")
        clock += 2 * DAY
        check()
        assertEquals(200, state.artists.count { it.checkedAt > 0 }.coerceAtLeast(sources.asked.toSet().size))
    }

    @Test fun waitsWhenSpotifySaysSoAndKeepsWhatWasFound() = runTest {
        sources.followed = listOf("a", "b", "c")
        sources.releases["a"] = listOf(release("new", "2026-12-24", "a"))
        sources.limit = 1
        check()
        assertEquals(listOf("new"), state.releases.map { it.id })
        assertEquals(clock + 2 * HOUR, state.pausedUntil)
        sources.limit = Int.MAX_VALUE
        clock += HOUR
        check()
        assertEquals(1, sources.asked.size, "Still waiting")
        clock += 2 * HOUR
        check()
        assertEquals(3, sources.asked.size)
    }

    @Test fun otherProblemsAreReported() = runTest {
        sources.followed = listOf("a")
        val broken = object : NewMusicSources by sources {
            override suspend fun artistReleases(artistId: String, groups: String): ReleasePage = throw SpotifyException(0, "NETWORK", "No connection")
        }
        assertFailsWith<SpotifyException> {
            NewMusicFinder(broken, state, { clock }, { today }, gapMs = 0) { s, _ -> state = s }.run()
        }
        assertEquals(0L, state.artists.single().checkedAt, "The artist still has to be checked")
    }

    @Test fun singlesAreAskedForWhenAlbumsCrowdThemOut() = runTest {
        sources.followed = listOf("a")
        sources.releases["a"] = (1..12).map { release("album-$it", "2010-01-0${it % 9 + 1}", "a").copy(type = "album") } + release("single", "2026-12-24", "a")
        check()
        assertEquals(listOf("a album,single", "a single"), sources.asked)
        assertEquals(listOf("single"), state.releases.map { it.id })
    }

    @Test fun unfollowingTakesTheirReleasesAway() = runTest {
        sources.followed = listOf("a", "b")
        sources.releases["a"] = listOf(release("from-a", "2026-12-24", "a"))
        sources.releases["b"] = listOf(release("from-b", "2026-12-24", "b"))
        check()
        sources.followed = listOf("b")
        clock += HOUR
        check(refresh = true)
        assertEquals(listOf("from-b"), state.releases.map { it.id })
    }

    @Test fun oldReleasesAreForgotten() = runTest {
        sources.followed = listOf("a")
        sources.releases["a"] = listOf(release("new", "2026-12-24", "a"))
        check()
        today = TODAY.plusDays(40)
        clock += 40 * DAY
        check()
        assertTrue(state.releases.isEmpty())
    }

    @Test fun theExplicitCopyIsTheOneThatStays() {
        val clean = release("clean", "2026-12-24", "a", explicit = false, name = "Same")
        val explicit = release("explicit", "2026-12-24", "a", explicit = true, name = "Same")
        assertEquals(listOf("explicit"), addRelease(addRelease(emptyList(), clean), explicit).map { it.id })
        assertEquals(listOf("explicit"), addRelease(addRelease(emptyList(), explicit), clean).map { it.id })
        assertEquals(2, addRelease(listOf(clean), release("other", "2026-12-24", "a", name = "Other")).size)
    }

    @Test fun thePageShowsTheDaysPicked() {
        val all = listOf("2026-12-27", "2026-12-26", "2026-12-19", "2026-12-18", "2026-12").map { release("r$it", it, "a") }
        assertEquals(listOf("2026-12-26", "2026-12-19"), all.fromLast(7, TODAY).map { it.date })
        assertNull(releaseDay("2026"))
    }

    @Test fun followingFromTheAppUpdatesTheList() {
        val before = NewMusicState(
            artists = listOf(FollowedArtist("a", "Ann", checkedAt = 5), FollowedArtist("b", "Bo")),
            leads = listOf(Lead("g/a", "a", "2026-12-20", true), Lead("g/b", "b", "2026-12-20", true)),
            releases = listOf(release("ra", "2026-12-24", "a"), release("rb", "2026-12-23", "b")),
        )
        assertEquals(before, before.withFollow(Artist("a", "Ann"), follow = true))
        assertEquals(listOf("a", "b", "c"), before.withFollow(Artist("c", "Cy"), follow = true).artists.map { it.id })
        val after = before.withFollow(Artist("a", "Ann"), follow = false)
        assertEquals(listOf("b"), after.artists.map { it.id })
        assertEquals(listOf("b"), after.leads.map { it.artistId })
        assertEquals(listOf("rb"), after.releases.map { it.id })
    }

    @Test fun everythingIsSavedAndReadBack() {
        val file = File.createTempFile("new-music", ".json")
        try {
            val full = NewMusicState(
                artists = listOf(FollowedArtist("a", "Artist \"A\"", "mb-a", 1, 2), FollowedArtist("b", "B")),
                followedAt = 3, listedAt = 4,
                leads = listOf(Lead("g/a", "a", "2026-12-20", true), Lead("h/a", "a", "2026-12-21", null)),
                doneLeads = setOf("x/a"),
                releases = listOf(release("r", "2026-12-24", "a", explicit = true, songs = 2), release("s", "2026-12-23", "a").copy(imageUrl = null, songs = release("s", "2026-12-23", "a").songs.map { it.copy(imageUrl = null) })),
                asked = listOf(5, 6), pausedUntil = 7, checkedAt = 8,
            )
            val store = NewMusicStore(file)
            store.save(full)
            assertEquals(full, store.load())
            file.writeText("{broken")
            assertEquals(NewMusicState(), store.load())
            store.clear()
            assertEquals(NewMusicState(), store.load())
        } finally {
            file.delete()
        }
    }
}
