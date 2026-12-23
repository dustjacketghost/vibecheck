package app.vibecheck.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.vibecheck.MainViewModel
import app.vibecheck.session.Haptic
import app.vibecheck.session.Voice
import app.vibecheck.session.VoiceState

/** Turns voice commands on or off, asking for the microphone the first time. */
@Composable
internal fun rememberVoiceSwitch(vm: MainViewModel): (Boolean) -> Unit {
    val context = LocalContext.current
    val askForMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) vm.updateVoiceCommands(true)
        else vm.message = "Voice commands need the microphone. You can allow it in Android's settings, under Apps, VibeCheck, Permissions."
    }
    return { on ->
        if (on && !Voice.hasPermission(context)) askForMic.launch(Manifest.permission.RECORD_AUDIO) else vm.updateVoiceCommands(on)
    }
}

/**
 * The mic button under the controls on the listening page. It turns voice commands on and off. The
 * words under it show what can be said, what was just heard, or why the mic is off.
 */
@Composable
internal fun VoiceButton(vm: MainViewModel, voice: VoiceState) {
    val colors = MaterialTheme.colorScheme
    val on = vm.voiceCommands && voice.mode != VoiceState.Mode.PROBLEM
    // The color means the mic is open. It stays plain while voice waits, for a call to end say.
    val listening = on && voice.mode == VoiceState.Mode.LISTENING
    val turn = rememberVoiceSwitch(vm)
    Column(
        Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            checked = on,
            onCheckedChange = { value ->
                vm.vibrate(Haptic.TICK)
                turn(value)
            },
            modifier = Modifier.size(52.dp).semantics { role = Role.Switch },
            shape = CircleShape,
            color = if (listening) colors.secondary.copy(alpha = 0.14f).compositeOver(colors.background) else colors.surfaceContainer,
            contentColor = if (listening) colors.secondary else colors.onSurfaceVariant,
            border = BorderStroke(1.5.dp, if (listening) colors.secondary else colors.outline),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(if (on) Lucide.Mic else Lucide.MicOff, contentDescription = "Voice commands", modifier = Modifier.size(24.dp))
            }
        }
        Text(
            voice.heard ?: voice.why ?: if (on) "Say “next” or “skip”" else "Voice is off",
            style = MaterialTheme.typography.bodyMedium,
            color = if (voice.heard != null) colors.secondary else colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
