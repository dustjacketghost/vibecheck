package app.vibecheck.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect

/** When the listening page keeps the screen from turning off. */
enum class KeepScreenOn(val label: String) {
    OFF("Off"),
    CHARGING("While charging"),
    ALWAYS("Always");

    /** Whether the screen stays on now. Only ever while a song is playing. */
    fun applies(playing: Boolean, pluggedIn: Boolean): Boolean = playing && when (this) {
        OFF -> false
        CHARGING -> pluggedIn
        ALWAYS -> true
    }

    companion object {
        fun fromName(name: String?): KeepScreenOn = entries.firstOrNull { it.name == name } ?: OFF
    }
}

/**
 * Keeps the screen on for as long as this is on the page and [choice] says so. Android only
 * honors it while the app is showing, and its own screen timer takes over again afterwards.
 */
@Composable
internal fun KeepScreenOnEffect(choice: KeepScreenOn, playing: Boolean) {
    val pluggedIn = if (choice == KeepScreenOn.CHARGING) rememberPluggedIn() else false
    val keepOn = choice.applies(playing, pluggedIn)
    val view = LocalView.current
    DisposableEffect(view, keepOn) {
        view.keepScreenOn = keepOn
        onDispose { view.keepScreenOn = false }
    }
}

/**
 * True while the phone is plugged in or on a wireless charger. A full battery, or one the phone
 * has stopped topping up to protect it, still counts.
 */
@Composable
private fun rememberPluggedIn(): Boolean {
    val context = LocalContext.current
    var pluggedIn by remember { mutableStateOf(false) }
    LifecycleStartEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                pluggedIn = intent.isPluggedIn()
            }
        }
        // Android hands back the battery's current state right away, then sends every change.
        val now = ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        pluggedIn = now?.isPluggedIn() == true
        onStopOrDispose { context.unregisterReceiver(receiver) }
    }
    return pluggedIn
}

private fun Intent.isPluggedIn() = getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
