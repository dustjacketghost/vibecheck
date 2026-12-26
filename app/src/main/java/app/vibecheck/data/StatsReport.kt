package app.vibecheck.data

import app.vibecheck.spotify.TRACK_URI
import app.vibecheck.spotify.pairArtists
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** The time spans the Stats page can show. */
enum class StatsPeriod(val label: String, val days: Int) {
    WEEK("Week", 7),
    MONTH("Month", 30),
    YEAR("Year", 365),
    ALL("All time", 0);

    companion object {
        fun fromName(name: String?) = entries.firstOrNull { it.name == name } ?: WEEK
    }
}

/** One bar or point in a chart. [text] is what's written on or under it. */
data class ChartPoint(val label: String, val value: Float, val text: String = "")

/** A name with how many of its songs were kept out of how many were heard. */
data class KeepCount(val name: String, val kept: Int, val total: Int) {
    val skipped: Int get() = total - kept
    val rate: Int get() = if (total == 0) 0 else Math.round(kept * 100f / total)
}

/**
 * Who an artist in Stats is in Spotify, to follow them. Without an [id], it can be found by looking
 * up [songUri], a song of theirs.
 */
data class ArtistLink(val id: String?, val songUri: String)

data class PlaylistProgress(val name: String, val songsLeft: Int, val msLeft: Long?)

