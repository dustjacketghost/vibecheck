@file:OptIn(ExperimentalMaterial3Api::class)

package app.vibecheck.ui

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vibecheck.MainViewModel
import app.vibecheck.session.CarButtons
import app.vibecheck.session.HapticStrength
import app.vibecheck.session.SortOrder
import app.vibecheck.spotify.Playlist
import kotlinx.coroutines.launch

private enum class SettingsTab(val label: String) { PLAYLIST("Playlist"), LISTENING("Listening"), LOOK("Look"), APP("App") }

/**
 * Settings, split into four tabs. Opened from the Settings pill on the home screen, or from the
 * listening page's menu. [listening] is true while a session is running.
 */
@Composable
internal fun SettingsScreen(vm: MainViewModel, listening: Boolean, onBack: () -> Unit, onShowHistory: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(SettingsTab.PLAYLIST) }
    BackHandler(onBack = onBack)

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Lucide.Back, contentDescription = "Back")
            }
            Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }
        TabBar(tab) { tab = it }
        when (tab) {
            SettingsTab.PLAYLIST -> PlaylistTab(vm, listening)
            SettingsTab.LISTENING -> TabColumn {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    SettingsCard { ListenControls(vm) }
                    SettingsCard { CarControls(vm) }
                    SettingsCard { VoiceControls(vm) }
                    SettingsCard { VibrationControls(vm) }
                }
            }
            SettingsTab.LOOK -> TabColumn {
                SettingsCard {
                    ColorPicker(vm)
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    SwitchRow("Show button labels", "The words under Skip, Undo, Pause and Keep, and next to Stop.", vm.showButtonLabels, vm::updateShowButtonLabels)
                }
            }
            SettingsTab.APP -> AppTab(vm, listening, onShowHistory)
        }
    }
}

