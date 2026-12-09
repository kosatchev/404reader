package app.reader404.library

import android.content.SharedPreferences
import app.reader404.R

internal enum class ListCoverMode(val id: String, val label: Int) {
    NONE("none", R.string.list_covers_none),
    SMALL("small", R.string.list_covers_small),
    LARGE("large", R.string.list_covers_large);

    companion object {
        const val KEY = "library_cover_mode"
        fun selected(prefs: SharedPreferences) = entries.firstOrNull {
            it.id == prefs.getString(KEY, SMALL.id)
        } ?: SMALL
    }
}
