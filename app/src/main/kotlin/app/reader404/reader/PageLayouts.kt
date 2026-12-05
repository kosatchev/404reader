package app.reader404.reader

import android.content.SharedPreferences

/** Pinch layouts are shared by page renderers and independent of double-tap scales. */
internal object PageLayouts {
    private const val COLUMNS = "page_thumbnail_columns"
    const val KEY = "page_pinch_layouts"
    const val DEFAULT = "strip50,grid3"
    val options = listOf("strip70", "strip50", "strip30", "grid2", "grid3", "grid4", "grid5")
    fun selected(prefs: SharedPreferences): Set<String> = prefs.getString(KEY, DEFAULT).orEmpty()
        .split(',').filter { it in options }.toSet()
    fun strips(prefs: SharedPreferences): List<PageZoom.Mode> =
        PageZoom.stripModes.filter { it.id in selected(prefs) }
    fun columns(prefs: SharedPreferences): List<Int> =
        (2..5).filter { "grid$it" in selected(prefs) }
    fun initialColumns(prefs: SharedPreferences): Int = prefs.getInt(COLUMNS, columns(prefs).firstOrNull() ?: 3).coerceIn(2, 5)
    fun rememberColumns(prefs: SharedPreferences, value: Int) { prefs.edit().putInt(COLUMNS, value.coerceIn(2, 5)).apply() }
    fun adjacentColumns(prefs: SharedPreferences, current: Int, outward: Boolean): Int? =
        if (outward) columns(prefs).lastOrNull { it < current }
        else columns(prefs).firstOrNull { it > current }
}
