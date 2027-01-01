package app.vibecheck.session

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.KeyEvent
import androidx.core.content.IntentCompat
import androidx.media.utils.MediaConstants
import app.vibecheck.R
import app.vibecheck.data.DebugLog
import app.vibecheck.data.Prefs
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/**
 * VibeCheck's card in the media controls at the top of the notification shade and on the
 * lock screen. Spotify plays the music, so this card only mirrors the session: the song, its
 * album art, the countdown as the progress bar, and VibeCheck's own buttons.
 *
 * Android 13 and later lay the buttons out from this session: the big Pause/Play button,
 * then Keep left of the progress bar, Skip right of it, and Stop and Undo after that.
 * Older Android versions use the notification's own buttons instead (see SessionService).
 *
 * Android Auto draws its playing screen from the same media session, and it needs that session
 * before any song plays. So there's one card for as long as VibeCheck is in memory, switched on
 * only while listening. While a car is connected, the buttons are in an order of their own (see
 * [carButtons]), and the car's forward and back buttons keep and skip (see [CarPresses]).
 */
internal class MediaCard private constructor(private val context: Context) {
    private val scope = MainScope()
    private val prefs = Prefs(context)
    private val carPresses = CarPresses()

    /** Where button presses go. Tests listen in here. */
    var send: (Command) -> Unit = Session::send

