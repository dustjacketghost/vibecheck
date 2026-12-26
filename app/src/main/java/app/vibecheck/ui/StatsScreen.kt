@file:OptIn(ExperimentalMaterial3Api::class)

package app.vibecheck.ui

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vibecheck.MainViewModel
import app.vibecheck.data.ChartPoint
import app.vibecheck.data.KeepCount
import app.vibecheck.data.StatsPeriod
import app.vibecheck.data.StatsReport
import java.text.NumberFormat
import kotlin.math.roundToInt

/** The tabs of the Stats page. */
internal enum class StatsTab(val label: String) {
    OVERVIEW("Overview"), MUSIC("Music"), HABITS("Habits"), PLAYLISTS("Playlists"), STORY("Story");

    companion object {
        fun fromName(name: String?) = entries.firstOrNull { it.name == name } ?: OVERVIEW
    }
}

/** Every stat that can be shown or hidden, the tab it sits on, and what it means. */
internal enum class StatKey(val tab: StatsTab, val label: String, val detail: String) {
    TIME_LISTENED(StatsTab.OVERVIEW, "Time listened", "Per day, week and month. Pauses aren't counted."),
    SONGS_SESSIONS(StatsTab.OVERVIEW, "Songs heard and sessions", "How many songs and sessions, and the longest one."),
    STREAK(StatsTab.OVERVIEW, "Listening streak", "Days in a row you used VibeCheck."),
    KEEP_RATE(StatsTab.OVERVIEW, "Keep rate", "Share of songs you keep, and how it changes."),
    TOP_ARTISTS(StatsTab.MUSIC, "Top kept and most skipped artists", "With each artist's keep rate."),
    GENRES(StatsTab.MUSIC, "Genres", "From MusicBrainz, a free music database. Lesser-known artists may have none."),
    DECADES(StatsTab.MUSIC, "Decades", "When the songs you keep came out."),
    SONG_LENGTH(StatsTab.MUSIC, "Song length", "Do you keep longer or shorter songs?"),
    WHEN_YOU_LISTEN(StatsTab.HABITS, "When you listen", "Day of the week and time of day."),
    DECIDE_SPEED(StatsTab.HABITS, "How fast you decide", "Seconds before a keep, and before a skip."),
    HOW_SONGS_END(StatsTab.HABITS, "How songs end", "Kept, the timer ran out, or you tapped Skip."),
    BUTTONS(StatsTab.HABITS, "Undo, Pause and Add time", "How often you use each."),
    PROGRESS(StatsTab.PLAYLISTS, "Progress through a playlist", "Songs left and time to finish at your pace."),
    PLAYLIST_KEEP_RATE(StatsTab.PLAYLISTS, "Keep rate per playlist", "Which playlists give you the most keepers."),
    WAITED(StatsTab.PLAYLISTS, "How long songs waited", "Days between a song being added and you hearing it."),
}

/** Opened from the Stats pill on the home screen. */
@Composable
internal fun StatsScreen(vm: MainViewModel, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    var choosing by remember { mutableStateOf(false) }
    val tab = StatsTab.fromName(vm.stats.statsTab)
    LaunchedEffect(Unit) { vm.stats.loadStats() }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Lucide.Back, contentDescription = "Back") }
            Text("Stats", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            IconButton(onClick = { choosing = true }) { Icon(Lucide.ChooseStats, contentDescription = "Choose which stats show") }
        }
        StatsTabBar(tab) { vm.stats.updateStatsTab(it.name) }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatsPeriod.entries.forEach { p ->
                ChoiceChip(selected = vm.stats.statsPeriod == p, label = p.label, onClick = { vm.stats.updateStatsPeriod(p) })
            }
        }
        val report = vm.stats.statsReport
        val shown = StatKey.entries.filter { it.name !in vm.stats.hiddenStats }.toSet()
        when {
            report == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            report.songs == 0 && report.listenedMs == 0L -> EmptyNote(
                "Nothing heard in this time yet. Listen to a playlist and your stats will show up here."
            )
            tab == StatsTab.STORY -> StoryTab(report, shown)
            shown.none { it.tab == tab } -> EmptyNote("Every stat on this tab is hidden. Use the button at the top right to show them again.")
            else -> LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (tab) {
                    StatsTab.OVERVIEW -> overview(report, shown)
                    StatsTab.MUSIC -> music(vm, report, shown)
                    StatsTab.HABITS -> habits(report, shown)
                    StatsTab.PLAYLISTS -> playlists(report, shown)
                    StatsTab.STORY -> Unit
                }
                if (report.includesHistory) {
                    item {
                        Text(
                            "Songs from History before stats began count toward keeps, artists and playlists. They have no listening times.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                }
            }
        }
    }
    if (choosing) ChooseStatsSheet(vm, onDismiss = { choosing = false })
}

