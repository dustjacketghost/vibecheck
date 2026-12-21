package app.vibecheck.session

import app.vibecheck.data.DebugLog
import app.vibecheck.data.PlaylistCache
import app.vibecheck.spotify.NotLoggedInException
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.PlaylistEntry
import app.vibecheck.spotify.Spotify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Gets a playlist's songs: the copy saved on the phone if the playlist hasn't changed since, just
 * the new songs if it has only grown, and otherwise everything from Spotify, saved for next time.
 */
internal class PlaylistLoader(private val client: Spotify, private val cache: PlaylistCache) {

    /**
     * A playlist's songs in playlist order, the version tag they match and how many items the
     * playlist holds (songs Spotify can't play count too). [snapshot] is null when there's no
     * saved copy to keep in step: Spotify gave no version tag, or the playlist is empty.
     */
    class Loaded(val entries: List<PlaylistEntry>, val snapshot: String?, val total: Int)

    /** [reload] loads everything from Spotify even if the saved copy looks current. [say] gets progress to show. */
    suspend fun load(playlist: Playlist, reload: Boolean = false, say: (String) -> Unit = {}): Loaded {
        say("Checking ${playlist.name}…")
        val version = quietly { client.playlistVersion(playlist.id) }
        val snapshot = version?.snapshot
        val saved = if (reload) null else cache.load(playlist.id)

        if (saved != null && snapshot != null && saved.snapshot == snapshot) {
            val total = savedTotal(saved)
            val totalNow = version?.total
            if (totalNow == null || totalNow == total) {
                DebugLog.i("Using ${saved.entries.size} saved songs; the playlist hasn't changed")
                return Loaded(saved.entries, snapshot, total)
            }
            // The version tag VibeCheck saves after its own changes also covers songs added in
            // Spotify meanwhile, so a matching tag isn't enough. The size gives those away.
            DebugLog.i("The playlist holds $totalNow items but the saved copy has $total; checking what changed")
        }

        val topped = if (saved != null && snapshot != null) quietly { topUp(playlist, saved, say) } else null
        if (topped != null && snapshot != null) {
            val (entries, total) = topped
            cache.save(playlist.id, snapshot, total, entries)
            return Loaded(entries, snapshot, total)
        }

        DebugLog.i(
            when {
                reload -> "Reloading songs, as asked"
                snapshot == null -> "Couldn't get the playlist's version; loading songs"
                saved != null -> "The playlist changed since songs were saved; loading songs"
                else -> "No saved songs yet; loading songs"
            }
        )
        say("Loading songs…")
        val (entries, total) = client.playlistEntries(playlist.id) { done, of ->
            if (of > 0) say("Loading songs… $done of $of")
        }
        when {
            // Without a version tag these can't be checked next time, so they aren't saved. An older
            // copy stays, because it may well still be right, unless a fresh load was asked for.
            snapshot == null -> if (reload) cache.delete(playlist.id)
            entries.isNotEmpty() -> cache.save(playlist.id, snapshot, total, entries)
            else -> cache.delete(playlist.id)
        }
        return Loaded(entries, snapshot.takeIf { entries.isNotEmpty() }, total)
    }

    /** How many items the playlist held when [saved] was made. Older copies didn't keep it. */
    private fun savedTotal(saved: PlaylistCache.Saved): Int =
        if (saved.total >= 0) saved.total else (saved.entries.maxOfOrNull { it.position } ?: -1) + 1

