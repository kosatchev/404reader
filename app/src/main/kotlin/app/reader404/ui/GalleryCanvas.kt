package app.reader404.ui
import app.reader404.reader.ContentRotation

import app.reader404.reader.LayoutPinch

import app.reader404.R
import app.reader404.formats.PdfMargins
import app.reader404.formats.PdfReadMode
import app.reader404.media.ImageCodec
import app.reader404.media.ImageSettings
import app.reader404.media.VideoKinds
import app.reader404.reader.PageLayouts
import app.reader404.reader.PageZoom
import app.reader404.reader.PageColors
import app.reader404.reader.ThumbnailGrid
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
    private val playbackCenterMotion = ZoomTransition()
    private var playbackTarget = -1
    private var playbackCenterPosted = false
    val playbackMoving get() = playbackTarget >= 0 || playbackCenterMotion.running()
    private val startPlaybackCenter = Runnable {
        playbackCenterPosted = false
        val page = playbackTarget
        if (page !in 0 until count || host.photo(page) == null) return@Runnable
        val height = rowHeight(page)
        val padding = if (mode == PdfReadMode.PAGED && height < getHeight()) (getHeight() - height) / 2 else 0f
        val from = (cells.firstOrNull { it.page == page }?.rect?.top ?: top) - padding
        val fromPan = panX
        playbackCenterMotion.settle(context, 0f, 1f, 1f, { value ->
            anchor = page
            val currentHeight = rowHeight(page)
            val targetTop = if (mode == PdfReadMode.PAGED) min(0f, (getHeight() - currentHeight) / 2)
                else (getHeight() - currentHeight) / 2
            top = from + (targetTop - from) * value
            panX = fromPan + (max(0f, (getWidth() * zoom - getWidth()) / 2) - fromPan) * value
            restoring = false
            invalidate()
        }, { playbackTarget = -1; invalidate() })
    }

    fun cancelPlaybackCenter() {
        host.ui.removeCallbacks(startPlaybackCenter)
        playbackCenterPosted = false
        playbackTarget = -1
        playbackCenterMotion.cancel()
    }

    fun centerForPlayback(page: Int) {
        if (page !in 0 until count) return
        go(page)
        playbackTarget = page
        invalidate()
    }
    @JvmField var crop: Boolean
    @JvmField var scaling = false
    @JvmField var multi = false
    @JvmField var touching = false
    @JvmField var restoring = true
    @JvmField var mode: PdfReadMode
    @JvmField var pageColors: PageColors? = null
    private var pinchLayout: LayoutPinch? = null
    private var pinchWasGrid = false
    private var dragPage = -1
    private var dragPrevious = -1
    private var dragPreviousRect = RectF()
    @JvmField var thumbnailTransition: ThumbnailTransition? = null
    internal var thumbnailReflow: ThumbnailReflow? = null
        private set
    private var pinching = false
    private var pinchPage = -1
    private var pinchFraction = .5f
    private var pinchSourceX = .5f
    private var pinchStartZoom = 1f
    private var pinchStartSpan = 0f
    private var pinchX = 0f
    private var pinchY = 0f
    private var pinchPath: ThumbnailTransition? = null
    private val pinchVelocity = GestureVelocity()
    private var overviewFocus = -1
    private var thumbnailKey: ThumbnailGrid.Viewport? = null
    @JvmField var thumbnailPages = IntRange.EMPTY
    private var thumbnailScheduled = false
    private val prepareThumbnails = Runnable {
        thumbnailScheduled = false
        if (!host.closed && host.foreground && !grid() && !touching && !scaling &&
            scroller.isFinished && !pageMotionActive) prepareThumbnailWindow()
    }

    private fun gridRow(page: Int): Int = page / columns
    private fun gridFirst(row: Int): Int = (row.toLong() * columns).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    private fun rowStart(page: Int): Int = if (grid()) gridFirst(gridRow(page)) else page
    private fun nextRow(page: Int): Int = if (grid()) gridFirst(gridRow(page) + 1) else page + 1
    private fun previousRow(page: Int): Int = if (grid()) rowStart(page - 1) else page - 1

    init {
        zoom = PageZoom.clamp(initial.pdfZoom)
        zoomMode =
            if (initial.pageZoomMode.isEmpty())
                (if (VideoKinds.supported(initial.name, initial.mime)) "fit" else "free")
            else initial.pageZoomMode
        panX = initial.pdfX
        startOffset = if (initial.pdfOffset.isFinite()) max(0f, initial.pdfOffset) else 0f
        columns = PageLayouts.initialColumns(host.a.prefs)
        if (grid()) zoom = 1f / columns
        crop = host.a.prefs.getBoolean("image_crop_margins", false)
        mode = PdfReadMode.from(host.a.prefs.getString("image_read_mode", "continuous"))

        setContentDescription(host.a.s(R.string.images_section))
        scroller = OverScroller(context)
        scale =
            ScaleGestureDetector(
                context,
                object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
                        if (!pinching) {
                            beginPinch(d.focusX, d.focusY, d.currentSpan.coerceAtLeast(1f))
                            pinchVelocity.start(d.eventTime, pinchLayout?.distance ?: 0f)
                        }
                        return true
                    }

                    override fun onScale(d: ScaleGestureDetector): Boolean {
                        return true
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
                                    mode == PdfReadMode.CONTINUOUS,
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
        return host.pageBounds(page, crop)
    }

    fun ratio(page: Int): Float {
        val p: ImageReaderSession.Photo? = host.photo(page)
        val b: PdfMargins.Bounds = bounds(page)
        val ratio = if (p == null) 1.414f else p.metadata.ratio() * b.height() / b.width()
        return if (rotated(page)) 1f / ratio else ratio
    }

    fun rotated(page: Int): Boolean {
        val photo = host.photo(page) ?: return false
        val key = if (host.isVideo(page) || photo.metadata.animated) ContentRotation.MEDIA else ContentRotation.IMAGES
        if (!host.a.prefs.getBoolean(key, false)) return false
        val crop = bounds(page)
        return ContentRotation.needed(photo.metadata.width * crop.width(), photo.metadata.height * crop.height(),
            getWidth().toFloat(), getHeight().toFloat())
    }

    private inline fun inContent(canvas: Canvas, content: RectF, rotated: Boolean, draw: (RectF) -> Unit) {
        val saved = canvas.save()
        try {
            canvas.clipRect(content)
            if (rotated) {
                canvas.translate(content.right, content.top)
                canvas.rotate(90f)
                draw(RectF(0f, 0f, content.height(), content.width()))
            } else draw(content)
        } finally { canvas.restoreToCount(saved) }
    }

    fun rowHeight(page: Int): Float {
        if (grid()) return min(getWidth() / columns.toFloat() * 1.25f, max(1f, (getHeight() - gap() * 2) * .5f))
        val height: Float = getWidth() * ratio(page)
        return max(16f, min(2000000f, height * zoom))
    }

    fun currentPage(): Int {
        return focused
    }

    fun reindex(page: Int, n: Int, refresh: Boolean) {
        if (thumbnailTransition != null || thumbnailReflow != null) cancelZoom()
        count = n
        focused = max(0, min(max(0, n - 1), page))
        overviewFocus = if (grid()) focused else -1
        anchor = focused
        if (grid()) anchor = rowStart(anchor)
        cells.clear()
        if (refresh) {
            top = 0f
            restoring = false
        }
        invalidate()
    }

    fun restoreGridRow(y: Float) {
        if (!grid()) return
        top = y
        restoring = false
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
        thumbnailTransition?.let { motion ->
            if (!pinching && !motion.returning) {
                motion.grid = thumbnailScene(motion.page)
                motion.grid.firstOrNull { it.page == motion.page }?.content?.let(motion::retarget)
            }
        }
        invalidate()
    }

    override fun resized(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        if (thumbnailTransition != null || thumbnailReflow != null) cancelZoom()
        refreshPreset()
        if (oldWidth > 0 && !restoring) {
            panX = panX * width / oldWidth
            preserveCentre(oldHeight.toFloat())
            normalize()
        }
    }

    override fun pageTransitionReady(): Boolean = host.poster(focused) != null ||
        host.photo(focused)?.error?.isNotEmpty() == true

    override fun preparePageDrag(direction: Int): Boolean {
        dragPage = -1
        val page = host.swipeTarget(direction) ?: return false
        if (page !in 0 until count) return false
        dragPage = page
        dragPrevious = focused
        dragPreviousRect = readingContentRect(focused)
        return true
    }

    override fun pageDragCommand(direction: Int): Runnable? =
        if (dragPage in 0 until count) host.swipeCommand(dragPage) else null

    override fun pageDragStarted() { host.video.motionStarted() }

    override fun pageDragFinished() { dragPage = -1; dragPrevious = -1 }

    override fun drawPreviousPage(canvas: Canvas) {
        canvas.drawColor(host.a.bg)
        if (dragPrevious in 0 until count) drawCachedPage(canvas, dragPrevious, dragPreviousRect)
    }

    override fun drawPageNeighbor(canvas: Canvas) {
        val page = dragPage
        if (page !in 0 until count) return
        canvas.drawColor(host.a.bg)
        val width = getWidth() * zoom
        val height = rowHeight(page)
        val left = max(0f, (getWidth() - width) / 2)
        val top = max(0f, (getHeight() - height) / 2)
        val content = RectF(left, top, left + width, top + height)
        drawCachedPage(canvas, page, content)
    }

    private fun drawCachedPage(canvas: Canvas, page: Int, content: RectF, alpha: Int = 255) {
        val previousAlpha = paint.alpha
        val photo = host.photo(page)
        val colors = pageColors?.takeIf { !host.isVideo(page) && photo?.metadata?.animated == false && it.accepts(photo.monochrome) }
        paint.colorFilter = null
        paint.color = colors?.background ?: host.a.surface
        paint.alpha = alpha
        canvas.drawRect(content, paint)
        paint.colorFilter = colors?.filter
        host.poster(page)?.let { draw(canvas, it, content, bounds(page), rotated(page)) }
        host.region(page)?.let { draw(canvas, it, content, bounds(page), rotated(page)) }
        paint.colorFilter = null
        paint.alpha = previousAlpha
    }

    private fun drawAnimation(canvas: Canvas, page: Int, content: RectF) {
        val animation = host.animation ?: return
        if (!host.foreground || !host.animationsEnabled || grid() || page != host.animationPage) return
        inContent(canvas, content, rotated(page)) { original ->
            val destination = destination(RectF(0f, 0f, 1f, 1f), original, bounds(page))
            canvas.translate(destination.left, destination.top)
            val bounds = animation.drawable.bounds
            canvas.scale(destination.width() / max(1, bounds.width()), destination.height() / max(1, bounds.height()))
            animation.drawable.draw(canvas)
        }
    }

    fun go(page: Int) {
        if (count == 0) return
        val page = page.coerceIn(0, count - 1)
        cancelZoom()
        if (kotlin.math.abs(page - focused) == 1 && !host.isVideo(page) && !host.isVideo(focused)) {
            if (mode == PdfReadMode.PAGED && !grid())
                beginDirectPageTransition(page.compareTo(focused)) {
                    dragPrevious = focused
                    dragPreviousRect = readingContentRect(focused)
                }
            else beginPageTransition()
        } else cancelPageTransition()
        host.video.motionStarted()
        scroller.forceFinished(true)
        focused = max(0, min(count - 1, page))
        overviewFocus = if (grid()) focused else -1
        anchor = rowStart(focused)
        top = 0f
        panX = 0f
        startOffset = 0f
        restoring = true
        host.positionChanged()
        invalidate()
    }

    fun setMode(value: PdfReadMode) {
        host.playback.cancel()
        val page: Int = focused
        mode = value
        if (value == PdfReadMode.PAGED && PageZoom.Mode.from(zoomMode) in PageZoom.stripModes) {
            zoomMode = PageZoom.Mode.FIT.id
            zoom = metrics(page).factor(PageZoom.Mode.FIT)
        }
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
        cancelPlaybackCenter()
        val reflow = thumbnailReflow
        thumbnailReflow = null
        val hadTransition = thumbnailTransition != null
        if (zoomTransition.running()) {
            if (thumbnailTransition == null && reflow == null) zoomMode = "free"
            zoomTransition.cancel()
        }
        if (reflow != null) adoptReflow(reflow, reflow.nearest())
        pinching = false
        pinchPage = -1
        pinchPath = null
        pinchVelocity.clear()
        pinchLayout = null
        scaling = false
        thumbnailTransition = null
        if (hadTransition || reflow != null) overviewMotion(false)
    }

    fun beginPinch(x: Float, y: Float, span: Float) {
        pinchWasGrid = grid()
        cancelZoom()
        cancelPageTransition()
        val cell = at(x, y)
        pinchPage = cell?.page ?: focused
        pinchFraction = if (cell == null) .5f else ((y - cell.content.top) / cell.content.height().coerceAtLeast(1f)).coerceIn(0f, 1f)
        pinchSourceX = if (cell == null) .5f else ((x - cell.content.left) / cell.content.width().coerceAtLeast(1f)).coerceIn(0f, 1f)
        pinching = true
        pinchStartZoom = zoom
        pinchStartSpan = span.coerceAtLeast(1f)
        pinchX = x
        pinchY = y
        scaling = true
        host.video.motionStarted()
        scroller.forceFinished(true)
        val density = context.resources.displayMetrics.density
        pinchLayout = LayoutPinch(zoom, pinchStartSpan / density,
            metrics(pinchPage).factor(PageZoom.Mode.FIT), min(getWidth(), getHeight()) / density,
            mode == PdfReadMode.CONTINUOUS, PageLayouts.strips(PageZoom.preferences(context)),
            PageLayouts.columns(PageZoom.preferences(context)), columns, if (pinchWasGrid) columns else null)
        if (pinchWasGrid && count > 0) {
            val page = pinchPage
            val centre = thumbnailCell(page, anchor, top).frame.centerY()
            focused = page
            overviewFocus = page
            thumbnailReflow = ThumbnailReflow(page, columns, PageLayouts.columns(host.a.prefs)) {
                reflowScene(it, page, centre)
            }.also { it.update(0f) }
            overviewMotion(true)
        }
        if (!pinchWasGrid) (pinchLayout?.closing as? LayoutPinch.Target.Grid)?.let { columns = it.columns }
        prepareThumbnailWindow()
        if (!pinchWasGrid && pinchLayout?.closing is LayoutPinch.Target.Grid &&
            pinchLayout?.origin == zoom) capturePinchPath()
    }

    private fun capturePinchPath() {
        if (PageLayouts.columns(PageZoom.preferences(context)).isEmpty()) return
        val scene = thumbnailScene(pinchPage)
        scene.firstOrNull { it.page == pinchPage }?.let { cell ->
            pinchPath = ThumbnailTransition(pinchPage, readingContentRect(pinchPage), cell.content).also { it.grid = scene }
        }
    }

    private fun prepareThumbnailWindow() {
        if (PageLayouts.columns(PageZoom.preferences(context)).isEmpty()) return
        if (count <= 0 || grid() || getWidth() <= 0 || getHeight() <= 0) return
        val gap = host.a.dp(6f).toFloat()
        val height = min(getWidth() / columns.toFloat() * 1.25f, max(1f, (getHeight() - gap * 2) * .5f))
        val page = if (pinching && pinchPage >= 0) pinchPage else focused
        thumbnailPages = ThumbnailGrid.window(page, count, columns, getHeight().toFloat()) { _, _ -> height + gap }
        thumbnailKey = ThumbnailGrid.Viewport(page, count, columns, getWidth(), getHeight(), crop)
        invalidate()
    }

    private fun prepareThumbnailsWhenSettled() {
        if (grid()) { thumbnailPages = IntRange.EMPTY; thumbnailKey = null; return }
        val key = ThumbnailGrid.Viewport(focused, count, columns, getWidth(), getHeight(), crop)
        if (thumbnailKey == key) return
        thumbnailPages = IntRange.EMPTY
        if (!thumbnailScheduled && attachedToUi() && host.foreground && !touching && !scaling &&
            scroller.isFinished && !pageMotionActive) {
            thumbnailScheduled = true
            postDelayed(prepareThumbnails, 150)
        }
    }

    fun endPinch(x: Float, y: Float) {
        finishPinch(x, y, true)
    }

    private fun finishPinch(x: Float, y: Float, allowOverview: Boolean, time: Long = android.os.SystemClock.uptimeMillis()) {
        val page = if (pinchPage >= 0) pinchPage else focused
        val policy = pinchLayout ?: return
        val velocity = pinchVelocity.velocity(time)
        val target = policy.finish(velocity, !allowOverview)
        val overlayVelocity = policy.overlayVelocity(velocity)
        pinchVelocity.clear()
        if (pinchWasGrid && grid()) {
            pinching = false
            val reflow = thumbnailReflow
            if (target is LayoutPinch.Target.Scale) zoomTo(target.mode)
            else if (reflow != null) finishReflow(reflow,
                (target as? LayoutPinch.Target.Grid)?.columns ?: reflow.initialColumns)
            else { scaling = false; zoom = 1f / columns; invalidate() }
            pinchWasGrid = false
            pinchPage = -1
            pinchPath = null
            pinchLayout = null
            return
        }
        pinching = false
        pinchPage = -1
        scaling = false
        focused = page
        val retreat = thumbnailTransition
        when (target) {
            is LayoutPinch.Target.Grid -> {
                columns = target.columns
                PageLayouts.rememberColumns(PageZoom.preferences(context), target.columns)
                openThumbnails(page, overlayVelocity)
            }
            is LayoutPinch.Target.Scale -> animateZoom(target.mode, x, y, page, null)
            null -> if (policy.returning) animateZoom(policy.returnMode, x, y, page, retreat,
                overlayVelocity, policy.origin)
            else {
                if (thumbnailTransition != null) { thumbnailTransition = null; overviewMotion(false) }
                host.positionChanged(); invalidate()
            }
        }
        pinchPath = null
        pinchLayout = null
    }

    fun setZoom(value: Float, x: Float, y: Float) {
        var value: Float = value
        val before: Boolean = grid()
        if (!pinching) overviewFocus = -1
        if (pinching && pinchWasGrid) {
            pinchLayout?.update(value)
            zoom = PageZoom.clamp(value)
            thumbnailReflow?.update(pinchLayout?.progress ?: 0f)
            invalidate()
            return
        }
        if (pinching && !before) {
            val policy = pinchLayout ?: return
            zoomMode = "free"
            val next = policy.update(value)
            if (policy.thumbnailProgress > 0f && pinchPath == null) {
                applyZoom(policy.origin, pinchX, pinchY, false)
                capturePinchPath()
            }
            val locked = policy.returning
            applyZoom(next, if (locked) pinchX else x, if (locked) pinchY else y, false)
            updatePinchTransition()
            return
        }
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
        val page: Int = if (pinching) pinchPage else if (c == null) focused else c.page
        val fraction: Float = if (pinching) pinchFraction else if (c == null) 0f else (y - c.rect.top) / max(1f, c.rect.height())
        val old: Float = zoom
        zoom = PageZoom.clamp(value)
        anchor = rowStart(page)
        if (pinching) focused = page
        top = y - fraction * rowHeight(anchor)
        panX =
            if (grid()) 0f
            else if (pinching) max(0f, min(max(0f, getWidth() * zoom - getWidth()),
                max(0f, (getWidth() - getWidth() * zoom) / 2) + pinchSourceX * getWidth() * zoom - x))
            else if (grid() != wasGrid) 0f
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
        if (!pinching) host.positionChanged()
        invalidate()
    }

    fun zoomTo(mode: PageZoom.Mode) = zoomTo(mode, getWidth() / 2f, getHeight() / 2f, focused)

    fun zoomTo(mode: PageZoom.Mode, x: Float, y: Float) {
        val tapped: Cell? = at(x, y)
        zoomTo(mode, x, y, if (tapped == null) focused else tapped.page)
    }

    fun zoomTo(mode: PageZoom.Mode, x: Float, y: Float, page: Int) = animateZoom(mode, x, y, page, null)

    private fun animateZoom(mode: PageZoom.Mode, x: Float, y: Float, page: Int, retreat: ThumbnailTransition?, velocity: Float = 0f, returnZoom: Float? = null) {
        var x: Float = x
        var y: Float = y
        val origin = returnZoom ?: if (retreat != null) pinchLayout?.origin else null
        cancelZoom()
        overviewFocus = -1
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
        if (retreat != null) {
            fraction = pinchFraction
            sourceX = pinchSourceX
            x = pinchX
            y = pinchY
        }
        val focusX: Float = x
        val focusY: Float = y
        val vertical: Float = fraction
        val horizontal: Float = sourceX
        anchor = page
        focused = anchor
        val from: Float = zoom
        val to: Float = origin ?: metrics(page).factor(mode)
        zoomMode = if (origin == null || PageZoom.same(to, metrics(page).factor(mode))) mode.id else "free"
        scaling = true
        restoring = false
        scroller.forceFinished(true)
        host.video.motionStarted()
        val returning = retreat
        val startProgress = returning?.progress ?: 0f
        if (returning != null) returning.returning = true
        if (returning != null) { thumbnailTransition = returning; overviewMotion(true) }
        val frame = Consumer { value: Float ->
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
                returning?.let {
                    val fraction = if (abs(to - from) < .00001f) 1f else ((value - from) / (to - from)).coerceIn(0f, 1f)
                    it.progress = startProgress * (1f - fraction)
                }
                invalidate()
            }
        val finished = Runnable {
                scaling = false
                if (returning != null) { thumbnailTransition = null; overviewMotion(false) }
                if (!host.closed) {
                    refreshPreset()
                    host.positionChanged()
                    invalidate()
                }
            }
        if (returning != null) zoomTransition.settle(context, from, to, startProgress, frame, finished,
            -velocity * to)
        else zoomTransition.start(context, from, to, frame, finished)
    }

    fun thumbnails() {
        openThumbnails(focused)
    }

    fun thumbnails(columns: Int) {
        PageLayouts.rememberColumns(PageZoom.preferences(context), columns)
        val page = focused
        val from = if (grid()) gridContentRect(page) else null
        this.columns = columns.coerceIn(2, 5)
        openThumbnails(page, source = from)
    }

    private fun openThumbnails(page: Int, velocity: Float = 0f, source: RectF? = null) {
        val held = thumbnailTransition
        cancelZoom()
        cancelPageTransition()
        if (count == 0 || getWidth() <= 0 || getHeight() <= 0 || grid() && source == null) return
        val from = source ?: readingContentRect(page)
        zoomMode = "grid"
        zoom = 1f / columns
        val position = thumbnailPosition(page)
        anchor = position.first
        top = position.top
        panX = 0f
        restoring = false
        focused = page
        overviewFocus = page
        normalize()
        host.video.motionStarted()
        val motion = held ?: ThumbnailTransition(page, from, gridContentRect(page))
        motion.retarget(gridContentRect(page))
        motion.grid = thumbnailScene(page)
        thumbnailTransition = motion
        scaling = true
        overviewMotion(true)
        host.positionChanged()
        zoomTransition.settle(context, motion.progress, 1f, 1f - motion.progress, { motion.progress = it; invalidate() }, {
            thumbnailTransition = null
            scaling = false
            overviewMotion(false)
            if (!host.closed) { host.positionChanged(); invalidate() }
        }, velocity)
    }

    private fun readingContentRect(page: Int): RectF {
        val width = getWidth() * zoom
        val height = rowHeight(page)
        val left = max(0f, (getWidth() - width) / 2) - panX
        var y = top
        var row = anchor
        var walked = 0
        while (row < page && walked++ < 128) { y += rowHeight(row) + gap(); row++ }
        while (row > page && walked++ < 128) { row--; y -= rowHeight(row) + gap() }
        if (mode == PdfReadMode.PAGED && height < getHeight()) y += (getHeight() - height) / 2
        return RectF(left, y, left + width, y + height)
    }

    private fun reflowScene(columns: Int, page: Int, centre: Float): ThumbnailReflow.Scene {
        val gap = host.a.dp(6f).toFloat()
        val width = getWidth() / columns.toFloat()
        val height = min(width * 1.25f, max(1f, (getHeight() - gap * 2) * .5f))
        return ThumbnailReflow.Scene(columns, count, page, centre - (height - gap) / 2,
            getHeight().toFloat(), 0f, -gap, { p ->
                val frame = RectF(p % columns * width + gap / 2, 0f,
                    (p % columns + 1) * width - gap / 2, height - gap)
                ThumbnailTransition.Cell(p, frame, reflowContent(p, frame))
            }, { _, _ -> height + gap })
    }

    private fun reflowContent(page: Int, frame: RectF): RectF {
        val content = RectF(frame).also { it.bottom = max(it.top + 1f, it.bottom - host.a.dp(22f)) }
        val ratio = ratio(page)
        val fit = min(content.width(), content.height() / ratio)
        val cx = content.centerX(); val cy = content.centerY()
        content.set(cx - fit / 2, cy - fit * ratio / 2, cx + fit / 2, cy + fit * ratio / 2)
        return content
    }

    private fun adoptReflow(motion: ThumbnailReflow, target: Int) {
        val frame = motion.layout(target).cell(motion.page).frame
        columns = target
        zoomMode = "grid"
        zoom = 1f / target
        focused = motion.page
        overviewFocus = motion.page
        anchor = rowStart(motion.page)
        top = frame.top
        panX = 0f
        restoring = false
        normalize()
        PageLayouts.rememberColumns(host.a.prefs, target)
    }

    private fun finishReflow(motion: ThumbnailReflow, target: Int) {
        scaling = true
        zoomTransition.settle(context, motion.columns, target.toFloat(),
            motion.remaining(target), {
                motion.move(it)
                zoom = 1f / motion.columns
                invalidate()
            }, {
                if (thumbnailReflow === motion) {
                    adoptReflow(motion, target)
                    thumbnailReflow = null
                    scaling = false
                    overviewMotion(false)
                    if (!host.closed) { host.positionChanged(); invalidate() }
                }
            })
    }

    private fun drawReflow(canvas: Canvas, motion: ThumbnailReflow) {
        canvas.drawColor(host.a.bg)
        cells.clear()
        val frames = motion.frames()
        for (cell in frames) {
            if (cell.frame.bottom <= 0f || cell.frame.top >= getHeight()) continue
            // Metadata may arrive during the gesture. Fit a new poster before its first draw,
            // while keeping the grid's frozen row geometry and anchor intact.
            val content = reflowContent(cell.page, cell.frame)
            cells.add(Cell(cell.page, cell.frame, content))
            paint.colorFilter = null
            paint.color = host.a.surface
            canvas.drawRect(cell.frame, paint)
            drawCachedPage(canvas, cell.page, content)
            if (host.isVideo(cell.page)) {
                paint.color = -0x45000000
                canvas.drawRect(content.left, content.bottom - host.a.dp(24f),
                    content.right, content.bottom, paint)
                paint.color = Color.WHITE
                paint.textSize = host.a.dp(12f).toFloat()
                val duration = host.photo(cell.page)?.duration?.takeIf { it > 0 }?.let(GalleryVideo::clock).orEmpty()
                canvas.drawText("▶ $duration", content.left + host.a.dp(4f), content.bottom - host.a.dp(6f), paint)
            }
            paint.color = host.a.muted
            paint.textSize = host.a.dp(12f).toFloat()
            canvas.drawText(host.pageLabel(cell.page, false), cell.frame.left + host.a.dp(4f),
                cell.frame.bottom - host.a.dp(4f), paint)
        }
        focused = motion.page
        val pages = motion.pages()
        val pixels = min(40000, min(2700000 / max(1, pages.size),
            max(2048, host.posters.maxSize() / max(1, pages.size + 1) / 8)))
        val visible = cells.map { it.page }.toSet()
        val requests = pages.map { ImageReaderSession.Want(it, RectF(0f, 0f, 1f, 1f), pixels, it in visible) }
            .sortedWith(compareBy<ImageReaderSession.Want> { !it.visible }.thenBy { abs(it.page - motion.page) })
        host.wanted(requests, motion.page)
    }

    private fun thumbnailHeight(): Float = min(getWidth() / columns.toFloat() * 1.25f,
        max(1f, (getHeight() - host.a.dp(6f) * 2) * .5f))

    private fun thumbnailPosition(page: Int): ThumbnailGrid.Position {
        val gap = host.a.dp(6f).toFloat()
        return ThumbnailGrid.position(page, count, columns, getHeight() + gap) { _, _ -> thumbnailHeight() + gap }
    }

    private fun thumbnailCell(page: Int, first: Int, top: Float): ThumbnailTransition.Cell {
        val gap = host.a.dp(6f).toFloat()
        val width = getWidth() / columns.toFloat()
        val height = thumbnailHeight()
        val y = top + (page / columns - first / columns) * (height + gap)
        val frame = RectF(page % columns * width + gap / 2, y,
            (page % columns + 1) * width - gap / 2, y + height - gap)
        val content = RectF(frame).also { it.bottom = max(it.top + 1f, it.bottom - host.a.dp(22f)) }
        val fit = min(content.width(), content.height() / ratio(page))
        val cx = content.centerX(); val cy = content.centerY()
        content.set(cx - fit / 2, cy - fit * ratio(page) / 2, cx + fit / 2, cy + fit * ratio(page) / 2)
        return ThumbnailTransition.Cell(page, frame, content)
    }

    private fun thumbnailScene(page: Int): List<ThumbnailTransition.Cell> {
        val position = if (grid()) ThumbnailGrid.Position(anchor, top) else thumbnailPosition(page)
        val result = ArrayList<ThumbnailTransition.Cell>()
        var row = position.first
        while (row < count && result.size < ThumbnailGrid.PRELOAD_LIMIT) {
            val cell = thumbnailCell(row, position.first, position.top)
            if (cell.frame.top >= getHeight()) break
            for (p in row until min(count, row + columns)) {
                if (result.size == ThumbnailGrid.PRELOAD_LIMIT) break
                val next = thumbnailCell(p, position.first, position.top)
                if (next.frame.bottom > 0) result.add(next)
            }
            row += columns
        }
        return result
    }

    private fun updatePinchTransition() {
        val progress = pinchLayout?.thumbnailProgress ?: 0f
        if (progress <= 0f) {
            if (thumbnailTransition != null) { thumbnailTransition = null; overviewMotion(false) }
            return
        }
        val motion = pinchPath ?: return
        motion.progress = progress
        thumbnailTransition = motion
        overviewMotion(true)
    }

    private fun drawThumbnailTransition(canvas: Canvas, motion: ThumbnailTransition) {
        canvas.drawColor(host.a.bg)
        for (cell in motion.grid) if (cell.page != motion.page) {
            drawCachedPage(canvas, cell.page, cell.content)
            paint.color = host.a.muted
            paint.textSize = host.a.dp(12f).toFloat()
            canvas.drawText(host.pageLabel(cell.page, false), cell.frame.left + host.a.dp(4f),
                cell.frame.bottom - host.a.dp(4f), paint)
        }
        canvas.drawColor((host.a.bg and 0x00ffffff) or (motion.backgroundAlpha shl 24))
        for (cell in motion.reading) if (cell.page != motion.page)
            drawCachedPage(canvas, cell.page, cell.content, motion.backgroundAlpha)
        drawCachedPage(canvas, motion.page, motion.rect())
        if (pinching || motion.returning) drawAnimation(canvas, motion.page, motion.rect())
    }

    fun gridContentRect(page: Int): RectF {
        val width = getWidth() / columns.toFloat()
        val height = rowHeight(page)
        val y = top + (gridRow(page) - gridRow(anchor)) * (height + gap())
        val column = page % columns
        val rect = RectF(column * width + gap() / 2, y,
            (column + 1) * width - gap() / 2, y + max(1f, height - gap() - host.a.dp(22f)))
        val fit = min(rect.width(), rect.height() / ratio(page))
        val cx = rect.centerX(); val cy = rect.centerY()
        return RectF(cx - fit / 2, cy - fit * ratio(page) / 2, cx + fit / 2, cy + fit * ratio(page) / 2)
    }

    fun move(dy: Float) {
        if (dy != 0f) overviewFocus = -1
        host.video.motionStarted()
        top -= dy
        restoring = false
        normalize()
        host.positionChanged()
        invalidate()
    }

    fun normalize() {
        if (getWidth() == 0 || count == 0) return
        if (grid()) {
            val step = (rowHeight(0) + gap()).toDouble()
            val rows = (count.toLong() + columns - 1) / columns
            val maximum = max(0.0, rows * step - gap() - getHeight())
            val offset = (gridRow(anchor.coerceIn(0, count - 1)) * step - top).coerceIn(0.0, maximum)
            val row = (offset / step).toInt()
            anchor = gridFirst(row)
            top = -(offset - row * step).toFloat()
            return
        }
        if (mode == PdfReadMode.PAGED && !grid()) {
            anchor = focused
            val h: Float = rowHeight(anchor)
            top = max(min(0f, getHeight() - h), min(0f, top))
            return
        }
        anchor = max(0, min(count - 1, anchor))
        if (grid()) anchor = rowStart(anchor)
        var walked: Int = 0
        while (top + rowHeight(anchor) + gap() < 0 && nextRow(anchor) < count && walked++ < 64) {
            top += rowHeight(anchor) + gap()
            anchor = nextRow(anchor)
        }
        while (top > 0 && anchor > 0 && walked++ < 128) {
            anchor = previousRow(anchor)
            top -= rowHeight(anchor) + gap()
        }
        if (walked >= 64 && top < -getHeight() * 4f) {
            val skip: Int =
                min(
                    if (grid()) gridRow(count - 1) - gridRow(anchor) else count - 1 - anchor,
                    max(0, (-top / (rowHeight(anchor) + gap())).toInt()),
                )
            anchor = if (grid()) gridFirst(gridRow(anchor) + skip) else anchor + skip
            top += skip * (rowHeight(anchor) + gap())
        }
        if (anchor == 0)
            top = min(if (grid()) 0f else max(0f, (getHeight() - rowHeight(0)) / 2), top)
        if (nextRow(anchor) >= count) top = max(min(0f, getHeight() - rowHeight(anchor)), top)
    }

    override fun draw(canvas: Canvas) {
        if (count == 0 || getWidth() == 0) { canvas.drawColor(host.a.bg); return }
        thumbnailReflow?.let { drawReflow(canvas, it); return }
        val motion = thumbnailTransition
        val hidden = if (motion != null) canvas.save().also { canvas.clipRect(0f, 0f, 0f, 0f) } else -1
        canvas.drawColor(host.a.bg)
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
            while (y > -margin && start > 0 && visited++ < 96) {
                start = previousRow(start)
                y -= rowHeight(start) + gap()
            }
        val requests: MutableList<ImageReaderSession.Want> = ArrayList<ImageReaderSession.Want>()
        var closest = Float.MAX_VALUE
        var center: Int = focused
        var row: Int = start
        while (row < count && y < h + margin && visited++ < 256) {
            val rh: Float = rowHeight(row)
            var col: Int = 0
            while (col < step && row + col < min(count, nextRow(row))) {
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
                    if (grid) content.bottom = max(content.top + 1f, content.bottom - host.a.dp(22f))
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
                    if (thumbnailTransition?.page != page) {
                        paint.colorFilter = null
                        paint.setColor(host.a.surface)
                        canvas.drawRect(rect, paint)
                        val photo: ImageReaderSession.Photo? = host.photo(page)
                        val colors = pageColors?.takeIf { !host.isVideo(page) && photo?.metadata?.animated == false && it.accepts(host.pageMonochrome(page, photo)) }
                        if (colors != null) {
                            paint.color = colors.background
                            canvas.drawRect(content, paint)
                        }
                        paint.setColor(host.a.muted)
                        val poster: ImageCodec.Raster? = host.poster(page)
                        val region: ImageCodec.Raster? = host.region(page)
                        paint.colorFilter = colors?.filter
                        if (poster != null) draw(canvas, poster, content, bounds(page), rotated(page))
                        if (region != null && !grid) draw(canvas, region, content, bounds(page), rotated(page))
                        paint.colorFilter = null
                        if (photo != null && !photo.error.isEmpty()) {
                            paint.setTextSize(host.a.dp(14f).toFloat())
                            canvas.drawText(
                                host.a.s(when (photo.error) {
                                    "comic_invalid" -> R.string.comic_invalid
                                    "comic_limit" -> R.string.comic_limit
                                    "comic_password" -> R.string.comic_password
                                    "comic_volumes" -> R.string.comic_volumes
                                    "image_limit" -> R.string.image_limit
                                    else -> R.string.image_invalid
                                }),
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
                                host.pageLabel(page, false),
                                rect.left + host.a.dp(4f),
                                rect.bottom - host.a.dp(4f),
                                paint,
                            )
                        }
                    }
                }
                val area: RectF = RectF(0f, 0f, 1f, 1f)
                val cropBounds: PdfMargins.Bounds = bounds(page)
                if (visible && !grid) {
                    val clip: RectF = RectF(content)
                    if (clip.intersect(0f, 0f, getWidth().toFloat(), h)) {
                        var normalized = RectF((clip.left - content.left) / content.width(),
                            (clip.top - content.top) / content.height(), (clip.right - content.left) / content.width(),
                            (clip.bottom - content.top) / content.height())
                        if (rotated(page)) normalized = ContentRotation.inverse(normalized)
                        area.set(
                            cropBounds.left + normalized.left * cropBounds.width(),
                            cropBounds.top + normalized.top * cropBounds.height(),
                            cropBounds.left + normalized.right * cropBounds.width(),
                            cropBounds.top + normalized.bottom * cropBounds.height(),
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
            row = nextRow(row)
        }
        val pinned = if (pinching) pinchPage else if (grid) overviewFocus else playbackTarget
        if (pinned >= 0 && cells.any { it.page == pinned }) center = pinned
        focused = center
        prepareThumbnailsWhenSettled()
        if (motion == null) for (cell in cells) if (cell.page == center) {
            drawAnimation(canvas, center, cell.content)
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
        val thumbnailPixels = min(60000, max(2048, host.posters.maxSize() / max(1, thumbnailPages.count() + 1) / 8))
        for (page in thumbnailPages) if (requests.none { it.page == page })
            requests.add(ImageReaderSession.Want(page, RectF(0f, 0f, 1f, 1f), thumbnailPixels, false))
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
        if (dragPage in 0 until count && bounded.none { it.page == dragPage })
            bounded.add(ImageReaderSession.Want(dragPage, RectF(0f, 0f, 1f, 1f), 60000, false))
        host.wanted(bounded, center)
        if (playbackTarget >= 0 && host.photo(playbackTarget) != null &&
            !playbackCenterPosted && !playbackCenterMotion.running()) {
            playbackCenterPosted = true
            host.ui.post(startPlaybackCenter)
        }
        if (motion != null) {
            if (pinching || motion.returning) motion.reading = cells.take(ThumbnailGrid.PRELOAD_LIMIT).map {
                ThumbnailTransition.Cell(it.page, RectF(it.rect), RectF(it.content))
            }
            canvas.restoreToCount(hidden)
            drawThumbnailTransition(canvas, motion)
        }
    }

    fun colors(value: PageColors?) {
        pageColors = value
        cancelPageTransition()
        invalidate()
    }

    fun draw(canvas: Canvas, raster: ImageCodec.Raster, content: RectF, crop: PdfMargins.Bounds, rotated: Boolean = false) {
        if (raster.bitmap.isRecycled) return
        inContent(canvas, content, rotated) { original ->
            canvas.drawBitmap(raster.bitmap, null, destination(raster.area, original, crop), paint)
        }
    }

    @JvmOverloads
    fun save(ref: DocRef, page: Int = focused) {
        if (host.count == 0) return
        ref.pdfZoom = zoom
        ref.pageZoomMode = zoomMode
        val part = host.sequence.part(page)
        ref.pdfPage = if (host.comic == null) 0 else part.source
        ref.pageHalf = part.half
        ref.pageHalfOrder = page - host.sequence.index(part.source)
        ref.pdfX = panX / max(1, getWidth())
        for (c in cells) if (c.page == page) {
            ref.pdfOffset = max(0f, -c.rect.top / max(1f, c.rect.height()))
            break
        }
    }

    override fun touch(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) host.playback.cancel()
        if (event.actionMasked == MotionEvent.ACTION_DOWN) cancelPageTransition()
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            removeCallbacks(prepareThumbnails)
            thumbnailScheduled = false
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
        if (pinching && pinchStartSpan > 0 && event.pointerCount == 2 &&
            (event.actionMasked == MotionEvent.ACTION_MOVE || event.actionMasked == MotionEvent.ACTION_POINTER_UP)) {
            val span = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
            setZoom(pinchStartZoom * span / pinchStartSpan,
                (event.getX(0) + event.getX(1)) / 2, (event.getY(0) + event.getY(1)) / 2)
            pinchVelocity.sample(event.eventTime, pinchLayout?.distance ?: 0f)
        }
        if (pinching && ((event.actionMasked == MotionEvent.ACTION_POINTER_UP && event.pointerCount <= 2) ||
                event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL))
            finishPinch(scale.focusX, scale.focusY, event.actionMasked != MotionEvent.ACTION_CANCEL, event.eventTime)
        val dragged = handlePageDrag(event, mode == PdfReadMode.PAGED && !grid() && zoom <= 1.05f && !multi && !scaling, gestures)
        if (!dragged && !scale.isInProgress() && !multi) gestures.onTouchEvent(event)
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
        if (!host.foreground) { scroller.forceFinished(true); return }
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
        host.playback.cancel()
        if (mode == PdfReadMode.PAGED || grid()) host.go(currentPage() + direction)
        else move(direction * getHeight() * .8f)
        return true
    }

    fun active(value: Boolean) {
        if (value) { invalidate(); return }
        cancelPageTransition()
        cancelZoom()
        scroller.forceFinished(true)
        touching = false
        multi = false
        removeCallbacks(prepareThumbnails)
        thumbnailScheduled = false
    }

    override fun detached() {
        val prepared = thumbnailPages
        thumbnailPages = IntRange.EMPTY
        thumbnailKey = null
        thumbnailScheduled = false
        host.wants = host.wants.filter { it.visible || it.page !in prepared }
        active(false)
        host.video.motionStarted()
    }

    override fun close() {
        cancelZoom()
        cancelPlaybackCenter()
        playbackCenterMotion.close()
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
