@file:OptIn(ExperimentalMaterial3Api::class)

package app.vibecheck.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vibecheck.MainViewModel
import app.vibecheck.background.headline
import app.vibecheck.data.MissingSong
import coil3.compose.AsyncImage

/** On Home when songs have left a watched playlist. Tapping it opens [MissingSheet]. */
@Composable
internal fun MissingCard(songs: List<MissingSong>, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(24.dp)
    Row(
        Modifier
            .padding(top = 8.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceContainerHigh)
            .border(1.5.dp, colors.primary, shape)
            .clickable(role = Role.Button, onClickLabel = "See the songs", onClick = onOpen)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(colors.primaryContainer),
            contentAlignment = Alignment.Center,
        ) { Icon(Lucide.Missing, contentDescription = null, tint = colors.onPrimaryContainer, modifier = Modifier.size(22.dp)) }
        Column(Modifier.weight(1f)) {
            Text(headline(songs), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("Not removed by VibeCheck", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        Text(
            "See",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = colors.onPrimary,
            modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(colors.primary).padding(horizontal = 18.dp, vertical = 9.dp),
        )
    }
}

/** The songs that went missing, by playlist, each with Put back. "Got it" clears the list. */
@Composable
internal fun MissingSheet(vm: MainViewModel, listening: Boolean, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val page = vm.missing
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 16.dp)) {
            Text(
                if (page.songs.isEmpty()) "No missing songs" else "Songs that went missing",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                when {
                    page.songs.isEmpty() -> "Nothing has left the playlists you're watching since you last looked."
                    page.songs.any { it.unsure } ->
                        "VibeCheck didn't take these out. Some may still be in the playlist, but Spotify can't play them any more."
                    else -> "VibeCheck didn't take these out, and Spotify doesn't say who did."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (listening && page.songs.isNotEmpty()) Note("You can put songs back once you stop listening.")
            page.problem?.let { Note(it, error = true) }
            LazyColumn(Modifier.weight(1f, fill = false).padding(vertical = 8.dp)) {
                page.songs.groupBy { it.playlistId }.forEach { (id, songs) ->
                    val canPutBack = vm.playlists.any { it.id == id && vm.canEdit(it) }
                    item(key = id) {
                        Text(
                            songs.first().playlistName,
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.primary,
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp).semantics { heading() },
                        )
                    }
                    items(songs, key = { "$id ${it.entry.track.uri}" }) { song ->
                        MissingRow(
                            song,
                            showPutBack = canPutBack,
                            enabled = !listening && page.puttingBack == null,
                            busy = page.puttingBack == song,
                            onPutBack = { page.putBack(song) },
                        )
                    }
                }
            }
            FilledTonalButton(
                onClick = { if (page.songs.isEmpty()) onDismiss() else page.gotIt() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text("Got it") }
        }
    }
}

@Composable
private fun Note(text: String, error: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (error) colors.error else colors.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun MissingRow(song: MissingSong, showPutBack: Boolean, enabled: Boolean, busy: Boolean, onPutBack: () -> Unit) {
    val track = song.entry.track
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AsyncImage(
            model = track.imageUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Column(Modifier.weight(1f)) {
            Text(track.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${track.artists} · still there ${playedWhen(song.lastSeenAt)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (showPutBack) {
            OutlinedButton(onClick = onPutBack, enabled = enabled) { Text(if (busy) "Putting back…" else "Put back") }
        }
    }
}
