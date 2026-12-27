package app.vibecheck.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vibecheck.MainViewModel
import app.vibecheck.session.Command
import app.vibecheck.session.Haptic
import app.vibecheck.session.Session
import app.vibecheck.session.SessionUi
import coil3.compose.AsyncImage

/**
 * The song playing now, along the bottom of every other page: its cover, name and countdown, with
 * Skip and Keep. Tapping anywhere else on it goes back to the song.
 */
@Composable
internal fun NowPlayingBar(ui: SessionUi, vm: MainViewModel, onOpenSong: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val track = ui.track
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceContainerHigh)
            .clickable(onClickLabel = "Go to the song", onClick = onOpenSong),
    ) {
        HorizontalDivider(color = colors.surfaceVariant)
        Row(
            Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AsyncImage(
                model = track?.imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(colors.primaryContainer),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    track?.name ?: "Getting ready…",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // Problems and progress show here too, because the listening page's own line is out of sight.
                if (ui.status.isNotBlank()) {
                    Text(
                        ui.status,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else if (track != null) {
                    ArtistLine(track.artists, track.explicit == true, MaterialTheme.typography.bodySmall)
                }
            }
            SmallRing(ui)
            BarButton(Lucide.Skip, "Skip", enabled = track != null) {
                if (ui.starting) return@BarButton
                vm.vibrate(Haptic.SKIP)
                Session.send(Command.SkipNow)
            }
            BarButton(Lucide.Keep, if (ui.kept) "Kept" else "Keep", enabled = track != null && !ui.kept, filled = true) {
                if (ui.starting) return@BarButton
                vm.vibrate(Haptic.KEEP)
                Session.send(Command.Keep)
            }
        }
    }
}

/** The listening page's countdown ring, small. */
@Composable
private fun SmallRing(ui: SessionUi) {
    val colors = MaterialTheme.colorScheme
    val brush = LocalAccent.current.gradient
    val left = ui.secondsLeft
    // In hands-on mode the ring shows how much of the song is left instead.
    val songLeft = ui.songSeconds?.let { (ui.songLength - it).coerceAtLeast(0) }
    val fraction = when {
        ui.kept -> 1f
        songLeft != null -> songLeft.toFloat() / ui.songLength.coerceAtLeast(1)
        left != null -> (left.toFloat() / ui.listenSeconds.coerceAtLeast(1)).coerceAtMost(1f)
        else -> 0f
    }
    val progress by animateFloatAsState(fraction, label = "small ring")
    val spoken = when {
        ui.kept -> "Kept"
        songLeft != null -> "${minutes(songLeft)} of the song left" + if (ui.paused) ", paused" else ""
        left != null -> "$left seconds left" + if (ui.paused) ", paused" else ""
        else -> "Waiting for the next song"
    }
    Box(
        Modifier.size(44.dp).clearAndSetSemantics { contentDescription = spoken },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 4.dp.toPx()
            val inset = stroke / 2 + 1.dp.toPx()
            val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
            drawArc(colors.surfaceVariant, -90f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
            drawArc(brush, -90f, 360f * progress, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
        }
        when {
            ui.kept -> Icon(Lucide.Kept, contentDescription = null, tint = colors.secondary, modifier = Modifier.size(18.dp))
            // While paused, a pause mark takes the number's place.
            ui.paused -> Icon(Lucide.Pause, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
            songLeft != null -> Text(minutes(songLeft), fontSize = 12.sp, fontFamily = SpaceGrotesk, fontWeight = FontWeight.Bold)
            else -> Text(left?.toString() ?: "…", fontSize = 16.sp, fontFamily = SpaceGrotesk, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun BarButton(icon: ImageVector, label: String, enabled: Boolean, filled: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val accent = LocalAccent.current
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (filled) Color.Transparent else colors.surfaceContainer,
        contentColor = if (filled) accent.onGradient else colors.onSurface,
        border = if (filled) null else BorderStroke(1.5.dp, colors.outline),
        modifier = Modifier
            .size(48.dp)
            .graphicsLayer { alpha = if (enabled || filled) 1f else 0.55f }
            .then(if (filled) Modifier.background(accent.gradient, CircleShape) else Modifier),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp))
        }
    }
}
