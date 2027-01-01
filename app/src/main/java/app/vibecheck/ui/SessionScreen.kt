@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package app.vibecheck.ui

import androidx.compose.ui.graphics.SolidColor
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vibecheck.MainViewModel
import app.vibecheck.session.Command
import app.vibecheck.session.Covers
import app.vibecheck.session.Haptic
import app.vibecheck.session.PLAY_TO_END
import app.vibecheck.session.RecentChoice
import app.vibecheck.session.Session
import app.vibecheck.session.SessionService
import app.vibecheck.session.SessionUi
import app.vibecheck.session.Voice
import app.vibecheck.session.VoiceState
import app.vibecheck.spotify.Track
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private val Card = RoundedCornerShape(28.dp)
private const val FLY_OFF_MS = 240

/** The listening screen: a swipeable song card with a ring timer, plus round action buttons. */
@Composable
internal fun SessionScreen(ui: SessionUi, vm: MainViewModel, onOpenPage: (Page) -> Unit) {
    val context = LocalContext.current
    var showQuickSettings by remember { mutableStateOf(false) }
    var showRecent by remember { mutableStateOf(false) }
    /** The position of the song whose list of playlists is open, after holding Keep. */
    var keepingIn by remember { mutableStateOf<Int?>(null) }
    /** The position of the song whose artists are listed, after tapping Follow on a song with several. */
    var followingAt by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) { if (vm.playlists.isEmpty()) vm.loadPlaylists() }
    val track = ui.track
    val colors = MaterialTheme.colorScheme
    KeepScreenOnEffect(vm.keepScreenOn, playing = track != null && !ui.paused)

    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            BoxWithConstraints(Modifier.weight(1f)) {
                // On narrow phones, or with large text, the logo stands alone so the name isn't cut off.
                val nameFits = maxWidth >= 51.dp + 112.dp * LocalDensity.current.fontScale
                AppTitle(compact = true, showName = nameFits)
            }
            PageMenu(onOpenPage)
            IconButton(onClick = { showQuickSettings = true }) {
                Icon(Lucide.Settings, contentDescription = "Quick settings", tint = colors.onSurfaceVariant)
            }
            if (vm.showButtonLabels) {
                TextButton(onClick = { SessionService.stop(context) }) {
                    Icon(Lucide.Stop, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Stop", color = colors.onSurfaceVariant)
                }
            } else {
                IconButton(onClick = { SessionService.stop(context) }) {
                    Icon(Lucide.Stop, contentDescription = "Stop", tint = colors.onSurfaceVariant)
                }
            }
        }
        // As tall as the song count from the start, so nothing moves when the count shows up.
        Row(Modifier.fillMaxWidth().heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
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
                SongCount("$position · ${ui.keptCount} kept") { onOpenPage(Page.HISTORY) }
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
            follow = { song, inFront ->
                val position = ui.position
                FollowOnCard(vm, song, enabled = inFront && !ui.starting) {
                    // Looking up the artists can take a moment, and another song may have come up by then.
                    if (Session.ui.value.position == position) followingAt = position
                }
            },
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

        // Hands-on mode has no countdown to add to, so the song's own bar takes this place.
        if (ui.handsOn) {
            SongBar(ui, Modifier.padding(bottom = 10.dp)) { seconds ->
                vm.vibrate(Haptic.TICK)
                vm.jumpTo(ui.position, seconds)
            }
        } else Row(
            // Add-time pills: a short and a long amount, both set in settings. They only work while the countdown runs,
            // except that the long one also brings it back after playing to the end.
            Modifier.fillMaxWidth().padding(bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        ) {
            val counting = ui.secondsLeft != null
            AddTimePill("+${vm.extraSeconds}s", "Add ${vm.extraSeconds} seconds", enabled = counting) {
                vm.vibrate(Haptic.TICK)
                vm.addTime()
            }
            val toEnd = vm.longExtraSeconds == PLAY_TO_END
            if (toEnd || vm.longExtraSeconds > 0) {
                AddTimePill(
                    if (toEnd) "To end" else "+${vm.longExtraSeconds}s",
                    if (toEnd) "Play to the end" else "Add ${vm.longExtraSeconds} seconds",
                    enabled = counting || ui.toEnd,
                    // Lit while the song plays to its end. Another tap brings the countdown back.
                    on = if (toEnd) ui.toEnd else null,
                ) {
                    vm.vibrate(Haptic.TICK)
                    vm.addLongTime()
                }
            }
        }

        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
            // While the next song is still starting, these stay lit, so they don't flicker at every
            // skip, but do nothing. A double tap can't skip a song you haven't heard.
            RoundAction(Lucide.Skip, "Skip", 76.dp, enabled = track != null, showLabel = vm.showButtonLabels) {
                if (ui.starting) return@RoundAction
                vm.vibrate(Haptic.SKIP)
                Session.send(Command.SkipNow)
            }
            // A tap takes back the last keep or skip. Holding it opens the last few, to take back
            // any one of them. If the last one is already taken back, a tap opens the list too.
            RoundAction(
                Lucide.Undo,
                "Undo",
                56.dp,
                enabled = ui.undoLabel != null || ui.recent.isNotEmpty(),
                showLabel = vm.showButtonLabels,
                // Android gives a hold its own buzz.
                onLongClick = { showRecent = true },
                longClickLabel = "Show the last few songs",
            ) {
                if (ui.undoLabel == null) {
                    showRecent = true
                } else {
                    vm.vibrate(Haptic.UNDO)
                    Session.send(Command.Undo)
                }
            }
            RoundAction(
                if (ui.paused) Lucide.Play else Lucide.Pause,
                if (ui.paused) "Play" else "Pause",
                56.dp,
                enabled = track != null,
                showLabel = vm.showButtonLabels,
            ) {
                if (ui.starting) return@RoundAction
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
                // Holding it opens your playlists, to pick where this one song goes.
                onLongClick = if (vm.holdKeep) {
                    { if (!ui.starting) keepingIn = ui.position }
                } else {
                    null
                },
                longClickLabel = "Pick playlists to keep it in",
            ) {
                if (ui.starting) return@RoundAction
                vm.vibrate(Haptic.KEEP)
                Session.send(Command.Keep)
            }
        }
        val voice by Voice.state.collectAsStateWithLifecycle()
        if (voice.mode == VoiceState.Mode.OFF) Spacer(Modifier.height(8.dp)) else VoiceLine(voice)
    }

    // Closes once its last song is taken back, and doesn't spring open again at the next skip.
    val nothingToTakeBack = ui.recent.isEmpty()
    LaunchedEffect(nothingToTakeBack) { if (nothingToTakeBack) showRecent = false }
    if (showRecent && !nothingToTakeBack) {
        ModalBottomSheet(onDismissRequest = { showRecent = false }) {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp)) {
                Text("Take back", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "The song goes back to how it was before you kept or skipped it. The music keeps playing.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                )
                // The newest five. An older one moves up when one of them is taken back.
                ui.recent.take(5).forEach { choice ->
                    RecentChoiceRow(choice) {
                        vm.vibrate(Haptic.UNDO)
                        Session.send(Command.UndoOne(choice.time))
                    }
                }
            }
        }
    }

    val songKeepingIn = track?.takeIf { keepingIn == ui.position && !ui.kept && !ui.starting }
    // Another song came up, so the list closes: what's ticked was meant for the one before.
    LaunchedEffect(songKeepingIn == null) { if (songKeepingIn == null) keepingIn = null }
    if (songKeepingIn != null) {
        KeepInSheet(
            vm = vm,
            ui = ui,
            song = songKeepingIn,
            onKeep = { places ->
                keepingIn = null
                vm.vibrate(Haptic.KEEP)
                vm.keepIn(ui.position, places)
            },
            onDismiss = { keepingIn = null },
        )
    }

    // Like the list behind Keep, it closes when another song comes up.
    val songFollowing = track?.takeIf { followingAt == ui.position && !ui.starting }
    LaunchedEffect(songFollowing == null) { if (songFollowing == null) followingAt = null }
    if (songFollowing != null) FollowSheet(vm, songFollowing, onDismiss = { followingAt = null })

    if (showQuickSettings) {
        ModalBottomSheet(onDismissRequest = { showQuickSettings = false }) {
            Column(
                // On a small phone, or with large text, there's more here than fits.
                Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                VoiceSwitch(vm, "See commands in Settings")
                HorizontalDivider()
                ListenSettings(vm)
                Text(
                    if (vm.handsOn) {
                        "Changes apply to the song playing now. A new start point jumps the song there."
                    } else {
                        "Changes apply to the song playing now. A new start point jumps the song there and restarts its countdown."
                    },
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

/** How far along the playlist is and how many songs were kept. Tapping it opens History. */
@Composable
private fun SongCount(text: String, onOpenHistory: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            // The tap highlight reaches past the text into the page's margin, so the text still lines up with the edge.
            .offset(x = 8.dp)
            .clip(CircleShape)
            .clickable(onClickLabel = "Open History", role = Role.Button, onClick = onOpenHistory)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Lucide.History, contentDescription = null, tint = colors.primary, modifier = Modifier.size(16.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
}

/** One of the last few songs in Undo's list, with a button that takes just that one back. */
@Composable
private fun RecentChoiceRow(choice: RecentChoice, onUndo: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AsyncImage(
            model = choice.track.imageUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(44.dp).clip(RoundedCornerShape(6.dp)).background(colors.surfaceVariant),
        )
        Column(Modifier.weight(1f)) {
            Text(choice.track.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${choice.track.artists} · ${if (choice.kept) "Kept" else "Skipped"}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        OutlinedButton(onClick = onUndo) { Text("Undo") }
    }
}

/** The menu in the top bar: every other page, with the music still playing. */
@Composable
private fun PageMenu(onOpenPage: (Page) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Lucide.Menu, contentDescription = "Menu", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Page.entries.forEach { page ->
                DropdownMenuItem(
                    text = { Text(page.label, style = MaterialTheme.typography.titleMedium) },
                    leadingIcon = { Icon(page.icon, contentDescription = null, modifier = Modifier.size(22.dp)) },
                    onClick = {
                        open = false
                        onOpenPage(page)
                    },
                )
            }
        }
    }
}

/** The card that's on its way out after a keep or skip, drawn as it last looked. */
private class LeavingCard(val ui: SessionUi, val offset: Animatable<Float, AnimationVector1D>, val toRight: Boolean) {
    var gone by mutableStateOf(false)
}

/** What the front card last showed, so it can fly off once the next song takes its place. */
private class FrontCard {
    var ui: SessionUi? = null
    var offset: Animatable<Float, AnimationVector1D>? = null
}

/**
 * The song's card, with the next song waiting behind it. After a keep or skip the next song moves
 * to the front right away, while the old card flies off over it.
 */
@Composable
private fun SwipeCard(
    ui: SessionUi,
    onKeep: () -> Unit,
    onSkip: () -> Unit,
    onFarEnough: () -> Unit,
    /** The Follow button for a song. It only does something on the card in front. */
    follow: @Composable (song: Track, inFront: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = ui.track
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme

    // Changes with every song, and also when the same song comes up twice in a row.
    val turn = ui.position to track?.id
    val currentTurn by rememberUpdatedState(turn)
    val front = remember { FrontCard() }
    val offset = remember(turn) { Animatable(0f) }
    val leaving = remember(turn) {
        // Only when moving on. Undo goes back a song, so nothing flies off.
        front.ui?.takeIf { it.track != null && track != null && ui.position > it.position }?.let {
            LeavingCard(it, Animatable(Snapshot.withoutReadObservation { front.offset?.value ?: 0f }), toRight = ui.lastWasKept)
        }
    }
    // 0 = where the waiting card sits, 1 = in front.
    val rise = remember(turn) { Animatable(if (leaving != null) 0f else 1f) }
    SideEffect {
        front.ui = ui
        front.offset = offset
    }

    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        // The card is as big as fits: art (square) plus about 64dp of song info below it.
        val cardWidth = minOf(maxWidth, maxHeight - 72.dp).coerceAtLeast(180.dp)
        val widthPx = with(LocalDensity.current) { maxWidth.toPx() }
        val threshold = widthPx * 0.28f

        LaunchedEffect(turn) {
            val card = leaving ?: return@LaunchedEffect
            launch { rise.animateTo(1f, tween(FLY_OFF_MS)) }
            card.offset.animateTo(widthPx * if (card.toRight) 1.6f else -1.6f, tween(FLY_OFF_MS))
            card.gone = true
        }

        // The next song's card, waiting behind. Swiping uncovers it.
        Box(
            Modifier
                .width(cardWidth - 28.dp)
                .height(cardWidth + 52.dp)
                .offset(y = 14.dp)
                .clip(Card)
                .background(colors.surfaceContainer)
                .border(1.dp, colors.surfaceVariant, Card)
                .clearAndSetSemantics { }
        ) {
            ui.nextTrack?.let { SongFace(it, it.name, it.artists, follow = { follow(it, false) }) }
        }

        Box(
            Modifier
                .width(cardWidth)
                .graphicsLayer {
                    val small = (cardWidth - 28.dp) / cardWidth
                    scaleX = small + (1f - small) * rise.value
                    scaleY = scaleX
                    translationY = 14.dp.toPx() * (1f - rise.value)
                    translationX = offset.value
                    rotationZ = offset.value / widthPx * 14f
                }
                .clip(Card)
                .background(colors.surfaceContainerHigh)
                .pointerInput(turn, ui.starting) {
                    if (track == null || ui.starting) return@pointerInput
                    var farEnough = false
                    detectHorizontalDragGestures(
                        onDragStart = { farEnough = false },
                        onDragEnd = {
                            scope.launch {
                                val keep = offset.value > threshold
                                if (!keep && offset.value > -threshold) {
                                    offset.animateTo(0f, spring())
                                    return@launch
                                }
                                if (keep) onKeep() else onSkip()
                                // Usually the next song takes over within a moment, and this card
                                // carries on from here as the one that's leaving.
                                offset.animateTo(widthPx * if (keep) 1.6f else -1.6f, tween(FLY_OFF_MS))
                                // If the session didn't move on (say, the playlist ended), bring the card back.
                                delay(5_000)
                                if (currentTurn == turn) offset.animateTo(0f, spring())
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
                    if (track != null && !ui.starting) {
                        customActions = listOf(
                            CustomAccessibilityAction("Keep") { onKeep(); true },
                            CustomAccessibilityAction("Skip") { onSkip(); true },
                        )
                    }
                }
        ) {
            SongFace(
                track,
                track?.name ?: "Getting ready…",
                track?.artists ?: ui.status,
                follow = { if (track != null) follow(track, true) },
            ) {
                val keepAlpha = if (ui.kept) 1f else (offset.value / threshold).coerceIn(0f, 1f)
                val skipAlpha = (-offset.value / threshold).coerceIn(0f, 1f)
                KeepStamp(ui.kept, keepAlpha)
                SkipStamp(skipAlpha)
            }
            if (!ui.handsOn) RingTimer(ui, Modifier.align(Alignment.TopEnd).padding(4.dp))
        }

        if (leaving != null && !leaving.gone) {
            Box(
                Modifier
                    .width(cardWidth)
                    .graphicsLayer {
                        translationX = leaving.offset.value
                        rotationZ = leaving.offset.value / widthPx * 14f
                    }
                    .clip(Card)
                    .background(colors.surfaceContainerHigh)
                    .clearAndSetSemantics { }
            ) {
                val gone = leaving.ui.track
                SongFace(gone, gone?.name.orEmpty(), gone?.artists.orEmpty(), follow = { if (gone != null) follow(gone, false) }) {
                    when {
                        // It ended by itself, so it was neither.
                        ui.lastUndecided -> Unit
                        leaving.toRight -> KeepStamp(kept = true, alpha = 1f)
                        else -> SkipStamp(1f)
                    }
                }
                if (!leaving.ui.handsOn) RingTimer(leaving.ui, Modifier.align(Alignment.TopEnd).padding(4.dp))
            }
        }
    }
}

/** What's on a song card: the cover with [onCover] over it, then the song's name, artists and [follow] button. */
@Composable
private fun SongFace(
    track: Track?,
    title: String,
    subtitle: String,
    follow: @Composable () -> Unit,
    onCover: @Composable BoxScope.() -> Unit = {},
) {
    val context = LocalContext.current
    Column(Modifier.padding(14.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.primaryContainer)
        ) {
            AsyncImage(
                model = remember(track?.imageUrl) { Covers.request(context, track?.imageUrl) },
                contentDescription = track?.let { "Album art for ${it.name}" },
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            onCover()
        }
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 12.dp),
        )
        Row(
            Modifier.padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ArtistLine(
                subtitle,
                explicit = track?.explicit == true,
                style = MaterialTheme.typography.bodyLarge,
                badgeSize = 17.dp,
                modifier = Modifier.weight(1f),
            )
            // The button reaches past this line at the top and bottom, so the card doesn't get taller.
            // It sits a little low, to stay clear of the title.
            Box(Modifier.offset(y = 3.dp).height(24.dp).wrapContentHeight(unbounded = true)) { follow() }
        }
    }
}

@Composable
private fun BoxScope.KeepStamp(kept: Boolean, alpha: Float) =
    Stamp(if (kept) "KEPT" else "KEEP", MaterialTheme.colorScheme.primary, alpha, -10f, Modifier.align(Alignment.TopStart).padding(16.dp))

@Composable
private fun BoxScope.SkipStamp(alpha: Float) =
    Stamp("SKIP", MaterialTheme.colorScheme.secondary, alpha, 10f, Modifier.align(Alignment.BottomEnd).padding(16.dp))

/**
 * How far in the song is, in hands-on mode. Dragging or tapping it goes to another part of the song,
 * once the finger is lifted.
 */
@Composable
private fun SongBar(ui: SessionUi, modifier: Modifier = Modifier, onJump: (seconds: Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val brush = LocalAccent.current.gradient
    // Where the finger has dragged it to. A new song drops it.
    var dragged by remember(ui.position) { mutableStateOf<Float?>(null) }
    // While the next song is still starting, its length is already known from the playlist.
    val length = (if (ui.songSeconds != null) ui.songLength else ((ui.track?.durationMs ?: 0L) / 1000).toInt()).coerceAtLeast(1)
    val at = (dragged ?: (ui.songSeconds ?: 0).toFloat()).coerceIn(0f, length.toFloat())
    val currentJump by rememberUpdatedState(onJump)
    val canJump = ui.songSeconds != null && !ui.starting
    Column(modifier.fillMaxWidth()) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(32.dp)
                .semantics {
                    contentDescription = "Place in the song"
                    stateDescription = "${minutes(at.toInt())} of ${minutes(length)}"
                    progressBarRangeInfo = ProgressBarRangeInfo(at, 0f..length.toFloat())
                    if (canJump) {
                        setProgress { target ->
                            currentJump(target.toInt().coerceIn(0, length))
                            true
                        }
                    }
                }
                .pointerInput(ui.position, length, canJump) {
                    if (canJump) detectTapGestures { currentJump(placeAt(it.x, length).toInt()) }
                }
                .pointerInput(ui.position, length, canJump) {
                    if (!canJump) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragStart = { dragged = placeAt(it.x, length) },
                        onDragEnd = {
                            dragged?.let { currentJump(it.toInt()) }
                            dragged = null
                        },
                        onDragCancel = { dragged = null },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            dragged = placeAt(change.position.x, length)
                        },
                    )
                },
        ) {
            val knob = SONG_BAR_KNOB.toPx() / 2
            val thick = 6.dp.toPx()
            val start = Offset(knob, (size.height - thick) / 2)
            val whole = size.width - knob * 2
            val played = whole * (at / length)
            val round = CornerRadius(thick / 2)
            drawRoundRect(colors.surfaceVariant, start, Size(whole, thick), round)
            drawRoundRect(brush, start, Size(played, thick), round)
            drawCircle(colors.onSurface, knob, Offset(knob + played, size.height / 2))
        }
        Row(Modifier.fillMaxWidth().clearAndSetSemantics { }, horizontalArrangement = Arrangement.SpaceBetween) {
            listOf(minutes(at.toInt()), minutes(length)).forEach {
                Text(it, fontSize = 13.sp, fontFamily = SpaceGrotesk, fontWeight = FontWeight.Medium, color = colors.onSurfaceVariant)
            }
        }
    }
}

/** The round end of the song bar that marks the place in the song. */
private val SONG_BAR_KNOB = 16.dp

/** The place in a song of [length] seconds that's under a finger at [x] on the song bar. */
private fun PointerInputScope.placeAt(x: Float, length: Int): Float {
    val knob = SONG_BAR_KNOB.toPx() / 2
    return ((x - knob) / (size.width - knob * 2).coerceAtLeast(1f)).coerceIn(0f, 1f) * length
}

/** Seconds as minutes and seconds, like 3:28. */
internal fun minutes(seconds: Int) = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

/**
 * A pill above the media buttons that gives the song playing now more time. [description] is for
 * screen readers. [on] is null for a pill that only adds time, and otherwise whether it's switched on.
 */
@Composable
private fun AddTimePill(label: String, description: String, enabled: Boolean, on: Boolean? = null, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val accent = LocalAccent.current
    val lit = on == true
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (lit) Color.Transparent else colors.surfaceContainer,
        border = if (lit) null else BorderStroke(1.5.dp, colors.outline),
        modifier = Modifier
            .height(40.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.55f }
            .semantics {
                contentDescription = description
                if (on != null) stateDescription = if (on) "On" else "Off"
            },
    ) {
        Row(
            // Filled in here, because outside the Surface it would cover the larger area that takes taps.
            Modifier
                .fillMaxHeight()
                .then(if (lit) Modifier.background(accent.gradient) else Modifier)
                .padding(start = 12.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Lucide.AddTime, contentDescription = null, tint = if (lit) accent.onGradient else colors.primary, modifier = Modifier.size(20.dp))
            Text(
                label,
                fontSize = 15.sp,
                fontFamily = SpaceGrotesk,
                fontWeight = FontWeight.Bold,
                color = if (lit) accent.onGradient else colors.onSurface,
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

/** The small countdown ring on the card's corner. For a song that plays to its end, it shows how much of it is left. */
@Composable
private fun RingTimer(ui: SessionUi, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val songLeft = ui.songSeconds?.takeIf { ui.toEnd }?.let { (ui.songLength - it).coerceAtLeast(0) }
    val fraction = when {
        ui.kept -> 1f
        songLeft != null -> songLeft.toFloat() / ui.songLength.coerceAtLeast(1)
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
                songLeft != null -> {
                    val time = minutes(songLeft)
                    // Ten minutes or more is a number longer.
                    Text(time, fontSize = if (time.length > 4) 17.sp else 21.sp, fontFamily = SpaceGrotesk, fontWeight = FontWeight.Bold, lineHeight = 26.sp)
                    Text(if (ui.paused) "paused" else "left", fontSize = 11.sp, color = colors.onSurfaceVariant, lineHeight = 12.sp)
                }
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
    onLongClick: (() -> Unit)? = null,
    longClickLabel: String? = null,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val accent = LocalAccent.current
    val big = size > 60.dp
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(76.dp).padding(top = if (big) 0.dp else 10.dp),
    ) {
        val color = if (filled) Color.Transparent else colors.surfaceContainer
        val contentColor = if (filled) accent.onGradient else tint
        val border = if (filled) null else BorderStroke(1.5.dp, colors.outline)
        val look = Modifier
            .size(size)
            .graphicsLayer { alpha = if (enabled || filled) 1f else 0.55f }
            .then(if (filled) Modifier.background(accent.gradient, CircleShape) else Modifier)
        val content: @Composable () -> Unit = {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = label, modifier = Modifier.size(if (big) 32.dp else 24.dp))
            }
        }
        if (onLongClick == null) {
            Surface(
                onClick = onClick,
                modifier = look,
                enabled = enabled,
                shape = CircleShape,
                color = color,
                contentColor = contentColor,
                border = border,
                content = content,
            )
        } else {
            // A Surface that's a button only knows taps, so this one listens for a tap and a hold itself.
            Surface(
                modifier = look.clip(CircleShape).combinedClickable(
                    enabled = enabled,
                    role = Role.Button,
                    onLongClickLabel = longClickLabel,
                    onLongClick = onLongClick,
                    onClick = onClick,
                ),
                shape = CircleShape,
                color = color,
                contentColor = contentColor,
                border = border,
                content = content,
            )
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
