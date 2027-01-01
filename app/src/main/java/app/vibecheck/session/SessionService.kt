package app.vibecheck.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.core.content.ContextCompat
import app.vibecheck.MainActivity
import app.vibecheck.R
import app.vibecheck.data.DebugLog
import app.vibecheck.data.SongHistory
import app.vibecheck.data.ListenStats
import app.vibecheck.data.Prefs
import app.vibecheck.spotify.SpotifyClient
import app.vibecheck.widget.VibeCheckWidget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps a session running with the screen off. Android requires a visible notification
 * for this, so the notification doubles as a remote: Keep, Pause and Skip. It's a media
 * notification, so on Android 13 and later it shows as VibeCheck's own card in the media
 * controls at the top of the notification shade (see [MediaCard]). The home-screen widget
 * is kept in step from here too.
 */
class SessionService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var runJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wakeLockJob: Job? = null
    /** True from the end of a session until its last playlist changes are done. */
    private var finishing = false
    /** True once Stop is pressed, so a car doesn't show the end of the session as a problem. */
    private var stopPressed = false
    private lateinit var mediaCard: MediaCard
    private var voice: VoiceListener? = null
    private var batteryLog: BatteryLog? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DebugLog.init(this)
        SongHistory.init(this)
        ListenStats.init(this)
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Listening sessions", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows the countdown with Keep, Pause and Skip buttons"
            }
        )
        mediaCard = MediaCard.get(this)
        scope.launch {
            Session.ui
                .map {
                    listOf(
                        it.running, it.track?.id, it.secondsLeft, it.kept, it.paused, it.status,
                        it.listenSeconds, it.undoLabel, it.playlist?.name, it.handsOn, it.toEnd, it.songSeconds, it.songLength,
                    )
                }
                .distinctUntilChanged()
                .collect { refresh() }
        }
    }

    /** Brings the notification, the media card and the widget up to date. */
    private fun refresh() {
        val ui = Session.ui.value
        if (ui.running) mediaCard.update(ui, onArtLoaded = ::refresh)
        if (ui.running && !finishing) {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(ui))
        }
        VibeCheckWidget.show(this, ui, mediaCard.art)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val config = Session.pending
                Session.pending = null
                if (config != null) startSession(config) else stopSelf()
            }
            // A song that's already kept stays put, like the dimmed Keep button in the app.
            ACTION_KEEP -> if (!Session.ui.value.kept) Session.send(Command.Keep)
            ACTION_PAUSE -> Session.send(Command.TogglePause)
            ACTION_SKIP -> Session.send(Command.SkipNow)
            ACTION_UNDO -> Session.send(Command.Undo)
            ACTION_STOP -> stopSession()
            ACTION_VOICE -> updateVoice()
        }
        if (runJob?.isActive != true && !finishing && intent?.action != ACTION_START) stopSelf()
        return START_NOT_STICKY
    }

    private fun startSession(config: SessionConfig) {
        val playlist = config.playlist
        runJob?.cancel()
        finishing = false
        stopPressed = false
        mediaCard.session.isActive = true
        val prefs = Prefs(this)
        prefs.sessionSummary = null
        Session.update {
            SessionUi(running = true, playlist = playlist, listenSeconds = prefs.listenSeconds, handsOn = prefs.handsOn, status = "Connecting to Spotify…")
        }
        goForeground()
        acquireWakeLock()

        // Spotify's own updates have changed what it plays when asked, so the debug log says which one this is.
        val spotify = runCatching { packageManager.getPackageInfo("com.spotify.music", 0).versionName }.getOrNull()
        DebugLog.i("Spotify app: ${spotify ?: "not found"}, Android Auto: ${if (CarService.inCar) "connected" else "not connected"}")

        val runner = SkipRunner(
            host = PhoneSessionHost(this),
            config = config,
            listenMs = prefs.listenSeconds * 1000L,
            startPercent = prefs.startPercent,
            handsOn = prefs.handsOn,
        )
        Session.runner = runner
        batteryLog = BatteryLog(this)
        updateVoice()
        runJob = scope.launch {
            val message = runner.run()
            finish(runner, message)
        }
    }

    /**
     * Asks the session to stop. The session stops by itself between songs, which lets a
     * keep or skip that's being saved finish first. If it's busy with something else, such as
     * loading songs or waiting on Spotify, it's stopped outright after a few seconds.
     */
    private fun stopSession() {
        val runner = Session.runner ?: run {
            // While the last playlist changes are finishing, the service stays until they're done.
            if (!finishing) stopSelf()
            return
        }
        DebugLog.i("Stop pressed")
        stopPressed = true
        if (runner.startedPlayback) {
            // Stop means stop the music too. Runs outside the service's own scope, so it still
            // finishes after the service shuts down, and a busy session can't hold it up.
            val client = SpotifyClient.get(this)
            backgroundScope.launch {
                try {
                    client.pause()
                    DebugLog.i("Paused Spotify")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    DebugLog.e("Couldn't pause Spotify", e)
                }
            }
        }
        Session.send(Command.Stop)
        Session.update { it.copy(status = "Stopping…") }
        val job = runJob
        scope.launch {
            delay(STOP_GRACE_MS)
            if (job?.isActive == true && Session.runner === runner) {
                DebugLog.e("Session didn't stop by itself in ${STOP_GRACE_MS / 1000} s; stopping it now")
                job.cancel()
                finish(runner, "Session stopped.")
            }
        }
    }

    private fun finish(runner: SkipRunner, message: String) {
        if (Session.runner !== runner) return
        DebugLog.i("Session ended: $message")
        Session.runner = null
        endVoice()
        // A session that ended because something went wrong only says what.
        val summary = if (stopPressed || runner.playedEverySong) runner.summary() else null
        // Also saved, because Stop can be pressed on the notification or in the car, long before
        // VibeCheck is opened again.
        Prefs(this).sessionSummary = summary
        Session.update { it.copy(running = false, secondsLeft = null, finishedMessage = message, summary = summary, recent = emptyList()) }
        // The song's card and its buttons go away now.
        mediaCard.ended(problem = message.takeUnless { stopPressed })
        if (!TidyQueue.busy) return shutDown()

        // The last songs' playlist changes are still on their way to Spotify. Android may close
        // an app that has nothing showing, so the notification stays until they're done.
        DebugLog.i("Waiting for the last clean-up before closing")
        finishing = true
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, finishingNotification())
        scope.launch {
            TidyQueue.waitUntilDone(FINISH_CLEAN_UP_MS)
            // A new session may have started meanwhile. It keeps the service for itself.
            if (finishing && Session.runner == null) shutDown()
        }
    }

    private fun shutDown() {
        finishing = false
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun finishingNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Finishing the last playlist changes…")
            .setContentIntent(openAppIntent(this))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    override fun onDestroy() {
        scope.cancel()
        releaseWakeLock()
        Session.runner = null
        endVoice()
        if (Session.ui.value.running) {
            Session.update { it.copy(running = false, secondsLeft = null) }
            mediaCard.ended(problem = null)
        }
        // Back to the Listen button.
        VibeCheckWidget.show(this, Session.ui.value, art = null)
        super.onDestroy()
    }

    private fun goForeground() {
        val notification = buildNotification(Session.ui.value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    /** Starts or stops listening for voice commands, to match the switch in Settings. */
    private fun updateVoice() {
        val wanted = Session.runner != null && Prefs(this).voiceCommands
        if (!wanted) {
            if (voice != null) {
                stopVoice()
                goForeground()
            }
            Voice.current.value = VoiceState()
            return
        }
        // Already listening, or waiting to.
        if (voice != null && Voice.state.value.mode != VoiceState.Mode.PROBLEM) return
        stopVoice()
        val problem = Voice.problem(this) ?: micProblem()
        if (problem != null || checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            DebugLog.e("Voice commands can't start: $problem")
            Voice.current.value = VoiceState(VoiceState.Mode.PROBLEM, problem)
            return
        }
        voice = VoiceListener(this, scope).also { it.start() }
    }

    /** Tells Android this service uses the mic. It only agrees while VibeCheck is on the screen. */
    private fun micProblem(): String? {
        // Before Android 11, any service that shows a notification may use it.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        return try {
            startForeground(NOTIFICATION_ID, buildNotification(Session.ui.value), type)
            null
        } catch (e: SecurityException) {
            DebugLog.e("Android didn't allow the mic", e)
            "Open VibeCheck once to turn the mic on."
        } catch (e: IllegalStateException) {
            DebugLog.e("Android didn't allow the mic", e)
            "Open VibeCheck once to turn the mic on."
        }
    }

    private fun stopVoice() {
        val listener = voice ?: return
        voice = null
        listener.stop()
        DebugLog.i(listener.summary())
    }

    /** The session is over: the mic goes off and the battery is noted. */
    private fun endVoice() {
        stopVoice()
        Voice.current.value = VoiceState()
        batteryLog?.ended("Voice commands were ${if (Prefs(this).voiceCommands) "on" else "off"}.")
        batteryLog = null
    }

    private fun buildNotification(ui: SessionUi): Notification {
        val track = ui.track
        val title = track?.name ?: ui.playlist?.name ?: getString(R.string.app_name)
        val text = ui.subtitle(withPaused = true, withCountdown = true)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setLargeIcon(mediaCard.art)
            .setContentIntent(openAppIntent(this))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        // These buttons are for Android 12 and older. Android 13 and later draw the media card's
        // buttons from the media session instead (see MediaCard).
        var actions = 0
        if (track != null) {
            if (!ui.kept) { builder.addAction(R.drawable.lc_keep, "Keep", buttonIntent(this, ACTION_KEEP)); actions++ }
            builder.addAction(
                if (ui.paused) R.drawable.lc_play else R.drawable.lc_pause,
                if (ui.paused) "Play" else "Pause",
                buttonIntent(this, ACTION_PAUSE),
            )
            actions++
            builder.addAction(R.drawable.lc_skip, "Skip", buttonIntent(this, ACTION_SKIP)); actions++
        }
        if (actions < 3) { builder.addAction(R.drawable.lc_stop, "Stop", buttonIntent(this, ACTION_STOP)); actions++ }
        builder.setStyle(
            MediaStyle()
                .setMediaSession(mediaCard.session.sessionToken)
                .setShowActionsInCompactView(*IntArray(minOf(actions, 3)) { it })
        )
        return builder.build()
    }

    private fun acquireWakeLock() {
        // Keeps the countdown ticking while the screen is off. Released when the session ends.
        val lock = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VibeCheck:session")
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        // Android wants a time limit on these, as a safety net. A session can run longer than
        // any sensible limit, so the lock is taken again well before each limit runs out.
        wakeLockJob?.cancel()
        wakeLockJob = scope.launch {
            while (true) {
                lock.acquire(WAKE_LOCK_MS)
                delay(WAKE_LOCK_MS / 2)
            }
        }
    }

    private fun releaseWakeLock() {
        wakeLockJob?.cancel()
        wakeLockJob = null
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    companion object {
        /** For short requests that must outlive the service, like pausing Spotify on Stop. */
        private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private const val CHANNEL_ID = "session"
        private const val NOTIFICATION_ID = 1
        private const val STOP_GRACE_MS = 3_000L
        /** How long the notification stays after a session for its last playlist changes. */
        private const val FINISH_CLEAN_UP_MS = 60_000L
        private const val WAKE_LOCK_MS = 60 * 60 * 1000L
        private const val ACTION_START = "app.vibecheck.START"
        const val ACTION_KEEP = "app.vibecheck.KEEP"
        const val ACTION_PAUSE = "app.vibecheck.PAUSE"
        const val ACTION_SKIP = "app.vibecheck.SKIP"
        const val ACTION_UNDO = "app.vibecheck.UNDO"
        const val ACTION_STOP = "app.vibecheck.STOP"
        private const val ACTION_VOICE = "app.vibecheck.VOICE"

        /** What the buttons in the notification and widget send here. */
        fun buttonIntent(context: Context, action: String): PendingIntent =
            PendingIntent.getService(
                context, action.hashCode(),
                Intent(context, SessionService::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        /** Opens VibeCheck, for a tap on the notification or the media card. */
        fun openAppIntent(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )

        fun start(context: Context, config: SessionConfig) {
            Session.pending = config
            val intent = Intent(context, SessionService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        /** Has the session playing now, if there is one, turn voice commands on or off as set in Settings. */
        fun refreshVoice(context: Context) {
            if (Session.runner == null) return
            context.startService(Intent(context, SessionService::class.java).setAction(ACTION_VOICE))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, SessionService::class.java).setAction(ACTION_STOP))
        }
    }
}
