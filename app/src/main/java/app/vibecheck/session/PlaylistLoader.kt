package app.vibecheck.session

import app.vibecheck.data.DebugLog
import app.vibecheck.data.MissingSong
import app.vibecheck.data.PlaylistCache
import app.vibecheck.data.PlaylistWatch
import app.vibecheck.spotify.NotLoggedInException
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.PlaylistEntry
import app.vibecheck.spotify.Spotify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Gets a playlist's songs: the copy saved on the phone if the playlist hasn't changed since, just
 * what changed if songs were only taken out or added at the end ([PlaylistChanges]), and otherwise
 * everything from Spotify, saved for next time.
 */
internal class PlaylistLoader(
    private val client: Spotify,
    private val cache: PlaylistCache,
    /** Told about songs that are gone. Null if nobody needs to know. */
    private val watch: PlaylistWatch? = null,
) {

    /**
     * A playlist's songs in playlist order, the version tag they match and how many items the
     * playlist holds (songs Spotify can't play count too). [snapshot] is null when there's no
     * saved copy to keep in step: Spotify gave no version tag, or the playlist is empty.
     */
    class Loaded(val entries: List<PlaylistEntry>, val snapshot: String?, val total: Int)

    /** [reload] loads everything from Spotify even if the saved copy looks current. [say] gets progress to show. */
    suspend fun load(playlist: Playlist, reload: Boolean = false, say: (String) -> Unit = {}): Loaded {
        say("Checking ${playlist.name}…")
        // The background check may be loading the same playlist. Waiting for it is quicker than doing it twice.
        return lockFor(playlist.id).withLock { loadNow(playlist, reload, say) }
    }

    private suspend fun loadNow(playlist: Playlist, reload: Boolean, say: (String) -> Unit): Loaded {
        // Asked before the copy is read, because reading it can write it again.
        val lastSeen = cache.lastSeen(playlist.id)
        val version = quietly { client.playlistVersion(playlist.id) }
        val snapshot = version?.snapshot
        val before = cache.load(playlist.id)
        val saved = if (reload) null else before

        if (saved != null && snapshot != null && saved.snapshot == snapshot) {
            val total = savedTotal(saved)
            val totalNow = version?.total
            if (totalNow == null || totalNow == total) {
                DebugLog.i("Using ${saved.entries.size} saved songs; the playlist hasn't changed")
                cache.stillRight(playlist.id)
                return Loaded(saved.entries, snapshot, total)
            }
            // The version tag VibeCheck saves after its own changes also covers songs added in
            // Spotify meanwhile, so a matching tag isn't enough. The size gives those away.
            DebugLog.i("The playlist holds $totalNow items but the saved copy has $total; checking what changed")
        }

        if (saved != null && snapshot != null) {
            say("Checking what changed…")
            val oldTotal = savedTotal(saved)
            val current = quietly { PlaylistChanges(client, playlist, saved, oldTotal).find(say) }
            if (current != null) {
                DebugLog.i("The playlist went from $oldTotal to ${current.total} items; loaded only what changed")
                noteMissing(playlist, saved, lastSeen, current.entries, current.total)
                cache.save(playlist.id, snapshot, current.total, current.entries)
                return Loaded(current.entries, snapshot, current.total)
            }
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
        noteMissing(playlist, before, lastSeen, entries, total)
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
     * Notes which saved songs aren't in the playlist any more: by name in the debug log, and for
     * [watch]. The saved copy is about to be replaced, and Spotify can't say what used to be there.
     */
    private suspend fun noteMissing(playlist: Playlist, before: PlaylistCache.Saved?, lastSeen: Long, now: List<PlaylistEntry>, total: Int) {
        if (before == null) return
        val unplayable = morePlayableBefore(before.entries, savedTotal(before), now, total)
        withContext(Dispatchers.Default) { missingNote(playlist.name, before.entries, now, unplayable) }
            ?.let { DebugLog.i(it) }
        watch?.compare(playlist, before.entries, lastSeen, now, unplayable)
    }

    /**
     * Puts [song] back in its playlist, where it was as nearly as that's known. The saved copy gets it
     * too if it was up to date, so the next Listen doesn't have to look for what changed.
     */
    suspend fun putBack(song: MissingSong) = lockFor(song.playlistId).withLock {
        val id = song.playlistId
        val saved = cache.load(id)
        val version = client.playlistVersion(id)
        val total = version?.total
        // The playlist may be shorter now than when the song was found missing.
        val place = if (total == null) song.place else minOf(song.place, total)
        val snapshot = client.addToPlaylist(id, song.entry.track.uri, place)
        if (saved == null || snapshot == null || total == null) return@withLock
        if (saved.snapshot != version.snapshot || savedTotal(saved) != total) return@withLock
        val (before, after) = saved.entries.partition { it.position < place }
        val entry = song.entry.copy(position = place, addedAt = java.time.Instant.now().toString())
        cache.save(id, snapshot, total + 1, before + entry + after.map { it.copy(position = it.position + 1) })
    }

    companion object {
        /** One for each playlist, shared by the whole app, so its saved copy is only loaded or changed once at a time. */
        private val locks = ConcurrentHashMap<String, Mutex>()

        private fun lockFor(playlistId: String) = locks.getOrPut(playlistId) { Mutex() }

        /** Songs Spotify stops offering stay in the playlist but can't be played, so they look gone too. */
        private fun morePlayableBefore(saved: List<PlaylistEntry>, savedTotal: Int, now: List<PlaylistEntry>, total: Int) =
            total - now.size > savedTotal - saved.size

        /** The debug log is kept small, so a playlist that was emptied mustn't fill it. */
        private const val MOST_NAMED = 50

        /**
         * The line for the debug log that names the songs in [saved] that aren't in [now]. Null if none
         * are missing. [unplayable] when some may still be there but can't be played.
         */
        fun missingNote(name: String, saved: List<PlaylistEntry>, now: List<PlaylistEntry>, unplayable: Boolean): String? {
            val uris = now.mapTo(HashSet()) { it.track.uri }
            val missing = saved.filter { it.track.uri !in uris }.distinctBy { it.track.uri }
            if (missing.isEmpty()) return null
            return (if (missing.size == 1) "1 saved song is" else "${missing.size} saved songs are") + " no longer in $name" +
                (if (unplayable) ", or Spotify can't play them any more" else "") + ": " +
                missing.take(MOST_NAMED).joinToString("; ") {
                    "${it.track.name} by ${it.track.artists} (was number ${it.position + 1}, ${it.track.id})"
                } +
                (if (missing.size > MOST_NAMED) "; and ${missing.size - MOST_NAMED} more" else "")
        }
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
