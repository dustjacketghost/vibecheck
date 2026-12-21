@file:OptIn(ExperimentalMaterial3Api::class)

package app.vibecheck.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.compose.ui.graphics.vector.ImageVector
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import app.vibecheck.R
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.Switch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vibecheck.HistoryNotice
import app.vibecheck.MainViewModel
import app.vibecheck.data.DebugLog
import app.vibecheck.session.Command
import app.vibecheck.session.Session
import app.vibecheck.session.SessionConfig
import app.vibecheck.session.SessionUi
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.SpotifyAuth
import app.vibecheck.update.UpdateInfo
import app.vibecheck.update.Updater
import kotlin.math.roundToInt

private val CLIENT_ID_PATTERN = Regex("^[0-9a-fA-F]{32}$")

/** The pages in the listening page's menu, in the order they're listed. */
internal enum class Page(val label: String) {
    HOME("Home"),
    HISTORY("History"),
    STATS("Stats"),
    SETTINGS("Settings");

    val icon: ImageVector
        @Composable get() = when (this) {
            HOME -> Lucide.Home
            HISTORY -> Lucide.History
            STATS -> Lucide.Stats
            SETTINGS -> Lucide.Settings
        }
}

@Composable
fun VibeCheckApp(vm: MainViewModel) {
    val session by Session.ui.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    // Kept here so History stays open if the session ends while it's showing.
    var showHistory by rememberSaveable { mutableStateOf(false) }
    // The page that's open when the song isn't: Home, Stats or Settings. History slides up over any of them.
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    // True while looking at another page during a session. The song then sits in the bar at the bottom.
    var awayFromSong by rememberSaveable { mutableStateOf(false) }
    // Whether Stats or Settings was opened from the listening page's menu, so Back returns to the song.
    var openedFromSong by rememberSaveable { mutableStateOf(false) }
    var wasRunning by rememberSaveable { mutableStateOf(false) }

    fun showSong() {
        awayFromSong = false
        page = Page.HOME
    }
    LaunchedEffect(session.running) {
        // A new session opens on its song. When one ends, the page that's open stays open.
        if (session.running && !wasRunning) showSong()
        if (!session.running) awayFromSong = false
        wasRunning = session.running
    }

    LaunchedEffect(vm.message) {
        vm.message?.let {
            vm.message = null
            snackbar.showSnackbar(it)
        }
    }
    LaunchedEffect(session.finishedMessage) {
        session.finishedMessage?.let {
            Session.update { s -> s.copy(finishedMessage = null) }
            // History covers the bottom of the screen, so it shows the message itself when it's open.
            if (showHistory) vm.historyNotice = HistoryNotice(it) else snackbar.showSnackbar(it)
        }
    }

    val ready = vm.clientId != null && vm.loggedIn
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (ready && session.running && awayFromSong) NowPlayingBar(session, vm, onOpenSong = ::showSong)
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                vm.clientId == null -> SetupScreen(vm)
                !vm.loggedIn -> LoginScreen(vm)
                session.running && !awayFromSong -> SessionScreen(session, vm, onOpenPage = { picked ->
                    if (picked == Page.HISTORY) {
                        showHistory = true
                    } else {
                        page = picked
                        openedFromSong = true
                        awayFromSong = true
                    }
                })
                else -> HomeScreen(
                    vm,
                    session,
                    page,
                    onOpenPage = { picked ->
                        if (picked == Page.HISTORY) {
                            showHistory = true
                        } else {
                            page = picked
                            openedFromSong = false
                        }
                    },
                    onBack = { if (session.running && openedFromSong) showSong() else page = Page.HOME },
                    onOpenSong = ::showSong,
                )
            }
        }
    }
    if (showHistory) HistorySheet(vm, session, onOpenSong = ::showSong, onDismiss = { showHistory = false })
}

// ---------- First run: connect a Spotify developer app ----------

