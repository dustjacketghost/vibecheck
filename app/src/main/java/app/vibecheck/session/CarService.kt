package app.vibecheck.session

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.support.v4.media.MediaBrowserCompat.MediaItem
import android.support.v4.media.MediaDescriptionCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.media.MediaBrowserServiceCompat
import androidx.media.utils.MediaConstants
import app.vibecheck.R
import app.vibecheck.data.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * How Android Auto finds VibeCheck. It gives the car one page with one button, Listen, which
 * starts the playlist picked in Settings. While a song plays, the car draws its own playing
 * screen from the same session as the media card on the phone (see [MediaCard]), so Keep, Skip,
 * Pause, Stop and Undo do the same there.
 *
 * Android Auto starts this service by itself when the phone is connected to a car. The listening
 * session runs in [SessionService], as always.
 */
class CarService : MediaBrowserServiceCompat() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var card: MediaCard

    override fun onCreate() {
        super.onCreate()
        DebugLog.init(this)
        card = MediaCard.get(this)
        sessionToken = card.session.sessionToken
        connected = this
        scope.launch {
            Session.ui.map { it.running }.distinctUntilChanged().drop(1).collect { notifyChildrenChanged(PAGE) }
        }
    }

    override fun onDestroy() {
        if (connected === this) connected = null
        if (inCar) DebugLog.i("Android Auto disconnected")
        inCar = false
        scope.cancel()
        super.onDestroy()
    }

    /** Android Auto connects to this service rather than starting it, so there's nothing to do here. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot? {
        // The phone asks for this to leave a "play again" card in the media controls after a
        // session. VibeCheck's card has always gone away then, so the answer is no.
        if (rootHints?.getBoolean(BrowserRoot.EXTRA_RECENT) == true) return null
        if (!mayConnect(clientPackageName, clientUid)) {
            DebugLog.e("Turned away $clientPackageName, which asked to control VibeCheck")
            return null
        }
        DebugLog.i("$clientPackageName connected")
        if (clientPackageName == ANDROID_AUTO) inCar = true
        card.forgetProblem()
        val extras = Bundle().apply {
            putInt(
                MediaConstants.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                MediaConstants.DESCRIPTION_EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            )
        }
        return BrowserRoot(ROOT, extras)
    }

    /**
     * Any app on the phone can ask to connect, and one that's let in could start a session and
     * keep or skip songs, which changes playlists when clean-up is on. So only Android itself,
     * VibeCheck, and the Android Auto that came with the phone are.
     */
    private fun mayConnect(packageName: String, uid: Int): Boolean {
        if (uid == Process.myUid() || uid == Process.SYSTEM_UID) return true
        if (packageName != ANDROID_AUTO) return false
        // The name alone proves nothing, so check that it's really that app asking.
        if (packageManager.getPackagesForUid(uid)?.contains(packageName) != true) return false
        return try {
            packageManager.getApplicationInfo(packageName, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    override fun onLoadChildren(parentId: String, result: Result<List<MediaItem>>) {
        result.sendResult(
            when (parentId) {
                // Cars show the first level as tabs, which can't be buttons themselves.
                ROOT -> listOf(page())
                PAGE -> listOf(listenButton())
                else -> emptyList()
            }
        )
    }

    private fun page() = MediaItem(
        MediaDescriptionCompat.Builder()
            .setMediaId(PAGE)
            .setTitle("Listen")
            .setIconUri(Uri.parse("android.resource://$packageName/drawable/${resources.getResourceEntryName(R.drawable.lc_play)}"))
            .build(),
        MediaItem.FLAG_BROWSABLE,
    )

    private fun listenButton(): MediaItem {
        val plan = planListenFromSaved(this)
        val underneath = when (plan) {
            is ListenPlan.Ready -> plan.config.playlist.name
            is ListenPlan.NotYet -> plan.problem.carMessage
        }
        return MediaItem(
            MediaDescriptionCompat.Builder()
                .setMediaId(MediaCard.LISTEN)
                .setTitle("Listen")
                .setSubtitle(underneath)
                .setIconBitmap(ContextCompat.getDrawable(this, R.drawable.car_listen)?.toBitmap(ICON_PX, ICON_PX))
                .build(),
            MediaItem.FLAG_PLAYABLE,
        )
    }

    companion object {
        private const val ROOT = "root"
        private const val PAGE = "page"
        private const val ANDROID_AUTO = "com.google.android.projection.gearhead"
        private const val ICON_PX = 256

        /** The service while a car is connected. Only touched on the main thread. */
        private var connected: CarService? = null

        /**
         * True while Android Auto is connected. The media card then puts its buttons in the car's
         * order, and the car's forward and back buttons work. Only touched on the main thread.
         */
        var inCar = false
            internal set

        /** Brings the line under the car's Listen button up to date after a change in the app. */
        fun refresh() {
            connected?.notifyChildrenChanged(PAGE)
        }
    }
}
