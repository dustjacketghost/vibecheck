package app.vibecheck.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.vibecheck.MainViewModel
import app.vibecheck.session.SpeechEngine
import app.vibecheck.session.Voice
import app.vibecheck.session.VoiceState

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
