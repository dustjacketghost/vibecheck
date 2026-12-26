package app.vibecheck.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.vibecheck.MainActivity
import app.vibecheck.R
import app.vibecheck.data.DebugLog
import app.vibecheck.data.MissingSong
import app.vibecheck.data.MissingSongs
import app.vibecheck.data.PlaylistCache
import app.vibecheck.data.PlaylistWatch
import app.vibecheck.data.Prefs
import app.vibecheck.data.SavedPlaylists
import app.vibecheck.session.PlaylistLoader
import app.vibecheck.session.Session
import app.vibecheck.session.TidyQueue
import app.vibecheck.spotify.NotLoggedInException
import app.vibecheck.spotify.SpotifyClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/** Looks for songs that have gone missing from the watched playlists. */
internal object MissingSongsCheck {
    private const val CHANNEL_ID = "missing"
    private const val NOTIFICATION_ID = 2
    private const val LAST_CLEAN_UP_MS = 60_000L
    private val running = Mutex()

    /** The background check: whatever it finds goes in a notification. */
    suspend fun runAndNotify(context: Context) {
        val start = System.currentTimeMillis()
        run(context)
        val found = MissingSongs(context).all().filter { it.foundAt >= start }
        if (found.isNotEmpty()) notify(context, found)
    }

    /**
     * Compares every watched playlist with its songs saved on the phone. Nothing is checked during a
     * session, which keeps its own playlist's saved songs in step itself.
     */
    suspend fun run(context: Context) {
        val prefs = Prefs(context)
        if (!prefs.isLoggedIn || !running.tryLock()) return
        try {
            // The last songs of a session may still be on their way out of a playlist.
            withContext(Dispatchers.Main) { TidyQueue.waitUntilDone(LAST_CLEAN_UP_MS) }
            // Only playlists still in your Spotify, because the others have no bell to turn off.
            val playlists = withContext(Dispatchers.IO) { SavedPlaylists(context).load() }?.playlists.orEmpty()
            val watched = prefs.watchedPlaylists
            val loader = PlaylistLoader(SpotifyClient.get(context), PlaylistCache(context), PlaylistWatch(context))
            for (playlist in playlists.filter { it.id in watched }) {
                if (Session.ui.value.running) return
                try {
                    loader.load(playlist)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: NotLoggedInException) {
                    return
                } catch (e: Exception) {
                    DebugLog.e("Couldn't check ${playlist.name} for missing songs", e)
                }
            }
        } finally {
            running.unlock()
        }
    }

    fun notify(context: Context, songs: List<MissingSong>) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Missing songs", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Says when songs leave a playlist you're watching"
            }
        )
        val open = PendingIntent.getActivity(
            context, NOTIFICATION_ID,
            Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_MISSING).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = lines(songs).joinToString("\n")
        manager.notify(
            NOTIFICATION_ID,
            Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(headline(songs))
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    /** Takes the notification away, once its songs have been seen in the app. */
    fun clearNotification(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
}
