package app.vibecheck.data

import android.content.Context
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.Upsert
import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One keep or skip, as shown in History. Each one is a row in the history database. */
@Entity(tableName = "history")
data class HistoryItem(
    /** When it happened, in milliseconds since 1970. Also used as the item's id. */
    @PrimaryKey val time: Long,
    val trackUri: String,
    val trackName: String,
    val artists: String,
    val imageUrl: String?,
    val sourceId: String,
    val sourceName: String,
    val kept: Boolean,
    /** Where a kept song went, like "Keepers" or "Liked Songs". Null with clean-up off. */
    val keepersName: String?,
    /** True if VibeCheck took the song out of [sourceName]. */
    val removed: Boolean,
    /** Where the song sat in the playlist when it was taken out, counting from 0. */
    val position: Int?,
    /** True once the song has been put back from History. */
    val restored: Boolean = false,
    /** The Spotify id of [keepersName], so Undo keep can find it. Missing on items saved before version 0.2.4. */
    val keepersId: String? = null,
    /** True if Spotify marks the song explicit. Null until it's looked up, on songs from before version 0.2.13. */
    val explicit: Boolean? = null,
    /**
     * For a kept song: false if it was already in [keepersName] before, so the keep added nothing
     * and Undo keep must leave it there. Null when that isn't known, as on items from before version 0.2.22.
     */
    val keepAdded: Boolean? = null,
    /**
     * The other places, when a song was kept in more than one: [keepersName] is only the first.
     * Read them all with [keptPlaces], and change them with [withKeptPlaces].
     */
    val alsoKeptIn: String? = null,
)

@Dao
interface HistoryDao {
    @Query("SELECT * FROM history ORDER BY time DESC")
    suspend fun all(): List<HistoryItem>

    @Query("SELECT * FROM history WHERE time = :time")
    suspend fun get(time: Long): HistoryItem?

    @Upsert
    suspend fun save(item: HistoryItem)

    @Upsert
    suspend fun saveAll(items: List<HistoryItem>)

    @Query("UPDATE history SET explicit = :explicit WHERE trackUri = :trackUri AND explicit IS NULL")
    suspend fun fillExplicit(trackUri: String, explicit: Boolean)

    @Query("DELETE FROM history WHERE time = :time")
    suspend fun delete(time: Long)

    @Query("DELETE FROM history")
    suspend fun deleteAll()

    /** Swaps everything for [items], all or nothing. */
    @Transaction
    suspend fun replaceAll(items: List<HistoryItem>) {
        deleteAll()
        saveAll(items)
    }

    @Query("SELECT COUNT(*) FROM history")
    suspend fun count(): Int

    /** Songs older than [before], or past the newest [keep] (-1 = keep all). */
    @Query("SELECT COUNT(*) FROM history WHERE time < :before OR time NOT IN (SELECT time FROM history ORDER BY time DESC LIMIT :keep)")
    suspend fun countPastLimits(before: Long, keep: Int): Int

    @Query("DELETE FROM history WHERE time < :before OR time NOT IN (SELECT time FROM history ORDER BY time DESC LIMIT :keep)")
    suspend fun deletePastLimits(before: Long, keep: Int)

    /** Bytes in use inside the database. Room left behind by deleted songs isn't counted; new songs reuse it. */
    @Query(
        "SELECT ((SELECT page_count FROM pragma_page_count) - (SELECT freelist_count FROM pragma_freelist_count)) " +
            "* (SELECT page_size FROM pragma_page_size)"
    )
    suspend fun usedBytes(): Long
}

/** How many songs History holds and roughly how much room they take. */
data class HistoryStats(val songs: Int, val bytes: Long)

@Database(entities = [HistoryItem::class], version = 4, exportSchema = false)
abstract class HistoryDatabase : RoomDatabase() {
    abstract fun history(): HistoryDao
}

/** Version 0.2.13 added the explicit mark. Songs already in History start without one. */
private val addExplicit = object : Migration(1, 2) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE history ADD COLUMN explicit INTEGER")
    }
}

/** Version 0.2.22 added whether a keep really added the song. Items already in History start without it. */
private val addKeepAdded = object : Migration(2, 3) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE history ADD COLUMN keepAdded INTEGER")
    }
}

/** Version 0.2.38 can keep a song in more than one place. Items already in History have at most one. */
private val addAlsoKeptIn = object : Migration(3, 4) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE history ADD COLUMN alsoKeptIn TEXT")
    }
}

/**
 * Every song VibeCheck kept or skipped, newest first, saved in a small database on the phone,
 * so a song removed by mistake can be found and put back.
 *
 * Before version 0.2.7 History was a file (history.json) holding the last 100 songs. The first
 * time History is used after the update, those songs are copied into the database and the file
 * is renamed to history-before-0.2.7.json as a backup.
 */
object SongHistory : HistoryLog {
    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var db: HistoryDatabase? = null
    private val opening = Mutex()

    private val sessionChangeCount = MutableStateFlow(0)
    /** Goes up each time listening adds a song or takes one back out, so an open History can refresh. */
    val sessionChanges: StateFlow<Int> = sessionChangeCount

    fun init(context: Context) {
        if (appContext == null) appContext = context.applicationContext
    }

    suspend fun all(): List<HistoryItem> = dao().all()

