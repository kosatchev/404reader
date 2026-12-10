package app.reader404.reader

import android.content.SharedPreferences
import app.reader404.R

/** Stable public preferences for the existing format groups and document root commands. */
internal object DocumentButtons {
    enum class Action(val bit: Int, val label: Int, val icon: String) {
        BOOKMARK(1, R.string.add_reading_bookmark, "bookmark"),
        VIEW(2, R.string.document_view, "image"),
        TOOLS(4, R.string.document_instruments, "settings"),
        SOURCE(8, R.string.show_source, "code"),
        LIGHT(16, R.string.screen_controls, "brightness"),
        FULLSCREEN(32, R.string.fullscreen, "fullscreen");

        fun label(group: Group): Int = if (this == SOURCE && group == Group.DOCUMENTS) R.string.pdf_page_text else label
        fun icon(group: Group): String = if (this == SOURCE && group == Group.DOCUMENTS) "text" else icon
    }

    enum class Group(val id: String, val label: Int, val defaultMask: Int, val hasSource: Boolean = true) {
        TEXT("text", R.string.format_text, Action.BOOKMARK.bit),
        DOCUMENTS("documents", R.string.format_documents, Action.SOURCE.bit),
        IMAGES("images", R.string.format_images, Action.FULLSCREEN.bit, false),
        MEDIA("media", R.string.format_media, Action.FULLSCREEN.bit, false),
        WEB("web", R.string.format_web, Action.SOURCE.bit);

        val key get() = "document_buttons_$id"
        val collapsedKey get() = "format_group_collapsed_$id"
        val actions get() = Action.entries.filter { it != Action.SOURCE || hasSource }
        val supportedMask get() = actions.fold(0) { value, action -> value or action.bit }
    }

    fun read(preferences: SharedPreferences, group: Group): Int =
        preferences.getInt(group.key, group.defaultMask) and group.supportedMask

    fun group(name: String, mime: String, animated: Boolean = false): Group = when (ExternalOpening.key(name, mime, animated)) {
        ExternalOpening.DOCUMENTS -> Group.DOCUMENTS
        ExternalOpening.IMAGES -> Group.IMAGES
        ExternalOpening.MEDIA -> Group.MEDIA
        ExternalOpening.WEB -> Group.WEB
        else -> Group.TEXT
    }
}
