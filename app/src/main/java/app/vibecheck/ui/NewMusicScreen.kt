@file:OptIn(ExperimentalMaterial3Api::class)

package app.vibecheck.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vibecheck.MainViewModel
import app.vibecheck.newmusic.NewMusic
import app.vibecheck.newmusic.NewMusicState
import app.vibecheck.newmusic.checkedSoFar
import app.vibecheck.newmusic.releaseDay
import app.vibecheck.session.Haptic
import app.vibecheck.session.SessionConfig
import app.vibecheck.spotify.Release
import app.vibecheck.spotify.SpotifyAuth
import app.vibecheck.spotify.Track
import coil3.compose.AsyncImage
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What's being added to playlists: one song, everything on a release or, without a [name], everything on the page. */
private class Adding(val songs: List<Track>, val name: String?, val detail: String)

/**
 * New releases by the artists you follow, newest first. The big button plays them in a normal
 * session, and each release or song can be added to playlists without listening.
 */
@Composable
internal fun NewMusicScreen(
    vm: MainViewModel,
    listening: Boolean,
    onBack: () -> Unit,
    onOpenSong: () -> Unit,
    onStart: (SessionConfig) -> Unit,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val page = vm.newMusic
    val state by NewMusic.state.collectAsStateWithLifecycle()
    val progress by NewMusic.progress.collectAsStateWithLifecycle()
    val problem by NewMusic.problem.collectAsStateWithLifecycle()
    var opened by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var adding by remember { mutableStateOf<Adding?>(null) }
    LaunchedEffect(progress == null) { page.refreshAllowed() }

    val releases = page.shown(state)
    val toHear = page.toHear(releases)

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Lucide.Back, contentDescription = "Back") }
            Text("New music", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (page.allowed) {
                IconButton(onClick = { page.checkNow(context) }, enabled = progress == null) {
                    Icon(Lucide.Reload, contentDescription = "Check for new music now")
                }
            }
        }
        if (!page.allowed) {
            AskToSeeFollowed(onAllow = { SpotifyAuth.startLogin(context) })
            return@Column
        }
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(7, 15, 30).forEach { days ->
                ChoiceChip(selected = page.days == days, label = "$days days", onClick = { page.updateDays(days) })
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
            item(key = "button") {
                Row(Modifier.padding(horizontal = Side), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val main = Modifier.weight(1.25f)
                    when {
                        listening -> BigButton("Now playing", Lucide.Play, main, onClick = onOpenSong)
                        toHear.isNotEmpty() -> BigButton(
                            if (toHear.size == 1) "VibeCheck 1 song" else "VibeCheck %,d".format(toHear.size),
                            Lucide.Play,
                            main,
                            onClick = { onStart(page.session(toHear)) },
                        )
                    }
                    // One song has its own button beside it.
                    if (toHear.size > 1) {
                        AddAllButton(enabled = page.progress == null, Modifier.weight(1f)) {
                            adding = Adding(toHear, null, "All %,d songs on this page. Songs a playlist already has are left out.".format(toHear.size))
                        }
                    }
                }
                page.progress?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(start = Side, top = 4.dp, end = Side),
                    )
                }
            }
            releases.groupBy { it.date }.forEach { (date, onDay) ->
                item(key = "day $date") {
                    Text(
                        dayName(date),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.animateItem().padding(start = Side, top = 16.dp, end = Side, bottom = 4.dp),
                    )
                }
                items(onDay, key = { it.id }) { release ->
                    ReleaseRows(
                        release,
                        open = release.id in opened,
                        canAdd = page.progress == null,
                        onOpen = { opened = if (release.id in opened) opened - release.id else opened + release.id },
                        onAdd = { adding = it },
                        onFarEnough = { vm.vibrate(Haptic.SWIPE_FAR_ENOUGH) },
                        onAway = { songs, name ->
                            vm.vibrate(Haptic.SKIP)
                            page.swipeAway(songs, name)
                        },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
            if (releases.isEmpty() && progress == null) {
                item(key = "empty") { Note(emptyNote(state, page.days)) }
            }
            item(key = "status") { Status(state, progress, problem) }
        }
    }

    adding?.let { what ->
        PlacesSheet(
            vm,
            title = "Add to…",
            detail = what.detail,
            usual = page.usualPlace,
            exclude = null,
            verb = "Add to",
            first = vm.listenPlaceToAdd ?: page.usualPlace,
            onDone = { places ->
                adding = null
                vm.rememberPlaces(places)
                page.add(what.songs, what.name, places)
            },
            onDismiss = { adding = null },
        )
    }
}

