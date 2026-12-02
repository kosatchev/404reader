package app.reader404.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.*
import java.io.Closeable

internal class ReaderDialogs {
    private class Entry(val content: @Composable (dismiss: () -> Unit) -> Unit)

    private val entries = mutableStateListOf<Entry>()

    fun show(content: @Composable (dismiss: () -> Unit) -> Unit): Closeable {
        val entry = Entry(content)
        entries.add(entry)
        return Closeable { entries.remove(entry) }
    }

    fun dismissLast(): Boolean {
        if (entries.isEmpty()) return false
        entries.removeAt(entries.lastIndex)
        return true
    }

    @Composable
    fun Content() {
        entries.toList().forEach { entry -> key(entry) { entry.content { entries.remove(entry) } } }
    }
}

