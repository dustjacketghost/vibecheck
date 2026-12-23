package app.vibecheck.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * What a backup file holds: History, Stats, which songs each playlist has left to hear, and the
 * settings. The Spotify sign-in is never part of it, and neither is anything else that belongs
 * to one phone only.
 */
class BackupContents(
    /** When the backup was saved, in milliseconds since 1970. */
    val savedAt: Long,
    /** The VibeCheck version that saved it, like "0.2.31". */
    val appVersion: String,
    val history: List<HistoryItem>,
    val listens: List<Listen>,
    val genres: List<TrackGenres>,
    /** For each playlist id, the songs already kept or skipped in it. */
    val heard: Map<String, List<String>>,
    val settings: BackupSettings,
)

/** Settings, by the name each is saved under, grouped by kind so each goes back as the kind it was. */
class BackupSettings(
    val numbers: Map<String, Int> = emptyMap(),
    val texts: Map<String, String> = emptyMap(),
    val switches: Map<String, Boolean> = emptyMap(),
    val lists: Map<String, Set<String>> = emptyMap(),
)

/** The file isn't a backup VibeCheck can read. [message] says why, in words for the screen. */
class BackupUnreadable(message: String) : Exception(message)

/**
 * Writes and reads a backup file. It's compressed text with one item per line: a first line
 * that says what the file is and how much it holds, then every song, then a last line that
 * shows the file wasn't cut short.
 */
object BackupFile {
    /** Goes up when the file changes in a way an older VibeCheck couldn't read. */
    const val FORMAT = 1

    const val NOT_A_BACKUP = "That isn't a VibeCheck backup file."
    const val TOO_NEW = "That backup was saved by a newer VibeCheck. Update the app, then restore it."
    const val CUT_SHORT = "That backup file is incomplete, so nothing was restored."

    @Throws(IOException::class)
    fun write(contents: BackupContents, out: OutputStream) {
        GZIPOutputStream(out).bufferedWriter().use { w ->
            fun line(o: JSONObject) {
                w.write(o.toString())
                w.write("\n")
            }
            line(
                JSONObject()
                    .put("vibecheckBackup", FORMAT)
                    .put("savedAt", contents.savedAt)
                    .put("app", contents.appVersion)
                    .put("history", contents.history.size)
                    .put("listens", contents.listens.size)
            )
            contents.history.forEach { line(it.toJson().put("t", "history")) }
            contents.listens.forEach { line(it.toJson().put("t", "listen")) }
            contents.genres.forEach {
                line(JSONObject().put("t", "genres").put("uri", it.trackUri).put("genres", it.genres).put("fetchedAt", it.fetchedAt))
            }
            contents.heard.forEach { (playlist, songs) ->
                line(JSONObject().put("t", "heard").put("playlist", playlist).put("songs", JSONArray(songs)))
            }
            val s = contents.settings
            line(
                JSONObject()
                    .put("t", "settings")
                    .put("numbers", JSONObject(s.numbers))
                    .put("texts", JSONObject(s.texts))
                    .put("switches", JSONObject(s.switches))
                    .put("lists", JSONObject().also { o -> s.lists.forEach { (k, v) -> o.put(k, JSONArray(v)) } })
            )
            line(JSONObject().put("t", "end"))
        }
    }

    /** Reads a whole backup, or throws [BackupUnreadable] without having changed anything. */
    @Throws(BackupUnreadable::class, IOException::class)
    fun read(input: InputStream): BackupContents {
        val buffered = BufferedInputStream(input)
        // Every compressed file starts with these two bytes.
        buffered.mark(2)
        val compressed = buffered.read() == 0x1f && buffered.read() == 0x8b
        buffered.reset()
        if (!compressed) throw BackupUnreadable(NOT_A_BACKUP)

        val history = ArrayList<HistoryItem>()
        val listens = ArrayList<Listen>()
        val genres = ArrayList<TrackGenres>()
        val heard = LinkedHashMap<String, List<String>>()
        var settings = BackupSettings()
        var ended = false
        try {
            GZIPInputStream(buffered).bufferedReader().use { r ->
                val head = try {
                    JSONObject(r.readLine() ?: throw BackupUnreadable(NOT_A_BACKUP))
                } catch (e: JSONException) {
                    throw BackupUnreadable(NOT_A_BACKUP)
                }
                val format = head.optInt("vibecheckBackup", 0)
                if (format < 1) throw BackupUnreadable(NOT_A_BACKUP)
                if (format > FORMAT) throw BackupUnreadable(TOO_NEW)

                for (text in r.lineSequence()) {
                    if (text.isBlank()) continue
                    val o = JSONObject(text)
                    when (o.optString("t")) {
                        "history" -> history += historyItem(o)
                        "listen" -> listens += listen(o)
                        "genres" -> genres += TrackGenres(o.getString("uri"), o.optString("genres"), o.optLong("fetchedAt"))
                        "heard" -> heard[o.getString("playlist")] = o.getJSONArray("songs").strings()
                        "settings" -> settings = settings(o)
                        "end" -> ended = true
                        // Anything else is from a newer version that kept the same format: left out.
                    }
                }
                if (!ended || history.size != head.optInt("history", -1) || listens.size != head.optInt("listens", -1)) {
                    throw BackupUnreadable(CUT_SHORT)
                }
                return BackupContents(head.optLong("savedAt"), head.optString("app"), history, listens, genres, heard, settings)
            }
        } catch (e: JSONException) {
            throw BackupUnreadable(CUT_SHORT)
        } catch (e: java.util.zip.ZipException) {
            throw BackupUnreadable(CUT_SHORT)
        } catch (e: java.io.EOFException) {
            throw BackupUnreadable(CUT_SHORT)
        }
    }

