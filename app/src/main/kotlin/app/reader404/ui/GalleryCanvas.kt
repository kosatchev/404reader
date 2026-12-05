package app.reader404.ui

import app.reader404.R
import app.reader404.formats.PdfMargins
import app.reader404.formats.PdfReadMode
import app.reader404.media.ImageCodec
import app.reader404.media.ImageSettings
import app.reader404.media.VideoKinds
import app.reader404.reader.PageZoom
import app.reader404.reader.PageColors
import app.reader404.storage.DirectoryIndex
import app.reader404.storage.DocRef

import android.graphics.*
import android.graphics.drawable.Drawable
import android.util.DisplayMetrics
import android.view.*
import android.widget.OverScroller
import java.util.*
import java.util.function.*
import kotlin.math.*

/** A viewport anchored to a local row; no array of all album page geometries. */
internal class GalleryCanvas(
    @JvmField val host: ImageReaderSession,
    initial: DocRef,
) : ReaderCanvasController(host.a), Drawable.Callback {
    @JvmRecord data class Cell(val page: Int, val rect: RectF, val content: RectF)

    @JvmField val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    @JvmField val gestures: GestureDetector
    @JvmField val scale: ScaleGestureDetector
    @JvmField val scroller: OverScroller
    @JvmField val cells = ArrayList<Cell>()
    @JvmField var anchor = 0
    @JvmField var focused = 0
    @JvmField var count = 1
    @JvmField var columns: Int
    @JvmField var lastScroll = 0
    @JvmField var top = 0f
    @JvmField var panX: Float
    @JvmField var zoom = 1f
    @JvmField var startOffset: Float
    @JvmField var zoomMode: String
    @JvmField val zoomTransition = ZoomTransition()
    @JvmField var crop: Boolean
    @JvmField var scaling = false
    @JvmField var multi = false
    @JvmField var touching = false
    @JvmField var restoring = true
    @JvmField var mode: PdfReadMode
    @JvmField var pageColors: PageColors? = null

    init {
        zoom = PageZoom.clamp(initial.pdfZoom)
        zoomMode =
            if (initial.pageZoomMode.isEmpty())
                (if (VideoKinds.supported(initial.name, initial.mime)) "fit" else "free")
            else initial.pageZoomMode
        panX = initial.pdfX
        startOffset = if (initial.pdfOffset.isFinite()) max(0f, initial.pdfOffset) else 0f
        columns = max(2, min(6, host.a.prefs.getInt("image_thumbnail_columns", 3)))
        crop = host.a.prefs.getBoolean("image_crop_margins", false)
        mode = PdfReadMode.from(host.a.prefs.getString("image_read_mode", "continuous"))

        setContentDescription(host.a.s(R.string.images_section))
        scroller = OverScroller(context)
        scale =
            ScaleGestureDetector(
                context,
                object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
                        cancelZoom()
                        scaling = true
                        host.video.motionStarted()
                        scroller.forceFinished(true)
                        return true
                    }

                    override fun onScale(d: ScaleGestureDetector): Boolean {
                        setZoom(zoom * d.getScaleFactor(), d.getFocusX(), d.getFocusY())
                        return true
                    }

                    override fun onScaleEnd(d: ScaleGestureDetector) {
                        scaling = false
                        if (grid()) zoom = 1f / columns
                        else if (zoom < metrics(focused).factor(PageZoom.Mode.FIT))
                            setZoom(
                                metrics(focused).factor(PageZoom.Mode.FIT),
                                d.getFocusX(),
                                d.getFocusY(),
                            )
                        invalidate()
                    }
                },
            )
        scale.setQuickScaleEnabled(false)
        gestures =
            GestureDetector(
                context,
                object : GestureDetector.SimpleOnGestureListener() {
                    override fun onDown(e: MotionEvent): Boolean {
                        scroller.forceFinished(true)
                        return true
                    }

                    override fun onScroll(
                        first: MotionEvent?,
                        e: MotionEvent,
                        dx: Float,
                        dy: Float,
                    ): Boolean {
                        if (!scaling) {
                            panX = max(0f, min(max(0f, getWidth() * zoom - getWidth()), panX + dx))
                            move(dy)
                        }
                        return true
                    }

                    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                        if (grid()) {
                            val c: Cell? = at(e.getX(), e.getY())
                            if (c != null) {
                                zoomMode = "free"
                                go(c.page)
                                zoomTo(PageZoom.Mode.FIT)
                            }
                        } else host.video.singleTap(e.getX(), e.getY())
                        return true
                    }

                    override fun onDoubleTap(e: MotionEvent): Boolean {
                        val tapped: Cell? = at(e.getX(), e.getY())
                        if (grid() && tapped != null) {
                            zoomMode = "free"
                            go(tapped.page)
                            zoomTo(PageZoom.Mode.FIT)
                        } else
                            zoomTo(
                                PageZoom.next(
                                    zoom,
                                    host.a.prefs,
                                    metrics(if (tapped == null) focused else tapped.page),
                                ),
                                e.getX(),
                                e.getY(),
                            )
                        return true
                    }

                    override fun onFling(
                        first: MotionEvent?,
                        end: MotionEvent,
                        vx: Float,
                        vy: Float,
                    ): Boolean {
                        if (first == null || scaling) return false
                        if (
                            !grid() &&
                                abs(vx) > abs(vy) * 1.3f &&
                                abs(end.getX() - first.getX()) > getWidth() * .12f &&
                                zoom <= 1.05f
                        ) {
                            host.turn(if (vx < 0) 1 else -1)
                            return true
                        }
                        if (
                            mode == PdfReadMode.PAGED &&
                                !grid() &&
                                zoom <= 1.05f &&
                                abs(vy) > abs(vx) * 1.5f &&
                                abs(end.getY() - first.getY()) > host.a.dp(40f) &&
                                (vy < 0 && top <= min(0f, getHeight() - rowHeight(focused)) + 1 ||
                                    vy > 0 && top >= -1)
                        ) {
                            host.turn(if (vy < 0) 1 else -1)
                            return true
                        }
                        lastScroll = 0
                        scroller.fling(0, 0, 0, Math.round(-vy), 0, 0, -1000000, 1000000)
                        postInvalidateOnAnimation()
                        return true
                    }
                },
            )
    }

    fun grid(): Boolean {
        return "grid".equals(zoomMode)
    }

    fun step(): Int {
        return if (grid()) columns else 1
    }

    fun gap(): Float {
        return (if (crop && !grid()) 0 else host.a.dp((if (grid()) 6 else 10).toFloat())).toFloat()
    }

    fun bounds(page: Int): PdfMargins.Bounds {
        val p: ImageReaderSession.Photo? = host.photo(page)
        return if (crop && p != null && !host.isVideo(page)) p.margins else PdfMargins.Bounds.FULL
    }

    fun ratio(page: Int): Float {
        val p: ImageReaderSession.Photo? = host.photo(page)
        val b: PdfMargins.Bounds = bounds(page)
        return if (p == null) 1.414f else p.metadata.ratio() * b.height() / b.width()
    }

    fun rowHeight(page: Int): Float {
        if (grid()) return getWidth() / columns.toFloat() * 1.25f
        val height: Float = getWidth() * ratio(page)
        return max(16f, min(2000000f, height * zoom))
    }

    fun currentPage(): Int {
        return focused
    }

    fun reindex(page: Int, n: Int, refresh: Boolean) {
        count = n
        focused = max(0, min(max(0, n - 1), page))
        anchor = focused
        if (grid()) anchor = anchor / columns * columns
        cells.clear()
        if (refresh) {
            top = 0f
            restoring = false
        }
        invalidate()
    }

    fun restorePosition(offset: Float) {
        startOffset = offset
        panX /= max(1, getWidth())
        top = 0f
        restoring = true
        invalidate()
    }

    fun preserveCentre(oldHeight: Float) {
        if (grid() || restoring || scaling) return
        for (cell in cells) if (cell.page == focused) {
            val fraction: Float = (oldHeight / 2 - cell.rect.top) / max(1f, cell.rect.height())
            anchor = focused
            top = getHeight() / 2f - fraction * rowHeight(focused)
            break
        }
    }

    fun dataChanged() {
        refreshPreset()
        preserveCentre(getHeight().toFloat())
        normalize()
        invalidate()
    }

    override fun resized(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        refreshPreset()
        if (oldWidth > 0 && !restoring) {
            panX = panX * width / oldWidth
            preserveCentre(oldHeight.toFloat())
            normalize()
        }
    }

    override fun pageTransitionReady(): Boolean = host.poster(focused) != null ||
        host.photo(focused)?.error?.isNotEmpty() == true

    fun go(page: Int) {
        if (count == 0) return
        if (kotlin.math.abs(page - focused) == 1 && !host.isVideo(page) && !host.isVideo(focused))
            beginPageTransition() else cancelPageTransition()
        cancelZoom()
        host.video.motionStarted()
        scroller.forceFinished(true)
        focused = max(0, min(count - 1, page))
        anchor = if (grid()) focused / columns * columns else focused
        top = 0f
        panX = 0f
        startOffset = 0f
        restoring = true
        host.positionChanged()
        invalidate()
    }

    fun setMode(value: PdfReadMode) {
        val page: Int = focused
        mode = value
        go(page)
    }

    fun at(x: Float, y: Float): Cell? {
        for (c in cells) if (c.rect.contains(x, y)) return c
        return null
    }

    fun metrics(page: Int): PageZoom.Metrics {
        val photo: ImageReaderSession.Photo? = host.photo(page)
        val b: PdfMargins.Bounds = bounds(page)
        val screen: DisplayMetrics = context.resources.getDisplayMetrics()
        val width: Float =
            if (photo == null) max(1, getWidth()).toFloat() else photo.metadata.width * b.width()
        val height: Float =
            if (photo == null) width * 1.414f else photo.metadata.height * b.height()
        val row: DirectoryIndex.Row? = host.row(page)
        val dpi: Float? = if (row == null) null else host.resolutions.get(row.uri)
        return PageZoom.Metrics(
            width,
            height,
            getWidth().toFloat(),
            getHeight().toFloat(),
            screen.density,
            screen.xdpi,
            if (dpi == null) 160f else dpi,
            true,
        )
    }

    fun refreshPreset() {
        val mode: PageZoom.Mode? = PageZoom.Mode.from(zoomMode)
        if (mode != null && !zoomTransition.running() && getWidth() > 0 && getHeight() > 0)
            zoom = metrics(focused).factor(mode)
    }

    fun cancelZoom() {
        if (zoomTransition.running()) {
            zoomMode = "free"
            zoomTransition.cancel()
        }
        scaling = false
    }

    fun setZoom(value: Float, x: Float, y: Float) {
        var value: Float = value
        val before: Boolean = grid()
        if (before && value > 1f / columns * 1.35f) {
            zoomMode = "free"
            value = metrics(focused).factor(PageZoom.Mode.FIT)
        } else if (!before && value < metrics(focused).factor(PageZoom.Mode.FIT) * .72f) {
            zoomMode = "grid"
            value = 1f / columns
        } else if (!before) zoomMode = "free"
        applyZoom(value, x, y, before)
    }

    fun applyZoom(value: Float, x: Float, y: Float, wasGrid: Boolean) {
        host.video.motionStarted()
        val c: Cell? = at(x, y)
        val page: Int = if (c == null) focused else c.page
        val fraction: Float = if (c == null) 0f else (y - c.rect.top) / max(1f, c.rect.height())
        val old: Float = zoom
        zoom = PageZoom.clamp(value)
        anchor = if (grid()) page / columns * columns else page
        top = y - fraction * rowHeight(anchor)
        panX =
            if (grid() != wasGrid) 0f
            else
                max(
                    0f,
                    min(
                        max(0f, getWidth() * zoom - getWidth()),
                        (panX + x) * zoom / max(PageZoom.MIN, old) - x,
                    ),
                )
        restoring = false
        normalize()
        host.positionChanged()
        invalidate()
    }

    fun zoomTo(mode: PageZoom.Mode) = zoomTo(mode, getWidth() / 2f, getHeight() / 2f, focused)

    fun zoomTo(mode: PageZoom.Mode, x: Float, y: Float) {
        val tapped: Cell? = at(x, y)
        zoomTo(mode, x, y, if (tapped == null) focused else tapped.page)
    }

    fun zoomTo(mode: PageZoom.Mode, x: Float, y: Float, page: Int) {
        var x: Float = x
        var y: Float = y
        cancelZoom()
        var c: Cell? = null
        for (candidate in cells) if (candidate.page == page) {
            c = candidate
            break
        }
        var fraction: Float = if (c == null) .5f else (y - c.rect.top) / max(1f, c.rect.height())
        var sourceX: Float =
            if (c == null) .5f else (x - c.content.left) / max(1f, c.content.width())
        if (mode == PageZoom.Mode.FIT) {
            fraction = .5f
            sourceX = .5f
            x = getWidth() / 2f
            y = getHeight() / 2f
        }
        val focusX: Float = x
        val focusY: Float = y
        val vertical: Float = fraction
        val horizontal: Float = sourceX
        anchor = page
        focused = anchor
        val from: Float = zoom
        val to: Float = metrics(page).factor(mode)
        zoomMode = mode.id
        scaling = true
        restoring = false
        scroller.forceFinished(true)
        host.video.motionStarted()
        zoomTransition.start(
            context,
            from,
            to,
            Consumer { value: Float ->
                if (host.closed) return@Consumer
                zoom = value
                anchor = page
                top = focusY - vertical * rowHeight(page)
                val width: Float = getWidth() * zoom
                val centered: Float = max(0f, (getWidth() - width) / 2)
                panX =
                    max(
                        0f,
                        min(
                            max(0f, width - getWidth()),
                            centered + horizontal * width - focusX,
                        ),
                    )
                normalize()
                invalidate()
            },
            Runnable {
                scaling = false
                if (!host.closed) {
                    refreshPreset()
                    host.positionChanged()
                    invalidate()
                }
            },
        )
    }

    fun thumbnails() {
        cancelZoom()
        val page: Int = focused
        zoomMode = "grid"
        zoom = 1f / columns
        anchor = page / columns * columns
        top = 0f
        panX = 0f
        restoring = false
        normalize()
        host.video.motionStarted()
        host.positionChanged()
        invalidate()
    }

    fun move(dy: Float) {
        host.video.motionStarted()
        top -= dy
        restoring = false
        normalize()
        host.positionChanged()
        invalidate()
    }

    fun normalize() {
        if (getWidth() == 0 || count == 0) return
        if (mode == PdfReadMode.PAGED && !grid()) {
            anchor = focused
            val h: Float = rowHeight(anchor)
            top = max(min(0f, getHeight() - h), min(0f, top))
            return
        }
        val step: Int = step()
        anchor = max(0, min(count - 1, anchor))
        if (grid()) anchor = anchor / columns * columns
        var walked: Int = 0
        while (top + rowHeight(anchor) + gap() < 0 && anchor + step < count && walked++ < 64) {
            top += rowHeight(anchor) + gap()
            anchor += step
        }
        while (top > 0 && anchor >= step && walked++ < 128) {
            anchor -= step
            top -= rowHeight(anchor) + gap()
        }
        if (walked >= 64 && top < -getHeight() * 4f) {
            val skip: Int =
                min(
                    (count - 1 - anchor) / step,
                    max(0, (-top / (rowHeight(anchor) + gap())).toInt()),
                )
            anchor += skip * step
            top += skip * (rowHeight(anchor) + gap())
        }
        if (anchor == 0)
            top = min(if (grid()) 0f else max(0f, (getHeight() - rowHeight(0)) / 2), top)
        if (anchor + step >= count) top = max(min(0f, getHeight() - rowHeight(anchor)), top)
    }

    override fun draw(canvas: Canvas) {
        canvas.drawColor(host.a.bg)
        if (count == 0 || getWidth() == 0) return
        if (restoring && host.photo(anchor) != null) {
            top = -startOffset * rowHeight(anchor)
            if (!grid() && mode == PdfReadMode.CONTINUOUS && startOffset == 0f)
                top = max(0f, (getHeight() - rowHeight(anchor)) / 2)
            panX = max(0f, min(getWidth() * zoom - getWidth(), panX * getWidth()))
            restoring = false
        }
        normalize()
        cells.clear()
        val grid: Boolean = grid()
        val h: Float = getHeight().toFloat()
        val step: Int = step()
        var start: Int = anchor
        var y: Float = top
        val preload: Int = ImageSettings.preload(host.a.prefs)
        val margin: Float = preload * h
        // Walk backwards by at most the configured viewport margin, independent of album size.
        var visited: Int = 0
        if (mode != PdfReadMode.PAGED || grid)
            while (y > -margin && start >= step && visited++ < 96) {
                start -= step
                y -= rowHeight(start) + gap()
            }
        val requests: MutableList<ImageReaderSession.Want> = ArrayList<ImageReaderSession.Want>()
        var closest = Float.MAX_VALUE
        var center: Int = focused
        var row: Int = start
        while (row < count && y < h + margin && visited++ < 256) {
            val rh: Float = rowHeight(row)
            var col: Int = 0
            while (col < step && row + col < count) {
                val page: Int = row + col
                val cw: Float = if (grid) getWidth() / columns.toFloat() else getWidth() * zoom
                val left: Float = if (grid) col * cw else max(0f, (getWidth() - cw) / 2) - panX
                var cellTop: Float = y
                if (mode == PdfReadMode.PAGED && !grid && rh < h) cellTop += (h - rh) / 2
                val rect: RectF =
                    RectF(
                        left + (if (grid) gap() / 2 else 0f),
                        cellTop,
                        left + cw - (if (grid) gap() / 2 else 0f),
                        cellTop + rh - (if (grid) gap() else 0f),
                    )
                val content: RectF = RectF(rect)
                if (grid || host.isVideo(page)) {
                    if (grid) content.bottom -= host.a.dp(22f).toFloat()
                    val ratio: Float = ratio(page)
                    val fit: Float = min(content.width(), content.height() / ratio)
                    val ch: Float = fit * ratio
                    val cx: Float = content.centerX()
                    val cy: Float = content.centerY()
                    content.set(cx - fit / 2, cy - ch / 2, cx + fit / 2, cy + ch / 2)
                }
                val visible: Boolean = rect.bottom > 0 && rect.top < h
                if (visible) {
                    val cell: Cell = Cell(page, rect, content)
                    cells.add(cell)
                    val distance: Float =
                        if (content.contains(getWidth() / 2f, h / 2)) -1f
                        else
                            hypot(content.centerY() - h / 2, content.centerX() - getWidth() / 2f)
                                .toFloat()
                    if (distance < closest) {
                        closest = distance
                        center = page
                    }
                    paint.colorFilter = null
                    paint.setColor(host.a.surface)
                    canvas.drawRect(rect, paint)
                    val photo: ImageReaderSession.Photo? = host.photo(page)
                    val colors = pageColors.takeIf { !host.isVideo(page) && photo?.metadata?.animated == false }
                    if (colors != null) {
                        paint.color = colors.background
                        canvas.drawRect(content, paint)
                    }
                    paint.setColor(host.a.muted)
                    val poster: ImageCodec.Raster? = host.poster(page)
                    val region: ImageCodec.Raster? = host.region(page)
                    paint.colorFilter = colors?.filter
                    if (poster != null) draw(canvas, poster, content, bounds(page))
                    if (region != null && !grid) draw(canvas, region, content, bounds(page))
                    paint.colorFilter = null
                    if (photo != null && !photo.error.isEmpty()) {
                        paint.setTextSize(host.a.dp(14f).toFloat())
                        canvas.drawText(
                            host.a.s(R.string.image_invalid),
                            rect.left + host.a.dp(8f),
                            max(host.a.dp(24f).toFloat(), rect.centerY()),
                            paint,
                        )
                    }
                    if (host.isVideo(page) && grid) {
                        paint.setColor(-0x45000000)
                        canvas.drawRect(
                            content.left,
                            content.bottom - host.a.dp(24f),
                            content.right,
                            content.bottom,
                            paint,
                        )
                        paint.setColor(Color.WHITE)
                        paint.setTextSize(host.a.dp(12f).toFloat())
                        val duration: String? =
                            if (photo == null || photo.duration <= 0) ""
                            else GalleryVideo.clock(photo.duration)
                        canvas.drawText(
                            "▶ " + duration,
                            content.left + host.a.dp(4f),
                            content.bottom - host.a.dp(6f),
                            paint,
                        )
                    }
                    if (grid) {
                        paint.setTextSize(host.a.dp(12f).toFloat())
                        paint.setColor(host.a.muted)
                        canvas.drawText(
                            (page + 1).toString(),
                            rect.left + host.a.dp(4f),
                            rect.bottom - host.a.dp(4f),
                            paint,
                        )
                    }
                }
                val area: RectF = RectF(0f, 0f, 1f, 1f)
                val cropBounds: PdfMargins.Bounds = bounds(page)
                if (visible && !grid) {
                    val clip: RectF = RectF(content)
                    if (clip.intersect(0f, 0f, getWidth().toFloat(), h)) {
                        area.set(
                            cropBounds.left +
                                (clip.left - content.left) / content.width() * cropBounds.width(),
                            cropBounds.top +
                                (clip.top - content.top) / content.height() * cropBounds.height(),
                            cropBounds.left +
                                (clip.right - content.left) / content.width() * cropBounds.width(),
                            cropBounds.top +
                                (clip.bottom - content.top) / content.height() *
                                    cropBounds.height(),
                        )
                    }
                }
                val visibleW: Float =
                    max(0f, min(content.right, getWidth().toFloat()) - max(content.left, 0f))
                val visibleH: Float = max(0f, min(content.bottom, h) - max(content.top, 0f))
                val pixels: Int =
                    if (visible)
                        max(
                            4096,
                            min(
                                    ImageCodec.MAX_PIXELS.toDouble(),
                                    visibleW.toDouble() * visibleH * 1.3,
                                )
                                .toInt(),
                        )
                    else 60000
                requests.add(ImageReaderSession.Want(page, area, pixels, visible))
                col++
            }
            if (mode == PdfReadMode.PAGED && !grid) break
            y += rh + gap()
            row += step
        }
        focused = center
        val animation: ImageCodec.Animation? = host.animation
        if (
            animation != null &&
                host.foreground &&
                host.animationsEnabled &&
                !grid &&
                center == host.animationPage
        )
            for (c in cells) if (c.page == center) {
                canvas.save()
                canvas.clipRect(c.content)
                val destination: RectF =
                    destination(RectF(0f, 0f, 1f, 1f), c.content, bounds(center))
                canvas.translate(destination.left, destination.top)
                val b: Rect = animation.drawable.bounds
                canvas.scale(
                    destination.width() / max(1, b.width()),
                    destination.height() / max(1, b.height()),
                )
                animation.drawable.draw(canvas)
                canvas.restore()
                break
            }
        if (mode == PdfReadMode.PAGED && !grid)
            for (delta in 1..preload) for (direction in intArrayOf(-1, 1)) {
                val nearby: Int = center + delta * direction
                if (nearby >= 0 && nearby < count)
                    requests.add(
                        ImageReaderSession.Want(nearby, RectF(0f, 0f, 1f, 1f), 60000, false)
                    )
            }
        var visiblePixels: Long = 0
        for (w in requests) if (w.visible) visiblePixels += w.pixels.toLong()
        if (visiblePixels > 3000000) {
            val factor: Float = 3000000f / visiblePixels
            for (i in 0 until requests.size) {
                val w: ImageReaderSession.Want = requests.get(i)
                if (w.visible)
                    requests.set(
                        i,
                        ImageReaderSession.Want(
                            w.page,
                            w.area,
                            max(1024, (w.pixels * factor).toInt()),
                            true,
                        ),
                    )
            }
        }
        val middle: Int = center
        requests.sortWith(
            Comparator.comparingInt<ImageReaderSession.Want>(
                    ToIntFunction { w: ImageReaderSession.Want -> if (w.visible) 0 else 1 }
                )
                .thenComparingInt(
                    ToIntFunction { w: ImageReaderSession.Want -> abs(w.page - middle) }
                )
        )
        val bounded: MutableList<ImageReaderSession.Want> = ArrayList<ImageReaderSession.Want>()
        var budget: Long = 0
        for (w in requests) {
            val cost: Long = min(120000, w.pixels).toLong()
            if (bounded.size >= 128 || !w.visible && budget + cost > 2700000) continue
            bounded.add(w)
            budget += cost
        }
        host.wanted(bounded, center)
    }

    fun colors(value: PageColors?) {
        pageColors = value
        cancelPageTransition()
        invalidate()
    }

    fun draw(canvas: Canvas, raster: ImageCodec.Raster, content: RectF, crop: PdfMargins.Bounds) {
        if (raster.bitmap.isRecycled) return
        canvas.save()
        canvas.clipRect(content)
        canvas.drawBitmap(raster.bitmap, null, destination(raster.area, content, crop), paint)
        canvas.restore()
    }

    @JvmOverloads
    fun save(ref: DocRef, page: Int = focused) {
        ref.pdfZoom = zoom
        ref.pageZoomMode = zoomMode
        ref.pdfPage = if (host.comic == null) 0 else page
        ref.pdfX = panX / max(1, getWidth())
        for (c in cells) if (c.page == page) {
            ref.pdfOffset = max(0f, -c.rect.top / max(1f, c.rect.height()))
            break
        }
    }

    override fun touch(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) cancelPageTransition()
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            cancelZoom()
            multi = false
            touching = true
        }
        if (
            event.getActionMasked() == MotionEvent.ACTION_UP ||
                event.getActionMasked() == MotionEvent.ACTION_CANCEL
        )
            touching = false
        if (event.getPointerCount() > 1) multi = true
        scale.onTouchEvent(event)
        if (!scale.isInProgress() && !multi) gestures.onTouchEvent(event)
        if (
            (event.getActionMasked() == MotionEvent.ACTION_UP ||
                event.getActionMasked() == MotionEvent.ACTION_CANCEL) && !scaling
        ) {
            normalize()
            invalidate()
        }
        return true
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            val y: Int = scroller.getCurrY()
            move((y - lastScroll).toFloat())
            lastScroll = y
            postInvalidateOnAnimation()
        }
    }

    override fun invalidateDrawable(d: Drawable) {
        postInvalidateOnAnimation()
    }

    override fun scheduleDrawable(d: Drawable, what: Runnable, `when`: Long) {
        postDelayed(what, max(0, `when` - android.os.SystemClock.uptimeMillis()))
    }

    override fun unscheduleDrawable(d: Drawable, what: Runnable) {
        removeCallbacks(what)
    }

    override fun accessibilityTurn(direction: Int): Boolean {
        if (mode == PdfReadMode.PAGED || grid()) host.turn(direction)
        else move(direction * getHeight() * .8f)
        return true
    }

    override fun detached() {
        cancelZoom()
        touching = false
        multi = false
        scroller.forceFinished(true)
        host.video.motionStarted()
    }

    override fun close() {
        super.close()
        zoomTransition.close()
        cells.clear()
    }

    companion object {
        @JvmStatic
        fun destination(area: RectF, content: RectF, crop: PdfMargins.Bounds): RectF {
            return RectF(
                content.left + (area.left - crop.left) / crop.width() * content.width(),
                content.top + (area.top - crop.top) / crop.height() * content.height(),
                content.left + (area.right - crop.left) / crop.width() * content.width(),
                content.top + (area.bottom - crop.top) / crop.height() * content.height(),
            )
        }
    }
}
