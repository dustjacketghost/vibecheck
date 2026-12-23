package app.vibecheck.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.vibecheck.MainViewModel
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
 * The line under the buttons on the listening page. It turns voice commands on and off, and shows
 * what can be said, what was just heard, or why the mic is off.
 */
@Composable
internal fun VoiceBar(vm: MainViewModel, voice: VoiceState) {
    val colors = MaterialTheme.colorScheme
    val on = vm.voiceCommands && voice.mode != VoiceState.Mode.PROBLEM
    val listening = voice.mode == VoiceState.Mode.LISTENING
    val turn = rememberVoiceSwitch(vm)
    Row(
        Modifier
            .padding(top = 12.dp, bottom = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(if (on) colors.secondary.copy(alpha = 0.14f) else colors.surfaceVariant.copy(alpha = 0.5f))
            .toggleable(value = on, role = Role.Switch, onValueChange = turn)
            .semantics { contentDescription = "Voice commands" }
            .heightIn(min = 48.dp)
            .padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            if (on) Lucide.Mic else Lucide.MicOff,
            contentDescription = null,
            tint = if (listening) colors.secondary else colors.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Text(
            voice.heard ?: voice.why ?: if (on) "Say “next” to keep, or “skip”" else "Voice is off",
            style = MaterialTheme.typography.bodyMedium,
            color = if (voice.heard != null) colors.secondary else colors.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        // The whole line is the switch, so this only shows which way it's set.
        Switch(checked = on, onCheckedChange = null, modifier = Modifier.scale(0.85f))
    }
}
