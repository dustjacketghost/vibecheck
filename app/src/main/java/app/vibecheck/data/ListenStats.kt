package app.vibecheck.data

import android.content.Context
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.Insert
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.Upsert
import androidx.sqlite.driver.AndroidSQLiteDriver
import app.vibecheck.spotify.SpotifyClient
import app.vibecheck.spotify.TRACK_URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/** How a song's turn ended. Saved as the name, so new ones can be added later. */
enum class Outcome {
    KEPT,
    /** The countdown ran out. */
    TIMER,
    /** Skip was tapped. */
    SKIPPED,
    /** Skipped, from History before stats were collected, so it's not known how. */
    SKIPPED_EARLIER,
    /** No keep or skip: the song played to its end, the session stopped, or Undo played an earlier song again. */
    NONE,
}

/**
 * One song's turn in a listening session, for Stats. Rows copied in from History (before stats
 * were collected) have [fromHistory] set and no listening times.
 */
@Entity(tableName = "listens", indices = [Index(value = ["startedAt"])])
data class Listen(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** When the song started and when its turn ended, in milliseconds since 1970. */
    val startedAt: Long,
    val endedAt: Long,
    /** When the session began. Songs with the same value were heard in the same session. */
    val sessionId: Long,
    val trackUri: String,
    val trackName: String,
    /** Comma-separated, as Spotify lists them. */
    val artists: String,
    val album: String?,
    val releaseYear: Int?,
    val durationMs: Long?,
    /** When the song was added to the playlist (milliseconds since 1970), if Spotify said. */
    val addedAt: Long?,
    val playlistId: String,
    val playlistName: String,
    /** Time the song actually played, pauses left out. */
    val playedMs: Long?,
    /** How long it had played when it was kept or skipped. */
    val decidedMs: Long?,
    /** An [Outcome] name. */
    val outcome: String,
    /** True if this keep or skip was taken back with Undo. */
    val undone: Boolean = false,
    val pauses: Int = 0,
    val addTimes: Int = 0,
    /** Songs still to come in the session's list after this one. */
    val songsLeft: Int? = null,
    val fromHistory: Boolean = false,
)

/**
 * Genres, saved so they aren't looked up every time. Holds a row for each song (its artists'
 * genres together) and a row for each artist, so an artist's next song needs no new lookup.
 * A song's artists are kept here too, in a row named "artists-of:" plus the song's address.
 */
@Entity(tableName = "track_genres")
data class TrackGenres(
    /** A song's Spotify address, an artist's ("spotify:artist:..."), or "artists-of:" plus a song's. */
    @PrimaryKey val trackUri: String,
    /** Separated by "|". Empty when none are listed. Artist ids instead, in an "artists-of:" row. */
    val genres: String,
    val fetchedAt: Long,
)

/** When a playlist was last listened to (milliseconds since 1970). */
data class PlaylistHeard(val playlistId: String, val lastAt: Long)

@Dao
interface ListenDao {
    @Insert
    suspend fun add(listen: Listen): Long

    @Insert
    suspend fun addAll(listens: List<Listen>)

    @Query("UPDATE listens SET undone = 1 WHERE id = :id")
    suspend fun markUndone(id: Long)

    @Query("SELECT * FROM listens WHERE startedAt >= :from ORDER BY startedAt")
    suspend fun since(from: Long): List<Listen>

    /** Just the days anything was heard, for the streak, which looks past the chosen time span. */
    @Query("SELECT startedAt FROM listens WHERE outcome != 'NONE' ORDER BY startedAt DESC")
    suspend fun times(): List<Long>

    /** When each playlist was last listened to. */
    @Query("SELECT playlistId, MAX(startedAt) AS lastAt FROM listens GROUP BY playlistId")
    suspend fun lastHeard(): List<PlaylistHeard>

    @Query("SELECT COUNT(*) FROM listens")
    suspend fun count(): Int

    @Query("SELECT * FROM listens ORDER BY id")
    suspend fun all(): List<Listen>

    /** Swaps everything for [listens] and [genres], all or nothing. */
    @Transaction
    suspend fun replaceAll(listens: List<Listen>, genres: List<TrackGenres>) {
        deleteAll()
        deleteGenres()
        addAll(listens)
        saveGenres(genres)
    }

    @Query("DELETE FROM listens")
    suspend fun deleteAll()

    @Query(
        "SELECT trackUri FROM listens WHERE trackUri LIKE 'spotify:track:%' " +
            "AND trackUri NOT IN (SELECT trackUri FROM track_genres WHERE genres != '' OR fetchedAt >= :retryBefore) " +
            "GROUP BY trackUri ORDER BY MAX(startedAt) DESC LIMIT :limit"
    )
    suspend fun songsWithoutGenres(retryBefore: Long, limit: Int): List<String>

    /** The saved rows for these artists, leaving out blanks old enough to look up again. */
    @Query("SELECT * FROM track_genres WHERE trackUri IN (:uris) AND (genres != '' OR fetchedAt >= :retryBefore)")
    suspend fun savedGenres(uris: List<String>, retryBefore: Long): List<TrackGenres>

