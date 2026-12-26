package app.vibecheck.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vibecheck.MainViewModel
import app.vibecheck.UpdateCheck
import app.vibecheck.update.UpdateInfo
import app.vibecheck.update.Updater
import kotlin.math.roundToInt

/**
 * The slim bar at the top of the home screen when there's a newer version. Its button updates right
 * away; tapping the rest of the bar opens and closes the list of what's new.
 */
@Composable
internal fun UpdateBar(info: UpdateInfo, vm: MainViewModel, listening: Boolean) {
    val accent = LocalAccent.current
    val shape = RoundedCornerShape(24.dp)
    var open by rememberSaveable(info.build) { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.5.dp, accent.gradient, shape)
            .whatsNewToggle(info, open) { open = !open }
            .animateContentSize()
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(accent.gradient),
                contentAlignment = Alignment.Center,
            ) {
                if (vm.updates.findingNewest) {
                    CircularProgressIndicator(Modifier.size(22.dp), color = accent.onGradient, strokeWidth = 2.5.dp)
                } else {
                    Icon(Lucide.Update, contentDescription = null, tint = accent.onGradient, modifier = Modifier.size(22.dp))
                }
            }
            UpdateText(info, vm, listening, open, Modifier.weight(1f))
            UpdateAction(vm, listening)
        }
        vm.updates.updateProgress?.let { FadeProgress(it, Modifier.padding(top = 12.dp)) }
        if (open) WhatsNew(info, Modifier.padding(top = 12.dp))
    }
}

/**
 * The updates row in Settings. Tapping it checks, and the row itself shows the answer: up to date,
 * or a new version with its Update button. Check again looks for one newer still.
 */
@Composable
internal fun UpdateRow(vm: MainViewModel, listening: Boolean) {
    val colors = MaterialTheme.colorScheme
    val info = vm.updates.update
    var open by rememberSaveable(info?.build) { mutableStateOf(false) }
    val version = "Version ${Updater.currentVersion}"
    Column(
        Modifier
            .fillMaxWidth()
            .then(
                if (info != null) Modifier.whatsNewToggle(info, open) { open = !open }
                else Modifier.clickable(enabled = !vm.updates.checkingForUpdate) { vm.updates.checkForUpdate(force = true) }
            )
            .animateContentSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 32.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when {
                vm.updates.checkingForUpdate || vm.updates.findingNewest ->
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                info == null && vm.updates.updateCheck == UpdateCheck.UP_TO_DATE ->
                    Icon(Lucide.Check, contentDescription = null, tint = colors.primary, modifier = Modifier.size(22.dp))
                else -> Icon(Lucide.Update, contentDescription = null, tint = colors.primary, modifier = Modifier.size(22.dp))
            }
            if (info != null) {
                val answer = when {
                    vm.updates.checkingForUpdate -> "Checking for a newer one…"
                    vm.updates.updateCheck == UpdateCheck.STILL_NEWEST -> "Still the newest. Checked just now."
                    vm.updates.updateCheck == UpdateCheck.FAILED -> "Couldn't check. ${vm.updates.updateCheckProblem}"
                    else -> null
                }
                UpdateText(info, vm, listening, open, Modifier.weight(1f), answer)
                UpdateAction(vm, listening)
            } else {
                val (title, detail) = when {
                    vm.updates.checkingForUpdate -> "Checking…" to version
                    vm.updates.updateCheck == UpdateCheck.UP_TO_DATE -> "Up to date" to "Version ${Updater.versionName} · Checked just now"
                    vm.updates.updateCheck == UpdateCheck.FAILED -> "Couldn't check" to "${vm.updates.updateCheckProblem} Tap to try again."
                    else -> "Check for updates" to version
                }
                TitleAndDetail(title, detail, Modifier.weight(1f))
            }
        }
        vm.updates.updateProgress?.let { FadeProgress(it, Modifier.padding(start = 36.dp, top = 10.dp)) }
        if (info != null && !vm.updates.checkingForUpdate && !vm.updates.findingNewest && vm.updates.updateProgress == null) {
            // Its own padding lines the words up with the title above.
            TextButton(
                onClick = { vm.updates.checkForUpdate(force = true) },
                contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier.padding(start = 24.dp),
            ) { Text("Check again") }
        }
        if (info != null && open) WhatsNew(info, Modifier.padding(top = 12.dp))
    }
}

