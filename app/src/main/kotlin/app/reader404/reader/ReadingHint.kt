package app.reader404.reader

import android.content.SharedPreferences

internal enum class HintField(val id: String) {
    FILE("file"), CHAPTER("chapter"), PAGE("page"), PROGRESS("progress")
}

internal enum class HintAlignment(val id: String) {
    LEFT("left"), CENTER("center"), RIGHT("right")
}

/** Available position metadata, independent of the navigation mode and its toolbar label. */
internal data class ReadingHint(
    val file: String = "",
    val chapter: String = "",
    val page: String = "",
    val progress: String = "",
) {
    fun text(fields: Set<HintField>): String = HintField.entries.mapNotNull { field ->
        if (field !in fields) return@mapNotNull null
        when (field) {
            HintField.FILE -> file
            HintField.CHAPTER -> chapter
            HintField.PAGE -> page
            HintField.PROGRESS -> progress
        }.takeIf { it.isNotBlank() }
    }.joinToString(" · ")
}

internal data class ReadingHintOptions(
    val enabled: Boolean = false,
    val fields: Set<HintField> = setOf(HintField.CHAPTER, HintField.PAGE),
    val durationMs: Int = 1800,
    val textSize: Int = 14,
    val backgroundOpacity: Int = 100,
    val alignment: HintAlignment = HintAlignment.CENTER,
) {
    fun save(prefs: SharedPreferences) {
        prefs.edit().putBoolean(ENABLED, enabled)
            .putString(FIELDS, HintField.entries.filter { it in fields }.joinToString(",") { it.id })
            .putInt(DURATION, durationMs.coerceIn(500, 10000))
            .putInt(TEXT_SIZE, textSize.coerceIn(10, 24))
            .putInt(OPACITY, backgroundOpacity.coerceIn(0, 100))
            .putString(ALIGNMENT, alignment.id).apply()
    }

    companion object {
        const val ENABLED = "reader_fullscreen_hint_enabled"
        const val FIELDS = "reader_fullscreen_hint_fields"
        const val DURATION = "reader_fullscreen_hint_duration_ms"
        const val TEXT_SIZE = "reader_fullscreen_hint_text_size"
        const val OPACITY = "reader_fullscreen_hint_opacity"
        const val ALIGNMENT = "reader_fullscreen_hint_alignment"
        const val DEFAULT_FIELDS = "chapter,page"

        fun read(prefs: SharedPreferences) = ReadingHintOptions(
            enabled = prefs.getBoolean(ENABLED, false),
            fields = prefs.getString(FIELDS, DEFAULT_FIELDS).orEmpty().split(',').mapNotNull { id ->
                HintField.entries.firstOrNull { it.id == id }
            }.toSet(),
            durationMs = prefs.getInt(DURATION, 1800).coerceIn(500, 10000),
            textSize = prefs.getInt(TEXT_SIZE, 14).coerceIn(10, 24),
            backgroundOpacity = prefs.getInt(OPACITY, 100).coerceIn(0, 100),
            alignment = HintAlignment.entries.firstOrNull { it.id == prefs.getString(ALIGNMENT, "center") }
                ?: HintAlignment.CENTER,
        )
    }
}
