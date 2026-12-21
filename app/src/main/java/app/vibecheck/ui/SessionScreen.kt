@file:OptIn(ExperimentalMaterial3Api::class)

package app.vibecheck.ui

import androidx.compose.ui.graphics.SolidColor
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.IconButton
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vibecheck.MainViewModel
import app.vibecheck.session.Command
import app.vibecheck.session.Haptic
import app.vibecheck.session.Session
import app.vibecheck.session.SessionService
import app.vibecheck.session.SessionUi
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private val Card = RoundedCornerShape(28.dp)

/** The listening screen: a swipeable song card with a ring timer, plus round action buttons. */
@Composable
internal fun SessionScreen(ui: SessionUi, vm: MainViewModel, onShowHistory: () -> Unit) {
    val context = LocalContext.current
    var showQuickSettings by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (vm.playlists.isEmpty()) vm.loadPlaylists() }
    val track = ui.track
    val colors = MaterialTheme.colorScheme

    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            BoxWithConstraints(Modifier.weight(1f)) {
                // On narrow phones, or with large text, the logo stands alone so the name isn't cut off.
                val nameFits = maxWidth >= 51.dp + 112.dp * LocalDensity.current.fontScale
                AppTitle(compact = true, showName = nameFits)
            }
            IconButton(onClick = onShowHistory) {
                Icon(Lucide.History, contentDescription = "History", tint = colors.onSurfaceVariant)
            }
            IconButton(onClick = { showQuickSettings = true }) {
                Icon(Lucide.Settings, contentDescription = "Quick settings", tint = colors.onSurfaceVariant)
            }
            TextButton(onClick = { SessionService.stop(context) }) {
                Icon(Lucide.Stop, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Stop", color = colors.onSurfaceVariant)
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                ui.playlist?.name.orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (ui.total > 0) {
                val position = if (ui.position > 0) "${ui.position} of ${ui.total}" else "${ui.total} songs"
                Text("$position · ${ui.keptCount} kept", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }

        SwipeCard(
            ui = ui,
            onKeep = {
                if (!Session.ui.value.kept) vm.vibrate(Haptic.KEEP)
                Session.send(Command.Keep)
            },
            onSkip = {
                vm.vibrate(Haptic.SKIP)
                Session.send(Command.SkipNow)
            },
            onFarEnough = { vm.vibrate(Haptic.SWIPE_FAR_ENOUGH) },
            modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 16.dp),
        )

        // Only progress and problems show here. Undo covers what just happened to a song.
        val note = when {
            track == null -> ui.status
            ui.status.isNotBlank() -> ui.status
            else -> ui.lastAction.orEmpty()
        }
        if (note.isNotBlank()) {
            Text(
                note,
                style = MaterialTheme.typography.bodyMedium,
                color = if (ui.status.isBlank() && track != null) colors.secondary else colors.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            )
        }

        // Add-time pills: a short and a long amount, both set in settings. They only work while the countdown runs.
        Row(
            Modifier.fillMaxWidth().padding(bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        ) {
            val counting = ui.secondsLeft != null
            AddTimePill(vm.extraSeconds, enabled = counting) {
                vm.vibrate(Haptic.TICK)
                vm.addTime()
            }
            if (vm.longExtraSeconds > 0) {
                AddTimePill(vm.longExtraSeconds, enabled = counting) {
                    vm.vibrate(Haptic.TICK)
                    vm.addLongTime()
                }
            }
        }

        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
            RoundAction(Lucide.Skip, "Skip", 76.dp, enabled = track != null, showLabel = vm.showButtonLabels) {
                vm.vibrate(Haptic.SKIP)
                Session.send(Command.SkipNow)
            }
            RoundAction(Lucide.Undo, "Undo", 56.dp, enabled = ui.undoLabel != null, showLabel = vm.showButtonLabels) {
                vm.vibrate(Haptic.UNDO)
                Session.send(Command.Undo)
            }
            RoundAction(
                if (ui.paused) Lucide.Play else Lucide.Pause,
                if (ui.paused) "Play" else "Pause",
                56.dp,
                enabled = track != null,
                showLabel = vm.showButtonLabels,
            ) {
                vm.vibrate(Haptic.TICK)
                Session.send(Command.TogglePause)
            }
            RoundAction(
                Lucide.Keep,
                if (ui.kept) "Kept" else "Keep",
                76.dp,
                enabled = track != null && !ui.kept,
                filled = true,
                showLabel = vm.showButtonLabels,
            ) {
                vm.vibrate(Haptic.KEEP)
                Session.send(Command.Keep)
            }
        }
        Text(
            "Swipe right to keep, left to skip",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp),
        )
    }

    if (showQuickSettings) {
        ModalBottomSheet(onDismissRequest = { showQuickSettings = false }) {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ListenSettings(vm)
                Text(
                    "Changes apply to the song playing now. A new start point jumps the song there and restarts its countdown.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                HorizontalDivider()
                // Sharing the log leaves the session and the music running.
                ActionRow(Lucide.Debug, "Share debug log", "Music keeps playing") {
                    showQuickSettings = false
                    shareDebugLog(context)
                }
            }
        }
    }
}