@Composable
private fun SetupScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var input by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        AppTitle()
        Text(
            "First, connect VibeCheck to a Spotify developer app of your own. " +
                "It's free, takes about 5 minutes, and you only do it once.",
            style = MaterialTheme.typography.bodyLarge,
        )
        Step(1, "Open the Spotify dashboard and log in with your Spotify account.")
        OutlinedButton(onClick = {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://developer.spotify.com/dashboard")))
        }) { Text("Open the Spotify dashboard") }
        Step(2, "Tap Create app. Any name and description are fine.")
        Step(3, "Under Redirect URIs, add exactly this:")
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(SpotifyAuth.REDIRECT_URI, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                TextButton(onClick = { clipboard.setText(AnnotatedString(SpotifyAuth.REDIRECT_URI)) }) { Text("Copy") }
            }
        }
        Step(4, "Tick Web API, agree to the terms, and save.")
        Step(5, "Copy the Client ID from your app's page and paste it here.")
        OutlinedTextField(
            value = input,
            onValueChange = { input = it; error = null },
            label = { Text("Client ID") },
            singleLine = true,
            isError = error != null,
            supportingText = { error?.let { Text(it) } },
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = {
                val id = input.trim()
                if (CLIENT_ID_PATTERN.matches(id)) {
                    vm.saveClientId(id)
                } else {
                    error = "A Client ID is 32 letters and numbers. Copy it from your app's page in the dashboard."
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Save") }
    }
}

@Composable
private fun Step(number: Int, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Text("$number.", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(24.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

// ---------- Log in ----------

@Composable
private fun LoginScreen(vm: MainViewModel) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AppTitle()
        Text(
            "Log in with the Spotify account you listen on. Spotify Premium is needed so VibeCheck can skip songs for you.",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        Button(onClick = { SpotifyAuth.startLogin(context) }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
            Text("Connect Spotify", style = MaterialTheme.typography.titleMedium)
        }
        TextButton(onClick = vm::changeClientId) { Text("Use a different Client ID") }
    }
}

// ---------- Home, and the pages opened from it ----------

/**
 * Home, or Stats or Settings when [page] says so. During a session these can be opened from the
 * listening page's menu, and Home's big button goes back to the song instead of starting one.
 */
@Composable
private fun HomeScreen(
    vm: MainViewModel,
    session: SessionUi,
    page: Page,
    onOpenPage: (Page) -> Unit,
    onBack: () -> Unit,
    onOpenSong: () -> Unit,
) {
    val context = LocalContext.current
    var waitingToStart by remember { mutableStateOf<SessionConfig?>(null) }

    // Ask for notification permission (Android 13+) so the Keep / Pause / Skip buttons show up.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        waitingToStart?.let { vm.startSession(context, it) }
        waitingToStart = null
    }
    fun listen() {
        vm.listenConfig()
            .onSuccess { config ->
                val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                if (needsPermission) {
                    waitingToStart = config
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    vm.startSession(context, config)
                }
            }
            .onFailure { problem ->
                vm.message = problem.message
                if (!vm.loading) onOpenPage(Page.SETTINGS)
            }
    }

    LaunchedEffect(Unit) {
        if (vm.playlists.isEmpty()) vm.loadPlaylists()
    }
    // The widget's Listen button: start the default playlist as soon as playlists have loaded,
    // or show why it can't start (the same as tapping Listen here).
    LaunchedEffect(vm.listenRequested, vm.loading, vm.playlists) {
        if (vm.listenRequested && !vm.loading && (vm.playlists.isNotEmpty() || vm.message != null)) {
            vm.listenRequested = false
            if (!Session.ui.value.running) listen()
        }
    }
    // Look for an update each time the app is opened or brought back to the front.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.checkForUpdate() }

    val listening = session.running
    if (page == Page.SETTINGS) {
        SettingsScreen(vm, listening, onBack = onBack, onShowHistory = { onOpenPage(Page.HISTORY) })
        return
    }
    if (page == Page.STATS) {
        StatsScreen(vm, onBack = onBack)
        return
    }
    BackHandler(enabled = listening, onBack = onOpenSong)

    val colors = MaterialTheme.colorScheme
    val accent = LocalAccent.current
    // The logo and pills sit in the middle of the screen, and scroll if an update card pushes them down.
    BoxWithConstraints(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(16.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                IconButton(onClick = { onOpenPage(Page.HISTORY) }) { Icon(Lucide.History, contentDescription = "History") }
            }
            vm.update?.let { info -> UpdateCard(info, vm, listening) }
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AppTitle(height = 76.dp)
            Spacer(Modifier.height(44.dp))
            Surface(
                onClick = { if (listening) onOpenSong() else listen() },
                shape = RoundedCornerShape(38.dp),
                color = Color.Transparent,
                contentColor = accent.onGradient,
                modifier = Modifier.fillMaxWidth().height(76.dp).background(accent.gradient, RoundedCornerShape(38.dp)),
            ) {
                Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    Icon(Lucide.Play, contentDescription = null, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(
                        if (listening) "Now playing" else "Listen",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            val playlist = vm.defaultPlaylist
            Text(
                when {
                    listening -> session.playlist?.name.orEmpty() +
                        if (session.position > 0 && session.total > 0) " · ${session.position} of ${session.total}" else ""
                    playlist != null -> "${playlist.name} · ${playlist.trackCount} songs"
                    vm.defaultPlaylistName != null -> vm.defaultPlaylistName!!
                    else -> "Pick a playlist in Settings"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 10.dp),
            )
            // Whether Listen will tidy the playlist, so it's clear before starting. Tap to change it.
            val cleanUpStatus = when {
                // The session goes by the settings it started with, so the ones for next time could mislead here.
                listening || playlist == null -> null
                !vm.cleanUp -> "Clean-up off"
                !vm.canEdit(playlist) -> "Clean-up off for this playlist (it isn't yours)"
                else -> vm.keepers?.let { "Clean-up on · kept songs go to ${it.name}" } ?: "Clean-up on · pick where kept songs go"
            }
            if (cleanUpStatus != null) {
                Text(
                    cleanUpStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (vm.cleanUp) colors.primary else colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onOpenPage(Page.SETTINGS) }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HomePill("Stats", Lucide.Stats, Modifier.weight(1f)) { onOpenPage(Page.STATS) }
                HomePill("Settings", Lucide.Settings, Modifier.weight(1f)) { onOpenPage(Page.SETTINGS) }
            }
        }
        Spacer(Modifier.height(48.dp))
    }
    }
}

/** An outlined pill under Listen on the home screen. */
@Composable
private fun HomePill(label: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(32.dp),
        color = colors.surfaceContainerHigh,
        border = BorderStroke(1.5.dp, colors.outlineVariant),
        modifier = modifier.height(64.dp),
    ) {
        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text(label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/** How long each song plays and where it starts, plus the labels switch. The listening page's quick settings. */
@Composable
internal fun ListenSettings(vm: MainViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ListenControls(vm)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Show button labels", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Switch(checked = vm.showButtonLabels, onCheckedChange = vm::updateShowButtonLabels)
        }
    }
}

/** How long each song plays, where it starts, and what the + button adds. */
@Composable
internal fun ListenControls(vm: MainViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Listen for ${vm.listenSeconds} seconds, then skip", style = MaterialTheme.typography.titleMedium)
        Slider(
            value = vm.listenSeconds.toFloat(),
            onValueChange = { vm.updateListenSeconds((it / 5f).roundToInt() * 5) },
            valueRange = 5f..60f,
            steps = 10,
        )
        Text("The short add-time button adds", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(5, 10, 15, 20, 25).forEach { seconds ->
                ChoiceChip(selected = vm.extraSeconds == seconds, label = "${seconds}s", onClick = { vm.updateExtraSeconds(seconds) })
            }
        }
        Text("The long add-time button adds", style = MaterialTheme.typography.titleMedium)
        // Six chips can be wider than a small phone, so this row scrolls sideways if it has to.
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0, 30, 40, 45, 50, 60).forEach { seconds ->
                ChoiceChip(
                    selected = vm.longExtraSeconds == seconds,
                    label = if (seconds == 0) "Off" else "${seconds}s",
                    onClick = { vm.updateLongExtraSeconds(seconds) },
                )
            }
        }
        Text("Start each song at", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "Beginning", 25 to "25%", 50 to "Middle").forEach { (percent, label) ->
                ChoiceChip(selected = vm.startPercent == percent, label = label, onClick = { vm.updateStartPercent(percent) })
            }
        }
    }
}