    /**
     * When a playlist changed only by songs being added at the end, loads just those and adds
     * them to [saved]. Returns null, so everything gets loaded, if anything else might have
     * changed. To check, it compares the first, a middle, and the last saved page with Spotify:
     * if a song was removed or moved before the end, the songs after it sit in other places.
     */
    private suspend fun topUp(
        playlist: Playlist,
        saved: PlaylistCache.Saved,
        say: (String) -> Unit,
    ): Pair<List<PlaylistEntry>, Int>? {
        val oldTotal = savedTotal(saved)
        if (oldTotal < 300 || saved.entries.isEmpty()) return null
        say("Checking for new songs…")
        val savedUris = withContext(Dispatchers.Default) { saved.entries.associate { it.position to it.track.uri } }
        val lastOffset = ((oldTotal - 1) / 100) * 100
        var newTotal = 0
        for (offset in listOf(0, (oldTotal / 200) * 100, lastOffset).distinct()) {
            val page = client.playlistPage(playlist.id, offset)
            if (offset == lastOffset) newTotal = page.total
            val end = minOf(offset + page.itemCount, oldTotal)
            val expected = savedUris.filterKeys { it in offset until end }
            val actual = page.entries.filter { it.position < end }.associate { it.position to it.track.uri }
            if (page.itemCount < minOf(100, oldTotal - offset) || expected != actual) {
                DebugLog.i("Songs were removed or moved in the playlist, not just added at the end")
                return null
            }
        }
        if (newTotal < oldTotal) return null
        val added = newTotal - oldTotal
        DebugLog.i("The playlist grew from $oldTotal to $newTotal items; loading only the new ones")
        if (added == 0) return saved.entries to oldTotal
        say("Adding $added new songs…")
        val (fresh, total) = client.playlistEntries(playlist.id, from = oldTotal) { done, of ->
            if (of > 0) say("Adding new songs… $done of $of")
        }
        return (saved.entries + fresh) to total
    }
}

/**
 * Knows which songs a playlist holds, so a kept song isn't added to it a second time. That
 * matters for Undo: Spotify takes out every copy of a song at once, so taking back a keep would
 * also remove a copy that was there before.
 *
 * The list is loaded the first time it's needed. If it can't be loaded, every answer is "not
 * there", and songs are added without checking, which at worst leaves a song in twice.
 */
internal class PlaylistContents(
    private val client: Spotify,
    private val loader: PlaylistLoader,
    private val playlist: Playlist,
) {
    /** Where each song sits, by song link. Null until loaded. */
    private var places: MutableMap<String, Int>? = null
    private var total = 0
    private var failures = 0

    /** True if the playlist holds [uri] right now. */
    suspend fun has(uri: String): Boolean {
        val place = places()?.get(uri) ?: return false
        // The list may be a little out of date, and wrongly skipping a keep would lose the song.
        // So a yes only counts once Spotify confirms the song still sits in that place.
        if (sitsAt(uri, place)) return true
        // It doesn't, so the playlist was changed somewhere else and places have moved. The list
        // is loaded again and the song looked for once more.
        places = null
        val placeNow = places()?.get(uri) ?: return false
        val still = sitsAt(uri, placeNow)
        if (!still) places?.remove(uri)
        return still
    }

    private suspend fun sitsAt(uri: String, place: Int): Boolean =
        quietly { client.playlistPage(playlist.id, place, limit = 1).entries.any { it.track.uri == uri } } == true

    /** Call after adding [uri] to the end of the playlist. */
    fun added(uri: String) {
        val known = places ?: return
        if (uri !in known) known[uri] = total
        total++
    }

    /** Call after taking every copy of [uri] out of the playlist. */
    fun removed(uri: String) {
        val known = places ?: return
        if (known.remove(uri) != null) total = (total - 1).coerceAtLeast(0)
    }

    private suspend fun places(): MutableMap<String, Int>? {
        places?.let { return it }
        if (failures >= MAX_FAILURES) return null
        try {
            val loaded = loader.load(playlist)
            total = loaded.total
            places = withContext(Dispatchers.Default) {
                HashMap<String, Int>(loaded.entries.size * 2).apply {
                    loaded.entries.forEach { if (it.track.uri !in this) put(it.track.uri, it.position) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NotLoggedInException) {
            throw e
        } catch (e: Exception) {
            failures++
            DebugLog.e("Couldn't check which songs the kept-songs playlist already holds", e)
        }
        return places
    }

    private companion object {
        /** After this many failed tries the list is left alone for the rest of the session. */
        const val MAX_FAILURES = 2
    }
}

/** Runs [block], giving null if it fails for any reason but a lost login. */
internal suspend fun <T> quietly(block: suspend () -> T): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: NotLoggedInException) {
    throw e
} catch (_: Exception) {
    null
}
