package app.vibecheck.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.vibecheck.MainActivity
import app.vibecheck.R
import app.vibecheck.data.DebugLog
import app.vibecheck.data.SongHistory
import app.vibecheck.data.Prefs
import app.vibecheck.spotify.SpotifyClient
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
 * for this, so the notification doubles as a remote: Keep, Pause and Skip.
 */
class SessionService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var runJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DebugLog.init(this)
        SongHistory.init(this)
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Listening sessions", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows the countdown with Keep, Pause and Skip buttons"
            }
        )
        scope.launch {
            Session.ui
                .map { listOf(it.running, it.track?.id, it.secondsLeft, it.kept, it.liked, it.paused, it.status) }
                .distinctUntilChanged()
                .collect {
                    val ui = Session.ui.value
                    if (ui.running) manager.notify(NOTIFICATION_ID, buildNotification(ui))
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val config = Session.pending
                Session.pending = null
                if (config != null) startSession(config) else stopSelf()
            }
            ACTION_KEEP -> Session.send(Command.Keep)
            ACTION_PAUSE -> Session.send(Command.TogglePause)
            ACTION_SKIP -> Session.send(Command.SkipNow)
            ACTION_STOP -> stopSession()
        }
        if (runJob?.isActive != true && intent?.action != ACTION_START) stopSelf()
        return START_NOT_STICKY
    }

    private fun startSession(config: SessionConfig) {
        val playlist = config.playlist
        runJob?.cancel()
        val prefs = Prefs(this)
        Session.update {
            SessionUi(running = true, playlist = playlist, listenSeconds = prefs.listenSeconds, status = "Connecting to Spotify…")
        }
        goForeground()
        acquireWakeLock()

        val runner = SkipRunner(
            context = applicationContext,
            client = SpotifyClient.get(this),
            config = config,
            listenMs = prefs.listenSeconds * 1000L,
            startPercent = prefs.startPercent,
        )
        Session.runner = runner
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
        val runner = Session.runner ?: return stopSelf()
        DebugLog.i("Stop pressed")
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
        Session.update { it.copy(running = false, secondsLeft = null, finishedMessage = message) }
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        releaseWakeLock()
        Session.runner = null
        Session.update { if (it.running) it.copy(running = false, secondsLeft = null) else it }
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

    private fun buildNotification(ui: SessionUi): Notification {
        val track = ui.track
        val title = track?.name ?: ui.playlist?.name ?: getString(R.string.app_name)
        val text = when {
            track == null -> ui.status.ifBlank { "Getting ready…" }
            ui.kept -> "Kept ✓ · ${track.artists}"
            ui.paused -> "Paused · ${track.artists}"
            ui.secondsLeft != null -> "Skipping in ${ui.secondsLeft}s · ${track.artists}"
            ui.status.isNotBlank() -> ui.status
            else -> track.artists
        }
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        var actions = 0
        if (track != null) {
            if (!ui.kept) { builder.addAction(0, "Keep", serviceIntent(ACTION_KEEP, 1)); actions++ }
            builder.addAction(0, if (ui.paused) "Play" else "Pause", serviceIntent(ACTION_PAUSE, 2)); actions++
            builder.addAction(0, "Skip", serviceIntent(ACTION_SKIP, 3)); actions++
        }
        if (actions < 3) builder.addAction(0, "Stop", serviceIntent(ACTION_STOP, 4))
        return builder.build()
    }

    private fun serviceIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this, requestCode,
            Intent(this, SessionService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        // Keeps the countdown ticking while the screen is off. Released when the session ends.
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VibeCheck:session")
            .apply {
                setReferenceCounted(false)
                acquire(3 * 60 * 60 * 1000L)
            }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    companion object {
        /** For short requests that must outlive the service, like pausing Spotify on Stop. */
        private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private const val CHANNEL_ID = "session"
        private const val NOTIFICATION_ID = 1
        private const val STOP_GRACE_MS = 3_000L
        private const val ACTION_START = "app.vibecheck.START"
        private const val ACTION_KEEP = "app.vibecheck.KEEP"
        private const val ACTION_PAUSE = "app.vibecheck.PAUSE"
        private const val ACTION_SKIP = "app.vibecheck.SKIP"
        private const val ACTION_STOP = "app.vibecheck.STOP"
        fun start(context: Context, config: SessionConfig) {
            Session.pending = config
            val intent = Intent(context, SessionService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, SessionService::class.java).setAction(ACTION_STOP))
        }
    }
}
