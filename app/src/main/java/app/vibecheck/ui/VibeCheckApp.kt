@file:OptIn(ExperimentalMaterial3Api::class)

package app.vibecheck.ui

import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import android.Manifest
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

@Composable
fun VibeCheckApp(vm: MainViewModel) {
    val session by Session.ui.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(vm.message) {
        vm.message?.let {
            vm.message = null
            snackbar.showSnackbar(it)
        }
    }
    LaunchedEffect(session.finishedMessage) {
        session.finishedMessage?.let {
            Session.update { s -> s.copy(finishedMessage = null) }
            snackbar.showSnackbar(it)
        }
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                vm.clientId == null -> SetupScreen(vm)
                !vm.loggedIn -> LoginScreen(vm)
                session.running -> SessionScreen(session, vm)
                else -> HomeScreen(vm)
            }
        }
    }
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

// ---------- Pick a playlist ----------

@Composable
private fun HomeScreen(vm: MainViewModel) {
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var waitingToStart by remember { mutableStateOf<SessionConfig?>(null) }
    var setupFor by remember { mutableStateOf<Playlist?>(null) }
    var showHistory by remember { mutableStateOf(false) }
    if (showHistory) HistorySheet(vm, onDismiss = { showHistory = false })

    // Ask for notification permission (Android 13+) so the Keep / Like / Skip buttons show up.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        waitingToStart?.let { vm.startSession(context, it) }
        waitingToStart = null
    }
    fun begin(config: SessionConfig) {
        setupFor = null
        val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            waitingToStart = config
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            vm.startSession(context, config)
        }
    }

    setupFor?.let { playlist ->
        SessionSetupSheet(playlist, vm, onStart = { begin(it) }, onDismiss = { setupFor = null })
    }

    LaunchedEffect(Unit) {
        if (vm.playlists.isEmpty()) vm.loadPlaylists()
    }
    // Look for an update each time the app is opened or brought back to the front.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.checkForUpdate() }
    val shown = vm.playlists.filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    IconButton(onClick = { showHistory = true }) { Icon(Lucide.History, contentDescription = "History") }
                    IconButton(onClick = vm::loadPlaylists) { Icon(Lucide.Reload, contentDescription = "Reload playlists") }
                    IconButton(onClick = vm::logOut) { Icon(Lucide.LogOut, contentDescription = "Log out") }
                }
                AppTitle(height = 64.dp)
            }
        }
        vm.update?.let { info -> item { UpdateCard(info, vm) } }
        item { SettingsCard(vm) }
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search your playlists") },
                leadingIcon = { Icon(Lucide.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (vm.loading && vm.playlists.isEmpty()) {
            item {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
        }
        items(shown, key = { it.id }) { playlist ->
            PlaylistRow(playlist) { setupFor = playlist }
        }
        if (!vm.loading && vm.playlists.isEmpty()) {
            item {
                Text(
                    "No playlists yet. Make one in Spotify, then tap reload.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** How long each song plays and where it starts. Shown on the home screen and the listening page. */
@Composable
internal fun ListenSettings(vm: MainViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Listen for ${vm.listenSeconds} seconds, then skip", style = MaterialTheme.typography.titleMedium)
        Slider(
            value = vm.listenSeconds.toFloat(),
            onValueChange = { vm.updateListenSeconds((it / 5f).roundToInt() * 5) },
            valueRange = 5f..60f,
            steps = 10,
        )
        Text("The + button adds", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(5, 10, 15, 20, 25).forEach { seconds ->
                ChoiceChip(selected = vm.extraSeconds == seconds, label = "${seconds}s", onClick = { vm.updateExtraSeconds(seconds) })
            }
        }
        Text("Start each song at", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "Beginning", 25 to "25%", 50 to "Middle").forEach { (percent, label) ->
                ChoiceChip(selected = vm.startPercent == percent, label = label, onClick = { vm.updateStartPercent(percent) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Show button labels", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Switch(checked = vm.showButtonLabels, onCheckedChange = vm::updateShowButtonLabels)
        }
    }
}

/** A choice in a row of options. The picked one fills with the accent's fade. */
@Composable
private fun ChoiceChip(selected: Boolean, label: String, onClick: () -> Unit) {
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
private fun ColorPicker(vm: MainViewModel) {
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
private fun SettingsCard(vm: MainViewModel) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ListenSettings(vm)
            ColorPicker(vm)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Version ${Updater.currentVersion}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { vm.checkForUpdate(force = true) }, enabled = !vm.checkingForUpdate) {
                    Icon(Lucide.Update, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (vm.checkingForUpdate) "Checking…" else "Check for updates")
                }
            }
            val context = LocalContext.current
            TextButton(onClick = { shareDebugLog(context) }) {
                Icon(Lucide.Debug, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Share debug log")
            }
        }
    }
}

@Composable
private fun UpdateCard(info: UpdateInfo, vm: MainViewModel) {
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
private fun PlaylistRow(playlist: Playlist, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(playlist.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val owner = if (playlist.ownerName.isNotBlank()) " · ${playlist.ownerName}" else ""
                Text(
                    "${playlist.trackCount} songs$owner",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val accent = LocalAccent.current
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(accent.gradient),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Lucide.Play, contentDescription = "Start", tint = accent.onGradient, modifier = Modifier.size(18.dp))
            }
        }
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
internal fun AppTitle(height: Dp = 64.dp, compact: Boolean = false) {
    if (compact) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Image(
                painterResource(R.drawable.brand_monogram),
                contentDescription = null,
                modifier = Modifier.height(32.dp),
            )
            Text(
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
private fun shareDebugLog(context: android.content.Context) {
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
