package app.reader404.reader

import android.content.SharedPreferences
import app.reader404.R

internal enum class PageThemeScope(val label: Int) {
    OFF(R.string.page_theme_off), MONOCHROME(R.string.page_theme_mono), ALL(R.string.page_theme_all);

    fun accepts(monochrome: Boolean?) = this == ALL || this == MONOCHROME && monochrome == true

    companion object {
        const val DOCUMENTS = "page_theme_documents"
        const val IMAGES = "page_theme_images"
        @JvmStatic fun selected(prefs: SharedPreferences, key: String): PageThemeScope =
            entries.getOrElse(prefs.getInt(key, 0)) { OFF }
    }
}
