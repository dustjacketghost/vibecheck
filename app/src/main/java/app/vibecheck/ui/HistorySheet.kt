package app.vibecheck.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.window.Dialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import app.vibecheck.data.inWords
import app.vibecheck.data.keptPlaces
import app.vibecheck.data.SongHistory
import app.vibecheck.session.SessionUi
import coil3.compose.AsyncImage
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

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

/** The three ways History can be shown, switched with the icons beside the title. */
internal enum class HistoryView(val label: String) {
    LIST("List"),
    WALL("Cover wall"),
    TIMELINE("Timeline");

    val icon: ImageVector
        @Composable get() = when (this) {
            LIST -> Lucide.ViewList
            WALL -> Lucide.ViewWall
            TIMELINE -> Lucide.ViewTimeline
        }
}

/** Songs marked as removed from their playlist use this orange in the cover wall and timeline. */
private val RemovedOrange = Color(0xFFF2994A)

/** One row of the History list: a day-and-playlist header, or a song. */
private sealed interface HistoryLine {
    /** [id] is the time of the first song under it, so headers keep their place when songs are added on top. */
    data class Header(val text: String, val id: Long) : HistoryLine
    data class Song(val item: HistoryItem) : HistoryLine
}

/**
 * Every song kept or skipped, with album covers, filters, and a way to put back a song that was
 * removed. Shown as a list (grouped by day and playlist), a wall of covers, or a timeline.
 * During a session the music keeps going, and the song playing now sits in a bar at the bottom.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HistorySheet(vm: MainViewModel, session: SessionUi, onOpenSong: () -> Unit, onDismiss: () -> Unit) {
    LaunchedEffect(Unit) { vm.historyPage.loadHistory() }
    // Songs keep being kept and skipped while this is open during a session.
    LaunchedEffect(Unit) { SongHistory.sessionChanges.drop(1).collect { vm.historyPage.refreshHistory() } }
    val listening = session.running
    var filter by rememberSaveable { mutableStateOf(HistoryFilter.ALL) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        // The now-playing bar runs down behind the phone's navigation buttons, so it leaves room for them itself.
        contentWindowInsets = {
            BottomSheetDefaults.windowInsets.let { if (listening) it.exclude(WindowInsets.navigationBars) else it }
        },
    ) {
        val view = HistoryView.entries.firstOrNull { it.name == vm.historyPage.historyView } ?: HistoryView.LIST
        var opened by remember { mutableStateOf<Long?>(null) }
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "History",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                ViewToggle(view) { vm.historyPage.updateHistoryView(it.name) }
            }
            Text(
                "Every song you've kept or skipped. Removed one by mistake? Put it back.",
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
        val shown = vm.historyPage.history.filter { filter.matches(it) }
        val context = LocalContext.current
        val snackbar = remember { SnackbarHostState() }
        LaunchedEffect(vm.historyPage.historyNotice) {
            val notice = vm.historyPage.historyNotice ?: return@LaunchedEffect
            val result = snackbar.showSnackbar(
                notice.text,
                actionLabel = if (notice.undo != null) "Undo" else null,
                duration = SnackbarDuration.Short,
            )
            if (vm.historyPage.historyNotice === notice) vm.historyPage.historyNotice = null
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
            } else if (view == HistoryView.WALL) {
                CoverWall(shown) { opened = it.time }
            } else if (view == HistoryView.TIMELINE) {
                Timeline(shown) { opened = it.time }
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
                                working = vm.historyPage.restoring == line.item.time,
                                busy = vm.historyPage.restoring != null,
                                onPlay = if (listening) null else ({ vm.historyPage.playAgain(context, line.item) }),
                                onPutBack = { vm.historyPage.putBack(line.item) },
                                onKeep = { vm.historyPage.keepAfterAll(line.item) },
                                onUndoKeep = { vm.historyPage.undoKeep(line.item) },
                            )
                        }
                    }
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp))
        }
        if (listening) {
            NowPlayingBar(session, vm, onOpenSong = {
                // The song is ready behind History by the time it has slid away.
                onOpenSong()
                scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss() }
            })
        }
        // A song tapped in the cover wall or timeline, with the same icons as the list.
        vm.historyPage.history.firstOrNull { it.time == opened }?.let { item ->
            SongDialog(
                item,
                working = vm.historyPage.restoring == item.time,
                busy = vm.historyPage.restoring != null,
                onDismiss = { opened = null },
                onPlay = if (listening) null else ({ opened = null; vm.historyPage.playAgain(context, item) }),
                onPutBack = { opened = null; vm.historyPage.putBack(item) },
                onKeep = { opened = null; vm.historyPage.keepAfterAll(item) },
                onUndoKeep = { opened = null; vm.historyPage.undoKeep(item) },
            )
        }
    }
}

/** Three icons beside the title. The one for the current view has the brand fade. */
@Composable
private fun ViewToggle(current: HistoryView, onPick: (HistoryView) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val accent = LocalAccent.current
    Row(
        Modifier
            .border(BorderStroke(1.dp, colors.outlineVariant), RoundedCornerShape(24.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        HistoryView.entries.forEach { v ->
            val on = v == current
            Box(
                Modifier
                    .size(width = 44.dp, height = 40.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .then(if (on) Modifier.background(accent.gradient) else Modifier)
                    .clickable(role = Role.Tab) { onPick(v) }
                    .semantics {
                        selected = on
                        contentDescription = "${v.label} view"
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    v.icon,
                    contentDescription = null,
                    tint = if (on) accent.onGradient else colors.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/**
 * Covers four across with no words, under the same day-and-playlist headers as the list.
 * Kept songs stay bright; skipped ones fade back. Tap a cover to see the song and its icons.
 */
@Composable
private fun CoverWall(items: List<HistoryItem>, onOpen: (HistoryItem) -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(4),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        gridItems(
            withHeaders(items),
            key = { line ->
                when (line) {
                    is HistoryLine.Header -> "h:${line.id}"
                    is HistoryLine.Song -> line.item.time
                }
            },
            span = { line -> if (line is HistoryLine.Header) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
        ) { line ->
            when (line) {
                is HistoryLine.Header -> Box(Modifier.padding(top = 10.dp, bottom = 4.dp)) { SectionHeader(line.text) }
                is HistoryLine.Song -> WallCover(line.item) { onOpen(line.item) }
            }
        }
    }
}

private val fadedCover = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0.3f) })

@Composable
private fun WallCover(item: HistoryItem, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(6.dp))
            .background(colors.surfaceVariant)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "${item.trackName}, ${if (item.explicit == true) "explicit, " else ""}${item.artists}. ${describe(item)}" },
    ) {
        AsyncImage(
            model = item.imageUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            colorFilter = if (item.kept) null else fadedCover,
            alpha = if (item.kept) 1f else 0.55f,
            modifier = Modifier.fillMaxSize(),
        )
        StatusMark(item, Modifier.align(Alignment.BottomEnd).padding(4.dp), size = 22.dp)
    }
}

/** A small round mark: the Keep heart for kept songs, the Skip icon for skipped (orange if removed). */
@Composable
private fun StatusMark(item: HistoryItem, modifier: Modifier = Modifier, size: androidx.compose.ui.unit.Dp) {
    val colors = MaterialTheme.colorScheme
    val tint = statusColor(item)
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(colors.surface.copy(alpha = 0.85f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(if (item.kept) Lucide.Keep else Lucide.Skip, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.62f))
    }
}

@Composable
private fun statusColor(item: HistoryItem): Color {
    val colors = MaterialTheme.colorScheme
    return when {
        item.kept -> colors.primary
        item.removed && !item.restored -> RemovedOrange
        else -> colors.onSurfaceVariant
    }
}

/** A run of songs from one playlist with no long break, shown as one heading on the timeline. */
private sealed interface TimelineLine {
    data class Session(val playlist: String, val meta: String, val id: Long) : TimelineLine
    data class Song(val item: HistoryItem, val showTime: Boolean) : TimelineLine
}

/** A new session starts when the playlist changes or there's a break of more than 30 minutes. */
private fun sessions(items: List<HistoryItem>): List<TimelineLine> {
    val groups = mutableListOf<MutableList<HistoryItem>>()
    for (item in items) {
        val last = groups.lastOrNull()?.lastOrNull()
        if (last == null || last.sourceId != item.sourceId || last.time - item.time > 30 * 60_000L) {
            groups += mutableListOf(item)
        } else {
            groups.last() += item
        }
    }
    val time = DateFormat.getTimeInstance(DateFormat.SHORT)
    val lines = mutableListOf<TimelineLine>()
    for (group in groups) {
        val newest = group.first()
        val oldest = group.last()
        val span = if (group.size == 1) time.format(Date(newest.time))
        else "${time.format(Date(oldest.time))} to ${time.format(Date(newest.time))}"
        val kept = group.count { it.kept }
        val songs = if (group.size == 1) "1 song" else "${group.size} songs"
        lines += TimelineLine.Session(newest.sourceName, "${dayLabel(newest.time)} $span · $songs · $kept kept", newest.time)
        var lastMinute: String? = null
        for (item in group) {
            val minute = time.format(Date(item.time))
            lines += TimelineLine.Song(item, showTime = minute != lastMinute)
            lastMinute = minute
        }
    }
    return lines
}

/** One line down the left with a dot for every song, and a heading for each listening session. */
@Composable
private fun Timeline(items: List<HistoryItem>, onOpen: (HistoryItem) -> Unit) {
    LazyColumn(contentPadding = PaddingValues(start = 12.dp, end = 20.dp, top = 4.dp, bottom = 24.dp)) {
        items(sessions(items), key = { line ->
            when (line) {
                is TimelineLine.Session -> "s:${line.id}"
                is TimelineLine.Song -> line.item.time
            }
        }) { line ->
            when (line) {
                is TimelineLine.Session -> TimelineSession(line)
                is TimelineLine.Song -> TimelineSong(line) { onOpen(line.item) }
            }
        }
    }
}

private val timeColumn = 52.dp
private val dotColumn = 28.dp

/** Draws the timeline's line down the middle of the dot column. */
@Composable
private fun Modifier.timelineLine(): Modifier {
    val line = MaterialTheme.colorScheme.outlineVariant
    return drawBehind {
        val x = (timeColumn + 12.dp + dotColumn / 2).toPx()
        drawLine(line, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2.dp.toPx())
    }
}

@Composable
private fun TimelineSession(line: TimelineLine.Session) {
    val accent = LocalAccent.current
    Row(
        Modifier.fillMaxWidth().timelineLine().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.width(timeColumn))
        Box(Modifier.width(dotColumn), contentAlignment = Alignment.Center) {
            Box(Modifier.size(14.dp).clip(CircleShape).background(accent.gradient))
        }
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
            Text(line.playlist, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(line.meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TimelineSong(line: TimelineLine.Song, onClick: () -> Unit) {
    val item = line.item
    val colors = MaterialTheme.colorScheme
    val tint = statusColor(item)
    Row(
        Modifier
            .fillMaxWidth()
            .timelineLine()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            if (line.showTime) DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(item.time)) else "",
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
            modifier = Modifier.width(timeColumn),
        )
        Box(Modifier.width(dotColumn), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceContainerLow)
                    .border(2.dp, tint, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(if (item.kept) Lucide.Keep else Lucide.Skip, contentDescription = null, tint = tint, modifier = Modifier.size(13.dp))
            }
        }
        AsyncImage(
            model = item.imageUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(44.dp).clip(RoundedCornerShape(6.dp)).background(colors.surfaceVariant),
        )
        Column(Modifier.weight(1f)) {
            Text(item.trackName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ArtistLine("${item.artists} · ${describe(item)}", item.explicit == true, MaterialTheme.typography.bodySmall)
        }
    }
}

/** The song's row from the list, in a small card, so the cover wall and timeline get the same icons. */
@Composable
private fun SongDialog(
    item: HistoryItem,
    working: Boolean,
    busy: Boolean,
    onDismiss: () -> Unit,
    onPlay: (() -> Unit)?,
    onPutBack: () -> Unit,
    onKeep: () -> Unit,
    onUndoKeep: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 18.dp, bottom = 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "${dayLabel(item.time)} · ${item.sourceName}".uppercase(),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                HistoryRow(item, working, busy, onPlay, onPutBack, onKeep, onUndoKeep)
            }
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
            lines += HistoryLine.Header(text, item.time)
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
    onPlay: (() -> Unit)?,
    onPutBack: () -> Unit,
    onKeep: () -> Unit,
    onUndoKeep: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Cover(item, enabled = !busy, onPlay = onPlay)
        Column(Modifier.weight(1f)) {
            Text(item.trackName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ArtistLine(item.artists, item.explicit == true, MaterialTheme.typography.bodySmall)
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
                item.keptPlaces.isNotEmpty() ->
                    ActionIcon(Lucide.UndoKeep, "Take ${item.trackName} out of ${item.keptIn()}", colors.secondary, !busy, onUndoKeep)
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

/** The album cover. Tapping it plays the song again in Spotify, unless [onPlay] is null. */
@Composable
private fun Cover(item: HistoryItem, enabled: Boolean, onPlay: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(52.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(colors.surfaceVariant)
            .then(if (onPlay != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onPlay) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = item.imageUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        if (onPlay != null) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.38f)))
            Icon(
                Lucide.PlayAgain,
                contentDescription = "Play ${item.trackName} again",
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** Where the song was kept, like "Keepers and Road Trip". */
private fun HistoryItem.keptIn(): String = keptPlaces.map { it.name }.inWords()

private fun describe(item: HistoryItem): String = when {
    item.restored -> "Put back"
    item.kept && item.removed -> "Kept, moved to ${item.keptIn().ifEmpty { "your keepers" }}"
    item.kept && item.keptPlaces.isNotEmpty() -> "Kept, added to ${item.keptIn()}"
    item.kept -> "Kept"
    item.removed -> "Skipped, removed"
    else -> "Skipped"
}