/** What the car's own forward and back buttons do. */
@Composable
private fun CarControls(vm: MainViewModel) {
    Text("Car's forward and back buttons", style = MaterialTheme.typography.titleMedium)
    Text(
        "Such as the ones on the steering wheel, while your phone is connected to Android Auto.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Column(Modifier.selectableGroup()) {
        CarButtons.entries.forEach { choice ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(vm.carButtons == choice, role = Role.RadioButton) { vm.updateCarButtons(choice) }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RadioButton(selected = vm.carButtons == choice, onClick = null)
                Column {
                    Text(choice.label, style = MaterialTheme.typography.bodyLarge)
                    Text(choice.explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** Voice commands, what can be said, and the tones that answer. */
@Composable
private fun VoiceControls(vm: MainViewModel) {
    VoiceSwitch(vm, "Say a phrase by itself while you listen. What you say stays on the phone.")
    HorizontalDivider()
    VoicePhrases()
    HorizontalDivider()
    SwitchRow(
        "Tones",
        "A rising tone for kept, a falling one for discarded.",
        vm.voiceTones,
        vm::updateVoiceTones,
        enabled = vm.voiceCommands,
    )
}

/** How strong vibrations are, and the buzz before a skip. */
@Composable
private fun VibrationControls(vm: MainViewModel) {
    Text("Vibration", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        HapticStrength.entries.forEach { strength ->
            ChoiceChip(selected = vm.hapticStrength == strength, label = strength.label, onClick = { vm.updateHapticStrength(strength) })
        }
    }
    Text("Tap one to feel it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val on = vm.hapticStrength != HapticStrength.OFF
    SwitchRow(
        "Nudge before a skip",
        when {
            !on -> "Turn vibration on to use this."
            vm.handsOn -> "Two buzzes when 5 seconds are left. Not in hands-on mode, which has no countdown."
            else -> "Two buzzes when 5 seconds are left, even with the screen off."
        },
        vm.nudgeBeforeSkip && on,
        vm::updateNudgeBeforeSkip,
        enabled = on,
    )
}

/** Four tabs in a rounded bar; the open one fills with the accent's fade. */
@Composable
private fun TabBar(selected: SettingsTab, onSelect: (SettingsTab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val accent = LocalAccent.current
    Row(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surfaceContainerHigh)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SettingsTab.entries.forEach { t ->
            val on = t == selected
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .then(if (on) Modifier.background(accent.gradient) else Modifier)
                    .clickable { onSelect(t) }
                    .semantics {
                        role = Role.Tab
                        this.selected = on
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    t.label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (on) accent.onGradient else colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun TabColumn(content: @Composable () -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) { item { content() } }
}

@Composable
private fun SettingsCard(content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
internal fun SwitchRow(title: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (detail != null) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/** A small square with the brand fade and headphones, standing in for playlist art. */
@Composable
internal fun PlaylistThumb(
    icon: androidx.compose.ui.graphics.vector.ImageVector = Lucide.Headphones,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(8.dp),
) {
    val accent = LocalAccent.current
    Box(
        Modifier.size(44.dp).clip(shape).background(accent.gradient),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = accent.onGradient, modifier = Modifier.size(20.dp))
    }
}

/** Options for the default playlist, then every playlist to pick a new default from. */
@Composable
private fun PlaylistTab(vm: MainViewModel, listening: Boolean) {
    val colors = MaterialTheme.colorScheme
    var query by rememberSaveable { mutableStateOf("") }
    val shown = vm.listenChoices.filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
    val current = vm.defaultPlaylist
    // This is where playlists are picked, so a list more than a few minutes old is refreshed in the background.
    LaunchedEffect(Unit) { vm.refreshPlaylistsIfOlderThan(10 * 60 * 1000L) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (listening) {
            item {
                Text(
                    "Changes here start with your next session. The one playing now keeps its playlist, order and clean-up. Only Hold Keep changes right away.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        if (current != null) {
            item { PlaylistOptions(vm, current) }
        }
        item {
            Text(
                if (current == null) "Pick the playlist the Listen button plays" else "Change playlist",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search your playlists") },
                leadingIcon = { Icon(Lucide.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (vm.loading && vm.playlists.isEmpty()) {
            item { Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
        }
        items(shown, key = { it.id }) { playlist ->
            val picked = playlist.id == vm.defaultPlaylistId
            Surface(
                onClick = { vm.updateDefaultPlaylist(playlist) },
                shape = RoundedCornerShape(16.dp),
                color = colors.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth().semantics { selected = picked },
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PlaylistThumb(if (playlist.isLikedSongs) Lucide.Keep else Lucide.Headphones)
                    Column(Modifier.weight(1f)) {
                        Text(
                            playlist.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = if (picked) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (hasCount(playlist)) Text("${playlist.trackCount} songs", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    if (picked) Icon(Lucide.Check, contentDescription = "Selected", tint = colors.primary)
                }
            }
        }
        if (!vm.loading && vm.playlists.isEmpty()) {
            item {
                Text(
                    "No playlists yet. Make one in Spotify, then tap Reload playlists in the App tab.",
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

/** False while the number of Liked Songs isn't known yet. */
private fun hasCount(playlist: Playlist) = !playlist.isLikedSongs || playlist.trackCount > 0

/** Play order, clean-up and reload for the default playlist. */
@Composable
private fun PlaylistOptions(vm: MainViewModel, playlist: Playlist) {
    val colors = MaterialTheme.colorScheme
    val editable = vm.canEdit(playlist)
    var sortMenuOpen by remember { mutableStateOf(false) }
    var keepersMenuOpen by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }

    SettingsCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PlaylistThumb(if (playlist.isLikedSongs) Lucide.Keep else Lucide.Headphones)
            Column(Modifier.weight(1f)) {
                Text("Listen plays", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                Text(playlist.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (hasCount(playlist)) Text("${playlist.trackCount} songs", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 4.dp))

        Text("Play in this order", style = MaterialTheme.typography.titleMedium)
        Box {
            OutlinedButton(onClick = { sortMenuOpen = true }, modifier = Modifier.fillMaxWidth()) {
                Text(vm.sortOrder.label, modifier = Modifier.weight(1f))
                Icon(Lucide.Dropdown, contentDescription = null)
            }
            DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                SortOrder.entries.forEach { order ->
                    DropdownMenuItem(
                        text = { Text(order.label) },
                        trailingIcon = { if (order == vm.sortOrder) Icon(Lucide.Check, contentDescription = "Selected") },
                        onClick = {
                            vm.updateSortOrder(order)
                            sortMenuOpen = false
                        },
                    )
                }
            }
        }

        if (vm.hasSavedSongs(playlist)) {
            SwitchRow(
                "Reload songs next time",
                "VibeCheck reuses the songs it saved while the playlist is unchanged. Turn this on if they look wrong.",
                vm.reloadSongs,
                { vm.reloadSongs = it },
            )
        }

        if (playlist.isLikedSongs) {
            SwitchRow(
                "Unlike skipped songs",
                "Undo likes a song again, but it moves to the top as newly added.",
                vm.unlikeSkipped,
                vm::updateUnlikeSkipped,
            )
        } else SwitchRow(
            "Clean up as I go",
            if (editable) {
                "Skipped songs are removed from this playlist. Kept songs move to the playlist you pick, or to Liked Songs. Undo puts a song back."
            } else {
                "Only works on playlists you own or collaborate on."
            },
            vm.cleanUp && editable,
            vm::updateCleanUp,
            enabled = editable,
        )

        if (vm.cleanUp && editable) {
            Text("Move kept songs to", style = MaterialTheme.typography.titleMedium)
            Box {
                OutlinedButton(onClick = { keepersMenuOpen = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        vm.keepersFor(playlist)?.name ?: "Choose a playlist",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(Lucide.Dropdown, contentDescription = null)
                }
                DropdownMenu(expanded = keepersMenuOpen, onDismissRequest = { keepersMenuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("New playlist called Keepers") },
                        leadingIcon = { Icon(Lucide.Plus, contentDescription = null) },
                        onClick = {
                            keepersMenuOpen = false
                            creating = true
                            vm.createKeepersPlaylist("Keepers") { created ->
                                if (created != null) vm.updateKeepers(created)
                                creating = false
                            }
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(Playlist.LikedSongs.name) },
                        leadingIcon = { Icon(Lucide.Keep, contentDescription = null) },
                        trailingIcon = { if (vm.keepers?.isLikedSongs == true) Icon(Lucide.Check, contentDescription = "Selected") },
                        onClick = {
                            vm.updateKeepers(Playlist.LikedSongs)
                            keepersMenuOpen = false
                        },
                    )
                    vm.editablePlaylists.filter { it.id != playlist.id }.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(option.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingIcon = { if (option.id == vm.keepers?.id) Icon(Lucide.Check, contentDescription = "Selected") },
                            onClick = {
                                vm.updateKeepers(option)
                                keepersMenuOpen = false
                            },
                        )
                    }
                }
            }
            if (creating) LinearProgressIndicator(Modifier.fillMaxWidth())
        }

        // Works with clean-up on or off, and right away, so also for the song playing now.
        SwitchRow(
            "Hold Keep for other playlists",
            "A tap on Keep works as usual. Holding it opens your playlists, so you can tick where that one song goes.",
            vm.holdKeep,
            vm::updateHoldKeep,
        )
    }
}

/** History, backups, reloading playlists, updates, the debug log and logging out. */
@Composable
private fun AppTab(vm: MainViewModel, listening: Boolean, onShowHistory: () -> Unit) {
    val context = LocalContext.current
    var confirmLogOut by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.historyPage.loadHistoryStats() }
    // "Checked just now" shouldn't still be there the next time this tab opens.
    DisposableEffect(Unit) { onDispose { vm.updates.clearUpdateCheck() } }
    TabColumn {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                ActionRow(Lucide.History, "History", "Every song you've kept or skipped, with Put back", onShowHistory)
                HorizontalDivider()
                HistoryLimits(vm)
            }
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                BackupRows(vm, listening)
            }
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                ActionRow(Lucide.Reload, "Reload playlists", if (vm.loading) "Loading…" else "Get your latest playlists from Spotify", vm::loadPlaylists)
                HorizontalDivider()
                UpdateRow(vm, listening)
                HorizontalDivider()
                ActionRow(Lucide.Debug, "Share debug log", "Send it to Claude when something goes wrong") { shareDebugLog(context) }
                HorizontalDivider()
                // Logging out would cut the session off before its last changes are saved.
                ActionRow(Lucide.LogOut, "Log out", if (listening) "Stop listening first" else null) {
                    if (listening) vm.message = "Go back to the song and tap Stop, then log out." else confirmLogOut = true
                }
            }
        }
    }
    if (confirmLogOut) {
        AlertDialog(
            onDismissRequest = { confirmLogOut = false },
            title = { Text("Log out?") },
            text = {
                Text(
                    "History on this phone will be deleted, so songs can no longer be put back from it. " +
                        "Stats and your settings stay. Nothing changes in Spotify."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmLogOut = false
                    vm.logOut()
                }) { Text("Log out") }
            },
            dismissButton = { TextButton(onClick = { confirmLogOut = false }) { Text("Cancel") } },
        )
    }
}

private val historyDayChoices = listOf(30 to "1 month", 90 to "3 months", 180 to "6 months", 365 to "1 year", 0 to "No limit")
private val historySongChoices = listOf(500 to "500 songs", 1000 to "1,000 songs", 5000 to "5,000 songs", 10000 to "10,000 songs", 0 to "No limit")

/** Megabytes. A song takes about 250 bytes, so each choice says roughly how many songs it holds. */
private val historySizeChoices = listOf(1 to "1 MB", 5 to "5 MB", 20 to "20 MB", 0 to "No limit")
private val historySizeSongs = mapOf(1 to "4,000 songs", 5 to "20,000 songs", 20 to "80,000 songs")

/** New limits for History, waiting for a yes because they would drop [dropped] songs right away. */
private class PendingLimits(val days: Int, val songs: Int, val mb: Int, val dropped: Int)

/**
 * How long History keeps songs, how many it holds and how much room they take. Whichever limit is reached first wins.
 * If a new limit would drop songs right away, it asks first. Also shows the size and a Clear button.
 */
@Composable
private fun HistoryLimits(vm: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<PendingLimits?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    fun choose(days: Int = vm.historyPage.historyMaxDays, songs: Int = vm.historyPage.historyMaxSongs, mb: Int = vm.historyPage.historyMaxMb) {
        scope.launch {
            // Null means History couldn't be read. The limit then stays as it is, and a message says why.
            val dropped = vm.historyPage.songsPastLimits(days, songs, mb) ?: return@launch
            if (dropped > 0) pending = PendingLimits(days, songs, mb, dropped) else vm.historyPage.updateHistoryLimits(days, songs, mb)
        }
    }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Keep history", style = MaterialTheme.typography.titleMedium)
        Text(
            "Whichever limit is reached first wins. Nothing changes in Spotify.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LimitMenu("For", historyDayChoices, vm.historyPage.historyMaxDays) { choose(days = it) }
        LimitMenu("Up to", historySongChoices, vm.historyPage.historyMaxSongs) { choose(songs = it) }
        LimitMenu("Size", historySizeChoices, vm.historyPage.historyMaxMb, historySizeSongs) { choose(mb = it) }
        vm.historyPage.historyStats?.let { stats ->
            val songs = if (stats.songs == 1) "1 song" else "%,d songs".format(stats.songs)
            Text(
                "$songs saved, about ${Formatter.formatShortFileSize(context, stats.bytes)} on your phone. Album covers aren't counted; they clear themselves.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OutlinedButton(onClick = { confirmClear = true }, enabled = (vm.historyPage.historyStats?.songs ?: 0) > 0) {
            Icon(Lucide.ClearHistory, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Clear history")
        }
    }
    pending?.let { new ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Remove older songs?") },
            text = {
                Text(
                    (if (new.dropped == 1) "1 song is" else "%,d songs are".format(new.dropped)) +
                        " past the new limit and will be removed from History now. Nothing changes in Spotify. This can't be undone.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    vm.historyPage.updateHistoryLimits(new.days, new.songs, new.mb)
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
        )
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear history?") },
            text = { Text("Every song in History will be deleted. Nothing changes in Spotify. This can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    vm.historyPage.clearHistory()
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

/** A label with a drop-down button on the right, like "For  [1 year v]". [notes] adds words after a choice in the open menu. */
@Composable
private fun LimitMenu(label: String, choices: List<Pair<Int, String>>, value: Int, notes: Map<Int, String> = emptyMap(), onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Box {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.width(170.dp)) {
                Text(
                    choices.firstOrNull { it.first == value }?.second ?: "No limit",
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                Icon(Lucide.Dropdown, contentDescription = null)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                choices.forEach { (v, text) ->
                    DropdownMenuItem(
                        text = { Text(notes[v]?.let { "$text · $it" } ?: text) },
                        trailingIcon = { if (v == value) Icon(Lucide.Check, contentDescription = "Selected") },
                        onClick = {
                            open = false
                            if (v != value) onPick(v)
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun ActionRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, detail: String?, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}
