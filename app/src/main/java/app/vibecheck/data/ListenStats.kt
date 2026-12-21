package app.vibecheck.data

import android.content.Context
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.Insert
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.Upsert
import androidx.sqlite.driver.AndroidSQLiteDriver
import app.vibecheck.spotify.SpotifyClient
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
    /** No keep or skip: the session stopped, or Undo played an earlier song again. */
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

/** The genres Spotify lists for a song's artists, saved so each song is only looked up once. */
@Entity(tableName = "track_genres")
data class TrackGenres(
    @PrimaryKey val trackUri: String,
    /** Separated by "|". Empty when Spotify lists none. */
    val genres: String,
    val fetchedAt: Long,
)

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

    @Query("SELECT COUNT(*) FROM listens")
    suspend fun count(): Int

    @Query("DELETE FROM listens")
    suspend fun deleteAll()

    @Query(
        "SELECT DISTINCT trackUri FROM listens WHERE trackUri LIKE 'spotify:track:%' " +
            "AND trackUri NOT IN (SELECT trackUri FROM track_genres) LIMIT :limit"
    )
    suspend fun songsWithoutGenres(limit: Int): List<String>

    @Query("SELECT * FROM track_genres")
    suspend fun genres(): List<TrackGenres>

    @Upsert
    suspend fun saveGenres(items: List<TrackGenres>)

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
object ListenStats {
    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var db: StatsDatabase? = null
    private val opening = Mutex()

    fun init(context: Context) {
        if (appContext == null) appContext = context.applicationContext
    }

    /** Opens the database ahead of time, so History's songs are copied before new ones arrive. */
    suspend fun prepare() {
        dao()
    }

    /** Saves a song's turn and returns its id, so Undo can mark it later. Null if saving failed. */
    suspend fun add(listen: Listen): Long? = try {
        dao().add(listen)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        DebugLog.e("Couldn't save a song's stats", e)
        null
    }

    suspend fun markUndone(id: Long) {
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

    suspend fun genres(): Map<String, List<String>> =
        dao().genres().associate { it.trackUri to it.genres.split('|').filter { g -> g.isNotBlank() } }

    suspend fun clear() {
        dao().deleteAll()
        dao().deleteGenres()
    }

    /**
     * Looks up genres for up to [limit] songs that don't have them yet. Returns how many songs
     * were looked up, or throws if Spotify refused.
     */
    suspend fun fetchGenres(client: SpotifyClient, limit: Int = 200): Int {
        val dao = dao()
        val uris = dao.songsWithoutGenres(limit)
        if (uris.isEmpty()) return 0
        val trackIds = uris.map { it.substringAfterLast(':') }
        val artistsByTrack = client.trackArtistIds(trackIds)
        val genresByArtist = client.artistGenres(artistsByTrack.values.flatten().distinct())
        val now = System.currentTimeMillis()
        dao.saveGenres(
            uris.map { uri ->
                val artists = artistsByTrack[uri.substringAfterLast(':')].orEmpty()
                val genres = artists.flatMap { genresByArtist[it].orEmpty() }.distinct()
                TrackGenres(uri, genres.joinToString("|"), now)
            }
        )
        DebugLog.i("Looked up genres for ${uris.size} songs")
        return uris.size
    }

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
