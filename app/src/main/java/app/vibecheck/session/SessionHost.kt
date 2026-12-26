package app.vibecheck.session

import app.vibecheck.data.HeardSongs
import app.vibecheck.data.HistoryLog
import app.vibecheck.data.PlaylistCache
import app.vibecheck.data.PlaylistWatch
import app.vibecheck.data.StatsLog
import app.vibecheck.spotify.Spotify

/**
 * Everything a listening session needs from outside itself: Spotify, the phone, and the places
 * it saves things. On a phone that's [PhoneSessionHost]. Tests hand a session a pretend one, so
 * a whole session, with clean-up and Undo, can be run without a phone or anyone's playlists.
 */
interface SessionHost {
    val spotify: Spotify
    /** Each playlist's songs, saved on the phone. */
    val songs: PlaylistCache
    val history: HistoryLog
    val stats: StatsLog
    /** The songs already kept or skipped in each playlist, which Listen leaves out. */
    val heard: HeardSongs
    /** Notes songs that have gone missing from the playlists being watched. */
    val watch: PlaylistWatch

    /** Milliseconds on a clock that keeps counting while the phone sleeps and never jumps. */
    fun now(): Long

    /**
     * True while music is coming out of this phone and no call is ringing or going on. It costs
     * nothing to ask, so it's how a session notices at once that something interrupted Spotify.
     * Only a hint: another app can be the one playing, or Spotify can be playing on a speaker.
     */
    fun musicPlaying(): Boolean

    /** True while a call is ringing or going on, in the Phone app or any other. */
    fun inCall(): Boolean

    /** Buzzes to say a skip is coming, if that's turned on in Settings. */
    fun nudge()

    /** Gets these covers ready, so they show at once when their songs come up. */
    fun preloadCovers(urls: List<String>)

    /** Opens the Spotify app, for when it isn't running yet. */
    fun openSpotify()
}
