package app.vibecheck.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * One of the places a kept song went: a playlist, or Liked Songs. [added] is false if the song was
 * there already, so the keep added nothing and Undo must leave it there. Null when that isn't known.
 * [id] is missing on History items saved before version 0.2.4.
 */
data class KeptPlace(val id: String?, val name: String, val added: Boolean?)

/** Every place this song was kept in. Empty if it wasn't kept, or was kept with clean-up off. */
val HistoryItem.keptPlaces: List<KeptPlace>
    get() {
        val first = keepersName?.let { KeptPlace(keepersId, it, keepAdded) } ?: return emptyList()
        return listOf(first) + alsoKeptIn.toPlaces()
    }

/** This item with [places] as the places it was kept in. The first goes where older versions kept the only one. */
fun HistoryItem.withKeptPlaces(places: List<KeptPlace>): HistoryItem {
    val first = places.firstOrNull()
    return copy(
        keepersName = first?.name,
        keepersId = first?.id,
        keepAdded = first?.added,
        alsoKeptIn = places.drop(1).takeIf { it.isNotEmpty() }?.toText(),
    )
}

/** The names in one phrase, like "Keepers, Gym and Road Trip". */
fun List<String>.inWords(): String =
    if (size < 2) firstOrNull().orEmpty() else dropLast(1).joinToString(", ") + " and " + last()

private fun List<KeptPlace>.toText(): String {
    val all = JSONArray()
    forEach { all.put(JSONObject().putOpt("id", it.id).put("name", it.name).putOpt("added", it.added)) }
    return all.toString()
}

private fun String?.toPlaces(): List<KeptPlace> {
    if (isNullOrEmpty()) return emptyList()
    return try {
        val all = JSONArray(this)
        (0 until all.length()).map { i ->
            val o = all.getJSONObject(i)
            KeptPlace(
                id = if (o.has("id")) o.getString("id") else null,
                name = o.getString("name"),
                added = if (o.has("added")) o.getBoolean("added") else null,
            )
        }
    } catch (_: JSONException) {
        emptyList()
    }
}
