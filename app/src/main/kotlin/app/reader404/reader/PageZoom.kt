package app.reader404.reader

import app.reader404.R

import android.content.Context
import android.content.SharedPreferences
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Page scale is independent of thumbnail state and rendering surface. */
internal object PageZoom {
    const val MIN = .00001f
    const val MAX = 32f
    const val CYCLE = "page_zoom_cycle"
    const val DEFAULT_CYCLE = "fit,width,width2"

    enum class Mode(@JvmField val id: String, @JvmField val label: Int) {
        FIT("fit", R.string.pdf_fit),
        WIDTH("width", R.string.zoom_width),
        STRIP_30("strip30", R.string.zoom_strip_30),
        STRIP_50("strip50", R.string.zoom_strip_50),
        STRIP_70("strip70", R.string.zoom_strip_70),
        HEIGHT("height", R.string.zoom_height),
        WIDTH_150("width150", R.string.zoom_150),
        WIDTH_2("width2", R.string.zoom_200),
        WIDTH_3("width3", R.string.zoom_300),
        WIDTH_4("width4", R.string.zoom_400),
        SCREEN("screen", R.string.zoom_screen),
        PIXELS("pixels", R.string.zoom_pixels),
        DPI("dpi", R.string.zoom_dpi);

        companion object {
            @JvmStatic fun from(id: String?): Mode? = entries.firstOrNull { it.id == id }
        }
    }

    val scaleModes: List<Mode> = listOf(Mode.FIT, Mode.WIDTH, Mode.HEIGHT, Mode.PIXELS,
        Mode.SCREEN, Mode.DPI, Mode.WIDTH_150, Mode.WIDTH_2, Mode.WIDTH_3, Mode.WIDTH_4)
    val stripModes: List<Mode> = listOf(Mode.STRIP_70, Mode.STRIP_50, Mode.STRIP_30)

    @JvmRecord
    data class Metrics(
        val width: Float,
        val height: Float,
        val viewportWidth: Float,
        val viewportHeight: Float,
        val density: Float,
        val screenDpi: Float,
        val sourceDpi: Float,
        val raster: Boolean,
    ) {
        fun factor(mode: Mode): Float {
            val w = max(1f, width)
            val h = max(1f, height)
            val vw = max(1f, viewportWidth)
            val vh = max(1f, viewportHeight)
            val physical = if (screenDpi in 80f..1200f) screenDpi else max(1f, density) * 160
            val source = if (sourceDpi in 36f..4800f) sourceDpi else 160f
            val value =
                when (mode) {
                    Mode.FIT -> min(1f, vh * w / (vw * h))
                    Mode.WIDTH -> 1f
                    Mode.STRIP_30 -> .3f
                    Mode.STRIP_50 -> .5f
                    Mode.STRIP_70 -> .7f
                    Mode.HEIGHT -> vh * w / (vw * h)
                    Mode.WIDTH_150 -> 1.5f
                    Mode.WIDTH_2 -> 2f
                    Mode.WIDTH_3 -> 3f
                    Mode.WIDTH_4 -> 4f
                    Mode.SCREEN -> max(.1f, density) * (if (raster) 1f else 96f / 72) * w / vw
                    Mode.PIXELS -> w / vw
                    Mode.DPI -> physical / (if (raster) source else 72f) * w / vw
                }
            return clamp(value)
        }
    }

    @JvmStatic
    fun clamp(factor: Float): Float = if (factor.isFinite()) factor.coerceIn(MIN, MAX) else 1f

    @JvmStatic
    fun same(a: Float, b: Float): Boolean = abs(a - b) < .0001f || abs(a - b) <= max(a, b) * .02f

    @JvmStatic
    fun configured(prefs: SharedPreferences): List<Mode> {
        val result =
            prefs
                .getString(CYCLE, DEFAULT_CYCLE)!!
                .split(',')
                .mapNotNull(Mode::from)
                .filter { it in scaleModes }
                .distinct()
        return result.sortedBy { scaleModes.indexOf(it) }.ifEmpty { listOf(Mode.FIT, Mode.WIDTH, Mode.WIDTH_2) }
    }