@Composable
private fun EmptyNote(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Five tabs in a rounded bar, like Settings; the open one fills with the accent's fade. */
@Composable
private fun StatsTabBar(selected: StatsTab, onSelect: (StatsTab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val accent = LocalAccent.current
    Row(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surfaceContainerHigh)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        StatsTab.entries.forEach { t ->
            val on = t == selected
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .then(if (on) Modifier.background(accent.gradient) else Modifier)
                    .clickable { onSelect(t) }
                    .semantics {
                        role = Role.Tab
                        this.selected = on
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    t.label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (on) accent.onGradient else colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// ---------- Tabs ----------

private fun LazyListScope.overview(r: StatsReport, shown: Set<StatKey>) {
    val tiles = buildList {
        if (StatKey.TIME_LISTENED in shown) add(TileData({ Lucide.StatsTime }, duration(r.listenedMs), "Listening time"))
        if (StatKey.SONGS_SESSIONS in shown) add(TileData({ Lucide.StatsSongs }, number(r.songs), "Songs heard"))
        if (StatKey.KEEP_RATE in shown) add(TileData({ Lucide.Keep }, number(r.kept), "Kept · ${r.keepRate}%"))
        if (StatKey.STREAK in shown) add(TileData({ Lucide.StatsStreak }, days(r.streak), "Streak · best ${days(r.bestStreak)}", secondary = true))
    }
    tiles.chunked(2).forEach { pair ->
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEach { Tile(it, Modifier.weight(1f)) }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
    if (StatKey.TIME_LISTENED in shown) {
        item {
            StatCard(if (r.timeUnit == "min") "Minutes a day" else "Hours a month") {
                BarChart(r.timeChart, "Time listened")
            }
        }
    }
    if (StatKey.KEEP_RATE in shown && r.keepTrend.size >= 2) {
        item {
            StatCard("Keep rate") {
                BigNumber("${r.keepRate}%", "of ${number(r.songs)} songs kept")
                LineChart(r.keepTrend)
            }
        }
    }
    if (StatKey.SONGS_SESSIONS in shown) {
        item {
            StatCard("Sessions") {
                Pairs(
                    "Sessions" to number(r.sessions),
                    "Longest session" to duration(r.longestSessionMs),
                    "Songs in a session, on average" to number(r.songsPerSession),
                )
            }
        }
    }
}

private fun LazyListScope.music(vm: MainViewModel, r: StatsReport, shown: Set<StatKey>) {
    val genreNote = vm.stats.genreNote
    val findingGenres = vm.stats.findingGenres
    if (StatKey.TOP_ARTISTS in shown) {
        item {
            StatCard("Artists you keep most") {
                if (r.topKept.isEmpty()) Muted("No kept songs in this time yet.")
                r.topKept.forEachIndexed { i, a -> 
                    // Short, to leave room for the button.
                    ArtistRow(i + 1, a, "${a.kept} kept · ${a.rate}%") { r.keptArtists[a.name]?.let { FollowInStats(vm, a.name, it) } }
                }
            }
        }
        item {
            StatCard("Artists you skip most") {
                if (r.topSkipped.isEmpty()) Muted("No skipped songs in this time yet.")
                r.topSkipped.forEachIndexed { i, a -> ArtistRow(i + 1, a, "${a.skipped} skipped · kept ${a.rate}%") }
            }
        }
    }
    if (StatKey.GENRES in shown) {
        item {
            StatCard("Genres") {
                if (r.genres.isEmpty()) {
                    Muted(
                        when {
                            findingGenres -> "Looking up genres on MusicBrainz. It takes about a second per artist, so the first time can take a few minutes."
                            genreNote != null -> genreNote
                            else -> "MusicBrainz doesn't list genres for these artists yet."
                        }
                    )
                } else {
                    r.genres.forEach { RateBar(it.name.replaceFirstChar { c -> c.uppercase() }, it.total.toFloat() / r.genres.first().total, "${it.total} · kept ${it.rate}%") }
                    Muted(
                        when {
                            findingGenres -> "From MusicBrainz. Still looking up more."
                            genreNote != null -> genreNote
                            else -> "From MusicBrainz"
                        }
                    )
                }
            }
        }
    }
    if (StatKey.DECADES in shown) {
        item {
            StatCard("Kept songs by decade") {
                val kept = r.decades.sumOf { it.kept }
                if (kept == 0) Muted("Counts start with songs heard from this update on.")
                r.decades.filter { it.kept > 0 }.forEach {
                    RateBar(it.name, it.kept.toFloat() / kept, "${(it.kept * 100f / kept).roundToInt()}%")
                }
            }
        }
    }
    if (StatKey.SONG_LENGTH in shown) {
        item {
            StatCard("Song length") {
                if (r.lengths.isEmpty()) {
                    Muted("Counts start with songs heard from this update on.")
                } else {
                    Pairs(
                        "Songs you keep, on average" to clock(r.keptLengthMs),
                        "Songs you skip, on average" to clock(r.skippedLengthMs),
                    )
                    Spacer(Modifier.height(4.dp))
                    Muted("Keep rate by length")
                    r.lengths.forEach { RateBar(it.name, it.rate / 100f, "${it.rate}%") }
                }
            }
        }
    }
}

private fun LazyListScope.habits(r: StatsReport, shown: Set<StatKey>) {
    if (StatKey.WHEN_YOU_LISTEN in shown) {
        item {
            StatCard("When you listen") {
                if (r.busiestDay != null && r.busiestBand != null) {
                    Text("Most often on ${r.busiestDay}s, and in the ${r.busiestBand.lowercase()}.", style = MaterialTheme.typography.bodyMedium)
                }
                HeatGrid(r.heat)
            }
        }
    }
    if (StatKey.DECIDE_SPEED in shown) {
        item {
            StatCard("How fast you decide") {
                Pairs(
                    "Time listened before deciding" to seconds(r.averageListenMs),
                    "Before a keep" to seconds(r.keepSpeedMs),
                    "Before you tap Skip" to seconds(r.skipSpeedMs),
                )
            }
        }
    }
    if (StatKey.HOW_SONGS_END in shown) {
        item {
            StatCard("How songs end") {
                val total = r.endedKept + r.endedTimer + r.endedSkipped
                if (total == 0) {
                    Muted("Counts start with songs heard from this update on.")
                } else {
                    SplitBar(
                        listOf(
                            Triple(r.endedKept, "Kept", 0),
                            Triple(r.endedTimer, "Timer ran out", 1),
                            Triple(r.endedSkipped, "You tapped Skip", 2),
                        )
                    )
                }
            }
        }
    }
    if (StatKey.BUTTONS in shown) {
        item {
            StatCard("Buttons") {
                Pairs(
                    "Undo" to times(r.undos),
                    "Pause" to times(r.pauses),
                    "Add time" to times(r.addTimes),
                )
            }
        }
    }
}

private fun LazyListScope.playlists(r: StatsReport, shown: Set<StatKey>) {
    if (StatKey.PROGRESS in shown) {
        item {
            StatCard("Progress") {
                if (r.progress.isEmpty()) Muted("Counts start with songs heard from this update on.")
                r.progress.forEach { p ->
                    Column {
                        Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Muted(
                            if (p.songsLeft == 0) "Finished" else "${number(p.songsLeft)} songs left" +
                                (p.msLeft?.let { " · about ${duration(it)} at your pace" } ?: "")
                        )
                    }
                }
            }
        }
    }
    if (StatKey.PLAYLIST_KEEP_RATE in shown) {
        item {
            StatCard("Keep rate per playlist") {
                r.playlists.forEach { RateBar(it.name, it.rate / 100f, "${it.rate}% of ${number(it.total)}") }
            }
        }
    }
    if (StatKey.WAITED in shown) {
        item {
            StatCard("How long songs waited") {
                if (r.averageWaitDays == null) {
                    Muted("Counts start with songs heard from this update on.")
                } else {
                    BigNumber(days(r.averageWaitDays), "on average, from being added to the playlist to being heard")
                    r.longestWait?.let { (song, d) -> Muted("Longest wait: $song, ${days(d)}") }
                }
            }
        }
    }
}

// ---------- Story ----------

private data class StoryCard(val kicker: String, val headline: String, val big: String, val body: String, val extras: List<Pair<String, String>> = emptyList())

private fun storyCards(r: StatsReport, shown: Set<StatKey>): List<StoryCard> = buildList {
    val span = when (r.period) {
        StatsPeriod.WEEK -> "this week"
        StatsPeriod.MONTH -> "this month"
        StatsPeriod.YEAR -> "this year"
        StatsPeriod.ALL -> "so far"
    }
    if (StatKey.TIME_LISTENED in shown && r.listenedMs > 0) {
        add(StoryCard("Time listened", "You've been busy.", duration(r.listenedMs), "of music $span, across ${number(r.sessions)} sessions.",
            listOf(number(r.songs) to "songs heard", duration(r.longestSessionMs) to "longest session")))
    }
    if (StatKey.DECIDE_SPEED in shown && r.averageListenMs != null) {
        add(StoryCard("Deciding", if (r.averageListenMs < 15_000) "You decide fast." else "You take your time.", seconds(r.averageListenMs),
            "is how long you listen, on average, before a song is kept or skipped.",
            listOf(seconds(r.keepSpeedMs) to "to keep a song", seconds(r.skipSpeedMs) to "to tap Skip")))
    }
    if (StatKey.KEEP_RATE in shown && r.songs > 0) {
        add(StoryCard("Keep rate", if (r.keepRate < 20) "You're picky." else "You like a lot of what you hear.", "${r.keepRate}%",
            "of the songs you heard $span made the cut.", listOf(number(r.kept) to "kept", number(r.songs - r.kept) to "skipped")))
    }
    if (StatKey.TOP_ARTISTS in shown) {
        r.topKept.firstOrNull()?.let { a ->
            add(StoryCard("Top artist", "Your favorite $span", a.name, "${a.kept} songs kept, ${a.rate}% of the ones you heard.",
                r.topKept.drop(1).take(2).map { it.name to "${it.kept} kept" }))
        }
    }
    if (StatKey.GENRES in shown) {
        r.genres.maxByOrNull { it.kept }?.takeIf { it.kept > 0 }?.let { g ->
            add(StoryCard("Genre", "Your sound $span", g.name.replaceFirstChar { it.uppercase() }, "${g.kept} kept songs from this genre."))
        }
    }
    if (StatKey.DECADES in shown) {
        val kept = r.decades.sumOf { it.kept }
        r.decades.maxByOrNull { it.kept }?.takeIf { it.kept > 0 }?.let { d ->
            add(StoryCard("Decades", "Your era", d.name, "${(d.kept * 100f / kept).roundToInt()}% of the songs you kept came out in the ${d.name}."))
        }
    }
    if (StatKey.WHEN_YOU_LISTEN in shown && r.busiestDay != null && r.busiestBand != null) {
        add(StoryCard("When you listen", "Your best time", "${r.busiestDay}s", "in the ${r.busiestBand.lowercase()} is when you listen most."))
    }
    if (StatKey.STREAK in shown && r.streak > 0) {
        add(StoryCard("Streak", "Keep it going.", days(r.streak), "in a row with VibeCheck.", listOf(days(r.bestStreak) to "best streak")))
    }
    if (StatKey.PROGRESS in shown) {
        r.progress.firstOrNull()?.takeIf { it.songsLeft > 0 }?.let { p ->
            add(StoryCard("Progress", p.name, number(p.songsLeft), "songs left to go" + (p.msLeft?.let { ", about ${duration(it)} at your pace." } ?: ".")))
        }
    }
}

@Composable
private fun StoryTab(r: StatsReport, shown: Set<StatKey>) {
    val cards = storyCards(r, shown)
    if (cards.isEmpty()) {
        EmptyNote("No story cards to show. Listen a bit more, or show more stats with the button at the top right.")
        return
    }
    val accent = LocalAccent.current
    val pager = rememberPagerState { cards.size }
    Column(Modifier.fillMaxSize()) {
        HorizontalPager(
            state = pager,
            contentPadding = PaddingValues(horizontal = 16.dp),
            pageSpacing = 12.dp,
            modifier = Modifier.weight(1f).padding(top = 8.dp),
        ) { page ->
            val c = cards[page]
            Column(
                Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(28.dp))
                    .background(accent.gradient)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val on = accent.onGradient
                Text("${c.kicker.uppercase()} · ${page + 1} OF ${cards.size}", color = on.copy(alpha = 0.9f), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                Text(c.headline, color = on, fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold)
                Text(c.big, color = on, fontSize = 56.sp, lineHeight = 60.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(c.body, color = on.copy(alpha = 0.95f), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.weight(1f))
                if (c.extras.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        c.extras.forEach { (value, label) ->
                            Column(
                                Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(Color(0x47000000)).padding(12.dp),
                            ) {
                                Text(value, color = on, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(label, color = on.copy(alpha = 0.9f), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            cards.indices.forEach { i ->
                val on = i == pager.currentPage
                Box(
                    Modifier
                        .height(8.dp)
                        .width(if (on) 22.dp else 8.dp)
                        .clip(CircleShape)
                        .background(if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant),
                )
            }
        }
    }
}

// ---------- Show or hide stats ----------

@Composable
private fun ChooseStatsSheet(vm: MainViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var confirmClear by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item {
                Column {
                    Text("Choose stats", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        "Hidden stats are still counted, so turning one back on shows everything.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
            }
            StatsTab.entries.filter { t -> StatKey.entries.any { it.tab == t } }.forEach { t ->
                item {
                    Text(
                        t.label.uppercase(),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                    )
                }
                StatKey.entries.filter { it.tab == t }.forEach { key ->
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(key.label, style = MaterialTheme.typography.titleMedium)
                                Text(key.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Spacer(Modifier.width(12.dp))
                            Switch(checked = key.name !in vm.stats.hiddenStats, onCheckedChange = { vm.stats.setStatShown(key.name, it) })
                        }
                    }
                }
            }
            item {
                Column {
                    HorizontalDivider(Modifier.padding(vertical = 12.dp))
                    Muted("Stats are kept on your phone, apart from History, and take about ${Formatter.formatShortFileSize(context, vm.stats.statsBytes)}.")
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { confirmClear = true }) {
                        Icon(Lucide.ClearHistory, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Clear stats")
                    }
                }
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear all stats?") },
            text = { Text("Every stat starts again from zero. History and your playlists don't change.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    vm.stats.clearStats()
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

// ---------- Building blocks ----------

private class TileData(val icon: @Composable () -> ImageVector, val value: String, val label: String, val secondary: Boolean = false)

@Composable
private fun Tile(t: TileData, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(t.icon(), contentDescription = null, tint = if (t.secondary) colors.secondary else colors.primary, modifier = Modifier.size(20.dp))
            Text(t.value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(t.label, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun StatCard(title: String, content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title.uppercase(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
            content()
        }
    }
}

@Composable
private fun Muted(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun BigNumber(value: String, caption: String) {
    Column {
        Text(value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Muted(caption)
    }
}

/** Label on the left, value on the right, one row each. */
@Composable
private fun Pairs(vararg rows: Pair<String, String>) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rows.forEach { (label, value) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun ArtistRow(rank: Int, a: KeepCount, detail: String, button: @Composable () -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("$rank", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(24.dp))
        Column(Modifier.weight(1f)) {
            Text(a.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Muted(detail)
        }
        button()
    }
}

/** A label, a bar filled to [fraction], and a value. */
@Composable
private fun RateBar(label: String, fraction: Float, value: String) {
    val accent = LocalAccent.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row {
            Text(label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(MaterialTheme.colorScheme.outlineVariant)) {
            Box(Modifier.fillMaxWidth(fraction.coerceIn(0.02f, 1f)).fillMaxHeight().clip(CircleShape).background(accent.gradient))
        }
    }
}

/** Upright bars, the last (newest) one in the accent's fade. */
@Composable
private fun BarChart(points: List<ChartPoint>, description: String) {
    val accent = LocalAccent.current
    val colors = MaterialTheme.colorScheme
    val max = points.maxOfOrNull { it.value }?.takeIf { it > 0f } ?: 1f
    val showValues = points.size <= 12
    Row(
        Modifier.fillMaxWidth().semantics { contentDescription = description + ": " + points.joinToString { "${it.label} ${it.text}" } },
        horizontalArrangement = Arrangement.spacedBy(if (points.size > 12) 2.dp else 8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        points.forEachIndexed { i, p ->
            val last = i == points.lastIndex
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (showValues) Text(p.text, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1)
                Box(Modifier.fillMaxWidth().height(110.dp), contentAlignment = Alignment.BottomCenter) {
                    val h = (p.value / max).coerceIn(0f, 1f)
                    if (h > 0f) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .fillMaxHeight(h.coerceAtLeast(0.03f))
                                .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 3.dp, bottomEnd = 3.dp))
                                .then(if (last) Modifier.background(accent.gradient) else Modifier.background(colors.outline.copy(alpha = 0.55f))),
                        )
                    }
                }
                Text(
                    p.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (last) colors.onSurface else colors.onSurfaceVariant,
                    fontWeight = if (last) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/** A line through the keep rate of each slice of time. */
@Composable
private fun LineChart(points: List<ChartPoint>) {
    val accent = LocalAccent.current
    val grid = MaterialTheme.colorScheme.outlineVariant
    val max = (points.maxOf { it.value } + 5f).coerceAtMost(100f)
    val min = (points.minOf { it.value } - 5f).coerceAtLeast(0f)
    Column {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(120.dp)
                .semantics { contentDescription = "Keep rate: " + points.joinToString { "${it.label} ${it.text}" } },
        ) {
            val range = (max - min).coerceAtLeast(1f)
            val stepX = size.width / (points.size - 1)
            val xy = points.mapIndexed { i, p -> Offset(i * stepX, size.height - (p.value - min) / range * size.height) }
            drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1.dp.toPx())
            val line = Path().apply {
                moveTo(xy[0].x, xy[0].y)
                xy.drop(1).forEach { lineTo(it.x, it.y) }
            }
            val area = Path().apply {
                moveTo(xy[0].x, xy[0].y)
                xy.drop(1).forEach { lineTo(it.x, it.y) }
                lineTo(xy.last().x, size.height)
                lineTo(xy[0].x, size.height)
                close()
            }
            drawPath(area, Brush.verticalGradient(listOf(accent.gradientColors[accent.gradientColors.size / 2].copy(alpha = 0.35f), Color.Transparent)))
            drawPath(line, Brush.horizontalGradient(accent.gradientColors), style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawCircle(accent.gradientColors.last(), radius = 5.dp.toPx(), center = xy.last())
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Text(points.first().label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text(points.last().label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Days down the side, times of day across; brighter squares mean more songs. */
@Composable
private fun HeatGrid(heat: List<List<Int>>) {
    val colors = MaterialTheme.colorScheme
    val max = heat.maxOf { it.maxOrNull() ?: 0 }.coerceAtLeast(1)
    val days = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    val bands = listOf("Night", "Morn", "Midday", "After", "Eve")
    Column(
        Modifier.semantics {
            contentDescription = "Songs by day and time of day: " + days.indices.joinToString { d ->
                days[d] + " " + heat[d].joinToString("/")
            }
        },
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        heat.forEachIndexed { d, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(days[d], style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, modifier = Modifier.width(34.dp))
                row.forEach { v ->
                    Box(
                        Modifier
                            .weight(1f)
                            .height(26.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.primary.copy(alpha = 0.08f + 0.8f * v / max)),
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Spacer(Modifier.width(34.dp))
            bands.forEach {
                Text(it, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.weight(1f), maxLines = 1)
            }
        }
    }
}

/** One bar split into parts, with a key underneath. Each part is (count, label, color slot). */
@Composable
private fun SplitBar(parts: List<Triple<Int, String, Int>>) {
    val colors = MaterialTheme.colorScheme
    val accent = LocalAccent.current
    val palette = listOf(colors.primary, accent.gradientColors[accent.gradientColors.size / 2], colors.secondary)
    val total = parts.sumOf { it.first }.coerceAtLeast(1)
    Row(Modifier.fillMaxWidth().height(12.dp).clip(CircleShape), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        parts.filter { it.first > 0 }.forEach { (n, _, slot) ->
            Box(Modifier.weight(n.toFloat()).fillMaxHeight().background(palette[slot]))
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        parts.forEach { (n, label, slot) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(palette[slot]))
                Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Text("${number(n)} · ${(n * 100f / total).roundToInt()}%", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }
    }
}

// ---------- Words and numbers ----------

private fun number(n: Int): String = NumberFormat.getIntegerInstance().format(n)

private fun days(n: Int) = if (n == 1) "1 day" else "${number(n)} days"

private fun times(n: Int) = if (n == 1) "once" else "${number(n)} times"

/** Like "3 h 04 m", "42 m" or "35 s". */
private fun duration(ms: Long): String {
    val totalMinutes = ms / 60_000
    val h = totalMinutes / 60
    val m = totalMinutes % 60
    return when {
        h > 0 -> "$h h ${m.toString().padStart(2, '0')} m"
        totalMinutes > 0 -> "$m m"
        else -> "${ms / 1000} s"
    }
}

private fun seconds(ms: Long?): String = if (ms == null) "–" else "${(ms / 1000f).roundToInt()} s"

/** A song length like "3:24". */
private fun clock(ms: Long?): String {
    if (ms == null) return "–"
    val s = ms / 1000
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}