    @Query("SELECT * FROM track_genres")
    suspend fun genres(): List<TrackGenres>

    @Query("SELECT * FROM track_genres WHERE trackUri LIKE 'artists-of:%' AND genres != ''")
    suspend fun songArtists(): List<TrackGenres>

    @Upsert
    suspend fun saveGenres(items: List<TrackGenres>)

    @Query("DELETE FROM track_genres WHERE genres = ''")
    suspend fun deleteBlankGenres()

    @Query("DELETE FROM track_genres")
    suspend fun deleteGenres()
}

@Database(entities = [Listen::class, TrackGenres::class], version = 1, exportSchema = false)
abstract class StatsDatabase : RoomDatabase() {
    abstract fun listens(): ListenDao
}

/**
 * Everything Stats counts, kept in its own small database (stats.db), apart from History, so
 * History's limits and Clear history don't touch it. The first time it opens, the songs already
 * in History are copied in, so keep rates and top artists have something to show from day one.
 */
object ListenStats : StatsLog {
    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var db: StatsDatabase? = null
    private val opening = Mutex()
    private const val ARTIST_URI = "spotify:artist:"
    internal const val ARTISTS_OF = "artists-of:"
    private const val RETRY_BLANKS_MS = 30 * 86_400_000L
    private const val DAY_MS = 86_400_000L
    /** How many songs a day Spotify is asked about for their artists. See [fetchGenres]. */
    private const val ARTIST_LOOKUPS_A_DAY = 100

    fun init(context: Context) {
        if (appContext == null) appContext = context.applicationContext
    }

    /** Opens the database ahead of time, so History's songs are copied before new ones arrive. */
    override suspend fun prepare() {
        dao()
    }

    /**
     * Saves a song's turn, and its artists' ids if they're known. Returns the turn's id, so Undo
     * can mark it later. Null if saving failed.
     */
    override suspend fun add(listen: Listen, artistIds: List<String>): Long? = try {
        val dao = dao()
        val id = dao.add(listen)
        if (artistIds.isNotEmpty()) dao.saveGenres(listOf(artistsRow(listen.trackUri, artistIds)))
        id
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        DebugLog.e("Couldn't save a song's stats", e)
        null
    }

