package app.vibecheck

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.vibecheck.data.DebugLog
import app.vibecheck.data.ListenStats
import app.vibecheck.data.MusicBrainzException
import app.vibecheck.data.Prefs
import app.vibecheck.data.StatsPeriod
import app.vibecheck.data.StatsReport
import app.vibecheck.spotify.SpotifyClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Stats page: the report for the chosen time span, which cards are shown, and looking up
 * genres. [say] shows a message on whatever page is open.
 */
class StatsPage internal constructor(
    private val scope: CoroutineScope,
    private val prefs: Prefs,
    private val client: SpotifyClient,
    private val say: (String) -> Unit,
) {
    var statsPeriod by mutableStateOf(StatsPeriod.fromName(prefs.statsPeriod))
        private set
    var statsTab by mutableStateOf(prefs.statsTab)
        private set
    var statsReport by mutableStateOf<StatsReport?>(null)
        private set
    /** StatKey names hidden on the Stats page. */
    var hiddenStats by mutableStateOf(prefs.hiddenStats)
        private set
    /** Why genres couldn't be looked up, if they couldn't. */
    var genreNote by mutableStateOf<String?>(null)
        private set
    var statsBytes by mutableStateOf(0L)
        private set
    /** True while genres are being looked up. */
    var findingGenres by mutableStateOf(false)
        private set
    private var genreJob: Job? = null

    /** Shows what a restored backup put in place: its settings for Stats and its listens. */
    internal fun settingsRestored() {
        statsPeriod = StatsPeriod.fromName(prefs.statsPeriod)
        statsTab = prefs.statsTab
        hiddenStats = prefs.hiddenStats
        genreNote = null
        loadStats()
    }

    fun updateStatsPeriod(period: StatsPeriod) {
        statsPeriod = period
        prefs.statsPeriod = period.name
        loadStats()
    }

    fun updateStatsTab(name: String) {
        statsTab = name
        prefs.statsTab = name
    }

    fun setStatShown(key: String, shown: Boolean) {
        hiddenStats = if (shown) hiddenStats - key else hiddenStats + key
        prefs.hiddenStats = hiddenStats
    }

    /** Works out the Stats page for the chosen time span, then looks up any missing genres. */
    fun loadStats() {
        val period = statsPeriod
        scope.launch {
            try {
                statsReport = buildStats(period)
                statsBytes = withContext(Dispatchers.IO) { ListenStats.bytes() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e("Couldn't work out stats", e)
                say("Couldn't work out your stats: ${e.message}")
                return@launch
            }
            if (genreJob?.isActive != true && "GENRES" !in hiddenStats) genreJob = scope.launch { lookUpGenres() }
        }
    }

    private suspend fun buildStats(period: StatsPeriod): StatsReport = withContext(Dispatchers.Default) {
        val now = System.currentTimeMillis()
        val from = if (period.days > 0) now - period.days * 86_400_000L else 0L
        val rows = withContext(Dispatchers.IO) { ListenStats.since(from) }
        val times = withContext(Dispatchers.IO) { ListenStats.times() }
        val genres = withContext(Dispatchers.IO) { ListenStats.genres() }
        StatsReport.build(period, rows, times, genres, now)
    }

    /**
     * Looks up the genres of songs that don't have them yet, a few songs at a time, since
     * MusicBrainz only allows one request a second. The page fills in after each batch.
     */
    private suspend fun lookUpGenres() {
        findingGenres = true
        try {
            // Up to 500 songs a go. Any left over are picked up the next time Stats opens. Songs
            // from before version 0.2.20 go more slowly: see ListenStats.fetchGenres.
            for (round in 1..50) {
                val songs = try {
                    withContext(Dispatchers.IO) { ListenStats.fetchGenres(client) }
                } catch (e: MusicBrainzException) {
                    showNewGenres() // Some may have been found before it stopped.
                    throw e
                }
                if (songs == 0) break
                genreNote = null
                showNewGenres()
            }
            genreNote = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.e("Couldn't look up genres", e)
            genreNote = "Genres can't be looked up right now. ${e.message}"
        } finally {
            findingGenres = false
        }
    }

    private suspend fun showNewGenres() {
        val period = statsPeriod
        val report = buildStats(period)
        if (period == statsPeriod) statsReport = report
    }

    fun clearStats() {
        scope.launch {
            withContext(Dispatchers.IO) { ListenStats.clear() }
            DebugLog.i("Cleared stats")
            loadStats()
        }
    }
}
