package app.vibecheck.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vibecheck.MainViewModel
import app.vibecheck.data.HistoryItem
import app.vibecheck.data.SongHistory
import java.text.DateFormat
import java.util.Date

/** The last 100 songs kept or skipped, with a way to put back a song that was removed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HistorySheet(vm: MainViewModel, onDismiss: () -> Unit) {
    LaunchedEffect(Unit) { vm.loadHistory() }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("History", style = MaterialTheme.typography.titleLarge)
            Text(
                "The last ${SongHistory.MAX} songs you kept or skipped. Removed one by mistake? Put it back.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (vm.history.isEmpty()) {
            Text("Nothing yet. Songs show up here after you keep or skip them.", Modifier.padding(20.dp))
        } else {
            LazyColumn(
                contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(vm.history, key = { it.time }) { item ->
                    HistoryRow(item, restoring = vm.restoring == item.time, busy = vm.restoring != null) { vm.putBack(item) }
                }
            }
        }
    }
}

@Composable
private fun HistoryRow(item: HistoryItem, restoring: Boolean, busy: Boolean, onPutBack: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(
            if (item.kept) Lucide.Keep else Lucide.Skip,
            contentDescription = if (item.kept) "Kept" else "Skipped",
            tint = if (item.kept) colors.primary else colors.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(item.trackName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.artists, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                describe(item) + " · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(item.time)),
                style = MaterialTheme.typography.bodySmall,
                color = if (item.kept) colors.primary else colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (item.removed && !item.restored) {
            OutlinedButton(onClick = onPutBack, enabled = !busy) {
                if (restoring) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Lucide.PutBack, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Put back")
                }
            }
        }
    }
}

private fun describe(item: HistoryItem): String = when {
    item.restored -> "Put back in ${item.sourceName}"
    item.kept && item.removed -> "Kept, moved from ${item.sourceName} to ${item.keepersName ?: "your keepers"}"
    item.kept && item.keepersName != null -> "Kept, added to ${item.keepersName}"
    item.kept -> "Kept in ${item.sourceName}"
    item.removed -> "Skipped, removed from ${item.sourceName}"
    else -> "Skipped in ${item.sourceName}"
}
