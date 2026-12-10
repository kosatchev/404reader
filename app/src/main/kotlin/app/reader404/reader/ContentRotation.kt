package app.reader404.reader

import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.min

/** Clockwise quarter turn in normalized source coordinates. Original files stay untouched. */
internal object ContentRotation {
    const val DOCUMENTS = "document_auto_rotate"
    const val IMAGES = "image_auto_rotate"
    const val MEDIA = "media_auto_rotate"

    fun needed(width: Float, height: Float, viewportWidth: Float, viewportHeight: Float): Boolean {
        if (width <= 0 || height <= 0 || viewportWidth <= 0 || viewportHeight <= 0) return false
        val normal = min(viewportWidth / width, viewportHeight / height)
        val rotated = min(viewportWidth / height, viewportHeight / width)
        return rotated > normal * 1.001f
    }

    fun forward(x: Float, y: Float) = PointF(1f - y, x)
    fun inverse(x: Float, y: Float) = PointF(y, 1f - x)
    fun forward(box: RectF) = RectF(1f - box.bottom, box.left, 1f - box.top, box.right)
    fun inverse(box: RectF) = RectF(box.top, 1f - box.right, box.bottom, 1f - box.left)
}
