package app.reader404.reader

import android.content.SharedPreferences
import kotlin.math.abs

/** Page scale cycles and reflowing text size are separate settings. */
internal object ZoomSettings {
    const val TEXT_VALUE = "reader_text_zoom"
    const val TEXT_CYCLE = "text_zoom_cycle"
    val textOptions = listOf(50, 75, 90, 100, 110, 125, 150, 175, 200, 250, 300, 400)

    @JvmStatic fun min(prefs: SharedPreferences): Int = textOptions.first()

    @JvmStatic
    fun max(prefs: SharedPreferences): Int = textOptions.last()

    @JvmStatic
    fun clamp(value: Int, prefs: SharedPreferences): Int = value.coerceIn(min(prefs), max(prefs))

    @JvmStatic
    fun textValue(prefs: SharedPreferences): Int = clamp(prefs.getInt(TEXT_VALUE, 100), prefs)

    @JvmStatic
    fun textSteps(prefs: SharedPreferences): IntArray {
        val values = LinkedHashSet<Int>()
        for (text in prefs.getString(TEXT_CYCLE, "100,125,150,200")!!.split(',')) {
            try {
                Integer.parseInt(text).takeIf { it in textOptions }?.let(values::add)
            } catch (_: NumberFormatException) {}
        }
        if (values.isEmpty()) values.add(clamp(100, prefs))
        return values.sorted().toIntArray()
    }

    @JvmStatic
    fun nextText(current: Int, prefs: SharedPreferences): Int {
        val values = textSteps(prefs)
        for (i in values.indices) if (abs(current - values[i]) < 3)
            return values[(i + 1) % values.size]
        return values.firstOrNull { it > current } ?: values[0]
    }



}
