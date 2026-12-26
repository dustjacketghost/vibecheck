package app.vibecheck.background

import app.vibecheck.data.MissingSong

/** "2 songs left Road Trip", or without the playlist's name if they left several. */
internal fun headline(songs: List<MissingSong>): String {
    val count = if (songs.size == 1) "1 song" else "%,d songs".format(songs.size)
    val playlist = songs.map { it.playlistName }.distinct().singleOrNull()
    return if (playlist != null) "$count left $playlist" else "$count went missing"
}

/** For the notification: the songs by name, one line per playlist. */
internal fun lines(songs: List<MissingSong>): List<String> {
    val playlists = songs.groupBy { it.playlistId }.values
    return playlists.map { of ->
        val names = of.take(MOST_NAMED).joinToString(", ") { it.entry.track.name } +
            if (of.size > MOST_NAMED) " and ${of.size - MOST_NAMED} more" else ""
        if (playlists.size == 1) names else "${of.first().playlistName}: $names"
    }
}

private const val MOST_NAMED = 4
