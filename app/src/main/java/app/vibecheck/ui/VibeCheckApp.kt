@file:OptIn(ExperimentalMaterial3Api::class)

package app.vibecheck.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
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
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vibecheck.HistoryNotice
import app.vibecheck.MainViewModel
import app.vibecheck.data.DebugLog
import app.vibecheck.data.SongHistory
import app.vibecheck.newmusic.NewMusic
import app.vibecheck.session.NEW_MUSIC
import app.vibecheck.session.PLAY_TO_END
import app.vibecheck.session.Session
import app.vibecheck.session.SessionConfig
import app.vibecheck.session.SessionUi
import app.vibecheck.session.TidyQueue
import app.vibecheck.spotify.SpotifyAuth
import app.vibecheck.update.Updater
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private val CLIENT_ID_PATTERN = Regex("^[0-9a-fA-F]{32}$")

/** The pages in the listening page's menu, in the order they're listed. */
internal enum class Page(val label: String) {
    HOME("Home"),
    NEW_MUSIC("New music"),
    HISTORY("History"),
    STATS("Stats"),
    SETTINGS("Settings");

    val icon: ImageVector
        @Composable get() = when (this) {
            HOME -> Lucide.Home
            NEW_MUSIC -> Lucide.NewMusic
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
    // The page that's open when the song isn't: Home, New music, Stats or Settings. History slides up over any of them.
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
        if (session.running && !wasRunning) {
            showSong()
            // Its songs came from New music, so that's the page to come back to.
            if (session.playlist?.id == NEW_MUSIC.id) page = Page.NEW_MUSIC
        }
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
            if (showHistory) {
                vm.historyPage.historyNotice = HistoryNotice(it)
            } else if (session.summary == null) {
                snackbar.showSnackbar(it)
            }
        }
    }

    LaunchedEffect(vm.newMusic.notice) {
        vm.newMusic.notice?.let { note ->
            // Longer than usual, so there's time to read it and to tap Undo.
            val answer = snackbar.showSnackbar(note.text, actionLabel = note.undo?.let { "Undo" }, duration = SnackbarDuration.Long)
            // Cleared first: Undo may have a note of its own.
            if (vm.newMusic.notice === note) vm.newMusic.notice = null
            if (answer == SnackbarResult.ActionPerformed) note.undo?.invoke()
        }
    }

    val ready = vm.clientId != null && vm.loggedIn
    // Nothing on Home says that Listen can be held, so it's said once. Holding Listen takes it away.
    val showHoldTip = ready && !session.running && page == Page.HOME && !showHistory &&
        vm.defaultPlaylist != null && !vm.holdListenTipDone && session.summary == null
    LaunchedEffect(showHoldTip) {
        if (showHoldTip) {
            snackbar.showSnackbar("Hold Listen to choose what it plays.", actionLabel = "Got it", duration = SnackbarDuration.Long)
            vm.finishHoldListenTip()
        }
    }
    Scaffold(
        snackbarHost = { NoteHost(snackbar) },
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
    if (ready && vm.missing.open) MissingSheet(vm, listening = session.running, onDismiss = { vm.missing.open = false })
    if (ready) AskToFollow(vm)
    // One page at a time: with History or the missing songs open, it waits until they're closed.
    session.summary?.let { summary ->
        if (ready && !session.running && !showHistory && !vm.missing.open) {
            SummarySheet(
                summary,
                onOpenHistory = {
                    vm.closeSummary()
                    showHistory = true
                },
                onDismiss = vm::closeSummary,
            )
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
    var confirmStartOver by remember { mutableStateOf(false) }
    // Whether the list of playlists to listen to is open.
    var choosing by rememberSaveable { mutableStateOf(false) }

    // Ask for notification permission (Android 13+) so the Keep / Pause / Skip buttons show up.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        waitingToStart?.let { vm.startSession(context, it) }
        waitingToStart = null
    }
    fun start(config: SessionConfig) {
        val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            waitingToStart = config
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            vm.startSession(context, config)
        }
    }
    fun listen() {
        vm.listenConfig()
            .onSuccess(::start)
            .onFailure { problem ->
                vm.message = problem.message
                if (!vm.loading) onOpenPage(Page.SETTINGS)
            }
    }

    LaunchedEffect(Unit) {
        // The list saved on the phone shows at once. Once a day it's refreshed in the background.
        if (vm.playlists.isEmpty()) vm.loadPlaylists() else vm.refreshPlaylistsIfOlderThan(24 * 60 * 60 * 1000L)
        vm.newMusic.open(context)
    }
    // The widget's Listen button: start the default playlist as soon as playlists have loaded,
    // or show why it can't start (the same as tapping Listen here).
    LaunchedEffect(vm.listenRequested, vm.loading, vm.playlists) {
        if (vm.listenRequested && !vm.loading && (vm.defaultPlaylist != null || vm.playlists.isNotEmpty() || vm.message != null)) {
            vm.listenRequested = false
            if (!Session.ui.value.running) listen()
        }
    }
    // Look for an update each time the app is opened or brought back to the front.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        vm.updates.checkForUpdate()
        vm.missing.check()
    }

    val listening = session.running
    // How many songs the playlist holds and how many of them Listen will leave out. Counted again
    // whenever a session ends or the playlist changes.
    LaunchedEffect(listening, vm.defaultPlaylistId) {
        if (!listening) {
            vm.refreshHeardCount()
            vm.refreshSongCount()
            vm.refreshLastHeard()
            // The last songs of a session may still be on their way to where they're kept.
            TidyQueue.waitUntilDone(10_000)
            vm.newMusic.refreshSongs()
        }
    }
    // A keep, skip or Undo during the session, or a change made in History.
    val historyChanges by SongHistory.sessionChanges.collectAsStateWithLifecycle()
    LaunchedEffect(historyChanges, page) {
        // History hears of a song a moment before the rest is noted.
        delay(500)
        vm.newMusic.refreshSongs()
    }
    if (page == Page.SETTINGS) {
        SettingsScreen(vm, listening, onBack = onBack, onShowHistory = { onOpenPage(Page.HISTORY) })
        return
    }
    if (page == Page.NEW_MUSIC) {
        NewMusicScreen(vm, listening, onBack = onBack, onOpenSong = onOpenSong, onStart = ::start)
        return
    }
    if (page == Page.STATS) {
        StatsScreen(vm, onBack = onBack)
        return
    }
    BackHandler(enabled = listening, onBack = onOpenSong)

    val accent = LocalAccent.current
    // The logo and pills sit in the middle of the screen, and scroll if the update bar pushes them down.
    BoxWithConstraints(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(16.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                IconButton(onClick = { onOpenPage(Page.HISTORY) }) { Icon(Lucide.History, contentDescription = "History") }
            }
            vm.updates.update?.let { info -> UpdateBar(info, vm, listening) }
            if (vm.missing.songs.isNotEmpty()) MissingCard(vm.missing.songs) { vm.missing.open = true }
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AppTitle(height = 76.dp)
            Spacer(Modifier.height(44.dp))
            // A Surface that's a button only knows taps, so this one listens for a tap and a hold itself.
            Surface(
                shape = RoundedCornerShape(38.dp),
                color = Color.Transparent,
                contentColor = accent.onGradient,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(76.dp)
                    .background(accent.gradient, RoundedCornerShape(38.dp))
                    .clip(RoundedCornerShape(38.dp))
                    .combinedClickable(
                        role = Role.Button,
                        onLongClickLabel = "Choose a playlist",
                        onLongClick = {
                            vm.finishHoldListenTip()
                            choosing = true
                        },
                        onClick = { if (listening) onOpenSong() else listen() },
                    ),
            ) {
                ListenLabel(listening, handsOn = vm.handsOn, voice = voiceIsOn(vm))
            }
            Spacer(Modifier.height(12.dp))
            val newMusic by NewMusic.state.collectAsStateWithLifecycle()
            HomePill("New music", Lucide.NewMusic, Modifier.fillMaxWidth(), count = vm.newMusic.toHear(vm.newMusic.shown(newMusic)).size) {
                onOpenPage(Page.NEW_MUSIC)
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HomePill("Stats", Lucide.Stats, Modifier.weight(1f)) { onOpenPage(Page.STATS) }
                HomePill("Settings", Lucide.Settings, Modifier.weight(1f)) { onOpenPage(Page.SETTINGS) }
            }
        }
        Spacer(Modifier.height(48.dp))
    }
    }

    if (choosing) {
        ListenToSheet(
            vm,
            listening,
            onOpenSettings = {
                choosing = false
                onOpenPage(Page.SETTINGS)
            },
            onStartOver = { confirmStartOver = true },
            onDismiss = { choosing = false },
        )
    }
    if (confirmStartOver) {
        AlertDialog(
            onDismissRequest = { confirmStartOver = false },
            title = { Text("Start over?") },
            text = {
                Text(
                    "Listen will play every song in ${vm.defaultPlaylistName ?: "this playlist"} again, including the " +
                        (if (vm.heardCount == 1) "one" else "%,d".format(vm.heardCount)) +
                        " you've already kept or skipped. History, Stats and Spotify stay as they are."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmStartOver = false
                    vm.forgetHeardSongs()
                }) { Text("Start over") }
            },
            dismissButton = { TextButton(onClick = { confirmStartOver = false }) { Text("Cancel") } },
        )
    }
}