    private fun HistoryItem.toJson() = JSONObject()
        .put("time", time)
        .put("uri", trackUri)
        .put("name", trackName)
        .put("artists", artists)
        .putOpt("image", imageUrl)
        .put("sourceId", sourceId)
        .put("sourceName", sourceName)
        .put("kept", kept)
        .putOpt("keepersName", keepersName)
        .put("removed", removed)
        .putOpt("position", position)
        .put("restored", restored)
        .putOpt("keepersId", keepersId)
        .putOpt("explicit", explicit)
        .putOpt("keepAdded", keepAdded)
        .putOpt("alsoKeptIn", alsoKeptIn)

    private fun historyItem(o: JSONObject) = HistoryItem(
        time = o.getLong("time"),
        trackUri = o.getString("uri"),
        trackName = o.optString("name"),
        artists = o.optString("artists"),
        imageUrl = o.text("image"),
        sourceId = o.getString("sourceId"),
        sourceName = o.optString("sourceName"),
        kept = o.getBoolean("kept"),
        keepersName = o.text("keepersName"),
        removed = o.optBoolean("removed"),
        position = o.int("position"),
        restored = o.optBoolean("restored"),
        keepersId = o.text("keepersId"),
        explicit = o.switch("explicit"),
        keepAdded = o.switch("keepAdded"),
        alsoKeptIn = o.text("alsoKeptIn"),
    )

    private fun Listen.toJson() = JSONObject()
        .put("id", id)
        .put("startedAt", startedAt)
        .put("endedAt", endedAt)
        .put("sessionId", sessionId)
        .put("uri", trackUri)
        .put("name", trackName)
        .put("artists", artists)
        .putOpt("album", album)
        .putOpt("releaseYear", releaseYear)
        .putOpt("durationMs", durationMs)
        .putOpt("addedAt", addedAt)
        .put("playlistId", playlistId)
        .put("playlistName", playlistName)
        .putOpt("playedMs", playedMs)
        .putOpt("decidedMs", decidedMs)
        .put("outcome", outcome)
        .put("undone", undone)
        .put("pauses", pauses)
        .put("addTimes", addTimes)
        .putOpt("songsLeft", songsLeft)
        .put("fromHistory", fromHistory)

    private fun listen(o: JSONObject) = Listen(
        id = o.optLong("id"),
        startedAt = o.getLong("startedAt"),
        endedAt = o.getLong("endedAt"),
        sessionId = o.optLong("sessionId"),
        trackUri = o.getString("uri"),
        trackName = o.optString("name"),
        artists = o.optString("artists"),
        album = o.text("album"),
        releaseYear = o.int("releaseYear"),
        durationMs = o.long("durationMs"),
        addedAt = o.long("addedAt"),
        playlistId = o.optString("playlistId"),
        playlistName = o.optString("playlistName"),
        playedMs = o.long("playedMs"),
        decidedMs = o.long("decidedMs"),
        outcome = o.getString("outcome"),
        undone = o.optBoolean("undone"),
        pauses = o.optInt("pauses"),
        addTimes = o.optInt("addTimes"),
        songsLeft = o.int("songsLeft"),
        fromHistory = o.optBoolean("fromHistory"),
    )

    private fun settings(o: JSONObject): BackupSettings {
        fun <T> group(name: String, value: (JSONObject, String) -> T): Map<String, T> {
            val g = o.optJSONObject(name) ?: return emptyMap()
            return g.keys().asSequence().associateWith { value(g, it) }
        }
        return BackupSettings(
            numbers = group("numbers") { g, k -> g.getInt(k) },
            texts = group("texts") { g, k -> g.getString(k) },
            switches = group("switches") { g, k -> g.getBoolean(k) },
            lists = group("lists") { g, k -> g.getJSONArray(k).strings().toSet() },
        )
    }

    private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

    // A value that's left out of a line was empty when the backup was saved.
    private fun JSONObject.text(key: String): String? = if (has(key)) getString(key) else null
    private fun JSONObject.int(key: String): Int? = if (has(key)) getInt(key) else null
    private fun JSONObject.long(key: String): Long? = if (has(key)) getLong(key) else null
    private fun JSONObject.switch(key: String): Boolean? = if (has(key)) getBoolean(key) else null
}
