package app.reader404.formats

import app.reader404.R

import android.content.SharedPreferences

/** IDs are persisted in preferences, model directories and recognition caches. */
internal enum class OcrProfile(@JvmField val id: String, @JvmField val label: Int) {
    FAST("fast", R.string.ocr_fast),
    BEST("best", R.string.ocr_best);

    companion object {
        @JvmStatic fun from(value: String?): OcrProfile = if (value == "best") BEST else FAST

        @JvmStatic
        fun selected(prefs: SharedPreferences): OcrProfile =
            from(prefs.getString("ocr_profile", "fast"))
    }
}