    /** Saves a new keep or skip, then drops songs past the limits chosen in Settings. */
    override suspend fun add(item: HistoryItem) {
        dao().save(item)
        trim()
        sessionChangeCount.update { it + 1 }
    }

    /** How many songs the limits in Settings would drop if they were [days], [songs] and [mb] (0 = no limit). */
    suspend fun countPastLimits(days: Int, songs: Int, mb: Int): Int = dao().countPastLimits(cutoff(days), keep(songs, mb))

    /** Drops songs past the limits chosen in Settings: older than the time limit, or past the song or size limit. */
    suspend fun trim() {
        val prefs = Prefs(appContext ?: return)
        val days = prefs.historyMaxDays
        val songs = prefs.historyMaxSongs
        val mb = prefs.historyMaxMb
        if (days <= 0 && songs <= 0 && mb <= 0) return
        dao().deletePastLimits(cutoff(days), keep(songs, mb))
    }

    suspend fun stats(): HistoryStats {
        val dao = dao()
        return HistoryStats(dao.count(), dao.usedBytes())
    }

    private fun cutoff(days: Int) = if (days > 0) System.currentTimeMillis() - days * 86_400_000L else 0L

    /** How many of the newest songs fit both the song limit and the size limit, or -1 to keep them all. */
    private suspend fun keep(songs: Int, mb: Int): Int =
        listOfNotNull(songs.takeIf { it > 0 }, songsThatFit(mb)).minOrNull() ?: -1

    /** How many songs fit in [mb] megabytes, going by the room each one takes now. Null if they all do. */
    private suspend fun songsThatFit(mb: Int): Int? {
        if (mb <= 0) return null
        val limit = mb * 1_000_000L
        val used = dao().usedBytes()
        if (used <= limit) return null
        return (dao().count() * limit / used).toInt()
    }

    /** Takes an item back out, for Undo. */
    override suspend fun remove(time: Long) {
        dao().delete(time)
        sessionChangeCount.update { it + 1 }
    }

    /**
     * Marks an item's song as taken out of its playlist, where it sat at [position], or as back in it
     * when [position] is null. Anything changed in History meanwhile stays.
     */
    override suspend fun setRemoved(time: Long, position: Int?) {
        update(time) { it.copy(removed = position != null, position = position) }
        sessionChangeCount.update { it + 1 }
    }

    /** Notes where a kept song ended up. If the keep was undone in History meanwhile, that stays. */
    override suspend fun setKeptIn(time: Long, places: List<KeptPlace>) {
        update(time) { if (it.kept) it.withKeptPlaces(places) else it }
        sessionChangeCount.update { it + 1 }
    }

    suspend fun markRestored(time: Long) = update(time) { it.copy(restored = true) }

    /** Changes one item, found by its [HistoryItem.time]. */
    suspend fun update(time: Long, edit: (HistoryItem) -> HistoryItem) {
        val dao = dao()
        dao.get(time)?.let { dao.save(edit(it)) }
    }

    /** Saves whether songs are explicit, by song link, on every item that doesn't say yet. */
    suspend fun fillExplicit(byUri: Map<String, Boolean>) {
        val dao = dao()
        byUri.forEach { (uri, explicit) -> dao.fillExplicit(uri, explicit) }
    }

    suspend fun clear() = dao().deleteAll()

    /** Swaps History for the songs of a backup. */
    suspend fun replaceAll(items: List<HistoryItem>) {
        dao().replaceAll(items)
        sessionChangeCount.update { it + 1 }
    }

    private suspend fun dao(): HistoryDao = (db ?: open()).history()

    private suspend fun open(): HistoryDatabase = opening.withLock {
        db?.let { return it }
        val context = appContext ?: error("SongHistory.init wasn't called")
        val database = Room.databaseBuilder<HistoryDatabase>(context, context.getDatabasePath("history.db").absolutePath)
            .setDriver(AndroidSQLiteDriver())
            .addMigrations(addExplicit, addKeepAdded, addAlsoKeptIn)
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
        moveOldFile(context, database.history())
        db = database
        database
    }

    /** Copies the songs from the old history.json into the database, once. */
    private suspend fun moveOldFile(context: Context, dao: HistoryDao) {
        val old = File(context.filesDir, "history.json")
        if (!old.exists()) return
        val items = try {
            JSONArray(old.readText()).let { arr -> (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) } }
        } catch (e: Exception) {
            DebugLog.e("The old history file couldn't be read, so it was left as it is", e)
            old.renameTo(File(context.filesDir, "history-unreadable.json"))
            return
        }
        // If saving fails, the file stays and the copy is tried again next time.
        dao.saveAll(items)
        old.renameTo(File(context.filesDir, "history-before-0.2.7.json"))
        DebugLog.i("Moved ${items.size} History songs into the database")
    }

    private fun fromJson(o: JSONObject) = HistoryItem(
        time = o.getLong("time"),
        trackUri = o.getString("uri"),
        trackName = o.optString("name"),
        artists = o.optString("artists"),
        imageUrl = o.optString("image").ifEmpty { null },
        sourceId = o.getString("sourceId"),
        sourceName = o.optString("sourceName"),
        kept = o.optBoolean("kept"),
        keepersName = o.optString("keepersName").ifEmpty { null },
        removed = o.optBoolean("removed"),
        position = o.optInt("position", -1).takeIf { it >= 0 },
        restored = o.optBoolean("restored"),
        keepersId = o.optString("keepersId").ifEmpty { null },
    )
}