    override suspend fun markUndone(id: Long) {
        try {
            dao().markUndone(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.e("Couldn't mark a song's stats as undone", e)
        }
    }

    suspend fun since(from: Long): List<Listen> = dao().since(from)

    suspend fun times(): List<Long> = dao().times()

    /** When each playlist was last listened to, by playlist id. */
    suspend fun lastHeard(): Map<String, Long> = dao().lastHeard().associate { it.playlistId to it.lastAt }

    suspend fun genres(): Map<String, List<String>> =
        dao().genres().associate { it.trackUri to it.list() }

    suspend fun clear() {
        dao().deleteAll()
        dao().deleteGenres()
    }

    /** Every listen and every saved genre, for a backup. */
    suspend fun everything(): Pair<List<Listen>, List<TrackGenres>> {
        val dao = dao()
        return dao.all() to dao.genres()
    }

    /** Swaps Stats for the listens and genres of a backup. */
    suspend fun replaceAll(listens: List<Listen>, genres: List<TrackGenres>) = dao().replaceAll(listens, genres)

    /**
     * Looks up genres for up to [limit] songs that don't have them yet, most recently heard first.
     * Returns how many songs were looked up, or throws if Spotify or MusicBrainz couldn't answer.
     * Each artist is saved as soon as it's found, so stopping part-way loses nothing.
     */
    suspend fun fetchGenres(client: SpotifyClient, limit: Int = 10): Int {
        val dao = dao()
        forgetSpotifyBlanks(dao)
        // Artists with no genres are asked about again after a while, in case someone has added some.
        val retryBefore = System.currentTimeMillis() - RETRY_BLANKS_MS
        val waiting = dao.songsWithoutGenres(retryBefore, 1_000)
        if (waiting.isEmpty()) return 0
        // Songs whose artists are already known go first. Only the rest need Spotify, which allows few of these.
        val known = dao.songArtists().associate { it.trackUri.removePrefix(ARTISTS_OF) to it.list() }
        val ready = waiting.filter { it in known }.take(limit)
        // The rest are songs heard before version 0.2.20. Spotify counts each one asked about, so
        // only a few are asked each day, and the others wait for another day.
        val uris = ready.ifEmpty { waiting.take(minOf(limit, artistLookupsLeftToday())) }
        if (uris.isEmpty()) {
            DebugLog.i("${waiting.size} older songs still wait for genres; today's questions to Spotify are used up")
            return 0
        }
        val artistsBySong = if (ready.isNotEmpty()) {
            known
        } else {
            countArtistLookups(uris.size)
            val found = client.trackArtistIds(uris.map { it.substringAfterLast(':') })
                .mapKeys { TRACK_URI + it.key }
                .filterValues { it.isNotEmpty() }
            dao.saveGenres(found.map { (uri, ids) -> artistsRow(uri, ids) })
            found
        }
        val artistIds = uris.flatMap { artistsBySong[it].orEmpty() }.distinct()
        val genresByArtist = dao.savedGenres(artistIds.map { ARTIST_URI + it }, retryBefore)
            .associate { it.trackUri.removePrefix(ARTIST_URI) to it.list() }
            .toMutableMap()
        val missing = artistIds.filter { it !in genresByArtist }
        var matches = emptyMap<String, String>()
        var failure: MusicBrainzException? = null
        try {
            if (missing.isNotEmpty()) matches = MusicBrainz.artistIds(missing)
            for (id in missing) {
                val genres = matches[id]?.let { MusicBrainz.genres(it) }.orEmpty()
                genresByArtist[id] = genres
                dao.saveGenres(listOf(TrackGenres(ARTIST_URI + id, genres.joinToString("|"), System.currentTimeMillis())))
            }
        } catch (e: MusicBrainzException) {
            // Save the songs that are finished before passing this on. The others wait for next time.
            failure = e
        }
        val now = System.currentTimeMillis()
        val done = uris.filter { uri -> artistsBySong[uri].orEmpty().all { it in genresByArtist } }
        val rows = done.map { uri ->
            val artists = artistsBySong[uri].orEmpty()
            TrackGenres(uri, artists.flatMap { genresByArtist[it].orEmpty() }.distinct().joinToString("|"), now)
        }
        dao.saveGenres(rows)
        DebugLog.i(
            "Looked up genres for ${done.size} of ${uris.size} songs: ${rows.count { it.genres.isNotEmpty() }} have some. " +
                "New artists: ${missing.size}, on MusicBrainz: ${matches.size}, " +
                "with genres: ${missing.count { !genresByArtist[it].isNullOrEmpty() }}"
        )
        failure?.let { throw it }
        return uris.size
    }

    /** How many more songs Spotify may be asked about today, for their artists. */
    private fun artistLookupsLeftToday(): Int {
        val prefs = Prefs(appContext ?: return 0)
        val today = System.currentTimeMillis() / DAY_MS
        return if (prefs.artistLookupDay == today) (ARTIST_LOOKUPS_A_DAY - prefs.artistLookupsToday).coerceAtLeast(0) else ARTIST_LOOKUPS_A_DAY
    }

    private fun countArtistLookups(songs: Int) {
        val prefs = Prefs(appContext ?: return)
        val today = System.currentTimeMillis() / DAY_MS
        prefs.artistLookupsToday = if (prefs.artistLookupDay == today) prefs.artistLookupsToday + songs else songs
        prefs.artistLookupDay = today
    }

    /** Clears the "no genres" answers saved while VibeCheck still asked Spotify. Done once. */
    private suspend fun forgetSpotifyBlanks(dao: ListenDao) {
        val prefs = Prefs(appContext ?: return)
        if (prefs.genresFromMusicBrainz) return
        dao.deleteBlankGenres()
        prefs.genresFromMusicBrainz = true
    }

    private fun artistsRow(trackUri: String, artistIds: List<String>) =
        TrackGenres(ARTISTS_OF + trackUri, artistIds.joinToString("|"), System.currentTimeMillis())

    private fun TrackGenres.list(): List<String> = genres.split('|').filter { it.isNotBlank() }

    /** Roughly how much room Stats takes on the phone. */
    fun bytes(): Long {
        val context = appContext ?: return 0
        val file = context.getDatabasePath("stats.db")
        return listOf(file, File(file.path + "-wal"), File(file.path + "-shm")).sumOf { if (it.exists()) it.length() else 0L }
    }

    private suspend fun dao(): ListenDao = (db ?: open()).listens()

    private suspend fun open(): StatsDatabase = opening.withLock {
        db?.let { return it }
        val context = appContext ?: error("ListenStats.init wasn't called")
        val database = Room.databaseBuilder<StatsDatabase>(context, context.getDatabasePath("stats.db").absolutePath)
            .setDriver(AndroidSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
        copyHistory(context, database.listens())
        db = database
        database
    }

    /** Copies History's songs in, once, the first time Stats opens. */
    private suspend fun copyHistory(context: Context, dao: ListenDao) {
        val prefs = Prefs(context)
        if (prefs.statsCopiedHistory) return
        try {
            SongHistory.init(context)
            val items = SongHistory.all()
            if (dao.count() == 0 && items.isNotEmpty()) {
                dao.addAll(
                    items.map {
                        Listen(
                            startedAt = it.time,
                            endedAt = it.time,
                            sessionId = 0,
                            trackUri = it.trackUri,
                            trackName = it.trackName,
                            artists = it.artists,
                            album = null,
                            releaseYear = null,
                            durationMs = null,
                            addedAt = null,
                            playlistId = it.sourceId,
                            playlistName = it.sourceName,
                            playedMs = null,
                            decidedMs = null,
                            outcome = if (it.kept) Outcome.KEPT.name else Outcome.SKIPPED_EARLIER.name,
                            fromHistory = true,
                        )
                    }
                )
                DebugLog.i("Copied ${items.size} History songs into Stats")
            }
            prefs.statsCopiedHistory = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Stats still work without them; the copy is tried again next time.
            DebugLog.e("Couldn't copy History into Stats", e)
        }
    }
}