@Composable
private fun SwipeCard(
    ui: SessionUi,
    onKeep: () -> Unit,
    onSkip: () -> Unit,
    onFarEnough: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = ui.track
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    val currentTrackId by rememberUpdatedState(track?.id)
    val colors = MaterialTheme.colorScheme

    // A new song brings the card back to the middle.
    LaunchedEffect(track?.id) { offset.snapTo(0f) }

    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        // The card is as big as fits: art (square) plus about 64dp of song info below it.
        val cardWidth = minOf(maxWidth, maxHeight - 72.dp).coerceAtLeast(180.dp)
        val widthPx = with(LocalDensity.current) { maxWidth.toPx() }
        val threshold = widthPx * 0.28f

        // The next song's card, peeking out behind.
        Box(
            Modifier
                .width(cardWidth - 28.dp)
                .height(cardWidth + 52.dp)
                .offset(y = 14.dp)
                .clip(Card)
                .background(colors.surfaceContainer)
                .border(1.dp, colors.surfaceVariant, Card)
        )

        Box(
            Modifier
                .width(cardWidth)
                .graphicsLayer {
                    translationX = offset.value
                    rotationZ = offset.value / widthPx * 14f
                }
                .clip(Card)
                .background(colors.surfaceContainerHigh)
                .pointerInput(track?.id) {
                    if (track == null) return@pointerInput
                    var farEnough = false
                    detectHorizontalDragGestures(
                        onDragStart = { farEnough = false },
                        onDragEnd = {
                            scope.launch {
                                when {
                                    offset.value > threshold -> {
                                        onKeep()
                                        offset.animateTo(0f, spring(dampingRatio = 0.6f))
                                    }
                                    offset.value < -threshold -> {
                                        val swipedId = currentTrackId
                                        onSkip()
                                        offset.animateTo(-widthPx * 1.6f, tween(220))
                                        // If Spotify didn't move on (say, the playlist ended), bring the card back.
                                        delay(5_000)
                                        if (currentTrackId == swipedId) offset.animateTo(0f, spring())
                                    }
                                    else -> offset.animateTo(0f, spring())
                                }
                            }
                        },
                        onDragCancel = { scope.launch { offset.animateTo(0f, spring()) } },
                        onHorizontalDrag = { change, amount ->
                            change.consume()
                            scope.launch {
                                offset.snapTo(offset.value + amount)
                                val nowFarEnough = abs(offset.value) > threshold
                                if (nowFarEnough && !farEnough) onFarEnough()
                                farEnough = nowFarEnough
                            }
                        },
                    )
                }
                .semantics {
                    customActions = listOf(
                        CustomAccessibilityAction("Keep") { onKeep(); true },
                        CustomAccessibilityAction("Skip") { onSkip(); true },
                    )
                }
        ) {
            Column(Modifier.padding(14.dp)) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(colors.primaryContainer)
                ) {
                    AsyncImage(
                        model = track?.imageUrl,
                        contentDescription = track?.let { "Album art for ${it.name}" },
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    val keepAlpha = if (ui.kept) 1f else (offset.value / threshold).coerceIn(0f, 1f)
                    val skipAlpha = (-offset.value / threshold).coerceIn(0f, 1f)
                    Stamp(if (ui.kept) "KEPT" else "KEEP", colors.primary, keepAlpha, -10f, Modifier.align(Alignment.TopStart).padding(16.dp))
                    Stamp("SKIP", colors.secondary, skipAlpha, 10f, Modifier.align(Alignment.BottomEnd).padding(16.dp))
                }
                Text(
                    track?.name ?: "Getting ready…",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 12.dp),
                )
                ArtistLine(
                    track?.artists ?: ui.status,
                    explicit = track?.explicit == true,
                    style = MaterialTheme.typography.bodyLarge,
                    badgeSize = 17.dp,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            RingTimer(ui, Modifier.align(Alignment.TopEnd).padding(4.dp))
        }
    }
}