/** Everything the Stats page shows for one time span. */
data class StatsReport(
    val period: StatsPeriod,
    // Listening
    val listenedMs: Long,
    val songs: Int,
    val sessions: Int,
    val longestSessionMs: Long,
    val songsPerSession: Int,
    val streak: Int,
    val bestStreak: Int,
    /** Time listened per day (or per month for longer spans), in minutes or hours, see [timeUnit]. */
    val timeChart: List<ChartPoint>,
    val timeUnit: String,
    /** Days Monday to Sunday, each with [BANDS] counts of songs heard. */
    val heat: List<List<Int>>,
    val busiestDay: String?,
    val busiestBand: String?,
    // Deciding
    val kept: Int,
    val keepTrend: List<ChartPoint>,
    val averageListenMs: Long?,
    val keepSpeedMs: Long?,
    val skipSpeedMs: Long?,
    val endedKept: Int,
    val endedTimer: Int,
    val endedSkipped: Int,
    val undos: Int,
    val pauses: Int,
    val addTimes: Int,
    // Music
    val topKept: List<KeepCount>,
    val topSkipped: List<KeepCount>,
    /** For each artist in [topKept], by name. One whose kept songs are all podcast episodes isn't in it. */
    val keptArtists: Map<String, ArtistLink>,
    val decades: List<KeepCount>,
    val lengths: List<KeepCount>,
    val keptLengthMs: Long?,
    val skippedLengthMs: Long?,
    val genres: List<KeepCount>,
    // Playlists
    val progress: List<PlaylistProgress>,
    val playlists: List<KeepCount>,
    val averageWaitDays: Int?,
    val longestWait: Pair<String, Int>?,
    /** True when this span includes songs copied from History, which have no listening times. */
    val includesHistory: Boolean,
) {
    val keepRate: Int get() = if (songs == 0) 0 else Math.round(kept * 100f / songs)

    companion object {
        val BANDS = listOf("Night", "Morning", "Midday", "Afternoon", "Evening")
        /** Where each band starts, in hours. Night is midnight to 6. */
        private val BAND_STARTS = listOf(0, 6, 11, 14, 18)

        private fun band(hour: Int) = BAND_STARTS.indexOfLast { hour >= it }

        private const val DAY = 86_400_000L

        /** Works out the report from the songs heard in the span and the times of every song ever (for streaks). */
        fun build(
            period: StatsPeriod,
            rows: List<Listen>,
            allTimes: List<Long>,
            genresBySong: Map<String, List<String>>,
            now: Long = System.currentTimeMillis(),
            zone: ZoneId = ZoneId.systemDefault(),
        ): StatsReport {
            val decided = rows.filter { it.outcome != Outcome.NONE.name && !it.undone }
            val tracked = rows.filter { !it.fromHistory }
            val decidedTracked = decided.filter { !it.fromHistory }
            val isKept = { l: Listen -> l.outcome == Outcome.KEPT.name }
            fun date(t: Long) = Instant.ofEpochMilli(t).atZone(zone)

            // Sessions
            val sessions = tracked.groupBy { it.sessionId }
            val longest = sessions.values.maxOfOrNull { s -> s.maxOf { it.endedAt } - s.minOf { it.startedAt } } ?: 0L
            val perSession = if (sessions.isEmpty()) 0 else Math.round(decidedTracked.size.toFloat() / sessions.size)

            // Streaks, counted over every day anything was heard
            val days = allTimes.map { date(it).toLocalDate() }.toSortedSet()
            val today = date(now).toLocalDate()
            var streak = 0
            var day: LocalDate = if (today in days) today else today.minusDays(1)
            while (day in days) {
                streak++
                day = day.minusDays(1)
            }
            var best = 0
            var run = 0
            var previous: LocalDate? = null
            for (d in days) {
                run = if (previous != null && previous.plusDays(1) == d) run + 1 else 1
                best = maxOf(best, run)
                previous = d
            }

            // Time listened chart
            val start = if (period.days > 0) now - period.days * DAY else (rows.minOfOrNull { it.startedAt } ?: now)
            val (timeChart, unit) = timeChart(period, tracked, start, now, zone)

            // When you listen
            val heat = List(7) { MutableList(BANDS.size) { 0 } }
            decided.forEach {
                val z = date(it.startedAt)
                heat[z.dayOfWeek.value - 1][band(z.hour)]++
            }
            val dayTotals = heat.map { it.sum() }
            val bandTotals = BANDS.indices.map { b -> heat.sumOf { it[b] } }
            val busiestDay = dayTotals.indices.maxByOrNull { dayTotals[it] }?.takeIf { dayTotals[it] > 0 }
                ?.let { DayOfWeek.of(it + 1).getDisplayName(TextStyle.FULL, Locale.getDefault()) }
            val busiestBand = bandTotals.indices.maxByOrNull { bandTotals[it] }?.takeIf { bandTotals[it] > 0 }?.let { BANDS[it] }

            // Keep rate over the span, in up to 12 slices
            val slices = when (period) {
                StatsPeriod.WEEK -> 7
                StatsPeriod.MONTH -> 6
                else -> 12
            }
            val sliceMs = ((now - start) / slices).coerceAtLeast(1)
            val slicePattern = when {
                sliceMs <= DAY -> "EEE"
                sliceMs < 20 * DAY -> "MMM d"
                else -> "MMM"
            }
            val sliceFormat = DateTimeFormatter.ofPattern(slicePattern, Locale.getDefault())
            val keepTrend = (0 until slices).mapNotNull { i ->
                val from = start + i * sliceMs
                val until = if (i == slices - 1) now + 1 else from + sliceMs
                val inSlice = decided.filter { it.startedAt in from until until }
                if (inSlice.isEmpty()) null else {
                    val rate = inSlice.count(isKept) * 100f / inSlice.size
                    ChartPoint(date(from).format(sliceFormat), rate, "${Math.round(rate)}%")
                }
            }

            // Artists
            val byArtist = mutableMapOf<String, IntArray>()
            val links = mutableMapOf<String, ArtistLink>()
            decided.forEach { l ->
                // With the ids known, a name with a comma in it stays whole.
                val known = pairArtists(l.artists, genresBySong[ListenStats.ARTISTS_OF + l.trackUri].orEmpty())
                val names = known?.map { it.name } ?: l.artists.split(", ")
                names.map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { a ->
                    val c = byArtist.getOrPut(a) { IntArray(2) }
                    if (isKept(l)) c[0]++
                    c[1]++
                    if (isKept(l) && l.trackUri.startsWith(TRACK_URI) && links[a]?.id == null) {
                        links[a] = ArtistLink(known?.firstOrNull { it.name.trim() == a }?.id, l.trackUri)
                    }
                }
            }
            val artists = byArtist.map { (name, c) -> KeepCount(name, c[0], c[1]) }
            val topKept = artists.filter { it.kept > 0 }.sortedWith(compareByDescending<KeepCount> { it.kept }.thenByDescending { it.rate }).take(10)
            val topSkipped = artists.filter { it.skipped > 0 }.sortedWith(compareByDescending<KeepCount> { it.skipped }.thenBy { it.rate }).take(10)

            // Decades
            val decades = decided.filter { it.releaseYear != null && it.releaseYear > 1800 }
                .groupBy { it.releaseYear!! / 10 * 10 }
                .map { (d, songs) -> KeepCount("${d}s", songs.count(isKept), songs.size) }
                .sortedByDescending { it.name }

            // Song length
            val lengthNames = listOf("Under 2:30", "2:30 to 3:30", "3:30 to 4:30", "Over 4:30")
            val withLength = decided.filter { (it.durationMs ?: 0) > 0 }
            val lengths = withLength.groupBy {
                val s = it.durationMs!! / 1000
                when {
                    s < 150 -> 0
                    s < 210 -> 1
                    s < 270 -> 2
                    else -> 3
                }
            }.toSortedMap().map { (i, songs) -> KeepCount(lengthNames[i], songs.count(isKept), songs.size) }

            // Genres
            val byGenre = mutableMapOf<String, IntArray>()
            decided.forEach { l ->
                genresBySong[l.trackUri].orEmpty().forEach { g ->
                    val c = byGenre.getOrPut(g) { IntArray(2) }
                    if (isKept(l)) c[0]++
                    c[1]++
                }
            }
            val genres = byGenre.map { (g, c) -> KeepCount(g, c[0], c[1]) }.sortedByDescending { it.total }.take(8)

            // Playlists
            val progress = tracked.filter { it.songsLeft != null }
                .groupBy { it.playlistId }
                .map { (_, songs) ->
                    val last = songs.maxBy { it.startedAt }
                    val turns = songs.filter { it.outcome != Outcome.NONE.name }.takeLast(500)
                    val pace = if (turns.isEmpty()) null else turns.sumOf { it.endedAt - it.startedAt } / turns.size
                    val left = last.songsLeft ?: 0
                    last.startedAt to PlaylistProgress(last.playlistName, left, pace?.let { it * left })
                }
                .sortedByDescending { it.first }
                .take(5)
                .map { it.second }
            val playlists = decided.groupBy { it.playlistId }
                .map { (_, songs) -> KeepCount(songs.last().playlistName, songs.count(isKept), songs.size) }
                .sortedByDescending { it.total }
                .take(8)
            val waits = decided.filter { it.addedAt != null && it.addedAt > 0 && it.startedAt >= it.addedAt }
                .map { it to ((it.startedAt - it.addedAt!!) / DAY).toInt() }
            val longestWait = waits.maxByOrNull { it.second }?.let { it.first.trackName to it.second }

            fun List<Long>.averageOrNull() = if (isEmpty()) null else sum() / size

            return StatsReport(
                period = period,
                listenedMs = tracked.sumOf { it.playedMs ?: 0L },
                songs = decided.size,
                sessions = sessions.size,
                longestSessionMs = longest,
                songsPerSession = perSession,
                streak = streak,
                bestStreak = best,
                timeChart = timeChart,
                timeUnit = unit,
                heat = heat,
                busiestDay = busiestDay,
                busiestBand = busiestBand,
                kept = decided.count(isKept),
                keepTrend = keepTrend,
                averageListenMs = decidedTracked.mapNotNull { it.playedMs }.averageOrNull(),
                keepSpeedMs = decidedTracked.filter(isKept).mapNotNull { it.decidedMs }.averageOrNull(),
                skipSpeedMs = decidedTracked.filter { it.outcome == Outcome.SKIPPED.name }.mapNotNull { it.decidedMs }.averageOrNull(),
                endedKept = decidedTracked.count(isKept),
                endedTimer = decidedTracked.count { it.outcome == Outcome.TIMER.name },
                endedSkipped = decidedTracked.count { it.outcome == Outcome.SKIPPED.name },
                undos = tracked.count { it.undone },
                pauses = tracked.sumOf { it.pauses },
                addTimes = tracked.sumOf { it.addTimes },
                topKept = topKept,
                topSkipped = topSkipped,
                keptArtists = topKept.mapNotNull { a -> links[a.name]?.let { a.name to it } }.toMap(),
                decades = decades,
                lengths = lengths,
                keptLengthMs = withLength.filter(isKept).map { it.durationMs!! }.averageOrNull(),
                skippedLengthMs = withLength.filterNot(isKept).map { it.durationMs!! }.averageOrNull(),
                genres = genres,
                progress = progress,
                playlists = playlists,
                averageWaitDays = waits.map { it.second.toLong() }.averageOrNull()?.toInt(),
                longestWait = longestWait,
                includesHistory = rows.any { it.fromHistory },
            )
        }

        /** Minutes a day for a week or month; hours a month (or a year) for longer spans. */
        private fun timeChart(period: StatsPeriod, tracked: List<Listen>, start: Long, now: Long, zone: ZoneId): Pair<List<ChartPoint>, String> {
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            fun dayOf(t: Long) = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
            return when (period) {
                StatsPeriod.WEEK, StatsPeriod.MONTH -> {
                    val n = period.days
                    val byDay = tracked.groupBy { dayOf(it.startedAt) }.mapValues { (_, l) -> l.sumOf { it.playedMs ?: 0L } }
                    val dayName = DateTimeFormatter.ofPattern(if (period == StatsPeriod.WEEK) "EEE" else "d", Locale.getDefault())
                    (n - 1 downTo 0).map { back ->
                        val d = today.minusDays(back.toLong())
                        val minutes = (byDay[d] ?: 0L) / 60_000f
                        // A month of days has room for a label on every 7th bar only.
                        val label = if (period == StatsPeriod.WEEK || back % 7 == 0) d.format(dayName) else ""
                        ChartPoint(label, minutes, Math.round(minutes).toString())
                    } to "min"
                }
                else -> {
                    // A year is this month and the 11 before it.
                    val first = if (period == StatsPeriod.YEAR) today.withDayOfMonth(1).minusMonths(11) else dayOf(start).withDayOfMonth(1)
                    val months = ((today.year - first.year) * 12 + today.monthValue - first.monthValue + 1).coerceAtLeast(1)
                    val byMonth = tracked.groupBy { dayOf(it.startedAt).withDayOfMonth(1) }.mapValues { (_, l) -> l.sumOf { it.playedMs ?: 0L } }
                    if (months <= 24) {
                        val fmt = DateTimeFormatter.ofPattern("MMM", Locale.getDefault())
                        (0 until months).map { i ->
                            val m = first.plusMonths(i.toLong())
                            val hours = (byMonth[m] ?: 0L) / 3_600_000f
                            ChartPoint(m.format(fmt), hours, formatHours(hours))
                        } to "h"
                    } else {
                        val byYear = tracked.groupBy { dayOf(it.startedAt).year }.mapValues { (_, l) -> l.sumOf { it.playedMs ?: 0L } }
                        (first.year..today.year).map { y ->
                            val hours = (byYear[y] ?: 0L) / 3_600_000f
                            ChartPoint(y.toString(), hours, formatHours(hours))
                        } to "h"
                    }
                }
            }
        }

        private fun formatHours(h: Float) = if (h < 10) String.format(Locale.getDefault(), "%.1f", h) else Math.round(h).toString()
    }
}
