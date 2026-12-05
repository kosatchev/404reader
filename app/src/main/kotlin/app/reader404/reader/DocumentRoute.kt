package app.reader404.reader

import app.reader404.library.DocumentSnapshot
import app.reader404.storage.DocRef

import android.os.Bundle
import java.io.Closeable
import org.json.JSONArray
import org.json.JSONException

/** Navigation owns live location references, independently of renderer and file path. */
internal class DocumentRoute(private val identity: (DocRef) -> DocumentLocations.Lease) :
    Closeable {
    companion object { const val LIMIT = 128 }
    private data class Entry(var ref: DocRef, val location: DocumentLocations.Lease)

    private val values = ArrayList<Entry>()
    @JvmField
    val entries: MutableList<DocRef> =
        object : AbstractMutableList<DocRef>() {
            override val size
                get() = values.size

            override fun get(index: Int): DocRef {
                val entry = values[index]
                entry.ref = entry.location.apply(DocumentSnapshot.capture(entry.ref)).restore()
                return entry.ref
            }

            override fun add(index: Int, element: DocRef) {
                values.add(index, Entry(element.copy(), identity(element)))
            }

            override fun set(index: Int, element: DocRef): DocRef {
                val previous = get(index)
                if (previous.id() == element.id()) values[index].ref = element.copy()
                else {
                    values[index].location.close()
                    values[index] = Entry(element.copy(), identity(element))
                }
                return previous
            }

            override fun removeAt(index: Int): DocRef {
                val previous = get(index)
                values.removeAt(index).location.close()
                return previous
            }
        }
    @JvmField var index = -1

    @JvmOverloads
    fun accept(ref: DocRef, append: Boolean, location: DocumentLocations.Lease? = null) {
        if (append) {
            if (index in entries.indices && entries[index].json().toString() == ref.json().toString()) {
                update(ref)
            } else {
                while (entries.size > index + 1) entries.removeAt(entries.lastIndex)
                entries.add(ref.copy())
                while (entries.size > LIMIT) entries.removeAt(0)
                index = entries.lastIndex
            }
        } else if (index < 0) {
            entries.add(ref.copy())
            index = 0
        } else update(ref)
        if (location != null) {
            val retained = location.retain()
            values[index].location.close()
            values[index] = Entry(ref.copy(), retained)
        }
    }

    fun update(ref: DocRef) {
        if (index in entries.indices) entries[index] = ref.copy()
    }

    fun canMove(delta: Int): Boolean = index + delta in entries.indices

    fun restore(state: Bundle) {
        close()
        try {
            val array = JSONArray(state.getString("route", "[]"))
            val first = (array.length() - LIMIT).coerceAtLeast(0)
            for (i in first until array.length()) entries.add(DocRef.fromJson(array.getJSONObject(i)))
            index = state.getInt("routeIndex", -1) - first
        } catch (_: JSONException) {
            close()
        }
        if (index < -1 || index >= entries.size) index = entries.lastIndex
    }

    fun save(state: Bundle) {
        val array = JSONArray()
        entries.forEach { array.put(it.json()) }
        state.putString("route", array.toString())
        state.putInt("routeIndex", index)
    }

    override fun close() {
        values.forEach { it.location.close() }
        values.clear()
        index = -1
    }
}
