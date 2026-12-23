package app.vibecheck.data

/**
 * Where a listening session writes down each keep and skip, so a song taken out of a playlist
 * can be found and put back. The app's own is [SongHistory]; tests use a list in memory.
 */
interface HistoryLog {
    suspend fun add(item: HistoryItem)

    suspend fun remove(time: Long)

    /** Marks an item as taken out of its playlist from [position], or as back in it when [position] is null. */
    suspend fun setRemoved(time: Long, position: Int?)

    /** Notes the places a kept song is in now, and for each whether the keep added it or it was there already. */
    suspend fun setKeptIn(time: Long, places: List<KeptPlace>)
}

/** Where a listening session saves what Stats counts. The app's own is [ListenStats]. */
interface StatsLog {
    /** Gets the database ready before the first song, so saving that song's turn doesn't wait for it. */
    suspend fun prepare()

    /**
     * Saves a song's turn, and its artists' ids if they're known. Returns the turn's id, so Undo
     * can mark it later. Null if saving failed.
     */
    suspend fun add(listen: Listen, artistIds: List<String> = emptyList()): Long?

    suspend fun markUndone(id: Long)
}
