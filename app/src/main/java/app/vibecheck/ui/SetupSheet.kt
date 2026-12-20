@file:OptIn(ExperimentalMaterial3Api::class)

package app.vibecheck.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vibecheck.MainViewModel
import app.vibecheck.session.SessionConfig
import app.vibecheck.session.SortOrder
import app.vibecheck.spotify.Playlist

/** Shown after tapping a playlist: choose the order, where to start, and whether to clean up. */
@Composable
internal fun SessionSetupSheet(
    playlist: Playlist,
    vm: MainViewModel,
    onStart: (SessionConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val editable = vm.canEdit(playlist)
    var startAtText by rememberSaveable(playlist.id) { mutableStateOf("1") }
    var keepers by remember(playlist.id) { mutableStateOf(if (editable) vm.keepersFor(playlist) else null) }
    var cleanUp by remember(playlist.id) { mutableStateOf(editable && keepers != null) }
    var sortMenuOpen by remember { mutableStateOf(false) }
    var keepersMenuOpen by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    val hasSavedSongs = remember(playlist.id) { vm.hasSavedSongs(playlist) }
    var reloadSongs by remember(playlist.id) { mutableStateOf(false) }

    val total = playlist.trackCount
    val startAt = startAtText.toIntOrNull()
    val startValid = startAt != null && startAt >= 1 && (total == 0 || startAt <= total)
    val canStart = startValid && (!cleanUp || keepers != null) && !creating

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column {
                Text(
                    playlist.name,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text("$total songs", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Play in this order", style = MaterialTheme.typography.titleMedium)
                Box {
                    OutlinedButton(onClick = { sortMenuOpen = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(vm.sortOrder.label, modifier = Modifier.weight(1f))
                        Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                    }
                    DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                        SortOrder.entries.forEach { order ->
                            DropdownMenuItem(
                                text = { Text(order.label) },
                                trailingIcon = { if (order == vm.sortOrder) Icon(Icons.Filled.Check, contentDescription = "Selected") },
                                onClick = {
                                    vm.updateSortOrder(order)
                                    sortMenuOpen = false
                                },
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = startAtText,
                onValueChange = { startAtText = it.filter(Char::isDigit).take(5) },
                label = { Text("Start at song") },
                supportingText = {
                    Text(
                        when {
                            startValid -> "1 is the first song in the order above"
                            total > 0 -> "Pick a number from 1 to $total"
                            else -> "Pick a number from 1 up"
                        }
                    )
                },
                isError = !startValid,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )

            if (hasSavedSongs) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Reload songs from Spotify", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "VibeCheck saved this playlist's songs last time and reuses them while the playlist is unchanged. Turn this on if the songs look wrong.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = reloadSongs, onCheckedChange = { reloadSongs = it })
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Clean up as I go", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (editable) {
                            "Skipped songs are removed from this playlist. Kept songs move to the playlist you pick, or to Liked Songs. Undo puts a song back."
                        } else {
                            "Only works on playlists you own or collaborate on."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(checked = cleanUp, onCheckedChange = { cleanUp = it }, enabled = editable)
            }

            if (cleanUp) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Move kept songs to", style = MaterialTheme.typography.titleMedium)
                    Box {
                        OutlinedButton(onClick = { keepersMenuOpen = true }, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                keepers?.name ?: "Choose a playlist",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                        }
                        DropdownMenu(expanded = keepersMenuOpen, onDismissRequest = { keepersMenuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("New playlist called Keepers") },
                                leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null) },
                                onClick = {
                                    keepersMenuOpen = false
                                    creating = true
                                    vm.createKeepersPlaylist("Keepers") { created ->
                                        if (created != null) keepers = created
                                        creating = false
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(Playlist.LikedSongs.name) },
                                leadingIcon = { Icon(Icons.Filled.Favorite, contentDescription = null) },
                                trailingIcon = { if (keepers?.isLikedSongs == true) Icon(Icons.Filled.Check, contentDescription = "Selected") },
                                onClick = {
                                    keepers = Playlist.LikedSongs
                                    keepersMenuOpen = false
                                },
                            )
                            vm.editablePlaylists.filter { it.id != playlist.id }.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    trailingIcon = { if (option.id == keepers?.id) Icon(Icons.Filled.Check, contentDescription = "Selected") },
                                    onClick = {
                                        keepers = option
                                        keepersMenuOpen = false
                                    },
                                )
                            }
                        }
                    }
                    if (creating) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }

            Button(
                onClick = { onStart(SessionConfig(playlist, vm.sortOrder, startAt ?: 1, if (cleanUp) keepers else null, reloadSongs)) },
                enabled = canStart,
                modifier = Modifier.fillMaxWidth().height(56.dp),
            ) {
                Text("Start", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}
