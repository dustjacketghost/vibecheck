package app.vibecheck.session

import app.vibecheck.data.DebugLog
import app.vibecheck.data.PlaylistCache
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.PlaylistEntry
import app.vibecheck.spotify.PlaylistPage
import app.vibecheck.spotify.Spotify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Works out what changed in a long playlist since its songs were saved, without loading all of it.
 *
 * Taking a song out moves every song after it up one place. So by looking at a few songs here and
 * there and seeing how far they've moved, it can close in on the exact places songs were taken out
 * of, the way you'd find a name in a phone book. Songs added at the end are simply loaded.
 *
 * It can only follow songs being taken out and songs being added at the end. Anything else, such as
 * songs added in the middle, gives null, and then every song has to be loaded.
 */
internal class PlaylistChanges(
    private val client: Spotify,
    private val playlist: Playlist,
    private val saved: PlaylistCache.Saved,
    private val oldTotal: Int,
) {
    /** The playlist as it is now: its songs, and how many items it holds. */
    class Current(val entries: List<PlaylistEntry>, val total: Int)

    /** Some items of the playlist now, found among the saved ones in places [start] until [end], without those in [removed]. */
    private class Match(val start: Int, val end: Int, val removed: List<Int>)

    /** Thrown when the changes can't be followed. Never leaves this class. */
    private class CantFollow(message: String) : Exception(message)

    /** The link of the song saved in each place. Null for an item Spotify couldn't play. */
    private val old = arrayOfNulls<String>(oldTotal)
    /** The places each song was saved in, lowest first. */
    private val places = HashMap<String, MutableList<Int>>()
    /** Saved places whose songs are gone. */
    private val removed = sortedSetOf<Int>()
    private var newTotal = 0
    private var looksLeft = 0

    /** The playlist's songs now, or null if they all have to be loaded. */
    suspend fun find(say: (String) -> Unit): Current? = try {
        follow(say)
    } catch (e: CantFollow) {
        DebugLog.i("Can't load only what changed: ${e.message}")
        null
    }

    private suspend fun follow(say: (String) -> Unit): Current {
        if (oldTotal < WORTH_IT || saved.entries.isEmpty()) throw CantFollow("the playlist is short enough to load whole")
        withContext(Dispatchers.Default) {
            for (e in saved.entries) {
                if (e.position !in old.indices) throw CantFollow("the saved copy doesn't add up")
                old[e.position] = e.track.uri
                places.getOrPut(e.track.uri) { mutableListOf() } += e.position
            }
        }
        val first = client.playlistPage(playlist.id, 0)
        newTotal = first.total
        if (newTotal < WORTH_IT) throw CantFollow("the playlist is short enough to load whole")
        // Past this many looks, loading everything would be about as quick.
        looksLeft = newTotal / 200 + 1

        // Near the end first, going further back if everything there is new.
        var tailAt = minOf(newTotal, oldTotal) - PAGE
        var step = PAGE
        var tail: PlaylistPage
        var tailMatch: Match?
        while (true) {
            tail = look(tailAt, PAGE)
            tailMatch = match(tail, tailAt, SURE, 0, oldTotal - tailAt - SURE)
            if (tailMatch != null) break
            tailAt -= step
            step *= 2
            if (tailAt < PAGE) throw CantFollow("too much changed near the end")
        }
        val tailStart = checkNotNull(tailMatch).start

        val head = match(first, 0, PAGE, 0, tailStart - tailAt) ?: throw CantFollow("songs were added or moved near the start")
        (0 until head.start).forEach { removed += it }
        removed += head.removed
        // The middle is looked at even if the numbers add up, in case songs were moved around.
        compare(PAGE, head.end, tailAt, tailStart, lookAnyway = true)
        if (tailStart - removed.size != tailAt) throw CantFollow("the numbers don't add up")

        val stayed = withContext(Dispatchers.Default) {
            PlaylistCache.without(saved.entries.filter { it.position < tailStart }, removed.toIntArray())
        }
        val rest = tailAt + tail.itemCount
        if (rest >= newTotal) return Current(stayed + tail.entries, newTotal)
        say("Adding new songs…")
        val (fresh, total) = client.playlistEntries(playlist.id, from = rest) { done, of ->
            if (of > 0) say("Adding new songs… $done of $of")
        }
        if (total != newTotal) throw CantFollow("the playlist changed again meanwhile")
        return Current(stayed + tail.entries + fresh, total)
    }

    /**
     * Finds which saved songs from [oldFrom] until [oldTo] are gone, given that the ones left are
     * now in places [from] until [to].
     */
    private suspend fun compare(from: Int, oldFrom: Int, to: Int, oldTo: Int, lookAnyway: Boolean = false) {
        val size = to - from
        val gone = (oldTo - oldFrom) - size
        if (gone < 0) throw CantFollow("songs were added or moved before the end")
        if (size == 0) {
            (oldFrom until oldTo).forEach { removed += it }
            return
        }
        if (gone == 0 && !lookAnyway) return
        val whole = size <= PAGE
        val at = if (whole) from else from + (size - LOOK) / 2
        val count = if (whole) size else LOOK
        val found = match(look(at, count), at, count, oldFrom - from, oldTo - to)
            ?: throw CantFollow("songs were added or moved before the end")
        removed += found.removed
        compare(from, oldFrom, at, found.start)
        compare(at + count, found.end, to, oldTo)
    }

    private suspend fun look(at: Int, count: Int): PlaylistPage {
        if (looksLeft-- <= 0) throw CantFollow("songs left from too many places")
        val page = client.playlistPage(playlist.id, at, count)
        if (page.total != newTotal || page.itemCount != count) throw CantFollow("the playlist changed again meanwhile")
        return page
    }

    /**
     * Finds the first [count] items of [page], which starts at place [at], among the saved songs.
     * Songs only ever move up, here by at least [least] and at most [most] places. Null if they
     * aren't there in the same order.
     */
    private fun match(page: PlaylistPage, at: Int, count: Int, least: Int, most: Int): Match? {
        val now = arrayOfNulls<String>(count)
        page.entries.forEach { if (it.position - at in now.indices) now[it.position - at] = it.track.uri }
        val lead = now.indexOfFirst { it != null }
        if (lead < 0) return null
        val end = minOf(at + count + most, oldTotal)
        return places[now[lead]].orEmpty()
            .filter { it - lead - at in least..most }
            .mapNotNull { place ->
                val start = place - lead
                if ((start until place).any { old[it] != null }) return@mapNotNull null
                val skipped = mutableListOf<Int>()
                var next = place
                for (i in lead until count) {
                    while (next < end && old[next] != now[i]) skipped += next++
                    if (next >= end) return@mapNotNull null
                    next++
                }
                Match(start, next, skipped)
            }
            // A song can be in the playlist twice. The place where the songs around it fit best is the right one.
            .minByOrNull { it.removed.size }
    }

    private companion object {
        const val PAGE = 100
        /** How many songs to look at in each place on the way to a removed one. */
        const val LOOK = 20
        /** How many songs in a row have to fit near the end to be sure they aren't new ones. */
        const val SURE = 50
        /** Shorter playlists load in a few requests anyway. */
        const val WORTH_IT = 300
    }
}
