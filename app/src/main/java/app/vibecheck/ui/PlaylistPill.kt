@file:OptIn(ExperimentalMaterial3Api::class)

package app.vibecheck.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.vibecheck.MainViewModel
import app.vibecheck.session.SessionUi
import app.vibecheck.spotify.Playlist
import coil3.compose.AsyncImage
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** What happens to songs kept or skipped in a playlist, in a few words. */
private class CleanUpNote(val text: String, val needsPick: Boolean = false)

private fun cleanUpNote(vm: MainViewModel, playlist: Playlist): CleanUpNote = when {
    !vm.cleanUp || !vm.canEdit(playlist) -> CleanUpNote("clean-up off")
    else -> vm.keepersFor(playlist)?.let { CleanUpNote("keeps go to ${it.name}") } ?: CleanUpNote("pick where keeps go", needsPick = true)
}

private fun songCount(count: Int) = if (count == 1) "1 song" else "%,d songs".format(count)

/**
 * Under Listen on Home: the playlist it plays, how many songs that has and where keeps go, so it's
 * clear before starting whether the playlist will be changed. Tapping it opens [ListenToSheet].
 * During a session it shows the playlist being played.
 */
@Composable
internal fun PlaylistPill(vm: MainViewModel, session: SessionUi, onOpenList: () -> Unit, onStartOver: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val listening = session.running
    val picked = vm.defaultPlaylist
    val shown = if (listening) session.playlist else picked
    val detail = buildAnnotatedString {
        when {
            listening -> {
                append(if (session.position > 0 && session.total > 0) "%,d of %,d".format(session.position, session.total) else "Getting ready…")
                // Picked while this one plays, so it's up next time.
                if (picked != null && picked.id != shown?.id) append(" · next time ${picked.name}")
            }
            picked != null -> {
                append(songCount(picked.trackCount) + " · ")
                val note = cleanUpNote(vm, picked)
                if (note.needsPick) {
                    withStyle(SpanStyle(color = colors.primary, fontWeight = FontWeight.SemiBold)) { append(note.text) }
                } else {
                    append(note.text)
                }
            }
            vm.loading -> append("Loading your playlists…")
            else -> append("Tap to choose what Listen plays")
        }
    }
    Surface(
        onClick = onOpenList,
        shape = RoundedCornerShape(32.dp),
        color = colors.surfaceContainerHigh,
        border = BorderStroke(1.5.dp, colors.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.heightIn(min = 64.dp).padding(start = 10.dp, end = 18.dp, top = 10.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PlaylistCover(shown, CircleShape)
                Column(Modifier.weight(1f)) {
                    Text(
                        shown?.name ?: vm.defaultPlaylistName ?: "Pick a playlist",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(Lucide.Dropdown, contentDescription = "Change playlist", tint = colors.onSurfaceVariant)
            }
            if (!listening && picked != null && vm.heardCount > 0) {
                StillToHear(done = vm.heardCount, total = picked.trackCount, onStartOver = onStartOver)
            }
        }
    }
}

/**
 * In the pill: how many songs of the playlist you've already kept or skipped, which Listen
 * leaves out, and Start over, which lets them all play again.
 */
@Composable
private fun StillToHear(done: Int, total: Int, onStartOver: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val left = (total - done).coerceAtLeast(0)
    val share = if (total > 0) (done.toFloat() / total).coerceIn(0.02f, 1f) else 1f
    Column(Modifier.padding(start = 8.dp, top = 10.dp)) {
        Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(colors.surfaceVariant)) {
            Box(Modifier.fillMaxWidth(share).fillMaxHeight().background(LocalAccent.current.gradient))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "%,d done · %,d still to hear".format(done, left),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                "Start over",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onStartOver)
                    .padding(horizontal = 4.dp, vertical = 8.dp),
            )
        }
    }
}

/**
 * The list behind the playlist pill on Home: every playlist, to pick the one Listen plays. The
 * current one comes first, then the ones listened to last. Picking one doesn't start it.
 */
