package app.reader404.library

import android.content.SharedPreferences

/** Device preference: applying a library profile must never change where this device writes. */
internal enum class ReaderDataLocation(val id: String) {
    FOLDERS("folders"), INTERNAL("internal");

    companion object {
        const val KEY = "reader_data_location"
        fun selected(prefs: SharedPreferences) = entries.firstOrNull {it.id==prefs.getString(KEY,FOLDERS.id)} ?: FOLDERS
    }
}
