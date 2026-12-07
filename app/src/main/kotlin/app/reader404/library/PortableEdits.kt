package app.reader404.library

import org.json.JSONObject

/** Durable local intent, independent of the last imported or successfully exported folder copy. */
internal class PortableEdits(private val index: PortableIndex) {
    fun bookmarkDeleted(folder: String, name: String, id: String) =
        index.get(folder, KIND, name, "bookmark:$id") != null

    fun deleteBookmark(folder: String, name: String, id: String) {
        index.put(folder, KIND, name, "bookmark:$id", JSONObject().put("deleted", true))
    }

    fun clearHistory(folder: String, name: String, through: Long) = clear(folder, name, "history", through)
    fun clearProgress(folder: String, name: String, through: Long) = clear(folder, name, "progress", through)

    fun acceptsHistory(folder: String, name: String, time: Long) = accepts(folder, name, "history", time)
    fun acceptsProgress(folder: String, name: String, time: Long) = accepts(folder, name, "progress", time)
    fun progressReset(folder: String, name: String): Long =
        index.get(folder, KIND, name, "progress")?.getLong("through") ?: 0

    private fun accepts(folder: String, name: String, entry: String, time: Long): Boolean =
        index.get(folder, KIND, name, entry)?.let { time > it.getLong("through") } ?: true

    private fun clear(folder: String, name: String, entry: String, through: Long) {
        merge(folder, name, entry, JSONObject().put("through", through.coerceAtLeast(0)))
    }

    /** Copy/move must not lower a destination's previously accepted clear boundary. */
    fun merge(folder: String, name: String, entry: String, data: JSONObject) {
        if (data.has("through")) data.put("through", maxOf(data.getLong("through"),
            index.get(folder, KIND, name, entry)?.optLong("through") ?: 0))
        index.put(folder, KIND, name, entry, data)
    }

    companion object { const val KIND = "E" }
}