/** Makes the whole bar or row open and close what's new, when there's anything to show. */
private fun Modifier.whatsNewToggle(info: UpdateInfo, open: Boolean, onToggle: () -> Unit): Modifier =
    if (info.changes.isEmpty()) this
    else clickable(onClickLabel = if (open) "Hide what's new" else "See what's new", onClick = onToggle)

/** The version and how it's going. [answer] is what Check again in Settings found, when it has just been tapped. */
@Composable
private fun UpdateText(
    info: UpdateInfo,
    vm: MainViewModel,
    listening: Boolean,
    open: Boolean,
    modifier: Modifier,
    answer: String? = null,
) {
    val context = LocalContext.current
    val size = if (info.bytes > 0) Formatter.formatShortFileSize(context, info.bytes) else null
    val progress = vm.updates.updateProgress
    val problem = vm.updates.updateProblem
    val youHave = listOfNotNull("You have ${Updater.versionName}", size).joinToString(" · ")
    val (title, detail) = when {
        progress != null && progress >= 1f -> "Installing ${info.version}" to "Android may ask you to confirm"
        progress != null -> "Downloading ${info.version}" to "${(progress * 100).roundToInt()}%" + (size?.let { " of $it" } ?: "")
        vm.updates.findingNewest -> "Finding the newest" to "Just a moment"
        // Installing restarts VibeCheck, which would cut the session off.
        listening -> "${info.version} is ready" to listOfNotNull(answer, "Stop listening first, then update").joinToString(" ")
        answer != null -> "${info.version} is ready" to answer
        problem != null -> "That didn't work" to problem
        open || info.changes.isEmpty() -> "${info.version} is ready" to youHave
        else -> "${info.version} is ready" to "See what's new"
    }
    TitleAndDetail(title, detail, modifier)
}

@Composable
private fun TitleAndDetail(title: String, detail: String, modifier: Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(
            detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The Update button, or Try again after a problem. Hidden while finding, downloading or listening. */
@Composable
private fun UpdateAction(vm: MainViewModel, listening: Boolean) {
    val context = LocalContext.current
    val accent = LocalAccent.current
    var askForPermission by remember { mutableStateOf(false) }
    val start: () -> Unit = {
        if (context.packageManager.canRequestPackageInstalls()) vm.updates.installUpdate(context) else askForPermission = true
    }
    when {
        listening || vm.updates.findingNewest || vm.updates.updateProgress != null -> Unit
        vm.updates.updateProblem != null -> TextButton(onClick = start) { Text("Try again") }
        else -> Box(
            Modifier
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = start),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.heightIn(min = 40.dp).clip(CircleShape).background(accent.gradient).padding(horizontal = 20.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Update", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = accent.onGradient)
            }
        }
    }
    if (askForPermission) {
        AlertDialog(
            onDismissRequest = { askForPermission = false },
            title = { Text("Allow VibeCheck to install updates") },
            text = {
                Text(
                    "Android needs your OK once before VibeCheck can install its own updates. " +
                        "Turn on \"Allow from this source\" on the next screen, then come back and tap Update again."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    askForPermission = false
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    )
                }) { Text("Open settings") }
            },
            dismissButton = { TextButton(onClick = { askForPermission = false }) { Text("Not now") } },
        )
    }
}

/** Every change since the installed version, one per line. */
@Composable
private fun WhatsNew(info: UpdateInfo, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider(Modifier.padding(bottom = 4.dp))
        info.changes.forEach { change ->
            Row(Modifier.padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.padding(top = 7.dp).size(6.dp).clip(CircleShape).background(colors.primary))
                Text(change, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** A thin progress line filled with the accent's fade. */
@Composable
private fun FadeProgress(progress: Float, modifier: Modifier) {
    val value = progress.coerceIn(0f, 1f)
    Box(
        modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f) },
    ) {
        Box(Modifier.fillMaxWidth(value).fillMaxHeight().clip(CircleShape).background(LocalAccent.current.gradient))
    }
}
