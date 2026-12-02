package app.reader404.reader

import android.content.SharedPreferences
import kotlin.math.abs

/** Page scale cycles and reflowing text size are separate settings. */
internal object ZoomSettings {
    const val TEXT_VALUE = "reader_text_zoom"
    const val TEXT_CYCLE = "text_zoom_cycle"
    const val TEXT_MIN = "text_zoom_min"
    const val TEXT_MAX = "text_zoom_max"

    @JvmStatic fun min(prefs: SharedPreferences): Int = prefs.getInt(TEXT_MIN, 75).coerceIn(50, 200)

    @JvmStatic
    fun max(prefs: SharedPreferences): Int = prefs.getInt(TEXT_MAX, 250).coerceIn(min(prefs), 400)

    @JvmStatic
    fun clamp(value: Int, prefs: SharedPreferences): Int = value.coerceIn(min(prefs), max(prefs))

    @JvmStatic
    fun textValue(prefs: SharedPreferences): Int = clamp(prefs.getInt(TEXT_VALUE, 100), prefs)

    @JvmStatic
    fun textSteps(prefs: SharedPreferences): IntArray {
        val values = LinkedHashSet<Int>()
        for (text in prefs.getString(TEXT_CYCLE, "100,125,150,200")!!.split(',')) {
            try {
                values.add(clamp(Integer.parseInt(text), prefs))
            } catch (_: NumberFormatException) {}
        }
        if (values.isEmpty()) values.add(clamp(100, prefs))
        return values.toIntArray()
    }

    @JvmStatic
    fun nextText(current: Int, prefs: SharedPreferences): Int {
        val values = textSteps(prefs)
        for (i in values.indices) if (abs(current - values[i]) < 3)
            return values[(i + 1) % values.size]
        return values.firstOrNull { it > current } ?: values[0]
    }



}