    // VibeCheck doesn't take voice searches: Listen only plays the playlist picked in Settings.
    @SuppressLint("MissingOnPlayFromSearch")
    val session = MediaSessionCompat(context, "VibeCheck").apply {
        setSessionActivity(SessionService.openAppIntent(context))
        setCallback(object : MediaSessionCompat.Callback() {
            override fun onPlay() = setPaused(false)
            override fun onPause() = setPaused(true)
            override fun onStop() = stop()
            override fun onMediaButtonEvent(intent: Intent?): Boolean {
                val key = intent?.let { IntentCompat.getParcelableExtra(it, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java) }
                if (key == null || !CarService.inCar) return super.onMediaButtonEvent(intent)
                val pressed = key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0
                if (pressed) DebugLog.i("The car sent ${KeyEvent.keyCodeToString(key.keyCode)}")
                // Android only passes these two on if the card has Next and Previous buttons, and
                // those would take the places beside Pause on the car's screen.
                val forward = when (key.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_NEXT -> true
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> false
                    else -> return super.onMediaButtonEvent(intent)
                }
                if (pressed) carPress(forward)
                return true
            }
            override fun onSkipToNext() = carPress(forward = true)
            override fun onSkipToPrevious() = carPress(forward = false)
            override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) {
                if (mediaId == LISTEN) listen()
            }
            override fun onCustomAction(action: String?, extras: Bundle?) {
                when (action) {
                    ACTION_KEEP -> if (!Session.ui.value.kept) send(Command.Keep)
                    ACTION_SKIP -> send(Command.SkipNow)
                    ACTION_UNDO -> send(Command.Undo)
                    ACTION_ADD_SHORT -> addTime(prefs.extraSeconds)
                    ACTION_ADD_LONG -> longTimeCommand(prefs.longExtraSeconds, Session.ui.value)?.let { send(it) }
                    ACTION_STOP -> stop()
                }
            }
        })
        setPlaybackState(idleState(problem = null))
    }

    /** Album art for the song playing now, once it has loaded. */
    var art: Bitmap? = null
        private set
    private var artTrackId: String? = null
    private var artJob: Job? = null
    private var lastMetadata: List<Any?>? = null

    /** Called with every change while listening, so the card stays in step with the app. */
    fun update(ui: SessionUi, onArtLoaded: () -> Unit) {
        loadArt(ui, onArtLoaded)
        updateMetadata(ui)
        session.setPlaybackState(playbackState(ui))
    }

    /**
     * Puts the card away once a session is over. A car goes back to its Listen button, or shows
     * [problem] if the session ended for a reason other than Stop.
     */
    fun ended(problem: String?) {
        artJob?.cancel()
        art = null
        artTrackId = null
        lastMetadata = null
        session.isActive = false
        session.setMetadata(MediaMetadataCompat.Builder().build())
        session.setPlaybackState(idleState(problem))
    }

    /** Clears a reason left over from an earlier drive. */
    fun forgetProblem() {
        if (!Session.ui.value.running) session.setPlaybackState(idleState(problem = null))
    }

    /**
     * The car's Listen button. This is the only thing in the car that starts a session: Play on its
     * own doesn't, because cars can press that by themselves when the phone connects, and with
     * clean-up on a session changes the playlist.
     */
    private fun listen() {
        val ui = Session.ui.value
        if (ui.running) return setPaused(false)
        DebugLog.i("Listen pressed in the car")
        when (val plan = planListenFromSaved(context)) {
            is ListenPlan.NotYet -> ended(plan.problem.carMessage)
            is ListenPlan.Ready -> try {
                SessionService.start(context, plan.config)
            } catch (e: IllegalStateException) {
                // Android limits what an app that isn't on screen may start.
                Session.pending = null
                DebugLog.e("Android didn't let a session start from the car", e)
                ended("Android didn't let VibeCheck start from the car. Press Listen on your phone instead.")
            }
        }
    }

    private fun stop() {
        if (Session.ui.value.running) SessionService.stop(context)
    }

    /** Nothing playing. Cars show their list of things to play for this, or [problem] if there's one. */
    private fun idleState(problem: String?): PlaybackStateCompat =
        PlaybackStateCompat.Builder()
            .setActions(PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID)
            .setState(
                if (problem == null) PlaybackStateCompat.STATE_NONE else PlaybackStateCompat.STATE_ERROR,
                PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN,
                0f,
            )
            .apply { if (problem != null) setErrorMessage(PlaybackStateCompat.ERROR_CODE_APP_ERROR, problem) }
            .build()

    /** The car's own forward or back button, such as one on the steering wheel. */
    private fun carPress(forward: Boolean) {
        if (!CarService.inCar) return
        val command = carPresses.commandFor(forward, CarButtons.fromName(prefs.carButtons), Session.ui.value)
        DebugLog.i("The car's ${if (forward) "forward" else "back"} button: ${command ?: "nothing to do"}")
        if (command != null) send(command)
    }

    /** Only while the countdown runs, as on the listening page. */
    private fun addTime(seconds: Int) {
        if (seconds > 0 && Session.ui.value.secondsLeft != null) send(Command.AddTime(seconds))
    }

    /** Only pauses or carries on when that changes something, so a double tap can't undo itself. */
    private fun setPaused(paused: Boolean) {
        val ui = Session.ui.value
        if (ui.track != null && ui.paused != paused) send(Command.TogglePause)
    }

    private fun updateMetadata(ui: SessionUi) {
        val track = ui.track
        val title = track?.name ?: ui.playlist?.name ?: context.getString(R.string.app_name)
        val subtitle = ui.subtitle()
        // The progress bar shows the countdown, so its length is the listening time. In hands-on
        // mode, and for a song that plays to its end, it shows the song itself. With neither, there's no bar.
        val barMs = when {
            ui.secondsLeft != null -> ui.listenSeconds * 1000L
            ui.songSeconds != null -> ui.songLength * 1000L
            else -> null
        }
        val explicit = track?.explicit == true
        val key = listOf(title, subtitle, barMs, art, ui.playlist?.name, explicit)
        if (key == lastMetadata) return
        lastMetadata = key
        val metadata = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, subtitle)
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, subtitle)
            .apply {
                ui.playlist?.name?.let { putString(MediaMetadataCompat.METADATA_KEY_ALBUM, it) }
                barMs?.let { putLong(MediaMetadataCompat.METADATA_KEY_DURATION, it) }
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
                    PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_STOP or
                    PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID
            )
        val secondsLeft = ui.secondsLeft
        val position = when {
            secondsLeft != null -> ((ui.listenSeconds - secondsLeft).coerceAtLeast(0)) * 1000L
            ui.songSeconds != null -> ui.songSeconds * 1000L
            else -> PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN
        }
        val moving = secondsLeft != null || ui.songSeconds != null
        val now = SystemClock.elapsedRealtime()
        when {
            // A spinner in the Pause button's place while VibeCheck connects or loads songs.
            ui.track == null -> builder.setState(PlaybackStateCompat.STATE_CONNECTING, position, 0f, now)
            ui.paused -> builder.setState(PlaybackStateCompat.STATE_PAUSED, position, 0f, now)
            // Speed 1 lets Android move the bar smoothly between the once-a-second updates.
            else -> builder.setState(PlaybackStateCompat.STATE_PLAYING, position, if (moving) 1f else 0f, now)
        }
        (if (CarService.inCar) carButtons(ui) else phoneButtons(ui)).forEach(builder::addCustomAction)
        return builder.build()
    }

    /** The order sets each button's place: Keep, Skip, Stop, then Undo when there's something to undo. */
    private fun phoneButtons(ui: SessionUi) = buildList {
        if (ui.track != null) {
            add(customAction(ACTION_KEEP, "Keep", R.drawable.lc_keep))
            add(customAction(ACTION_SKIP, "Skip", R.drawable.lc_skip))
        }
        add(customAction(ACTION_STOP, "Stop", R.drawable.lc_stop))
        ui.undoLabel?.let { add(customAction(ACTION_UNDO, it, R.drawable.lc_undo)) }
    }

    /**
     * Android Auto puts the first two beside Pause and the rest at the other side, and what doesn't
     * fit in a menu. The add time buttons go in the middle, so Keep and Skip aren't side by side.
     * In hands-on mode there's no countdown to add to, so Undo takes that place, or Stop until
     * there's something to undo.
     */
    private fun carButtons(ui: SessionUi) = buildList {
        val stop = customAction(ACTION_STOP, "Stop", R.drawable.lc_stop)
        if (ui.track != null && ui.handsOn) {
            val undo = ui.undoLabel?.let { customAction(ACTION_UNDO, it, R.drawable.lc_undo) }
            add(customAction(ACTION_KEEP, "Keep", R.drawable.lc_keep))
            add(undo ?: stop)
            add(customAction(ACTION_SKIP, "Skip", R.drawable.lc_skip))
            if (undo == null) return@buildList
        } else if (ui.track != null) {
            val long = prefs.longExtraSeconds
            add(customAction(ACTION_KEEP, "Keep", R.drawable.lc_keep))
            add(addTimeAction(ACTION_ADD_SHORT, prefs.extraSeconds))
            when {
                long == PLAY_TO_END && ui.toEnd -> add(customAction(ACTION_ADD_LONG, "Bring back the countdown", R.drawable.car_to_end_on))
                long == PLAY_TO_END -> add(customAction(ACTION_ADD_LONG, "Play to the end", R.drawable.car_to_end))
                long > 0 -> add(addTimeAction(ACTION_ADD_LONG, long))
            }
            add(customAction(ACTION_SKIP, "Skip", R.drawable.lc_skip))
            ui.undoLabel?.let { add(customAction(ACTION_UNDO, it, R.drawable.lc_undo)) }
        }
        add(stop)
    }

    /** Cars show only the picture, so it has the number of seconds in it. There's one for each choice in Settings. */
    private fun addTimeAction(action: String, seconds: Int) = customAction(
        action,
        "Add $seconds seconds",
        when (seconds) {
            5 -> R.drawable.car_add_5
            10 -> R.drawable.car_add_10
            15 -> R.drawable.car_add_15
            20 -> R.drawable.car_add_20
            25 -> R.drawable.car_add_25
            30 -> R.drawable.car_add_30
            40 -> R.drawable.car_add_40
            45 -> R.drawable.car_add_45
            50 -> R.drawable.car_add_50
            60 -> R.drawable.car_add_60
            else -> R.drawable.lc_add_time
        },
    )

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
                art = result.image.toBitmap()
                onArtLoaded()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e("Couldn't load album art for the media card", e)
            }
        }
    }

    companion object {
        /** The id of the car's Listen button. */
        const val LISTEN = "listen"

        @SuppressLint("StaticFieldLeak") // It only holds the application, which is always there anyway.
        private var card: MediaCard? = null

        /** VibeCheck's one media card. Call it on the main thread. */
        fun get(context: Context): MediaCard =
            card ?: MediaCard(context.applicationContext).also { card = it }

        private const val ART_SIZE_PX = 512
        private const val ACTION_KEEP = "app.vibecheck.card.KEEP"
        private const val ACTION_SKIP = "app.vibecheck.card.SKIP"
        private const val ACTION_UNDO = "app.vibecheck.card.UNDO"
        private const val ACTION_ADD_SHORT = "app.vibecheck.card.ADD_SHORT"
        private const val ACTION_ADD_LONG = "app.vibecheck.card.ADD_LONG"
        private const val ACTION_STOP = "app.vibecheck.card.STOP"
    }
}