/** A pill above the media buttons that gives the song playing now [seconds] more. */
@Composable
private fun AddTimePill(seconds: Int, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = colors.surfaceContainer,
        border = BorderStroke(1.5.dp, colors.outline),
        modifier = Modifier
            .height(40.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.55f }
            .semantics { contentDescription = "Add $seconds seconds" },
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Lucide.AddTime, contentDescription = null, tint = colors.primary, modifier = Modifier.size(20.dp))
            Text(
                "+${seconds}s",
                fontSize = 15.sp,
                fontFamily = SpaceGrotesk,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
                modifier = Modifier.clearAndSetSemantics { },
            )
        }
    }
}

@Composable
private fun Stamp(text: String, color: Color, alpha: Float, angle: Float, modifier: Modifier) {
    if (alpha <= 0.01f) return
    Text(
        text,
        color = color,
        fontSize = 22.sp,
        fontFamily = SpaceGrotesk,
        fontWeight = FontWeight.Bold,
        letterSpacing = 2.sp,
        modifier = modifier
            .graphicsLayer { this.alpha = alpha; rotationZ = angle }
            .background(Color(0xD9121017), RoundedCornerShape(10.dp))
            .border(3.dp, color, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 4.dp),
    )
}

/** The small countdown ring on the card's corner. */
@Composable
private fun RingTimer(ui: SessionUi, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val fraction = when {
        ui.kept -> 1f
        ui.secondsLeft != null -> (ui.secondsLeft.toFloat() / ui.listenSeconds.coerceAtLeast(1)).coerceAtMost(1f)
        else -> 0f
    }
    val progress by animateFloatAsState(fraction, label = "ring")
    val ringBrush = if (ui.kept) SolidColor(colors.secondary) else LocalAccent.current.gradient
    Box(modifier.size(84.dp).clip(CircleShape).background(colors.background), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(84.dp)) {
            val stroke = 7.dp.toPx()
            val inset = 5.dp.toPx() + stroke / 2
            val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
            drawArc(colors.surfaceVariant, -90f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
            drawArc(ringBrush, -90f, 360f * progress, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            when {
                ui.kept -> Icon(Lucide.Kept, contentDescription = "Kept", tint = colors.secondary, modifier = Modifier.size(32.dp))
                ui.secondsLeft != null -> {
                    Text("${ui.secondsLeft}", fontSize = 28.sp, fontFamily = SpaceGrotesk, fontWeight = FontWeight.Bold, lineHeight = 28.sp)
                    Text(if (ui.paused) "paused" else "sec", fontSize = 11.sp, color = colors.onSurfaceVariant, lineHeight = 12.sp)
                }
                else -> Text("…", fontSize = 24.sp, fontFamily = SpaceGrotesk, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun RoundAction(
    icon: ImageVector,
    label: String,
    size: Dp,
    enabled: Boolean,
    filled: Boolean = false,
    showLabel: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val accent = LocalAccent.current
    val big = size > 60.dp
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(76.dp).padding(top = if (big) 0.dp else 10.dp),
    ) {
        Surface(
            onClick = onClick,
            enabled = enabled,
            shape = CircleShape,
            color = if (filled) Color.Transparent else colors.surfaceContainer,
            contentColor = if (filled) accent.onGradient else tint,
            border = if (filled) null else BorderStroke(1.5.dp, colors.outline),
            modifier = Modifier
                .size(size)
                .graphicsLayer { alpha = if (enabled || filled) 1f else 0.55f }
                .then(if (filled) Modifier.background(accent.gradient, CircleShape) else Modifier),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = label, modifier = Modifier.size(if (big) 32.dp else 24.dp))
            }
        }
        if (showLabel) {
            Spacer(Modifier.height(8.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = if (filled) colors.primary else colors.onSurfaceVariant,
                fontWeight = if (filled) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
    }
}