/** A choice in a row of options. The picked one fills with the accent's fade. */
@Composable
internal fun ChoiceChip(selected: Boolean, label: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val accent = LocalAccent.current
    val shape = RoundedCornerShape(8.dp)
    val isSelected = selected
    Surface(
        onClick = onClick,
        shape = shape,
        color = Color.Transparent,
        border = if (selected) null else BorderStroke(1.dp, colors.outline),
        modifier = Modifier
            .then(if (selected) Modifier.background(accent.gradient, shape) else Modifier)
            .semantics { this.selected = isSelected },
    ) {
        Box(Modifier.height(32.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) accent.onGradient else colors.onSurfaceVariant,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
    }
}

/** A row of color swatches. The whole app switches color as soon as one is tapped. */
@Composable
internal fun ColorPicker(vm: MainViewModel) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Lucide.Colors, contentDescription = null, modifier = Modifier.size(20.dp))
        Text("Colors", style = MaterialTheme.typography.titleMedium)
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Accent.entries.forEach { accent ->
            val selected = vm.accent == accent
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.clickable { vm.updateAccent(accent) },
            ) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(listOf(accent.primary, accent.secondary)))
                        .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) Icon(Lucide.Check, contentDescription = "Selected", tint = accent.onPrimary, modifier = Modifier.size(20.dp))
                }
                Text(
                    accent.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun UpdateCard(info: UpdateInfo, vm: MainViewModel, listening: Boolean) {
    val context = LocalContext.current
    var askForPermission by remember { mutableStateOf(false) }
    val progress = vm.updateProgress
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Update available", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(info.title, style = MaterialTheme.typography.bodyMedium)
            if (info.notes.isNotBlank()) {
                Text(
                    info.notes,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (progress != null) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                Text("Downloading… ${(progress * 100).roundToInt()}%", style = MaterialTheme.typography.bodySmall)
            } else if (listening) {
                // Installing restarts VibeCheck, which would cut the session off.
                Text("Stop listening first, then update here.", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
            } else {
                Button(onClick = {
                    if (context.packageManager.canRequestPackageInstalls()) vm.installUpdate(context) else askForPermission = true
                }) { Text("Update") }
            }
        }
    }
    if (askForPermission) {
        AlertDialog(
            onDismissRequest = { askForPermission = false },
            title = { Text("Allow VibeCheck to install updates") },
            text = {
                Text(
                    "Android needs your OK once before VibeCheck can install its own updates. " +
                        "Turn on \"Allow from this source\" on the next screen, then come back and tap Update again."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    askForPermission = false
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    )
                }) { Text("Open settings") }
            },
            dismissButton = { TextButton(onClick = { askForPermission = false }) { Text("Not now") } },
        )
    }
}

