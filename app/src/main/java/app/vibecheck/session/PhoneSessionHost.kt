package app.vibecheck.session

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import app.vibecheck.data.HeardSongs
import app.vibecheck.data.HistoryLog
import app.vibecheck.data.ListenStats
import app.vibecheck.data.PlaylistCache
import app.vibecheck.data.PlaylistWatch
import app.vibecheck.data.Prefs
import app.vibecheck.data.SongHistory
import app.vibecheck.data.StatsLog
import app.vibecheck.spotify.Spotify
import app.vibecheck.spotify.SpotifyClient

/** The real thing: Spotify over the internet, and this phone. */
class PhoneSessionHost(context: Context) : SessionHost {
    private val context = context.applicationContext
    private val prefs = Prefs(this.context)
    private val haptics = Haptics(this.context)
    private val audio = this.context.getSystemService(AudioManager::class.java)

    override val spotify: Spotify = SpotifyClient.get(this.context)
    override val songs = PlaylistCache(this.context)
    override val history: HistoryLog = SongHistory
    override val stats: StatsLog = ListenStats
    override val heard = HeardSongs(this.context)
    override val watch = PlaylistWatch(this.context)

    override fun now() = SystemClock.elapsedRealtime()

    override fun musicPlaying() = audio.isMusicActive && !inCall()

    // Needs no permission. It only says that there's a call, not whose.
    override fun inCall() = when (audio.mode) {
        AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION -> true
        else -> false
    }

    override fun nudge() {
        if (prefs.nudgeBeforeSkip) haptics.play(Haptic.NUDGE)
    }

    override fun preloadCovers(urls: List<String>) = Covers.preload(context, urls)

    override fun openSpotify() {
        val intent = context.packageManager.getLaunchIntentForPackage(SPOTIFY_PACKAGE) ?: return
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            // Android may block this if VibeCheck is in the background. The user can open Spotify themselves.
        }
    }

    private companion object {
        const val SPOTIFY_PACKAGE = "com.spotify.music"
    }
}
