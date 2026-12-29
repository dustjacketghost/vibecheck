package app.vibecheck.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vibecheck.data.SessionSummary

/** Slides up over Home after Stop, or after the last song: how many songs were heard, kept and skipped. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SummarySheet(summary: SessionSummary, onOpenHistory: () -> Unit, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 16.dp)) {
            Text(
                "Session summary",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                "${summary.playlistName} · ${listenedFor(summary.listenedMs)}",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 16.dp).height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Tile(Lucide.StatsSongs, colors.onSurfaceVariant, summary.heard, "Heard", Modifier.weight(1f))
                Tile(Lucide.Keep, colors.primary, summary.kept, "Kept", Modifier.weight(1f))
                // With clean-up off, a skipped song stays in the playlist.
                Tile(Lucide.Skip, colors.secondary, summary.skipped, if (summary.cleanUp) "Removed" else "Skipped", Modifier.weight(1f))
            }
            Shares(summary)
            Spacer(Modifier.height(10.dp))
            if (summary.undecided > 0) Line(Lucide.Play, "${songs(summary.undecided)} left undecided")
            if (summary.unfinished > 0) Line(Lucide.Missing, "${songs(summary.unfinished)} may still be in the playlist")
            Line(Lucide.StatsTime, if (summary.stillToHear == 0) "No songs left to hear" else "${songs(summary.stillToHear)} still to hear")
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onOpenHistory,
                    border = BorderStroke(1.5.dp, colors.outline),
                    modifier = Modifier.weight(1f).height(56.dp),
                ) {
                    Icon(Lucide.History, contentDescription = null, tint = colors.onSurface, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("History", style = MaterialTheme.typography.titleMedium, color = colors.onSurface, maxLines = 1)
                }
                BigButton("Done", modifier = Modifier.weight(1f), onClick = onDismiss)
            }
        }
    }
}

@Composable
private fun Tile(icon: ImageVector, tint: Color, count: Int, label: String, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(18.dp))
            .background(colors.surfaceContainerHigh)
            .padding(14.dp)
            // Read out as one thing: "47, Heard".
            .semantics(mergeDescendants = true) {},
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Text(
            "%,d".format(count),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.padding(top = 6.dp),
        )
        Text(label, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1)
    }
}

/** A bar that shows the kept and skipped songs, and in gray the rest, side by side. */
@Composable
private fun Shares(summary: SessionSummary) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().height(10.dp).clip(CircleShape),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        listOf(
            summary.kept to colors.primary,
            summary.skipped to colors.secondary,
            (summary.heard - summary.kept - summary.skipped) to colors.outline,
        ).forEach { (count, color) ->
            if (count > 0) Box(Modifier.weight(count.toFloat()).fillMaxHeight().background(color))
        }
    }
}

@Composable
private fun Line(icon: ImageVector, text: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun songs(n: Int) = if (n == 1) "1 song" else "%,d songs".format(n)

/** Like "35 sec", "19 min" or "1 hr 4 min". */
internal fun listenedFor(ms: Long): String {
    val minutes = ms / 60_000
    val hours = minutes / 60
    return when {
        minutes == 0L -> "${ms / 1000} sec"
        hours == 0L -> "$minutes min"
        minutes % 60 == 0L -> "$hours hr"
        else -> "$hours hr ${minutes % 60} min"
    }
}
