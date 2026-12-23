package app.vibecheck.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.vibecheck.MainViewModel
import app.vibecheck.session.SpeechEngine
import app.vibecheck.session.Voice
import app.vibecheck.session.VoiceCommand
import app.vibecheck.session.VoiceState
import app.vibecheck.session.VoiceWords

/**
 * The switch for voice commands, in Settings and in the listening page's quick settings. Turning
 * them on asks for the microphone the first time.
 */
@Composable
internal fun VoiceSwitch(vm: MainViewModel, detail: String) {
    val context = LocalContext.current
    val askForMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) vm.updateVoiceCommands(true)
        else vm.message = "Voice commands need the microphone. You can allow it in Android's settings, under Apps, VibeCheck, Permissions."
    }
    SwitchRow(
        "Voice commands",
        if (SpeechEngine.fitsThisPhone) detail else Voice.problem(context),
        vm.voiceCommands && Voice.problem(context) == null,
        { on -> if (on && !Voice.hasPermission(context)) askForMic.launch(Manifest.permission.RECORD_AUDIO) else vm.updateVoiceCommands(on) },
        enabled = SpeechEngine.fitsThisPhone,
    )
}

/** What each command does on the left, and what can be said for it on the right. */
@Composable
internal fun VoicePhrases() {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        VoiceWords.sayable.forEach { (command, phrases) ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    command.label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(0.3f).alignByBaseline(),
                )
                Text(
                    phrases.joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(0.7f).alignByBaseline(),
                )
            }
        }
    }
}

private val VoiceCommand.label: String
    get() = when (this) {
        VoiceCommand.KEEP -> "Keep"
        VoiceCommand.SKIP -> "Skip"
        VoiceCommand.PAUSE -> "Pause"
        VoiceCommand.PLAY -> "Play"
        VoiceCommand.UNDO -> "Undo"
        VoiceCommand.ADD_TIME -> "Short + time"
        VoiceCommand.ADD_LONG_TIME -> "Long + time"
    }

/** Takes the swipe hint's place while voice commands are on: what can be said, what was just heard, or why the mic is off. */
@Composable
internal fun VoiceLine(voice: VoiceState) {
    val colors = MaterialTheme.colorScheme
    val listening = voice.mode == VoiceState.Mode.LISTENING
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        Icon(
            Lucide.Mic,
            contentDescription = null,
            tint = if (listening) colors.secondary else colors.onSurfaceVariant,
            modifier = Modifier.size(18.dp).graphicsLayer { alpha = if (listening) 1f else 0.55f },
        )
        Text(
            voice.heard ?: voice.why ?: "Say “next” or “skip”",
            style = MaterialTheme.typography.bodyMedium,
            color = if (voice.heard != null) colors.secondary else colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
