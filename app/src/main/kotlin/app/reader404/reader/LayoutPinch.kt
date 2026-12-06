package app.reader404.reader

import kotlin.math.abs
import kotlin.math.min

/** Frozen neighbours for one physical pinch. Free zoom above the layout boundary stays proportional. */
internal class LayoutPinch(
    private val startZoom: Float,
    private val startSpan: Float,
    fit: Float,
    viewport: Float,
    continuous: Boolean,
    strips: List<PageZoom.Mode>,
    columns: List<Int>,
    entryColumns: Int?,
    grid: Int? = null,
) {
    sealed interface Target {
        data class Scale(val mode: PageZoom.Mode) : Target
        data class Grid(val columns: Int) : Target
    }

    private val currentStrip = strips.firstOrNull { continuous && PageZoom.same(startZoom, PageZoom.stripFactor(it)) }
    val origin = if (grid != null || currentStrip != null) startZoom
        else min(startZoom, if (continuous && strips.isNotEmpty()) maxOf(1f, fit) else fit)
    val returnMode = currentStrip ?: if (PageZoom.same(origin, 1f)) PageZoom.Mode.WIDTH else PageZoom.Mode.FIT
    private val originSpan = startSpan * origin / startZoom
    val threshold = GesturePolicy.pinchDistance(originSpan, viewport)
    private val entry = entryColumns?.takeIf { it in columns } ?: columns.firstOrNull()
    val closing: Target? = if (grid != null) columns.firstOrNull { it > grid }?.let(Target::Grid)
        else strips.firstOrNull { continuous && PageZoom.stripFactor(it) < origin * .97f }?.let(Target::Scale)
            ?: entry?.let(Target::Grid)
    val opening: Target? = if (grid != null) columns.lastOrNull { it < grid }?.let(Target::Grid)
        ?: Target.Scale(if (continuous) strips.lastOrNull() ?: PageZoom.Mode.FIT else PageZoom.Mode.FIT)
        else if (currentStrip != null) Target.Scale(strips.lastOrNull { PageZoom.stripFactor(it) > origin * 1.03f } ?: PageZoom.Mode.WIDTH)
        else null
    private val isGrid = grid != null
    var distance = originSpan - startSpan
        private set
    val progress get() = (distance / threshold).coerceIn(-1f, 1f)
    val thumbnailProgress get() = if (!isGrid && closing is Target.Grid) progress.coerceAtLeast(0f) * .5f else 0f
    val returning get() = distance > 0f || distance < 0f && opening != null

    fun update(naturalZoom: Float): Float {
        distance = originSpan - startSpan * naturalZoom / startZoom
        val target = if (distance >= 0) closing else opening
        if (isGrid) return naturalZoom
        if (distance < 0 && target == null) return naturalZoom
        val to = when (target) {
            is Target.Scale -> PageZoom.stripFactor(target.mode)
            is Target.Grid -> origin * .5f
            null -> origin
        }
        return origin + (to - origin) * abs(progress)
    }

    fun finish(velocity: Float, cancelled: Boolean = false): Target? {
        if (cancelled) return null
        val predicted = GesturePolicy.pinchProjection(distance, velocity, threshold)
        if (predicted * distance <= 0 || abs(predicted) + .001f < threshold) return null
        return if (distance > 0) closing else opening
    }

    /** The overlay covers half its journey while held; release continues that same journey. */
    fun overlayVelocity(velocity: Float): Float = velocity * .5f / threshold
}
