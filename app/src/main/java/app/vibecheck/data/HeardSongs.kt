package app.vibecheck.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * For each playlist, the songs you've already kept or skipped that are still in it. Listen
 * leaves these out, so a session only plays songs still to hear, in any order.
 *
 * It's a small file per playlist with one song per line, apart from History on purpose:
 * History's limits and Clear history mustn't bring songs back into Listen. Nothing here is
 * ever sent to Spotify.
 */
class HeardSongs(private val dir: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "heard-songs"))

    /** The songs (Spotify URIs) already kept or skipped in [playlistId]. */
    suspend fun load(playlistId: String): Set<String> = locked { read(playlistId) }

    suspend fun count(playlistId: String): Int = load(playlistId).size

    suspend fun add(playlistId: String, uri: String) = locked {
        dir.mkdirs()
        // Added to the end, so a long list isn't written out again for every song.
        fileFor(playlistId).appendText(uri + "\n")
    }

    /** The same for several songs at once. Returns the ones that weren't on the list yet, for an Undo. */
    suspend fun addAll(playlistId: String, uris: Collection<String>): Set<String> = locked {
        val new = uris.toSet() - read(playlistId)
        if (new.isNotEmpty()) {
            dir.mkdirs()
            fileFor(playlistId).appendText(new.joinToString("\n", postfix = "\n"))
        }
        new
    }

    /** Takes back [addAll]. */
    suspend fun removeAll(playlistId: String, uris: Set<String>) = locked {
        val songs = read(playlistId)
        val left = songs - uris
        if (left.size != songs.size) write(playlistId, left)
    }

    /** Lets [uri] play again in [playlistId], after an Undo. */
    suspend fun remove(playlistId: String, uri: String) = locked {
        val songs = read(playlistId)
        if (uri in songs) write(playlistId, songs - uri)
    }

    /**
     * Forgets the songs that aren't in [inPlaylist] any more, such as ones taken out in Spotify,
     * and returns the ones that are left.
     */
    suspend fun keepOnly(playlistId: String, inPlaylist: Set<String>): Set<String> = locked {
        val songs = read(playlistId)
        val left = songs.filterTo(LinkedHashSet()) { it in inPlaylist }
        if (left.size != songs.size) write(playlistId, left)
        left
    }

    /** Start over: every song in [playlistId] plays again. */
    suspend fun clear(playlistId: String) = locked {
        fileFor(playlistId).delete()
        Unit
    }

    suspend fun clearAll() = locked {
        dir.listFiles()?.forEach { it.delete() }
        Unit
    }

    /** Every playlist's list, by playlist id, for a backup. */
    suspend fun all(): Map<String, List<String>> = locked {
        dir.listFiles().orEmpty()
            .filter { it.name.endsWith(".txt") }
            .sortedBy { it.name }
            .associate { it.name.removeSuffix(".txt").let { id -> id to read(id).toList() } }
    }

    /** Swaps every list for the ones in a backup. */
    suspend fun replaceAll(lists: Map<String, List<String>>) = locked {
        dir.listFiles()?.forEach { it.delete() }
        lists.forEach { (playlistId, songs) ->
            write(playlistId, songs.filterTo(LinkedHashSet()) { it.isNotBlank() && '\n' !in it })
        }
    }

    private fun read(playlistId: String): Set<String> {
        val file = fileFor(playlistId)
        if (!file.exists()) return emptySet()
        return file.readLines().filterTo(LinkedHashSet()) { it.isNotBlank() }
    }

    private fun write(playlistId: String, songs: Set<String>) {
        val file = fileFor(playlistId)
        if (songs.isEmpty()) {
            file.delete()
            return
        }
        dir.mkdirs()
        // Written beside the real file and then swapped in, so the list is never left half-written.
        val draft = File(dir, file.name + ".tmp")
        draft.writeText(songs.joinToString("\n", postfix = "\n"))
        if (!draft.renameTo(file)) {
            file.writeText(draft.readText())
            draft.delete()
        }
    }

    private fun fileFor(playlistId: String) = File(dir, playlistId.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".txt")

    private suspend fun <T> locked(work: () -> T): T = withContext(Dispatchers.IO) { lock.withLock { work() } }

    private companion object {
        /** One for the whole app: the session and the home screen each hold their own HeardSongs. */
        val lock = Mutex()
    }
}
