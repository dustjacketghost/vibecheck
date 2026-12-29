package app.vibecheck.data

import org.json.JSONObject

/** What a listening session came to, shown over Home once it ends. */
data class SessionSummary(
    val playlistName: String,
    /** Songs that played. */
    val heard: Int,
    val kept: Int,
    /** Songs skipped. With clean-up on ([cleanUp]), only the ones taken out of the playlist, so not those in [unfinished]. */
    val skipped: Int,
    /** Songs neither kept nor skipped, such as the one playing at Stop, and those taken back. */
    val undecided: Int,
    /** Kept and skipped songs whose clean-up went wrong, so they may still be in the playlist. */
    val unfinished: Int,
    /** Songs of the session's list that the next session will play. */
    val stillToHear: Int,
    /** How long music really played, pauses left out. */
    val listenedMs: Long,
    val cleanUp: Boolean,
) {
    fun toJson(): String = JSONObject()
        .put("playlistName", playlistName)
        .put("heard", heard)
        .put("kept", kept)
        .put("skipped", skipped)
        .put("undecided", undecided)
        .put("unfinished", unfinished)
        .put("stillToHear", stillToHear)
        .put("listenedMs", listenedMs)
        .put("cleanUp", cleanUp)
        .toString()

    companion object {
        /** Null if [text] can't be read. Then there's just no summary to show. */
        fun fromJson(text: String): SessionSummary? = try {
            val o = JSONObject(text)
            SessionSummary(
                playlistName = o.getString("playlistName"),
                heard = o.getInt("heard"),
                kept = o.getInt("kept"),
                skipped = o.getInt("skipped"),
                undecided = o.getInt("undecided"),
                unfinished = o.getInt("unfinished"),
                stillToHear = o.getInt("stillToHear"),
                listenedMs = o.getLong("listenedMs"),
                cleanUp = o.getBoolean("cleanUp"),
            )
        } catch (e: Exception) {
            DebugLog.e("The last session's summary couldn't be read", e)
            null
        }
    }
}
