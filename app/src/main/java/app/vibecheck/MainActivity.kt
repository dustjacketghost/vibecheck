package app.vibecheck

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import app.vibecheck.data.DebugLog
import app.vibecheck.data.SongHistory
import app.vibecheck.ui.VibeCheckApp
import app.vibecheck.ui.VibeTheme

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugLog.init(this)
        SongHistory.init(this)
        enableEdgeToEdge()
        // Only on a fresh start, so rotating the phone doesn't replay an old login link.
        if (savedInstanceState == null) handleLoginRedirect(intent)
        setContent {
            VibeTheme(vm.accent) {
                VibeCheckApp(vm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLoginRedirect(intent)
    }

    private fun handleLoginRedirect(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "vibecheck" && data.host == "callback") {
            vm.onLoginRedirect(data)
            intent.data = null
        }
    }
}
