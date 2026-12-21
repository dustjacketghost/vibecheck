package app.vibecheck.session

import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.media.utils.MediaConstants
import app.vibecheck.R
import app.vibecheck.data.DebugLog
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * VibeCheck's card in the media controls at the top of the notification shade and on the
 * lock screen. Spotify plays the music, so this card only mirrors the session: the song, its
 * album art, the countdown as the progress bar, and VibeCheck's own buttons.
 *
 * Android 13 and later lay the buttons out from this session: the big Pause/Play button,
 * then Keep left of the progress bar, Skip right of it, and Stop and Undo after that.
 * Older Android versions use the notification's own buttons instead (see SessionService).
 */
internal class MediaCard(
    private val context: Context,
    private val scope: CoroutineScope,
    openApp: PendingIntent,
) {
    val session = MediaSessionCompat(context, "VibeCheck").apply {
        setSessionActivity(openApp)
        setCallback(object : MediaSessionCompat.Callback() {
            override fun onPlay() = setPaused(false)
            override fun onPause() = setPaused(true)
            override fun onStop() = SessionService.stop(context)
            override fun onCustomAction(action: String?, extras: Bundle?) {
                when (action) {
                    ACTION_KEEP -> if (!Session.ui.value.kept) Session.send(Command.Keep)
                    ACTION_SKIP -> Session.send(Command.SkipNow)
                    ACTION_UNDO -> Session.send(Command.Undo)
                    ACTION_STOP -> SessionService.stop(context)
                }
            }
        })
        isActive = true
    }

    /** Album art for the song playing now, once it has loaded. */
    var art: Bitmap? = null
        private set
    private var artTrackId: String? = null
    private var artJob: Job? = null
    private var lastMetadata: List<Any?>? = null

    /** Called with every change to the session, so the card stays in step with the app. */
    fun update(ui: SessionUi, onArtLoaded: () -> Unit) {
        loadArt(ui, onArtLoaded)
        updateMetadata(ui)
        session.setPlaybackState(playbackState(ui))
    }

    fun release() {
        artJob?.cancel()
        session.isActive = false
        session.release()
    }

    /** Only pauses or carries on when that changes something, so a double tap can't undo itself. */
    private fun setPaused(paused: Boolean) {
        val ui = Session.ui.value
        if (ui.track != null && ui.paused != paused) Session.send(Command.TogglePause)
    }

    private fun updateMetadata(ui: SessionUi) {
        val track = ui.track
        val title = track?.name ?: ui.playlist?.name ?: context.getString(R.string.app_name)
        val subtitle = when {
            track == null -> ui.status.ifBlank { "Getting ready…" }
            ui.kept -> "Kept ✓ · ${track.artists}"
            else -> track.artists
        }
        // The progress bar shows the countdown, so its length is the listening time.
        // While a kept song plays through there's no countdown, and no bar.
        val countdownMs = if (ui.secondsLeft != null) ui.listenSeconds * 1000L else null
        val explicit = track?.explicit == true
        val key = listOf(title, subtitle, countdownMs, art, ui.playlist?.name, explicit)
        if (key == lastMetadata) return
        lastMetadata = key
        val metadata = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, subtitle)
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, subtitle)
            .apply {
                ui.playlist?.name?.let { putString(MediaMetadataCompat.METADATA_KEY_ALBUM, it) }
                countdownMs?.let { putLong(MediaMetadataCompat.METADATA_KEY_DURATION, it) }
                // Android draws its own small E beside the artist for this.
                if (explicit) {
                    putLong(MediaConstants.METADATA_KEY_IS_EXPLICIT, MediaConstants.METADATA_VALUE_ATTRIBUTE_PRESENT)
                }
                art?.let { putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it) }
            }
            .build()
        session.setMetadata(metadata)
    }

    private fun playbackState(ui: SessionUi): PlaybackStateCompat {
        val builder = PlaybackStateCompat.Builder()
            .setActions(
                PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                    PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_STOP
            )
        val secondsLeft = ui.secondsLeft
        val position = if (secondsLeft != null) {
            ((ui.listenSeconds - secondsLeft).coerceAtLeast(0)) * 1000L
        } else {
            PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN
        }
        val now = SystemClock.elapsedRealtime()
        when {
            // A spinner in the Pause button's place while VibeCheck connects or loads songs.
            ui.track == null -> builder.setState(PlaybackStateCompat.STATE_CONNECTING, position, 0f, now)
            ui.paused -> builder.setState(PlaybackStateCompat.STATE_PAUSED, position, 0f, now)
            // Speed 1 lets Android move the bar smoothly between the once-a-second updates.
            else -> builder.setState(PlaybackStateCompat.STATE_PLAYING, position, if (secondsLeft != null) 1f else 0f, now)
        }
        // The order sets each button's place: Keep, Skip, Stop, then Undo when there's something to undo.
        if (ui.track != null) {
            builder.addCustomAction(customAction(ACTION_KEEP, "Keep", R.drawable.lc_keep))
            builder.addCustomAction(customAction(ACTION_SKIP, "Skip", R.drawable.lc_skip))
        }
        builder.addCustomAction(customAction(ACTION_STOP, "Stop", R.drawable.lc_stop))
        ui.undoLabel?.let { builder.addCustomAction(customAction(ACTION_UNDO, it, R.drawable.lc_undo)) }
        return builder.build()
    }

    private fun customAction(action: String, name: String, icon: Int) =
        PlaybackStateCompat.CustomAction.Builder(action, name, icon).build()

    /** Loads each song's album art once, then shows it on the card. */
    private fun loadArt(ui: SessionUi, onArtLoaded: () -> Unit) {
        val track = ui.track
        if (track?.id == artTrackId) return
        artTrackId = track?.id
        artJob?.cancel()
        art = null
        val url = track?.imageUrl ?: return
        artJob = scope.launch {
            try {
                val request = ImageRequest.Builder(context)
                    .data(url)
                    .size(ART_SIZE_PX)
                    // Android copies the picture to show it, which hardware bitmaps don't allow.
                    .allowHardware(false)
                    .build()
                val result = context.imageLoader.execute(request) as? SuccessResult ?: return@launch
                if (artTrackId != track.id) return@launch
                art = result.drawable.toBitmap()
                onArtLoaded()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e("Couldn't load album art for the media card", e)
            }
        }
    }

    companion object {
        private const val ART_SIZE_PX = 512
        private const val ACTION_KEEP = "app.vibecheck.card.KEEP"
        private const val ACTION_SKIP = "app.vibecheck.card.SKIP"
        private const val ACTION_UNDO = "app.vibecheck.card.UNDO"
        private const val ACTION_STOP = "app.vibecheck.card.STOP"
    }
}
