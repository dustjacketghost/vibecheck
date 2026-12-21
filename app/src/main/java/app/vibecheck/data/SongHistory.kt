package app.vibecheck.data

import android.content.Context
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.Upsert
import androidx.sqlite.driver.AndroidSQLiteDriver
import kotlinx.coroutines.Dispatchers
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

    @Query("DELETE FROM history WHERE time = :time")
    suspend fun delete(time: Long)

    @Query("DELETE FROM history")
    suspend fun deleteAll()
}

@Database(entities = [HistoryItem::class], version = 1, exportSchema = false)
abstract class HistoryDatabase : RoomDatabase() {
    abstract fun history(): HistoryDao
}

/**
 * Every song VibeCheck kept or skipped, newest first, saved in a small database on the phone,
 * so a song removed by mistake can be found and put back.
 *
 * Before version 0.2.7 History was a file (history.json) holding the last 100 songs. The first
 * time History is used after the update, those songs are copied into the database and the file
 * is renamed to history-before-0.2.7.json as a backup.
 */
object SongHistory {
    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var db: HistoryDatabase? = null
    private val opening = Mutex()

    fun init(context: Context) {
        if (appContext == null) appContext = context.applicationContext
    }

    suspend fun all(): List<HistoryItem> = dao().all()

    suspend fun add(item: HistoryItem) = dao().save(item)

    /** Takes an item back out, for Undo. */
    suspend fun remove(time: Long) = dao().delete(time)

    suspend fun markRestored(time: Long) = update(time) { it.copy(restored = true) }

    /** Changes one item, found by its [HistoryItem.time]. */
    suspend fun update(time: Long, edit: (HistoryItem) -> HistoryItem) {
        val dao = dao()
        dao.get(time)?.let { dao.save(edit(it)) }
    }

    suspend fun clear() = dao().deleteAll()

    private suspend fun dao(): HistoryDao = (db ?: open()).history()

    private suspend fun open(): HistoryDatabase = opening.withLock {
        db?.let { return it }
        val context = appContext ?: error("SongHistory.init wasn't called")
        val database = Room.databaseBuilder<HistoryDatabase>(context, context.getDatabasePath("history.db").absolutePath)
            .setDriver(AndroidSQLiteDriver())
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
