package app.reader404.ui

import android.graphics.*
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.launch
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
    private val gear = Path().apply {
        fillType = Path.FillType.EVEN_ODD
        for (tooth in 0 until 8) for (corner in 0 until 4) {
            val angle = Math.toRadians(tooth * 45.0 + corner * 11.25 - 90.0)
            val radius = if (corner == 1 || corner == 2) 10f else 7.5f
            val x = 12 + kotlin.math.cos(angle).toFloat() * radius
            val y = 12 + kotlin.math.sin(angle).toFloat() * radius
            if (tooth == 0 && corner == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
        addCircle(12f, 12f, 3.5f, Path.Direction.CW)
    }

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
            "check" -> line(c, 4f, 12f, 9f, 17f, 20f, 6f)
            "edit" -> {
                line(c, 4f, 16f, 16f, 4f, 20f, 8f, 8f, 20f, 3f, 21f, 4f, 16f)
                line(c, 13f, 7f, 17f, 11f)
            }
            "brightness" -> {
                c.drawCircle(12f, 12f, 4f, p)
                line(c, 12f, 1f, 12f, 4f); line(c, 12f, 20f, 12f, 23f)
                line(c, 1f, 12f, 4f, 12f); line(c, 20f, 12f, 23f, 12f)
                line(c, 4f, 4f, 6f, 6f); line(c, 18f, 18f, 20f, 20f)
                line(c, 4f, 20f, 6f, 18f); line(c, 18f, 6f, 20f, 4f)
            }
            "rotate" -> {
                c.drawRoundRect(3f, 9f, 13f, 21f, 1f, 1f, p)
                c.drawArc(1f, 3f, 21f, 23f, -105f, 105f, false, p)
                line(c, 17f, 10f, 21f, 14f, 23f, 9f)
            }
            "layout" -> {
                c.drawRect(3f, 4f, 21f, 20f, p)
                line(c, 3f, 9f, 21f, 9f)
                line(c, 10f, 9f, 10f, 20f)
            }
            "scan" -> {
                for (i in 0..3) {
                    line(c, 3f, 8f, 3f, 3f, 8f, 3f)
                    c.rotate(90f, 12f, 12f)
                }
                line(c, 8f, 9f, 16f, 9f)
                line(c, 12f, 9f, 12f, 16f)
            }
            "trash" -> {
                line(c, 4f, 6f, 20f, 6f)
                line(c, 9f, 6f, 9f, 3f, 15f, 3f, 15f, 6f)
                line(c, 6f, 6f, 7f, 21f, 17f, 21f, 18f, 6f)
                line(c, 10f, 10f, 10f, 17f)
                line(c, 14f, 10f, 14f, 17f)
            }
            "play" -> line(c, 6f, 4f, 19f, 12f, 6f, 20f, 6f, 4f)
            "timer" -> {
                c.drawCircle(12f, 14f, 8f, p)
                line(c, 10f, 2f, 14f, 2f)
                line(c, 12f, 14f, 12f, 9f)
            }
            "globe" -> {
                c.drawCircle(12f, 12f, 9f, p)
                c.drawOval(8f, 3f, 16f, 21f, p)
                line(c, 3f, 12f, 21f, 12f)
            }
            "crop" -> { line(c, 6f, 2f, 6f, 18f, 22f, 18f); line(c, 2f, 6f, 18f, 6f, 18f, 22f) }
            "share" -> {
                line(c, 7f, 11f, 17f, 5f); line(c, 7f, 13f, 17f, 19f)
                c.drawCircle(5f, 12f, 2.5f, p); c.drawCircle(19f, 4f, 2.5f, p); c.drawCircle(19f, 20f, 2.5f, p)
            }
            "info" -> { c.drawCircle(12f, 12f, 9f, p); line(c, 12f, 10f, 12f, 18f); c.drawCircle(12f, 6f, .7f, p) }
            "theme" -> { c.drawCircle(12f, 12f, 8f, p); line(c, 12f, 4f, 12f, 20f) }
            "thumb-up" -> {
                line(c, 3f, 10f, 7f, 10f, 7f, 21f, 3f, 21f, 3f, 10f)
                line(c, 7f, 11f, 12f, 3f, 15f, 3f, 15f, 10f, 21f, 10f, 19f, 21f, 7f, 21f)
            }
            "feedback" -> { line(c, 3f, 4f, 21f, 4f, 21f, 17f, 10f, 17f, 5f, 21f, 5f, 17f, 3f, 17f, 3f, 4f); line(c, 7f, 9f, 17f, 9f); line(c, 7f, 13f, 14f, 13f) }
            "repeat" -> { line(c, 3f, 10f, 3f, 6f, 21f, 6f, 17f, 2f); line(c, 21f, 14f, 21f, 18f, 3f, 18f, 7f, 22f) }
            "play-next" -> { line(c, 5f, 4f, 17f, 12f, 5f, 20f, 5f, 4f); line(c, 20f, 4f, 20f, 20f) }
            "text" -> { line(c, 4f, 20f, 10f, 4f, 16f, 20f); line(c, 6f, 14f, 14f, 14f) }
            "settings" -> { p.style = Paint.Style.FILL; c.drawPath(gear, p) }
            "move" -> {
                val shape = Path().apply {
                    fillType = Path.FillType.EVEN_ODD
                    moveTo(4f, 3.5f); lineTo(10f, 3.5f); lineTo(12.5f, 6.5f); lineTo(20f, 6.5f)
                    quadTo(22f, 6.5f, 22f, 8.5f); lineTo(22f, 18.5f)
                    quadTo(22f, 20.5f, 20f, 20.5f); lineTo(4f, 20.5f)
                    quadTo(2f, 20.5f, 2f, 18.5f); lineTo(2f, 5.5f); quadTo(2f, 3.5f, 4f, 3.5f); close()
                    moveTo(12.5f, 9f); lineTo(8f, 13.5f); lineTo(12.5f, 18f)
                    lineTo(12.5f, 14.5f); lineTo(18f, 14.5f); lineTo(18f, 12.5f)
                    lineTo(12.5f, 12.5f); close()
                }
                p.style = Paint.Style.FILL
                c.drawPath(shape, p)
            }
            "document-tools" -> {
                line(c, 4f, 2f, 14f, 2f, 20f, 8f, 20f, 22f, 4f, 22f, 4f, 2f)
                line(c, 14f, 2f, 14f, 8f, 20f, 8f)
                line(c, 8f, 12f, 16f, 12f)
                c.drawCircle(11f, 12f, 1.5f, p)
                line(c, 8f, 17f, 16f, 17f)
                c.drawCircle(14f, 17f, 1.5f, p)
            }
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
            "chevron-left" -> line(c, 14f, 6f, 8f, 12f, 14f, 18f)
            "chevron-right" -> line(c, 10f, 6f, 16f, 12f, 10f, 18f)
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
            "wrap" -> {
                line(c, 3f, 5f, 21f, 5f)
                line(c, 3f, 10f, 17f, 10f)
                c.drawArc(15f, 10f, 23f, 18f, -90f, 180f, false, p)
                line(c, 19f, 18f, 11f, 18f, 14f, 15f)
                line(c, 11f, 18f, 14f, 21f)
                line(c, 3f, 15f, 7f, 15f)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderTooltip(description: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val state = rememberTooltipState()
    val scope = rememberCoroutineScope()
    Box(modifier.pointerInput(state) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var held = true
            withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (held) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    held = event.changes.any { it.pressed } && event.changes.all {
                        (it.position - down.position).getDistance() <= viewConfiguration.touchSlop
                    }
                }
            }
            if (held) {
                scope.launch { state.show() }
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }
    }) {
        TooltipBox(
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
            tooltip = { PlainTooltip { Text(description) } },
            state = state,
            enableUserInput = false,
            content = content,
        )
    }
}
