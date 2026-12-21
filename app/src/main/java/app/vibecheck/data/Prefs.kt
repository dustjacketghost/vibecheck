package app.vibecheck.data

import android.content.Context
import androidx.core.content.edit

/** Everything VibeCheck remembers. It stays on the phone and is never uploaded anywhere. */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("vibecheck", Context.MODE_PRIVATE)

    var clientId: String?
        get() = sp.getString(KEY_CLIENT_ID, null)
        set(value) = sp.edit { putString(KEY_CLIENT_ID, value) }

    var accessToken: String?
        get() = sp.getString(KEY_ACCESS, null)
        set(value) = sp.edit { putString(KEY_ACCESS, value) }

    var refreshToken: String?
        get() = sp.getString(KEY_REFRESH, null)
        set(value) = sp.edit { putString(KEY_REFRESH, value) }

    var expiresAtMs: Long
        get() = sp.getLong(KEY_EXPIRES, 0L)
        set(value) = sp.edit { putLong(KEY_EXPIRES, value) }

    /** Saved between tapping "Connect Spotify" and Spotify sending the user back. */
    var pendingVerifier: String?
        get() = sp.getString(KEY_VERIFIER, null)
        set(value) = sp.edit { putString(KEY_VERIFIER, value) }

    var pendingState: String?
        get() = sp.getString(KEY_STATE, null)
        set(value) = sp.edit { putString(KEY_STATE, value) }

    var listenSeconds: Int
        get() = sp.getInt(KEY_LISTEN, 20)
        set(value) = sp.edit { putInt(KEY_LISTEN, value) }

    /** An Accent name: the app's color choice. */
    var accent: String?
        get() = sp.getString("accent", null)
        set(value) = sp.edit { putString("accent", value) }

    /** How many seconds the short add-time button on the listening page adds to the countdown. */
    var extraSeconds: Int
        get() = sp.getInt("extra_seconds", 10)
        set(value) = sp.edit { putInt("extra_seconds", value) }

    /** How many seconds the long add-time button adds. 0 hides that button. */
    var longExtraSeconds: Int
        get() = sp.getInt("long_extra_seconds", 45)
        set(value) = sp.edit { putInt("long_extra_seconds", value) }

    /** Whether the words under the Skip, Undo, Pause and Keep buttons show. */
    var showButtonLabels: Boolean
        get() = sp.getBoolean("show_button_labels", true)
        set(value) = sp.edit { putBoolean("show_button_labels", value) }

    /** A HapticStrength name: how strong vibrations are, or off. */
    var hapticStrength: String?
        get() = sp.getString("haptic_strength", null)
        set(value) = sp.edit { putString("haptic_strength", value) }

    /** Whether the phone buzzes shortly before a song is skipped. */
    var nudgeBeforeSkip: Boolean
        get() = sp.getBoolean("nudge_before_skip", false)
        set(value) = sp.edit { putBoolean("nudge_before_skip", value) }

    /** A HistoryView name: how History was last shown (list, cover wall or timeline). */
    var historyView: String?
        get() = sp.getString("history_view", null)
        set(value) = sp.edit { putString("history_view", value) }

    /** History drops songs older than this many days. 0 = no limit. */
    var historyMaxDays: Int
        get() = sp.getInt("history_max_days", 0)
        set(value) = sp.edit { putInt("history_max_days", value) }

    /** History holds at most this many songs, dropping the oldest. 0 = no limit. */
    var historyMaxSongs: Int
        get() = sp.getInt("history_max_songs", 0)
        set(value) = sp.edit { putInt("history_max_songs", value) }

    /** History takes up at most this many megabytes, dropping the oldest songs. 0 = no limit. */
    var historyMaxMb: Int
        get() = sp.getInt("history_max_mb", 0)
        set(value) = sp.edit { putInt("history_max_mb", value) }

    /** True once History's songs have been copied into Stats (done once, the first time Stats opens). */
    var statsCopiedHistory: Boolean
        get() = sp.getBoolean("stats_copied_history", false)
        set(value) = sp.edit { putBoolean("stats_copied_history", value) }

    /** True once the "no genres" answers saved from Spotify are cleared, so MusicBrainz gets asked instead. */
    var genresFromMusicBrainz: Boolean
        get() = sp.getBoolean("genres_from_musicbrainz", false)
        set(value) = sp.edit { putBoolean("genres_from_musicbrainz", value) }

    /** When Spotify said song lookups (genres and explicit badges) may start again. 0 if they aren't paused. */
    var songLookupsPausedUntil: Long
        get() = sp.getLong("song_lookups_paused_until", 0L)
        set(value) = sp.edit { putLong("song_lookups_paused_until", value) }

    /** StatKey names of the stats hidden on the Stats page. */
    var hiddenStats: Set<String>
        get() = sp.getStringSet("hidden_stats", null)?.toSet() ?: emptySet()
        set(value) = sp.edit { putStringSet("hidden_stats", value) }

    /** A StatsTab name: the Stats tab last open. */
    var statsTab: String?
        get() = sp.getString("stats_tab", null)
        set(value) = sp.edit { putString("stats_tab", value) }

    /** A StatsPeriod name: the time span last picked on the Stats page. */
    var statsPeriod: String?
        get() = sp.getString("stats_period", null)
        set(value) = sp.edit { putString("stats_period", value) }

    /** 0 = start each song from the beginning, otherwise jump this far in (percent). */
    var startPercent: Int
        get() = sp.getInt(KEY_START, 0)
        set(value) = sp.edit { putInt(KEY_START, value) }

    /** A SortOrder name. */
    var sortOrder: String?
        get() = sp.getString(KEY_SORT, null)
        set(value) = sp.edit { putString(KEY_SORT, value) }

    /** The playlist the Listen button plays, picked in Settings. */
    var defaultPlaylistId: String?
        get() = sp.getString("default_playlist", null)
        set(value) = sp.edit { putString("default_playlist", value) }

    /** Its name, so the home screen can show it before playlists finish loading. */
    var defaultPlaylistName: String?
        get() = sp.getString("default_playlist_name", null)
        set(value) = sp.edit { putString("default_playlist_name", value) }

    /**
     * Remove skipped songs and move kept ones while listening. Off unless turned on in Settings,
     * and then it stays on until turned off there. Saved to the phone's storage before the switch
     * moves on, so an update or the app closing right after can't lose it.
     */
    var cleanUp: Boolean
        get() = sp.getBoolean("clean_up", false)
        set(value) = sp.edit(commit = true) { putBoolean("clean_up", value) }

    /** Where kept songs move when [cleanUp] is on: a playlist id, or Liked Songs. Saved right away too. */
    var keepersId: String?
        get() = sp.getString("keepers_id", null)
        set(value) = sp.edit(commit = true) { putString("keepers_id", value) }

    /** When VibeCheck last looked for an update (milliseconds since 1970). */
    var lastUpdateCheck: Long
        get() = sp.getLong(KEY_UPDATE_CHECK, 0L)
        set(value) = sp.edit { putLong(KEY_UPDATE_CHECK, value) }

    val isLoggedIn: Boolean get() = refreshToken != null

    fun clearTokens() = sp.edit {
        remove(KEY_ACCESS)
        remove(KEY_REFRESH)
        remove(KEY_EXPIRES)
    }

    private companion object {
        const val KEY_CLIENT_ID = "client_id"
        const val KEY_ACCESS = "access_token"
        const val KEY_REFRESH = "refresh_token"
        const val KEY_EXPIRES = "expires_at"
        const val KEY_VERIFIER = "pending_verifier"
        const val KEY_STATE = "pending_state"
        const val KEY_LISTEN = "listen_seconds"
        const val KEY_START = "start_percent"
        const val KEY_SORT = "sort_order"
        const val KEY_UPDATE_CHECK = "last_update_check"
    }
}
