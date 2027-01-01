package app.reader404.ui

import app.reader404.MainActivity

import android.content.Context
import android.os.Bundle
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.text.input.TextFieldState
import java.util.Locale
import java.util.function.Consumer

/** Header filter state and list callbacks; it does not own an input widget. */
internal class ListFilter(@JvmField val app: MainActivity) {
    class State {
        val input = TextFieldState()
        var query = ""
            set(value) {
                field = value
                input.syncQuery(value)
            }
        var open = false
    }

    private val states = LinkedHashMap<String, State>()
    private var boundKey = ""
    private var apply: Consumer<String?>? = null
    var focusRequest = 0
        private set

    fun available() = app.screen in setOf("folders", "bookmarks", "history")

    fun key(): String =
        when (app.screen) {
            "folders" -> "folders:tree"
            "bookmarks" -> "bookmarks:${app.bookmarkLibrary.document}"
            "history" -> "history"
            else -> ""
        }

    fun state(): State = states.getOrPut(key()) { State() }

    fun query() = if (available()) state().query else ""

    fun needle() = query().trim()

    fun needle(context: String) = states[context]?.query?.trim().orEmpty()

    fun active() = available() && state().open

    fun bind(key: String, filter: Consumer<String?>?) {
        boundKey = key
        apply = filter
        if (available() && key == key()) filter?.accept(needle())
    }

    fun leave() {
        (app.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(app.root.windowToken, 0)
        apply = null
        boundKey = ""
    }

    fun open() {
        if (!available()) return
        state().open = true
        focusRequest++
        app.updateHeader()
    }

    fun edit(value: String) {
        // A pending edit from the previous folder must not filter the newly selected list.
        if (active() && state().input.text.toString() == value) change(value)
    }

    fun change(value: String) {
        if (!available()) return
        val state = state()
        if (state.query == value && state.input.text.toString() == value) return
        state.query = value
        if (boundKey == key()) apply?.accept(needle())
        app.updateHeader()
    }

    fun close() {
        if (!available()) return
        change("")
        state().open = false
        (app.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(app.root.windowToken, 0)
        app.updateHeader()
    }

    fun back(): Boolean {
        if (!active()) return false
        close()
        return true
    }

    fun action() {
        if (!active()) open() else close()
    }

    fun save(out: Bundle) {
        val data = Bundle()
        for ((key, state) in states) {
            if (!state.open && state.query.isEmpty()) continue
            data.putBundle(
                key,
                Bundle().apply {
                    putString("query", state.input.text.toString())
                    putBoolean("open", state.open)
                },
            )
        }
        out.putBundle("listFilter", data)
    }

    fun restore(saved: Bundle) {
        val data = saved.getBundle("listFilter") ?: return
        for (key in data.keySet()) {
            val item = data.getBundle(key) ?: continue
            states[key] =
                State().apply {
                    query = item.getString("query", "")
                    open = item.getBoolean("open")
                }
        }
    }

    companion object {
    }
}
