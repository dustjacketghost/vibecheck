package app.vibecheck.data

import android.content.Context
import androidx.core.content.edit
import app.vibecheck.spotify.Playlist

/** Everything VibeCheck remembers. It stays on the phone and is never uploaded anywhere. */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("vibecheck", Context.MODE_PRIVATE)

    var clientId: String?
        get() = sp.getString(KEY_CLIENT_ID, null)
        set(value) = sp.edit { putString(KEY_CLIENT_ID, value) }

    var accessToken: String?
        get() = secret(KEY_ACCESS)
        set(value) = saveSecret(KEY_ACCESS, value)

    var refreshToken: String?
        get() = secret(KEY_REFRESH)
        set(value) = saveSecret(KEY_REFRESH, value)

    /**
     * Reads a login token. Tokens are saved locked (see [SecretBox]) and unlocked once each time
     * the app starts. One saved by a version before 0.2.23 is locked the first time it's read.
     * If a token can't be unlocked, it counts as missing, and VibeCheck asks to connect Spotify again.
     */
    private fun secret(key: String): String? = synchronized(secrets) {
        if (secrets.containsKey(key)) return@synchronized secrets[key]
        val saved = sp.getString(key, null)
        val value = when {
            saved == null -> null
            SecretBox.isSealed(saved) -> SecretBox.open(saved)
            else -> saved.also { plain -> SecretBox.seal(plain)?.let { sealed -> sp.edit { putString(key, sealed) } } }
        }
        secrets[key] = value
        value
    }

    private fun saveSecret(key: String, value: String?) = synchronized(secrets) {
        secrets[key] = value
        // If this phone can't lock it, it's saved as it always was, so logging in still works.
        sp.edit { if (value == null) remove(key) else putString(key, SecretBox.seal(value) ?: value) }
    }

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

    /** Hands-on mode: songs play until they're kept or skipped, without a countdown. */
    var handsOn: Boolean
        get() = sp.getBoolean("hands_on", false)
        set(value) = sp.edit { putBoolean("hands_on", value) }

    /** The summary of a session that has ended, until it's been closed. See [SessionSummary]. */
    var sessionSummary: SessionSummary?
        get() = sp.getString("session_summary", null)?.let(SessionSummary::fromJson)
        set(value) = sp.edit { if (value == null) remove("session_summary") else putString("session_summary", value.toJson()) }

    /** An Accent name: the app's color choice. */
    var accent: String?
        get() = sp.getString("accent", null)
        set(value) = sp.edit { putString("accent", value) }

    /** How many seconds the short add-time button on the listening page adds to the countdown. */
    var extraSeconds: Int
        get() = sp.getInt("extra_seconds", 10)
        set(value) = sp.edit { putInt("extra_seconds", value) }

    /** How many seconds the long add-time button adds, or [app.vibecheck.session.PLAY_TO_END]. 0 hides that button. */
    var longExtraSeconds: Int
        get() = sp.getInt("long_extra_seconds", 45)
        set(value) = sp.edit { putInt("long_extra_seconds", value) }

    /** Whether the words under the Skip, Undo, Pause and Keep buttons show. */
    var showButtonLabels: Boolean
        get() = sp.getBoolean("show_button_labels", true)
        set(value) = sp.edit { putBoolean("show_button_labels", value) }

    /** A KeepScreenOn name: when the listening page keeps the screen on. */
    var keepScreenOn: String?
        get() = sp.getString("keep_screen_on", null)
        set(value) = sp.edit { putString("keep_screen_on", value) }

    /** A CarButtons name: what the car's own forward and back buttons do. */
    var carButtons: String?
        get() = sp.getString("car_buttons", null)
        set(value) = sp.edit { putString("car_buttons", value) }

    /** A HapticStrength name: how strong vibrations are, or off. */
    var hapticStrength: String?
        get() = sp.getString("haptic_strength", null)
        set(value) = sp.edit { putString("haptic_strength", value) }

    /** Whether the phone buzzes shortly before a song is skipped. */
    var nudgeBeforeSkip: Boolean
        get() = sp.getBoolean("nudge_before_skip", false)
        set(value) = sp.edit { putBoolean("nudge_before_skip", value) }

    /** Whether VibeCheck listens for "next", "skip" and the like during a session. Off unless turned on. */
    var voiceCommands: Boolean
        get() = sp.getBoolean("voice_commands", false)
        set(value) = sp.edit { putBoolean("voice_commands", value) }

    /** Whether a tone says what a voice command did. */
    var voiceTones: Boolean
        get() = sp.getBoolean("voice_tones", true)
        set(value) = sp.edit { putBoolean("voice_tones", value) }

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

    /** The playlist the Listen button plays, picked in Settings or by holding Listen. */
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

    /**
     * Unlike the songs skipped while listening to Liked Songs. Apart from [cleanUp], and off unless
     * turned on in Settings. Saved right away too.
     */
    var unlikeSkipped: Boolean
        get() = sp.getBoolean(KEY_UNLIKE, false)
        set(value) = sp.edit(commit = true) { putBoolean(KEY_UNLIKE, value) }

    /** Where kept songs move when [cleanUp] is on: a playlist id, or Liked Songs. Saved right away too. */
    var keepersId: String?
        get() = sp.getString("keepers_id", null)
        set(value) = sp.edit(commit = true) { putString("keepers_id", value) }

    /**
     * The playlists VibeCheck watches for missing songs, by id, and since when (milliseconds since
     * 1970). Until a bell is tapped, that's just the one Listen plays. Liked Songs has no bell.
     */
    var watchedPlaylists: Map<String, Long>
        get() = sp.getStringSet("watched_playlists", null)?.associate { it.substringBefore(' ') to (it.substringAfter(' ').toLongOrNull() ?: 0L) }
            ?: setOfNotNull(defaultPlaylistId?.takeIf { it != Playlist.LIKED_SONGS_ID }).associateWith { 0L }
        set(value) = sp.edit { putStringSet("watched_playlists", value.mapTo(HashSet()) { (id, since) -> "$id $since" }) }

    fun forgetWatchedPlaylists() = sp.edit { remove("watched_playlists") }

    /** Whether the Spotify connection lets VibeCheck see which artists you follow, and follow artists for you. */
    var canSeeFollowed: Boolean
        get() = sp.getBoolean("can_see_followed", false)
        set(value) = sp.edit { putBoolean("can_see_followed", value) }

    /** How many days back New music goes: 7, 15 or 30. */
    var newMusicDays: Int
        get() = sp.getInt("new_music_days", 7)
        set(value) = sp.edit { putInt("new_music_days", value) }

    /** Whether the one-time tip about holding Listen is done with. */
    var holdListenTipDone: Boolean
        get() = sp.getBoolean("hold_listen_tip_done", false)
        set(value) = sp.edit { putBoolean("hold_listen_tip_done", value) }

    /** Whether holding Keep opens a list of playlists to keep the song in. */
    var holdKeep: Boolean
        get() = sp.getBoolean("hold_keep", true)
        set(value) = sp.edit { putBoolean("hold_keep", value) }

    /**
     * The playlists last picked from that list, newest first, and when (milliseconds since 1970),
     * so they can be shown at the top.
     */
    var keptInLately: List<Pair<String, Long>>
        get() = sp.getString("kept_in_lately", null).orEmpty().split(' ').mapNotNull { one ->
            val time = one.substringAfterLast(':', "").toLongOrNull() ?: return@mapNotNull null
            one.substringBeforeLast(':') to time
        }
        set(value) = sp.edit { putString("kept_in_lately", value.joinToString(" ") { (id, time) -> "$id:$time" }) }

    /** When VibeCheck last looked for an update (milliseconds since 1970). */
    var lastUpdateCheck: Long
        get() = sp.getLong(KEY_UPDATE_CHECK, 0L)
        set(value) = sp.edit { putLong(KEY_UPDATE_CHECK, value) }

    /** The update the last check found, as saved text, so its bar shows again without asking GitHub. Null if there's none. */
    var savedUpdate: String?
        get() = sp.getString("saved_update", null)
        set(value) = sp.edit { if (value == null) remove("saved_update") else putString("saved_update", value) }

    /**
     * Songs heard before version 0.2.20 need a question to Spotify before their genres can be found,
     * and Spotify allows few of those. This is how many were asked about on [artistLookupDay].
     */
    var artistLookupsToday: Int
        get() = sp.getInt("artist_lookups_today", 0)
        set(value) = sp.edit { putInt("artist_lookups_today", value) }

    /** The day [artistLookupsToday] counts, as days since 1970. */
    var artistLookupDay: Long
        get() = sp.getLong("artist_lookup_day", 0L)
        set(value) = sp.edit { putLong("artist_lookup_day", value) }

    val isLoggedIn: Boolean get() = refreshToken != null

    // ---------- Backup ----------

    /** When the last backup file was saved, in milliseconds since 1970. 0 if never. */
    var lastBackupAt: Long
        get() = sp.getLong("last_backup_at", 0L)
        set(value) = sp.edit { putLong("last_backup_at", value) }

    /** How big that file was, in bytes. */
    var lastBackupBytes: Long
        get() = sp.getLong("last_backup_bytes", 0L)
        set(value) = sp.edit { putLong("last_backup_bytes", value) }

    /**
     * The settings a backup holds: only the ones named in [BACKED_UP_NUMBERS] and the lists after
     * it. The sign-in, the app's Spotify ID and everything else that belongs to this phone stay out.
     */
    @Suppress("UNCHECKED_CAST")
    fun settingsForBackup(): BackupSettings {
        val all = sp.all
        return BackupSettings(
            numbers = BACKED_UP_NUMBERS.mapNotNull { k -> (all[k] as? Int)?.let { k to it } }.toMap(),
            texts = BACKED_UP_TEXTS.mapNotNull { k -> (all[k] as? String)?.let { k to it } }.toMap(),
            switches = BACKED_UP_SWITCHES.mapNotNull { k -> (all[k] as? Boolean)?.let { k to it } }.toMap(),
            lists = BACKED_UP_LISTS.mapNotNull { k -> (all[k] as? Set<String>)?.let { k to it.toSet() } }.toMap(),
        )
    }

    /**
     * Puts a backup's settings in place of this phone's. A setting the backup doesn't have goes
     * back to how a new install has it, and anything in the backup that isn't one of the settings
     * above is ignored. Clean-up and unliking skipped songs are never switched on by a restore: they
     * change things in a way Spotify can't undo, so they only come on when turned on in Settings.
     */
    fun restoreSettings(s: BackupSettings) {
        val cleanUpNow = cleanUp
        val unlikeNow = unlikeSkipped
        sp.edit(commit = true) {
            BACKED_UP_NUMBERS.forEach { k -> s.numbers[k]?.let { putInt(k, it) } ?: remove(k) }
            BACKED_UP_TEXTS.forEach { k -> s.texts[k]?.let { putString(k, it) } ?: remove(k) }
            BACKED_UP_SWITCHES.forEach { k -> s.switches[k]?.let { putBoolean(k, it) } ?: remove(k) }
            BACKED_UP_LISTS.forEach { k -> s.lists[k]?.let { putStringSet(k, it) } ?: remove(k) }
            putBoolean(KEY_CLEAN_UP, cleanUpNow && s.switches[KEY_CLEAN_UP] == true)
            putBoolean(KEY_UNLIKE, unlikeNow && s.switches[KEY_UNLIKE] == true)
            // Stats came from the backup, so History's songs mustn't be copied into them again.
            putBoolean("stats_copied_history", true)
        }
    }

    fun clearTokens() = synchronized(secrets) {
        secrets[KEY_ACCESS] = null
        secrets[KEY_REFRESH] = null
        sp.edit {
            remove(KEY_ACCESS)
            remove(KEY_REFRESH)
            remove(KEY_EXPIRES)
            remove("can_see_followed")
        }
    }

    /**
     * A random code only VibeCheck knows, made the first time it's needed. The widget's Listen
     * button carries it, so VibeCheck can tell that button from another app asking for the same thing.
     */
    val widgetKey: String
        get() = synchronized(secrets) {
            sp.getString(KEY_WIDGET, null) ?: run {
                val bytes = ByteArray(24).also { java.security.SecureRandom().nextBytes(it) }
                val key = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE)
                sp.edit(commit = true) { putString(KEY_WIDGET, key) }
                key
            }
        }

    private companion object {
        /** Unlocked login tokens, shared by every [Prefs] in the app so each is unlocked only once. */
        val secrets = HashMap<String, String?>()
        const val KEY_WIDGET = "widget_key"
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
        const val KEY_CLEAN_UP = "clean_up"
        const val KEY_UNLIKE = "unlike_skipped"

        val BACKED_UP_NUMBERS = listOf(
            KEY_LISTEN, KEY_START, "extra_seconds", "long_extra_seconds",
            "history_max_days", "history_max_songs", "history_max_mb", "new_music_days",
        )
        val BACKED_UP_TEXTS = listOf(
            KEY_SORT, "accent", "keep_screen_on", "car_buttons", "haptic_strength", "history_view", "stats_tab", "stats_period",
            "default_playlist", "default_playlist_name", "keepers_id", "kept_in_lately",
        )
        val BACKED_UP_SWITCHES = listOf("hands_on", "show_button_labels", "nudge_before_skip", "hold_keep", "voice_tones", KEY_CLEAN_UP, KEY_UNLIKE, "genres_from_musicbrainz")
        val BACKED_UP_LISTS = listOf("hidden_stats", "watched_playlists")
    }
}
