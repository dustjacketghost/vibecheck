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

    /** How many seconds the "+" button on the listening page adds to the countdown. */
    var extraSeconds: Int
        get() = sp.getInt("extra_seconds", 10)
        set(value) = sp.edit { putInt("extra_seconds", value) }

    /** Whether the words under the Skip, Undo, Pause and Keep buttons show. */
    var showButtonLabels: Boolean
        get() = sp.getBoolean("show_button_labels", true)
        set(value) = sp.edit { putBoolean("show_button_labels", value) }

    /** 0 = start each song from the beginning, otherwise jump this far in (percent). */
    var startPercent: Int
        get() = sp.getInt(KEY_START, 0)
        set(value) = sp.edit { putInt(KEY_START, value) }

    /** A SortOrder name. */
    var sortOrder: String?
        get() = sp.getString(KEY_SORT, null)
        set(value) = sp.edit { putString(KEY_SORT, value) }

    /** The playlist kept songs move to when cleaning up [playlistId], or null when clean-up is off. */
    fun keepersFor(playlistId: String): String? = sp.getString("keepers_$playlistId", null)

    fun setKeepersFor(playlistId: String, keepersId: String?) = sp.edit {
        if (keepersId == null) remove("keepers_$playlistId") else putString("keepers_$playlistId", keepersId)
    }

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
