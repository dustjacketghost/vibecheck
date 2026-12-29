@file:OptIn(ExperimentalMaterial3Api::class)

package app.vibecheck.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedIconToggleButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.vibecheck.MainViewModel
import app.vibecheck.session.SpeechEngine
import app.vibecheck.spotify.Playlist
import coil3.compose.AsyncImage
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** What happens to songs kept or skipped in a playlist, in a few words. Null if there's nothing to say. */
private fun cleanUpNote(vm: MainViewModel, playlist: Playlist): String? = when {
    playlist.isLikedSongs -> if (vm.unlikeSkipped) "skips are unliked" else null
    !vm.cleanUp || !vm.canEdit(playlist) -> "clean-up off"
    else -> vm.keepersFor(playlist)?.let { "keeps go to ${it.name}" } ?: "pick where keeps go"
}

private fun songCount(count: Int) = if (count == 1) "1 song" else "%,d songs".format(count)

/**
 * Under the current playlist in the list: how many of its songs you've already kept or skipped,
 * which Listen leaves out, and Start over, which lets them all play again.
 */
@Composable
private fun StillToHear(done: Int, total: Int, onStartOver: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val left = (total - done).coerceAtLeast(0)
    val share = if (total > 0) (done.toFloat() / total).coerceIn(0.02f, 1f) else 1f
    Column(Modifier.padding(top = 4.dp, bottom = 4.dp)) {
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
 * The list behind a long press on Listen: every playlist, to pick the one Listen plays. The
 * current one comes first, with where its keeps go and how far through it you are, then Liked
 * Songs, then the ones listened to last. Picking one doesn't start it. Beside the title, hands-on mode and voice
 * commands can be switched, for the song playing now too.
 */
@Composable
internal fun ListenToSheet(
    vm: MainViewModel,
    listening: Boolean,
    onOpenSettings: () -> Unit,
    onStartOver: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    val playlists = remember(vm.playlists, vm.likedSongs, vm.lastHeard) {
        // Sorting keeps the order of playlists that tie, so the rest stay as Spotify lists them.
        vm.listenChoices.sortedWith(
            compareByDescending<Playlist> { it.id == vm.defaultPlaylistId }
                .thenByDescending { it.isLikedSongs }
                .thenByDescending { vm.lastHeard[it.id] ?: 0L }
        )
    }
    val shown = playlists.filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
    LaunchedEffect(Unit) { vm.refreshPlaylistsIfOlderThan(10 * 60 * 1000L) }
    // Android 13 and later only show notifications once you've said yes to them. Without it the card on Home still works.
    val context = LocalContext.current
    val askToNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    fun toggleBell(playlist: Playlist) {
        vm.missing.toggle(playlist)
        if (playlist.id in vm.missing.watched && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.imePadding().padding(start = 24.dp, end = 24.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Listen to…",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                ModeToggle("Hands-on mode", Lucide.HandsOn, Lucide.HandsOnOff, vm.handsOn, vm::updateHandsOn)
                ModeToggle(
                    "Voice commands",
                    Lucide.Mic,
                    Lucide.MicOff,
                    voiceIsOn(vm),
                    // The list would cover the message that says why it can't be turned on.
                    rememberVoiceToggle(vm, onRefused = onDismiss),
                    enabled = SpeechEngine.fitsThisPhone,
                )
            }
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
                    val watched = playlist.id in vm.missing.watched
                    SheetRow(
                        title = playlist.name,
                        detail = listOfNotNull(
                            // Not known yet, right after an update to the version that has Liked Songs here.
                            songCount(playlist.trackCount).takeUnless { playlist.isLikedSongs && playlist.trackCount == 0 },
                            when {
                                // Whether Listen will change the playlist, so it's clear before starting.
                                current && cleanUpNote(vm, playlist) != null -> cleanUpNote(vm, playlist)
                                // Clean-up is on, but not for this one.
                                vm.cleanUp && !playlist.isLikedSongs && !vm.canEdit(playlist) -> "clean-up off"
                                else -> vm.lastHeard[playlist.id]?.let { "played " + playedWhen(it) }
                            },
                            when {
                                playlist.id in vm.missing.saving -> "saving songs…"
                                watched -> "watching"
                                else -> null
                            },
                        ).joinToString(" · "),
                        onClick = {
                            if (!current) vm.updateDefaultPlaylist(playlist)
                            onDismiss()
                        },
                        modifier = Modifier.semantics { selected = current },
                        start = { PlaylistCover(playlist) },
                        end = {
                            if (current) Icon(Lucide.Check, contentDescription = null, tint = colors.primary)
                            // Liked Songs isn't watched for missing songs.
                            if (!playlist.isLikedSongs) IconToggleButton(checked = watched, onCheckedChange = { toggleBell(playlist) }) {
                                Icon(
                                    if (watched) Lucide.Bell else Lucide.BellOff,
                                    contentDescription = "Tell me when songs go missing from ${playlist.name}",
                                    tint = if (watched) colors.primary else colors.outline,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        },
                    )
                    if (current && !listening && vm.heardCount > 0) {
                        StillToHear(done = vm.heardCount, total = playlist.trackCount, onStartOver = onStartOver)
                    }
                }
                if (shown.isEmpty() || vm.playlists.isEmpty()) {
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
                    val note = cleanUpNote(vm, playlist)
                    // It also goes for the next playlist picked, so the list says so too.
                    if (vm.cleanUp && vm.canEdit(playlist)) "Clean-up on · $note" else note?.replaceFirstChar { it.uppercase() } ?: "Play order"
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

/** A round button beside the title of [ListenToSheet]: filled while the mode is on, crossed out while it's off. */
@Composable
private fun ModeToggle(
    name: String,
    onIcon: ImageVector,
    offIcon: ImageVector,
    on: Boolean,
    onChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    OutlinedIconToggleButton(
        checked = on,
        onCheckedChange = onChange,
        enabled = enabled,
        colors = IconButtonDefaults.outlinedIconToggleButtonColors(
            contentColor = colors.onSurfaceVariant,
            checkedContainerColor = colors.primary,
            checkedContentColor = colors.onPrimary,
        ),
        border = BorderStroke(1.5.dp, if (on) colors.primary else colors.outline),
    ) {
        Icon(if (on) onIcon else offIcon, contentDescription = name, modifier = Modifier.size(22.dp))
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