@Composable
internal fun AddToDialog(ui: SessionUi, vm: MainViewModel, onDismiss: () -> Unit) {
    val options = vm.editablePlaylists.filter { it.id != ui.playlist?.id }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Add to a playlist") },
        text = {
            when {
                vm.loading -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                options.isEmpty() -> Text("You don't have any other playlists you can add to yet.")
                else -> LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(options, key = { it.id }) { playlist ->
                        val added = playlist.name in ui.addedTo
                        ListItem(
                            headlineContent = { Text(playlist.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingContent = { if (added) Icon(Lucide.Check, contentDescription = "Added") },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable(enabled = !added) {
                                Session.send(Command.AddTo(playlist))
                                onDismiss()
                            },
                        )
                    }
                }
            }
        },
    )
}

/**
 * The brand logo. [compact] shows the headphones monogram beside the name, for tight top bars;
 * otherwise the full logo with "Discover your sound", [height] tall.
 */
@Composable
internal fun AppTitle(height: Dp = 64.dp, compact: Boolean = false, showName: Boolean = true) {
    if (compact) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Image(
                painterResource(R.drawable.brand_monogram),
                contentDescription = if (showName) null else "VibeCheck",
                modifier = Modifier.height(32.dp),
            )
            if (showName) Text(
                "VibeCheck",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
    } else {
        Image(
            painterResource(R.drawable.brand_logo_lockup),
            contentDescription = "VibeCheck. Discover your sound.",
            modifier = Modifier.height(height),
        )
    }
}

/** Opens the share sheet with the debug log attached as a .txt file. */
internal fun shareDebugLog(context: android.content.Context) {
    val file = DebugLog.exportFile(context)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, "VibeCheck debug log (${Updater.currentVersion})")
        .putExtra(Intent.EXTRA_STREAM, uri)
        // Lets the app picked in the share sheet read the file.
        .apply { clipData = android.content.ClipData.newRawUri("", uri) }
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Share debug log"))
}