@Composable
internal fun ListenToSheet(vm: MainViewModel, listening: Boolean, onOpenSettings: () -> Unit, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    val playlists = remember(vm.playlists, vm.lastHeard) {
        // Sorting keeps the order of playlists that tie, so the rest stay as Spotify lists them.
        vm.playlists.sortedWith(
            compareByDescending<Playlist> { it.id == vm.defaultPlaylistId }.thenByDescending { vm.lastHeard[it.id] ?: 0L }
        )
    }
    val shown = playlists.filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
    LaunchedEffect(Unit) { vm.refreshPlaylistsIfOlderThan(10 * 60 * 1000L) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.imePadding().padding(start = 24.dp, end = 24.dp, bottom = 16.dp)) {
            Text("Listen to…", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (listening) {
                Text(
                    "The playlist playing now carries on. What you pick here is for next time.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search your playlists") },
                leadingIcon = { Icon(Lucide.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
            // Leaves room for the settings row below, whatever the size of the screen or the keyboard.
            LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 380.dp).padding(vertical = 8.dp)) {
                items(shown, key = { it.id }) { playlist ->
                    val current = playlist.id == vm.defaultPlaylistId
                    SheetRow(
                        title = playlist.name,
                        detail = listOfNotNull(
                            songCount(playlist.trackCount),
                            when {
                                // Clean-up is on, but not for this one.
                                vm.cleanUp && !vm.canEdit(playlist) -> "clean-up off"
                                current -> null
                                else -> vm.lastHeard[playlist.id]?.let { "played " + playedWhen(it) }
                            },
                        ).joinToString(" · "),
                        onClick = {
                            if (!current) vm.updateDefaultPlaylist(playlist)
                            onDismiss()
                        },
                        modifier = Modifier.semantics { selected = current },
                        start = { PlaylistCover(playlist) },
                        end = { if (current) Icon(Lucide.Check, contentDescription = null, tint = colors.primary) },
                    )
                }
                if (shown.isEmpty()) {
                    item {
                        Text(
                            when {
                                vm.playlists.isNotEmpty() -> "No playlist matches that."
                                vm.loading -> "Loading your playlists…"
                                else -> "No playlists yet. Make one in Spotify, then tap Reload playlists in Settings, on the App tab."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 16.dp),
                        )
                    }
                }
            }
            HorizontalDivider()
            SheetRow(
                title = "Playlist settings",
                detail = vm.defaultPlaylist?.let { playlist ->
                    val note = cleanUpNote(vm, playlist).text
                    // It also goes for the next playlist picked, so the list says so too.
                    if (vm.cleanUp && vm.canEdit(playlist)) "Clean-up on · $note" else note.replaceFirstChar { it.uppercase() }
                } ?: "Play order and clean-up",
                onClick = onOpenSettings,
                modifier = Modifier.padding(top = 8.dp),
                start = {
                    Box(Modifier.size(44.dp).clip(CircleShape).background(colors.surfaceVariant), contentAlignment = Alignment.Center) {
                        Icon(Lucide.Settings, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    }
                },
                end = {
                    Icon(Lucide.Dropdown, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.rotate(-90f))
                },
            )
        }
    }
}

/** A row of [ListenToSheet]. The whole row can be tapped. */
@Composable
private fun SheetRow(
    title: String,
    detail: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    start: @Composable () -> Unit,
    end: @Composable () -> Unit,
) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        start()
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        end()
    }
}

/** A playlist's cover from Spotify, or the brand fade with an icon while there's none to show. */
@Composable
internal fun PlaylistCover(playlist: Playlist?, shape: Shape = RoundedCornerShape(8.dp)) {
    Box {
        PlaylistThumb(if (playlist?.isLikedSongs == true) Lucide.Keep else Lucide.Headphones, shape)
        if (playlist?.imageUrl != null) {
            AsyncImage(
                model = playlist.imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(44.dp).clip(shape),
            )
        }
    }
}

/** The day of [time] (milliseconds since 1970) as it's said: "today", "3 days ago", or "Dec 10". */
internal fun playedWhen(time: Long, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): String {
    val day = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
    return when (val days = ChronoUnit.DAYS.between(day, today)) {
        in Long.MIN_VALUE..0L -> "today"
        1L -> "yesterday"
        in 2L..6L -> "$days days ago"
        else -> day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "MMM d" else "MMM d, yyyy"))
    }
}