/**
 * What the Listen button says, with a hand or a microphone at its end while hands-on mode or voice
 * commands are on. "Listen" stays in the middle of the button; "Now playing" is too wide for that,
 * so it sits in the middle of what the icons leave.
 */
@Composable
private fun ListenLabel(listening: Boolean, handsOn: Boolean, voice: Boolean) {
    val icons = listOf(handsOn, voice).count { it }
    val iconsWidth = if (icons == 0) 0.dp else 24.dp * icons + 12.dp * (icons - 1)
    Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!listening) Spacer(Modifier.width(iconsWidth))
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Icon(Lucide.Play, contentDescription = null, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Text(
                if (listening) "Now playing" else "Listen",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
        Row(Modifier.width(iconsWidth), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (handsOn) Icon(Lucide.HandsOn, contentDescription = "Hands-on mode is on", modifier = Modifier.size(24.dp))
            if (voice) Icon(Lucide.Mic, contentDescription = "Voice commands are on", modifier = Modifier.size(24.dp))
        }
    }
}

/** An outlined pill under Listen on the home screen. [count], unless it's 0, is how many songs wait behind it. */
@Composable
private fun HomePill(label: String, icon: ImageVector, modifier: Modifier, count: Int = 0, onClick: () -> Unit) {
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
            if (count > 0) {
                Spacer(Modifier.width(10.dp))
                Text(
                    "%,d".format(count),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.onPrimary,
                    modifier = Modifier
                        .background(colors.primary, CircleShape)
                        .padding(horizontal = 9.dp, vertical = 2.dp)
                        .semantics { contentDescription = if (count == 1) "1 song" else "$count songs" },
                )
            }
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

/** Hands-on mode, how long each song plays, where it starts, what the + buttons add, and when the screen stays on. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ListenControls(vm: MainViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SwitchRow(
            "Hands-on mode",
            "Songs play until you keep or skip them. One that plays to the end stays in the playlist.",
            vm.handsOn,
            vm::updateHandsOn,
        )
        // Without a countdown there's nothing to set for it.
        if (!vm.handsOn) {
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
            // Too many for one line on most phones, so they carry on below.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0, 30, 40, 45, 50, 60, PLAY_TO_END).forEach { seconds ->
                    ChoiceChip(
                        selected = vm.longExtraSeconds == seconds,
                        label = when (seconds) {
                            0 -> "Off"
                            PLAY_TO_END -> "To end"
                            else -> "${seconds}s"
                        },
                        onClick = { vm.updateLongExtraSeconds(seconds) },
                    )
                }
            }
        }
        Text("Start each song at", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "Beginning", 25 to "25%", 50 to "Middle").forEach { (percent, label) ->
                ChoiceChip(selected = vm.startPercent == percent, label = label, onClick = { vm.updateStartPercent(percent) })
            }
        }
        Text("Keep screen on", style = MaterialTheme.typography.titleMedium)
        // Scrolls sideways if large text makes the three wider than the phone.
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KeepScreenOn.entries.forEach { choice ->
                ChoiceChip(selected = vm.keepScreenOn == choice, label = choice.label, onClick = { vm.updateKeepScreenOn(choice) })
            }
        }
        Text(
            "While a song plays on the listening page.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
