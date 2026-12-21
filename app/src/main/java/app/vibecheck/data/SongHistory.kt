package app.vibecheck.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One keep or skip, as shown in the History list. */
data class HistoryItem(
    /** When it happened, in milliseconds since 1970. Also used as the item's id. */
    val time: Long,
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
    /** True once the song has been put back from the History list. */
    val restored: Boolean = false,
    /** The Spotify id of [keepersName], so Undo keep can find it. Missing on items saved before version 0.2.4. */
    val keepersId: String? = null,
)

/**
 * The last [MAX] songs VibeCheck kept or skipped, newest first, saved on the phone,
 * so a song removed by mistake can be found and put back.
 */
object SongHistory {
    const val MAX = 100

    @Volatile
    private var file: File? = null
    private var items: List<HistoryItem>? = null

    fun init(context: Context) {
        if (file == null) file = File(context.applicationContext.filesDir, "history.json")
    }

    fun all(): List<HistoryItem> = synchronized(this) { loaded() }

    fun add(item: HistoryItem) = change { listOf(item) + it }

    /** Takes an item back out, for Undo. */
    fun remove(time: Long) = change { list -> list.filterNot { it.time == time } }

    fun markRestored(time: Long) = update(time) { it.copy(restored = true) }

    /** Changes one item, found by its [HistoryItem.time]. */
    fun update(time: Long, edit: (HistoryItem) -> HistoryItem) = change { list -> list.map { if (it.time == time) edit(it) else it } }

    fun clear() = change { emptyList() }

    private fun change(edit: (List<HistoryItem>) -> List<HistoryItem>) = synchronized(this) {
        val updated = edit(loaded()).take(MAX)
        items = updated
        save(updated)
    }

    private fun loaded(): List<HistoryItem> {
        items?.let { return it }
        val f = file
        val list = try {
            if (f == null || !f.exists()) emptyList()
            else JSONArray(f.readText()).let { arr -> (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) } }
        } catch (e: Exception) {
            DebugLog.e("History couldn't be read; starting it again", e)
            emptyList()
        }
        items = list
        return list
    }

    private fun save(list: List<HistoryItem>) {
        val f = file ?: return
        try {
            f.writeText(JSONArray().apply { list.forEach { put(toJson(it)) } }.toString())
        } catch (e: Exception) {
            DebugLog.e("Couldn't save history", e)
        }
    }

    private fun toJson(i: HistoryItem) = JSONObject()
        .put("time", i.time)
        .put("uri", i.trackUri)
        .put("name", i.trackName)
        .put("artists", i.artists)
        .put("image", i.imageUrl ?: "")
        .put("sourceId", i.sourceId)
        .put("sourceName", i.sourceName)
        .put("kept", i.kept)
        .put("keepersName", i.keepersName ?: "")
        .put("removed", i.removed)
        .put("position", i.position ?: -1)
        .put("restored", i.restored)
        .put("keepersId", i.keepersId ?: "")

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
