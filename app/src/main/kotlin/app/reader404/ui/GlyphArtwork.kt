package app.reader404.ui

import android.graphics.*
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.dp

/** A vector shared by Compose and platform action-mode icons, without constructing a View. */
internal class GlyphArtwork {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    fun line(c: Canvas, vararg points: Float) {
        val path: Path = Path()
        path.moveTo(points[0], points[1])
        var i: Int = 2
        while (i < points.size) {
            path.lineTo(points[i], points[i + 1])
            i += 2
        }
        c.drawPath(path, p)
    }

    fun draw(c: Canvas, kind: String, color: Int, width: Float, height: Float) {
        c.save()
        val scale = minOf(width, height) / 24f
        c.translate((width - 24f * scale) / 2f, (height - 24f * scale) / 2f)
        c.scale(scale, scale)
        p.color = color
        p.strokeWidth = 1.8f
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        p.style = Paint.Style.STROKE
        when (kind) {
            "fullscreen" -> {
                line(c, 3f, 9f, 3f, 3f, 9f, 3f)
                line(c, 15f, 3f, 21f, 3f, 21f, 9f)
                line(c, 3f, 15f, 3f, 21f, 9f, 21f)
                line(c, 15f, 21f, 21f, 21f, 21f, 15f)
            }
            "fullscreen-exit" -> {
                line(c, 3f, 9f, 9f, 9f, 9f, 3f)
                line(c, 15f, 3f, 15f, 9f, 21f, 9f)
                line(c, 3f, 15f, 9f, 15f, 9f, 21f)
                line(c, 15f, 21f, 15f, 15f, 21f, 15f)
            }
            "home" -> {
                line(c, 3f, 11f, 12f, 3f, 21f, 11f)
                line(
                    c,
                    5f,
                    10f,
                    5f,
                    21f,
                    10f,
                    21f,
                    10f,
                    15f,
                    14f,
                    15f,
                    14f,
                    21f,
                    19f,
                    21f,
                    19f,
                    10f,
                )
            }
            "phone" -> {
                line(c, 7f, 2f, 17f, 2f, 17f, 22f, 7f, 22f, 7f, 2f)
                line(c, 10f, 19f, 14f, 19f)
            }
            "image" -> {
                line(c, 3f, 4f, 21f, 4f, 21f, 20f, 3f, 20f, 3f, 4f)
                line(c, 4f, 18f, 10f, 11f, 14f, 15f, 17f, 12f, 21f, 17f)
                c.drawCircle(16f, 8f, 1.5f, p)
            }
            "folder",
            "open" -> {
                line(c, 3f, 6f, 10f, 6f, 12f, 9f, 21f, 9f, 21f, 20f, 3f, 20f, 3f, 6f)
                if (kind.equals("open")) line(c, 8f, 14f, 12f, 11f, 16f, 14f)
            }
            "chapters" -> {
                var y: Int = 6
                while (y <= 18) {
                    line(c, 8f, y.toFloat(), 21f, y.toFloat())
                    c.drawCircle(3f, y.toFloat(), .8f, p)
                    y += 6
                }
            }
            "bookmark" -> line(c, 6f, 3f, 18f, 3f, 18f, 21f, 12f, 17f, 6f, 21f, 6f, 3f)
            "history" -> {
                c.drawCircle(12f, 12f, 9f, p)
                line(c, 12f, 6f, 12f, 12f, 16f, 14f)
            }
            "back" -> {
                line(c, 14f, 5f, 7f, 12f, 14f, 19f)
                line(c, 7f, 12f, 21f, 12f)
            }
            "forward" -> {
                line(c, 10f, 5f, 17f, 12f, 10f, 19f)
                line(c, 3f, 12f, 17f, 12f)
            }
            "up" -> line(c, 5f, 15f, 12f, 8f, 19f, 15f)
            "down" -> line(c, 5f, 9f, 12f, 16f, 19f, 9f)
            "close" -> {
                line(c, 6f, 6f, 18f, 18f)
                line(c, 18f, 6f, 6f, 18f)
            }
            "plus" -> {
                line(c, 5f, 12f, 19f, 12f)
                line(c, 12f, 5f, 12f, 19f)
            }
            "search" -> {
                c.drawCircle(10f, 10f, 6f, p)
                line(c, 15f, 15f, 21f, 21f)
            }
            "copy" -> {
                c.drawRoundRect(8f, 7f, 20f, 21f, 2f, 2f, p)
                line(c, 15f, 3f, 4f, 3f, 4f, 16f)
            }
            "code" -> {
                line(c, 7f, 5f, 1f, 12f, 7f, 19f)
                line(c, 17f, 5f, 23f, 12f, 17f, 19f)
                line(c, 14f, 3f, 10f, 21f)
            }
            "more" -> {
                p.setStyle(Paint.Style.FILL)
                c.drawCircle(12f, 5f, 1.8f, p)
                c.drawCircle(12f, 12f, 1.8f, p)
                c.drawCircle(12f, 19f, 1.8f, p)
            }
            else -> {
                line(c, 5f, 2f, 15f, 2f, 20f, 7f, 20f, 22f, 5f, 22f, 5f, 2f)
                line(c, 14f, 2f, 14f, 8f, 20f, 8f)
                line(c, 8f, 13f, 16f, 13f)
                line(c, 8f, 17f, 16f, 17f)
            }
        }
        c.restore()
    }
}

internal class GlyphPainter(private val kind: String) : Painter() {
    private val artwork = GlyphArtwork()
    override val intrinsicSize = Size(24f, 24f)

    override fun DrawScope.onDraw() {
        drawIntoCanvas {
            artwork.draw(
                it.nativeCanvas,
                kind,
                android.graphics.Color.BLACK,
                size.width,
                size.height,
            )
        }
    }
}

@Composable
internal fun ReaderGlyph(
    kind: String,
    description: String? = null,
    modifier: Modifier = Modifier,
    tint: Color = androidx.compose.material3.LocalContentColor.current,
) {
    Icon(remember(kind) { GlyphPainter(kind) }, description, modifier.size(24.dp), tint)
}
