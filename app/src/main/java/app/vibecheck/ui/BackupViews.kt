package app.vibecheck.ui

import android.content.ActivityNotFoundException
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.vibecheck.MainViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Settings' two backup rows: Save a backup writes History, Stats and the settings to a file kept
 * wherever you choose in Android's file picker, and Restore from a backup reads such a file back
 * in after asking. Under them, when the last backup was saved from this phone.
 */
@Composable
internal fun BackupRows(vm: MainViewModel, listening: Boolean) {
    val context = LocalContext.current
    val backup = vm.backup
    val saveTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { file ->
        if (file != null) backup.save(file)
    }
    // A backup has no file type Android knows, so the picker shows every file.
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
        if (file != null) backup.open(file)
    }
    fun openPicker(open: () -> Unit) {
        try {
            open()
        } catch (e: ActivityNotFoundException) {
            vm.message = "This phone has no app for choosing files, so a backup can't be saved or picked."
        }
    }

    ActionRow(
        Lucide.SaveBackup,
        "Save a backup",
        if (backup.busy) "Working…" else "History, Stats and settings in one file, saved where you choose",
    ) {
        if (!backup.busy) openPicker { saveTo.launch(backup.fileName()) }
    }
    HorizontalDivider()
    // Restoring replaces what a session is still writing to.
    ActionRow(
        Lucide.RestoreBackup,
        "Restore from a backup",
        if (listening) "Stop listening first" else "Pick a backup file. Asks before replacing anything",
    ) {
        when {
            listening -> vm.message = "Go back to the song and tap Stop, then restore."
            !backup.busy -> openPicker { pickFile.launch(arrayOf("*/*")) }
        }
    }
    if (backup.lastSavedAt > 0) {
        HorizontalDivider()
        Text(
            "Last saved ${dayAndTime(backup.lastSavedAt)} · ${Formatter.formatShortFileSize(context, backup.lastSavedBytes)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }

    backup.waiting?.let { found ->
        AlertDialog(
            onDismissRequest = backup::cancelRestore,
            title = { Text("Restore this backup?") },
            text = {
                Text(
                    "Saved ${dayAndTime(found.savedAt)} by version ${found.appVersion}. " +
                        "It holds %,d songs in History and %,d in Stats.\n\n".format(found.history.size, found.listens.size) +
                        "It replaces the History, Stats, settings and songs still to hear on this phone. " +
                        "Nothing changes in Spotify, and you stay logged in."
                )
            },
            confirmButton = { TextButton(onClick = backup::restore) { Text("Restore") } },
            dismissButton = { TextButton(onClick = backup::cancelRestore) { Text("Cancel") } },
        )
    }
}

/** "today at 5:40 PM", or "Dec 21, 2026 at 5:40 PM" for another day, the way this phone writes them. */
private fun dayAndTime(time: Long): String {
    val at = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
    val clock = at.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
    val day = if (at.toLocalDate() == LocalDate.now()) "today" else at.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
    return "$day at $clock"
}
