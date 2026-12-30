@file:OptIn(ExperimentalMaterial3Api::class)

package app.vibecheck.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vibecheck.MainViewModel
import app.vibecheck.session.Command
import app.vibecheck.session.Session
import app.vibecheck.session.SessionUi
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.Track

/**
 * The list behind a long press on Keep: every place [song] can go, to tick one or several. The
 * countdown waits while it's open.
 */
@Composable
internal fun KeepInSheet(
    vm: MainViewModel,
    ui: SessionUi,
    song: Track,
    onKeep: (List<Playlist>) -> Unit,
    onDismiss: () -> Unit,
) {
    DisposableEffect(Unit) {
        Session.send(Command.Choosing(true))
        onDispose { Session.send(Command.Choosing(false)) }
    }
    PlacesSheet(
        vm,
        title = "Keep in…",
        detail = "${song.name} · the countdown is waiting",
        usual = ui.keepers,
        exclude = ui.playlist?.id,
        verb = "Keep in",
        onDone = onKeep,
        onDismiss = onDismiss,
    )
}

/**
 * A list of the places songs can go, to tick one or several: playlists you can add to, and Liked
 * Songs. The [first] one starts ticked. After it come the [usual] place and the playlists picked last.
 * [exclude] is the id of a playlist to leave out, and [verb] starts the button's label.
 */
@Composable
internal fun PlacesSheet(
    vm: MainViewModel,
    title: String,
    detail: String,
    usual: Playlist?,
    exclude: String?,
    verb: String,
    first: Playlist? = usual,
    onDone: (List<Playlist>) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val lately = remember { vm.keptInLately.toMap() }
    var ticked by remember { mutableStateOf(setOfNotNull(first?.id)) }
    var query by remember { mutableStateOf("") }

    val places = remember(vm.playlists, first, usual, exclude) {
        val all = listOfNotNull(first, usual) + Playlist.LikedSongs + vm.editablePlaylists
        all.distinctBy { it.id }
            .filter { it.id != exclude }
            // Sorting keeps the order of places that tie, so the rest stay as Spotify lists them.
            .sortedWith(compareByDescending<Playlist> { it.id == first?.id }.thenByDescending { it.id == usual?.id }.thenByDescending { lately[it.id] ?: 0L })
    }
    val shown = places.filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
    val picked = places.filter { it.id in ticked }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.imePadding().padding(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search your playlists") },
                leadingIcon = { Icon(Lucide.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            // Leaves room for the button below, whatever the size of the screen or the keyboard.
            LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 380.dp).padding(vertical = 8.dp)) {
                items(shown, key = { it.id }) { place ->
                    PlaceRow(
                        place = place,
                        detail = when {
                            place.id == usual?.id -> "Your usual place"
                            place.id == first?.id -> "Listen plays this one"
                            place.id in lately -> "Used " + DateUtils.getRelativeTimeSpanString(
                                lately.getValue(place.id), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
                            ).toString().replaceFirstChar { it.lowercase() }
                            place.isLikedSongs -> "Your likes in Spotify"
                            else -> if (place.trackCount == 1) "1 song" else "${place.trackCount} songs"
                        },
                        ticked = place.id in ticked,
                        onTick = { on -> ticked = if (on) ticked + place.id else ticked - place.id },
                    )
                }
                if (shown.isEmpty()) {
                    item {
                        Text(
                            "No playlist you can add to matches that.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 16.dp),
                        )
                    }
                }
            }
            val accent = LocalAccent.current
            Surface(
                onClick = { onDone(picked) },
                enabled = picked.isNotEmpty(),
                shape = CircleShape,
                color = Color.Transparent,
                contentColor = accent.onGradient,
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { alpha = if (picked.isEmpty()) 0.55f else 1f }
                    .background(accent.gradient, CircleShape),
            ) {
                Text(
                    when (picked.size) {
                        0 -> "Tick at least one"
                        1 -> "$verb ${picked.single().name}"
                        else -> "$verb ${picked.size} playlists"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                )
            }
        }
    }
}

/** One place a song can go, with its cover and a tick box. The whole row can be tapped. */
@Composable
private fun PlaceRow(place: Playlist, detail: String, ticked: Boolean, onTick: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .toggleable(value = ticked, role = Role.Checkbox, onValueChange = onTick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PlaylistCover(place)
        Column(Modifier.weight(1f)) {
            Text(place.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // The row itself is what gets tapped, so the box only shows the tick.
        Checkbox(checked = ticked, onCheckedChange = null, modifier = Modifier.padding(end = 4.dp))
    }
}