    @JvmStatic
    @JvmOverloads
    fun distinct(prefs: SharedPreferences, metrics: Metrics, continuous: Boolean = false): List<Mode> {
        val result = ArrayList<Mode>()
        for (mode in configured(prefs)) {
            if (mode == Mode.PIXELS && !metrics.raster) continue
            val factor = metrics.factor(mode)
            if (result.none { same(factor, metrics.factor(it)) }) result.add(mode)
        }
        return result.ifEmpty { listOf(Mode.FIT) }
    }

    @JvmStatic
    @JvmOverloads
    fun next(current: Float, prefs: SharedPreferences, metrics: Metrics, continuous: Boolean = false): Mode {
        val modes = distinct(prefs, metrics, continuous)
        for (i in modes.indices) if (same(current, metrics.factor(modes[i])))
            return modes[(i + 1) % modes.size]
        return modes.firstOrNull { metrics.factor(it) > current * 1.02f } ?: modes[0]
    }

    private fun nextStrip(start: Float, continuous: Boolean, strips: List<Mode>): Mode? =
        if (!continuous) null else strips.firstOrNull { stripFactor(it) < start * .97f }

    fun stripFactor(mode: Mode): Float = when (mode) {
        Mode.STRIP_30 -> .3f; Mode.STRIP_50 -> .5f; Mode.STRIP_70 -> .7f
        else -> 1f
    }

    @JvmOverloads
    fun pinchFloor(fit: Float, start: Float, continuous: Boolean, strips: List<Mode> = listOf(Mode.STRIP_50)): Float =
        nextStrip(start, continuous, strips)?.let(::stripFactor) ?: min(fit, start) * .5f

    @JvmOverloads
    fun thumbnailOrigin(fit: Float, start: Float, continuous: Boolean, strips: List<Mode> = listOf(Mode.STRIP_50)): Float? =
        if (nextStrip(start, continuous, strips) != null) null else min(start, fit)

    /** The first half is controlled by the fingers; release continues the same progress to one. */
    @JvmOverloads
    fun thumbnailProgress(zoom: Float, fit: Float, start: Float, continuous: Boolean, strips: List<Mode> = listOf(Mode.STRIP_50)): Float {
        val origin = thumbnailOrigin(fit, start, continuous, strips) ?: return 0f
        return .5f * ((origin - zoom) / (origin - pinchFloor(fit, start, continuous, strips)).coerceAtLeast(MIN)).coerceIn(0f, 1f)
    }

    @JvmOverloads
    fun pinchOverview(zoom: Float, fit: Float, start: Float, continuous: Boolean, strips: List<Mode> = listOf(Mode.STRIP_50)): Boolean =
        thumbnailOrigin(fit, start, continuous, strips)?.let { zoom < it * .72f } == true

    @JvmOverloads
    fun pinchStop(zoom: Float, fit: Float, start: Float, continuous: Boolean, strips: List<Mode> = listOf(Mode.STRIP_50)): Mode? {
        val current = if (continuous) strips.firstOrNull { same(start, stripFactor(it)) } else null
        if (current != null && zoom > start * 1.03f) {
            val previous = strips.lastOrNull { stripFactor(it) > start * 1.03f } ?: Mode.WIDTH
            val target = if (previous == Mode.FIT) fit else stripFactor(previous)
            return if (zoom > (start + target) * .5f) previous else current
        }
        val next = nextStrip(start, continuous, strips)
        if (next != null && zoom < (start + stripFactor(next)) * .5f) return next
        if (current != null) return current
        if (zoom < fit) return Mode.FIT
        return null
    }

    @JvmStatic
    fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences("preferences", Context.MODE_PRIVATE)
}
