package app.vibecheck

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import app.vibecheck.data.DebugLog
import app.vibecheck.data.Prefs
import app.vibecheck.data.SongHistory
import app.vibecheck.data.ListenStats
import app.vibecheck.session.Covers
import app.vibecheck.session.Session
import app.vibecheck.session.SessionService
import app.vibecheck.ui.VibeCheckApp
import app.vibecheck.ui.VibeTheme
import app.vibecheck.widget.VibeCheckWidget

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugLog.init(this)
        SongHistory.init(this)
        ListenStats.init(this)
        enableEdgeToEdge()
        // Only on a fresh start, so rotating the phone doesn't replay an old login link.
        if (savedInstanceState == null) {
            handleLoginRedirect(intent)
            handleListen(intent)
            handleMissing(intent)
            // Off the main thread, because deleting files can take a moment.
            Thread { Covers.deleteOldSavedCovers(applicationContext) }.start()
        }
        // A widget placed before version 0.2.23 gets its Listen button's code this way.
        VibeCheckWidget.refreshIdle(this)
        setContent {
            VibeTheme(vm.accent) {
                VibeCheckApp(vm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLoginRedirect(intent)
        handleListen(intent)
        handleMissing(intent)
    }

    override fun onResume() {
        super.onResume()
        // Android only lets the mic be turned on while VibeCheck is on the screen. A session started
        // from the car, or a mic permission given in Android's settings, gets its voice commands now.
        SessionService.refreshVoice(this)
    }

    /** The widget's Listen button opens VibeCheck this way, to start the default playlist. */
    private fun handleListen(intent: Intent?) {
        if (intent?.action != ACTION_LISTEN) return
        intent.action = Intent.ACTION_MAIN
        // Any app on the phone can open VibeCheck and ask for this, so only the widget's own
        // button, which carries a code no other app can see, may start a session.
        val fromWidget = intent.getStringExtra(EXTRA_WIDGET_KEY) == Prefs(this).widgetKey
        intent.removeExtra(EXTRA_WIDGET_KEY)
        if (!fromWidget) {
            DebugLog.e("Ignored a Listen request that didn't come from VibeCheck's widget")
            return
        }
        if (vm.loggedIn && !Session.ui.value.running) vm.listenRequested = true
    }

    /** A tap on the notification about missing songs opens the list of them. */
    private fun handleMissing(intent: Intent?) {
        if (intent?.action != ACTION_MISSING) return
        intent.action = Intent.ACTION_MAIN
        vm.missing.open = true
    }

    companion object {
        const val ACTION_MISSING = "app.vibecheck.MISSING"
        const val ACTION_LISTEN = "app.vibecheck.LISTEN"
        const val EXTRA_WIDGET_KEY = "app.vibecheck.WIDGET_KEY"
    }

    private fun handleLoginRedirect(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "vibecheck" && data.host == "callback") {
            vm.onLoginRedirect(data)
            intent.data = null
        }
    }
}
