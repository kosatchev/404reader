package app.reader404.reader

import android.content.SharedPreferences
import app.reader404.R

internal enum class NavigationMode(val id: String, val label: Int) {
    COMPACT("compact", R.string.navigation_compact),
    NORMAL("normal", R.string.navigation_normal),
    LABELS("labels", R.string.navigation_labels);

    companion object {
        const val KEY = "navigation_mode"
        fun selected(prefs: SharedPreferences): NavigationMode =
            entries.firstOrNull { it.id == prefs.getString(KEY, NORMAL.id) } ?: NORMAL
    }
}
