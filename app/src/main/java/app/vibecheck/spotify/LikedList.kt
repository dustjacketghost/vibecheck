package app.vibecheck.spotify

/**
 * Presents Liked Songs as a playlist, so the songs saved on the phone, and working out what
 * changed since, work the same for both.
 *
 * Spotify lists Liked Songs with the newest first and gives them no version tag. Turned around,
 * the oldest first, a newly liked song is one added at the end, which is the change that's
 * quickest to follow. The number of songs together with the newest one does for a version tag:
 * liking a song changes both, and unliking one changes the number.
 *
 * [newestFirst] asks Spotify for the songs from a place in its own order, at most [MOST] at once.
 */
class LikedList(private val newestFirst: suspend (offset: Int, limit: Int) -> PlaylistPage) {
    /** How many songs there were at the last look. Places can't be turned around without it. */
    @Volatile
    private var size: Int? = null

    /** One small request. */
    suspend fun version(): PlaylistVersion {
        val page = newestFirst(0, 1)
        size = page.total
        return PlaylistVersion(versionTag(page.total, page.entries.firstOrNull()), page.total)
    }

    /** The songs from [offset], counted from the oldest. */
    suspend fun page(offset: Int, limit: Int): PlaylistPage {
        repeat(TRIES) {
            val total = size ?: newestFirst(0, 1).total.also { size = it }
            val count = minOf(limit, total - offset)
            if (count <= 0) return PlaylistPage(emptyList(), 0, total)
            val end = total - offset
            var at = end - count
            val found = ArrayList<PlaylistEntry>(count)
            while (at < end) {
                val part = newestFirst(at, minOf(MOST, end - at))
                if (part.total != total) {
                    // A song was liked or unliked meanwhile, so every place has moved. Look again.
                    size = part.total
                    return@repeat
                }
                if (part.itemCount == 0) throw SpotifyException(0, "EMPTY_PAGE", "Spotify didn't send all of your Liked Songs. Try again.")
                found += part.entries
                at += part.itemCount
            }
            return PlaylistPage(found.asReversed().map { it.copy(position = total - 1 - it.position) }, count, total)
        }
        throw SpotifyException(0, "KEEPS_CHANGING", "Your Liked Songs kept changing while they were loading. Try again.")
    }

    companion object {
        /** The most liked songs Spotify gives at once. */
        const val MOST = 50
        private const val TRIES = 4

        /** What stands in for a version tag when there are [total] liked songs and [newest] was liked last. */
        fun versionTag(total: Int, newest: PlaylistEntry?): String =
            "liked $total ${newest?.track?.uri.orEmpty()} ${newest?.addedAt.orEmpty()}"
    }
}
