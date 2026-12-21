package app.vibecheck.ui

import androidx.compose.foundation.clickable
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vibecheck.MainViewModel
import app.vibecheck.data.HistoryItem
import app.vibecheck.data.SongHistory
import coil.compose.AsyncImage
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

/** Which songs the History list shows. */
private enum class HistoryFilter(val label: String, val emptyText: String) {
    ALL("All", "Nothing yet. Songs show up here after you keep or skip them."),
    KEPT("Kept", "No kept songs yet."),
    SKIPPED("Skipped", "No skipped songs yet."),
    REMOVED(
        "Removed",
        "No removed songs. Songs only leave a playlist when Remove skipped songs is on in Settings.",
    );

    fun matches(item: HistoryItem) = when (this) {
        ALL -> true
        KEPT -> item.kept
        SKIPPED -> !item.kept
        REMOVED -> item.removed
    }
}

/** One row of the History list: a day-and-playlist header, or a song. */
private sealed interface HistoryLine {
    data class Header(val text: String, val id: Int) : HistoryLine
    data class Song(val item: HistoryItem) : HistoryLine
}

/**
 * The last 100 songs kept or skipped, with album covers, filters, and a way to put back a song
 * that was removed. Songs are grouped under a header for each day and playlist.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HistorySheet(vm: MainViewModel, onDismiss: () -> Unit) {
    LaunchedEffect(Unit) { vm.loadHistory() }
    var filter by rememberSaveable { mutableStateOf(HistoryFilter.ALL) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("History", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Text(
                "The last ${SongHistory.MAX} songs you kept or skipped. Removed one by mistake? Put it back.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HistoryFilter.entries.forEach { f ->
                ChoiceChip(selected = filter == f, label = f.label, onClick = { filter = f })
            }
        }
        val shown = vm.history.filter { filter.matches(it) }
        val context = LocalContext.current
        val snackbar = remember { SnackbarHostState() }
        LaunchedEffect(vm.historyNotice) {
            val notice = vm.historyNotice ?: return@LaunchedEffect
            val result = snackbar.showSnackbar(
                notice.text,
                actionLabel = if (notice.undo != null) "Undo" else null,
                duration = SnackbarDuration.Short,
            )
            if (vm.historyNotice === notice) vm.historyNotice = null
            if (result == SnackbarResult.ActionPerformed) notice.undo?.invoke()
        }
        Box(Modifier.weight(1f, fill = false)) {
            if (shown.isEmpty()) {
                Text(
                    filter.emptyText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(20.dp),
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(withHeaders(shown), key = { line ->
                        when (line) {
                            is HistoryLine.Header -> "h:${line.id}"
                            is HistoryLine.Song -> line.item.time
                        }
                    }) { line ->
                        when (line) {
                            is HistoryLine.Header -> SectionHeader(line.text)
                            is HistoryLine.Song -> HistoryRow(
                                line.item,
                                working = vm.restoring == line.item.time,
                                busy = vm.restoring != null,
                                onPlay = { vm.playAgain(context, line.item) },
                                onPutBack = { vm.putBack(line.item) },
                                onKeep = { vm.keepAfterAll(line.item) },
                                onUndoKeep = { vm.undoKeep(line.item) },
                            )
                        }
                    }
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp))
        }
    }
}

/** Puts a header above each run of songs from the same day and playlist. */
private fun withHeaders(items: List<HistoryItem>): List<HistoryLine> {
    val lines = mutableListOf<HistoryLine>()
    var last: String? = null
    for (item in items) {
        val text = "${dayLabel(item.time)} · ${item.sourceName}"
        if (text != last) {
            lines += HistoryLine.Header(text, lines.size)
            last = text
        }
        lines += HistoryLine.Song(item)
    }
    return lines
}

private fun dayLabel(time: Long): String {
    val then = Calendar.getInstance().apply { timeInMillis = time }
    val now = Calendar.getInstance()
    fun sameDay(a: Calendar, b: Calendar) =
        a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
    val yesterday = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    return when {
        sameDay(then, now) -> "Today"
        sameDay(then, yesterday) -> "Yesterday"
        else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(time))
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .padding(top = 6.dp)
            .semantics { heading() },
    )
}

@Composable
private fun HistoryRow(
    item: HistoryItem,
    working: Boolean,
    busy: Boolean,
    onPlay: () -> Unit,
    onPutBack: () -> Unit,
    onKeep: () -> Unit,
    onUndoKeep: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Cover(item, enabled = !busy, onPlay = onPlay)
        Column(Modifier.weight(1f)) {
            Text(item.trackName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.artists, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                describe(item) + " · " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(item.time)),
                style = MaterialTheme.typography.bodySmall,
                color = if (item.kept) colors.primary else colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (working) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        } else {
            if (item.removed && !item.restored) {
                ActionIcon(Lucide.PutBack, "Put back ${item.trackName} in ${item.sourceName}", colors.primary, !busy, onPutBack)
            }
            when {
                !item.kept -> ActionIcon(Lucide.KeepAfterAll, "Keep ${item.trackName} after all", colors.primary, !busy, onKeep)
                item.keepersName != null ->
                    ActionIcon(Lucide.UndoKeep, "Take ${item.trackName} out of ${item.keepersName}", colors.secondary, !busy, onUndoKeep)
            }
        }
    }
}

/** A borderless icon-only button with a 48 dp touch area. */
@Composable
private fun ActionIcon(icon: ImageVector, label: String, tint: Color, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (enabled) tint else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
    }
}

/** The album cover. Tapping it plays the song again in Spotify. */
@Composable
private fun Cover(item: HistoryItem, enabled: Boolean, onPlay: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(52.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(colors.surfaceVariant)
            .clickable(enabled = enabled, role = Role.Button, onClick = onPlay),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = item.imageUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.38f)))
        Icon(
            Lucide.PlayAgain,
            contentDescription = "Play ${item.trackName} again",
            tint = Color.White,
            modifier = Modifier.size(20.dp),
        )
    }
}

private fun describe(item: HistoryItem): String = when {
    item.restored -> "Put back"
    item.kept && item.removed -> "Kept, moved to ${item.keepersName ?: "your keepers"}"
    item.kept && item.keepersName != null -> "Kept, added to ${item.keepersName}"
    item.kept -> "Kept"
    item.removed -> "Skipped, removed"
    else -> "Skipped"
}
