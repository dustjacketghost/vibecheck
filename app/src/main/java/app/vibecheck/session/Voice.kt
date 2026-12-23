package app.vibecheck.session

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the listening page shows about voice commands. */
data class VoiceState(
    val mode: Mode = Mode.OFF,
    /** Why it isn't listening, for [Mode.WAITING] and [Mode.PROBLEM]. */
    val why: String? = null,
    /** What was just heard, for a few seconds. */
    val heard: String? = null,
) {
    enum class Mode {
        OFF,
        LISTENING,
        /** The mic is off for now and comes back by itself. */
        WAITING,
        /** It can't listen until something changes. */
        PROBLEM,
    }
}

/** Voice commands: whether they can work on this phone, and what they're doing now. */
object Voice {
    internal val current = MutableStateFlow(VoiceState())
    val state: StateFlow<VoiceState> = current

    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Why voice commands can't work here, in words for the screen, or null if they can. */
    fun problem(context: Context): String? = when {
        !SpeechEngine.fitsThisPhone -> "Voice commands need a phone with a 64-bit processor."
        !hasPermission(context) -> "VibeCheck isn't allowed to use the microphone."
        else -> null
    }
}
