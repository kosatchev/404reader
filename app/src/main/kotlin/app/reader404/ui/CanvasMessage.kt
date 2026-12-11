package app.reader404.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils

/** A readable page message constrained to the visible part of its own cell. */
internal object CanvasMessage {
    fun draw(canvas: Canvas, text: String, bounds: RectF, viewport: RectF, paint: Paint, padding: Float) {
        val clip = Rect()
        if (!canvas.getClipBounds(clip)) return
        val area = RectF(bounds)
        if (!area.intersect(viewport) || !area.intersect(RectF(clip))) return
        area.inset(padding, padding)
        val width = area.width().toInt()
        if (width < 1 || area.height() < 1) return
        val textPaint = TextPaint(paint).apply { textAlign = Paint.Align.LEFT }
        val lines = (area.height() / textPaint.fontSpacing.coerceAtLeast(1f)).toInt().coerceIn(1, 32)
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, textPaint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            // The builder's SIMPLE default works on all supported API levels.
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .setMaxLines(lines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setEllipsizedWidth(width)
            .build()
        val saved = canvas.save()
        try {
            canvas.clipRect(area)
            canvas.translate(area.left, area.top + ((area.height() - layout.height) / 2).coerceAtLeast(0f))
            layout.draw(canvas)
        } finally {
            canvas.restoreToCount(saved)
        }
    }
}