private fun emptyNote(state: NewMusicState, days: Int) = when {
    state.followedAt > 0L && state.artists.isEmpty() -> "You don't follow any artists in Spotify yet. Follow some there, then check again with the button at the top right."
    else -> "Nothing new to hear from the last $days days."
}

/** The day a release came out, as its heading. */
private fun dayName(date: String): String {
    val day = releaseDay(date) ?: return date
    return when (day) {
        LocalDate.now() -> "Today"
        LocalDate.now().minusDays(1) -> "Yesterday"
        else -> day.format(DateTimeFormatter.ofPattern("EEEE, MMMM d"))
    }
}

@Composable
internal fun BigButton(label: String, icon: ImageVector? = null, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val accent = LocalAccent.current
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = Color.Transparent,
        contentColor = accent.onGradient,
        modifier = modifier.fillMaxWidth().padding(vertical = 4.dp).height(56.dp).background(accent.gradient, CircleShape),
    ) {
        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
            }
            Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun AddAllButton(enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val color = MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else 0.55f)
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = Color.Transparent,
        contentColor = color,
        border = BorderStroke(1.5.dp, color),
        modifier = modifier.padding(vertical = 4.dp).height(56.dp),
    ) {
        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Icon(Lucide.Plus, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text("Add all", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The space left free at the sides of the page. A row being swiped away moves through it. */
private val Side = 16.dp

/** Swiping left any faster than this, per second, takes a row away however short the swipe. */
private val FlickSpeed = 900.dp

/** A row that leaves the page when it's swiped left, like Skip on the listening page. */
@Composable
private fun SwipeAway(onFarEnough: () -> Unit, onAway: () -> Unit, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var width by remember { mutableIntStateOf(0) }
    /** How far the row has moved, in pixels. Never more than 0, because it only goes left. */
    var offset by remember { mutableFloatStateOf(0f) }
    var farEnough by remember { mutableStateOf(false) }
    // Once it's on its way out, another swipe can't hold it back.
    var leaving by remember { mutableStateOf(false) }
    var settling by remember { mutableStateOf<Job?>(null) }
    val threshold = width * 0.35f
    val flick = with(density) { FlickSpeed.toPx() }

    fun letGo(speed: Float) {
        leaving = offset < 0f && (offset < -threshold || speed < -flick)
        settling = scope.launch {
            if (leaving) {
                animate(offset, -width.toFloat(), animationSpec = tween(180)) { at, _ -> offset = at }
                onAway()
            } else {
                animate(offset, 0f, animationSpec = spring()) { at, _ -> offset = at.coerceAtMost(0f) }
            }
        }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .onSizeChanged { width = it.width }
            .draggable(
                rememberDraggableState { amount ->
                    offset = (offset + amount).coerceAtMost(0f)
                    val now = offset < -threshold
                    if (now && !farEnough) onFarEnough()
                    farEnough = now
                },
                Orientation.Horizontal,
                enabled = !leaving,
                onDragStarted = {
                    settling?.cancel()
                    farEnough = false
                },
                onDragStopped = { speed -> letGo(speed) },
            )
    ) {
        if (offset < 0f) {
            Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterEnd) {
                Box(
                    Modifier.fillMaxHeight().width(with(density) { (-offset).toDp() }).background(colors.secondary).clipToBounds(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        Modifier.wrapContentWidth(unbounded = true).clearAndSetSemantics { },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(Lucide.Skip, contentDescription = null, tint = colors.onSecondary, modifier = Modifier.size(20.dp))
                        Text(NOT_INTERESTED, color = colors.onSecondary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
        }
        Box(Modifier.graphicsLayer { translationX = offset }.background(colors.background).padding(horizontal = Side)) { content() }
    }
}

private const val NOT_INTERESTED = "Not interested"

/** The same as swiping the row away, for screen readers. */
private fun Modifier.awayAction(onAway: () -> Unit) = semantics(mergeDescendants = true) {
    customActions = listOf(CustomAccessibilityAction(NOT_INTERESTED) { onAway(); true })
}

/** A release, and under it its songs once it's opened. A release with one song is that song. */
@Composable
private fun ReleaseRows(
    release: Release,
    open: Boolean,
    canAdd: Boolean,
    onOpen: () -> Unit,
    onAdd: (Adding) -> Unit,
    onFarEnough: () -> Unit,
    /** Swiped away: these songs, by this name. */
    onAway: (List<Track>, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val songs = release.songs
    val single = songs.singleOrNull()
    val name = single?.name ?: release.name
    Column(modifier) {
        SwipeAway(onFarEnough, onAway = { onAway(songs, name) }) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .awayAction { onAway(songs, name) }
                    .clip(RoundedCornerShape(12.dp))
                    .then(
                        if (single != null) Modifier else Modifier
                            .semantics { stateDescription = if (open) "Songs shown" else "Songs hidden" }
                            .clickable(onClickLabel = if (open) "Hide its songs" else "Show its songs", onClick = onOpen)
                    )
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AsyncImage(
                    model = release.imageUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).background(colors.primaryContainer),
                )
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ArtistLine(
                        if (single != null) single.artists else "${release.artists} · ${songs.size} songs",
                        explicit = single?.explicit == true,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (single == null) {
                    Icon(Lucide.Dropdown, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.rotate(if (open) 180f else 0f))
                }
                AddButton(name, canAdd) {
                    onAdd(Adding(songs, name, if (single != null) "$name · ${single.artists}" else "$name · ${songs.size} songs"))
                }
            }
        }
        if (open && single == null) {
            songs.forEach { song ->
                key(song.uri) {
                    SwipeAway(onFarEnough, onAway = { onAway(listOf(song), song.name) }) {
                        Row(
                            Modifier.fillMaxWidth().awayAction { onAway(listOf(song), song.name) }.padding(start = 64.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(song.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                ArtistLine(song.artists, song.explicit == true, MaterialTheme.typography.bodySmall)
                            }
                            AddButton(song.name, canAdd) { onAdd(Adding(listOf(song), song.name, "${song.name} · ${song.artists}")) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** The add button of a song or release. */
@Composable
private fun AddButton(name: String, enabled: Boolean, onAdd: () -> Unit) {
    IconButton(onClick = onAdd, enabled = enabled) {
        Icon(
            Lucide.Plus,
            contentDescription = "Add $name to playlists",
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.graphicsLayer { alpha = if (enabled) 1f else 0.55f },
        )
    }
}

/** Shown until Spotify lets VibeCheck see who you follow. */
@Composable
private fun AskToSeeFollowed(onAllow: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("See what your artists released", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Text(
            "Spotify needs your OK before VibeCheck can see which artists you follow, and follow artists for you when you ask it to. A Spotify page opens, and you tap Agree there. " +
                "You stay logged in, and your History, Stats and settings stay as they are.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        BigButton("Continue in Spotify", onClick = onAllow)
    }
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 32.dp),
    )
}

/**
 * What the check is doing, or how far it got. Spotify only answers so many questions a day, so
 * with many artists it says how many have had their turn: a release can still be on its way.
 */
@Composable
private fun Status(state: NewMusicState, progress: String?, problem: String?) {
    val text = progress ?: problem ?: checkedSoFar(state) ?: return
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(start = Side, top = 20.dp, end = Side),
    )
}
