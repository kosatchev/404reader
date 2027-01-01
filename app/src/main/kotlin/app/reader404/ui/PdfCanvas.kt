package app.reader404.ui

import app.reader404.reader.LayoutPinch

import app.reader404.reader.PageSequence

import app.reader404.R
import app.reader404.formats.PdfEngine
import app.reader404.formats.RotatedPdfEngine
import app.reader404.reader.ContentRotation
import app.reader404.formats.PdfMargins
import app.reader404.formats.PdfPageLayout
import app.reader404.formats.PdfReadMode
import app.reader404.reader.AppPalette
import app.reader404.reader.PageLayouts
import app.reader404.reader.PageZoom
import app.reader404.reader.PageColors
import app.reader404.reader.ThumbnailGrid
import app.reader404.storage.DocRef

import android.content.Context
import android.graphics.*
import android.util.DisplayMetrics
import android.util.LongSparseArray
import android.util.LruCache
import android.util.TypedValue
import android.view.*
import android.widget.OverScroller
import java.util.*
import java.util.function.*
import kotlin.math.*

/** Virtual PDF/DjVu geometry, gestures and bounded tile cache; rendered by Compose Canvas. */
internal class PdfCanvas @JvmOverloads constructor(
    context: Context,
    @JvmField var pages: List<PdfEngine.PageSize>,
    initial: DocRef,
    @JvmField val palette: AppPalette,
    @JvmField val host: Host,
    columns: Int,
    crop: Boolean,
    mode: PdfReadMode,
    @JvmField var sequence: PageSequence = PageSequence.create(pages.size, PageSequence.Mode.OFF),
    private var orientation: RotatedPdfEngine? = null,
) : ReaderCanvasController(context) {
    @JvmRecord
    data class Tile(
        val page: Int,
        val width: Int,
        val height: Int,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
    )

    @JvmRecord
    data class Anchor(
        val page: Int,
        val x: Float,
        val y: Float,
        val screenX: Float,
        val screenY: Float,
    )

    interface Host {
        fun viewport(width: Int, height: Int): RotatedPdfEngine? = null
        fun tile(tile: Tile)

        fun pageLabel(page: Int, total: Boolean): String? = null

        fun preview(page: Int)

        fun crop(page: Int)

        fun openPage(page: Int)

        fun pageChanged(page: Int)

        fun interaction() {}

        fun tap(page: Int, x: Float, y: Float)

        fun select(page: Int, x: Float, y: Float, anchor: Int?)

        fun selectionCleared() {}

        fun scaleChanged() {}

        fun swipeTarget(page: Int, direction: Int): Int? = page + direction

        fun swipeCommand(page: Int): Runnable = Runnable { openPage(page) }
    }

    @JvmField val paint = Paint(3)
    @JvmField val labelPaint = Paint(3)
    @JvmField val tileKeys = LongSparseArray<Tile>()
    @JvmField val pending = HashSet<Tile>()
    @JvmField val previewPending = HashSet<Int>()
    @JvmField val previewFailed = HashSet<Int>()
    @JvmField val cropPending = HashSet<Int>()
    @JvmField val tiles: LruCache<Tile, Bitmap>
    @JvmField val previews: LruCache<Int, Bitmap>
    @JvmField var margins = arrayOfNulls<PdfMargins.Bounds>(pages.size)
    @JvmField val fling: OverScroller
    @JvmField val scale: ScaleGestureDetector
    @JvmField val gestures: GestureDetector
    @Volatile @JvmField var wantedTiles: Set<Tile> = emptySet()
    @Volatile @JvmField var wantedPages: Set<Int> = emptySet()
    @Volatile @JvmField var closed = false
    lateinit var layout: PdfPageLayout
        private set

    private val hasLayout
        get() = ::layout.isInitialized

    @JvmField var readMode: PdfReadMode
    @JvmField var thumbnailColumns: Int
    @JvmField var focusedPage: Int
    @JvmField var visiblePage = -1
    @JvmField var highlightPage = -1
    @JvmField var zoom = 1f
    private var pinchLayout: LayoutPinch? = null
    private var pinchWasGrid = false
    @JvmField var sx = 0f
    @JvmField var sy = 0f
    @JvmField var zoomMode: String
    @JvmField var rasterUnits = false
    @JvmField var sourceDpi = IntToDoubleFunction { 160.0 }
    @JvmField val zoomTransition = ZoomTransition()
    @JvmField var cropEnabled: Boolean
    @JvmField var pageColors: PageColors? = null
    private val pageMonochrome = android.util.LruCache<Int, Boolean>(128)
    private fun colors(page: Int) = pageColors?.takeIf { it.accepts(pageMonochrome.get(page)) }
    @JvmField var scaling = false
    @JvmField var draggingSelection = false
    @JvmField var anchor: Int? = null
    @JvmField var selection: PdfEngine.Selection? = null
    @JvmField var highlights: List<RectF> = emptyList()
    @Volatile private var dragPage = -1
    private var dragPrevious = -1
    private var dragPreviousRect = RectF()
    @JvmField var thumbnailTransition: ThumbnailTransition? = null
    internal var thumbnailReflow: ThumbnailReflow? = null
        private set
    private var pinching = false
    private var pinchAnchor: Anchor? = null
    private var pinchStartZoom = 1f
    private var pinchStartSpan = 0f
    private var pinchX = 0f
    private var pinchY = 0f
    private var pinchPath: ThumbnailTransition? = null
    private var pinchReadingAnchor: Anchor? = null
    private val pinchVelocity = GestureVelocity()
    private var overviewFocus = -1
    private var touching = false
    private var foreground = true
    private var thumbnailKey: ThumbnailGrid.Viewport? = null
    private var thumbnailScheduled = false
    @Volatile @JvmField var thumbnailPages: Set<Int> = emptySet()
    private val prepareThumbnails = Runnable {
        thumbnailScheduled = false
        if (foreground && !closed && !overview() && !touching && !scaling && fling.isFinished && !pageMotionActive &&
            (context as? app.reader404.MainActivity)?.resumed != false) prepareThumbnailWindow()
    }
    private var unresolvedHalf: DocRef? = initial.copy().takeIf { it.pageHalf != 0 && sequence.sources > 0 && sequence.isWhole(it.pdfPage.coerceIn(0, sequence.sources - 1)) }
    private var initial: DocRef? = initial.copy()
    private var lastSelection = 0L

    init {
        thumbnailColumns = max(2, min(6, columns))
        cropEnabled = crop
        readMode = mode
        focusedPage = sequence.index(initial.pdfPage, initial.pageHalf)

        zoom = PageZoom.clamp(initial.pdfZoom)
        zoomMode = if (initial.pageZoomMode.isEmpty()) "free" else initial.pageZoomMode
        if (overview()) zoom = minZoom()
        tiles =
            object :
                LruCache<Tile, Bitmap>(
                    max(
                            8 * 1024 * 1024,
                            min(32 * 1024 * 1024, Runtime.getRuntime().maxMemory() / 6),
                        )
                        .toInt()
                ) {
                override fun sizeOf(key: Tile, bitmap: Bitmap): Int {
                    return bitmap.getAllocationByteCount()
                }
            }
        previews =
            object :
                LruCache<Int, Bitmap>(
                    max(
                            4 * 1024 * 1024,
                            min(8 * 1024 * 1024, Runtime.getRuntime().maxMemory() / 16),
                        )
                        .toInt()
                ) {
                override fun sizeOf(page: Int, bitmap: Bitmap): Int {
                    return bitmap.getAllocationByteCount()
                }
            }
        labelPaint.textSize =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, context.resources.displayMetrics)
        labelPaint.setTextAlign(Paint.Align.CENTER)
        fling = OverScroller(context)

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
                        fling.forceFinished(true)
                        return true
                    }

                    override fun onScroll(
                        first: MotionEvent?,
                        e: MotionEvent,
                        dx: Float,
                        dy: Float,
                    ): Boolean {
                        if (!scaling) scroll(dx, dy)
                        return true
                    }

                    override fun onFling(
                        first: MotionEvent?,
                        e: MotionEvent,
                        vx: Float,
                        vy: Float,
                    ): Boolean {
                        if (!hasLayout || scaling) return true
                        fling.fling(
                            sx.toInt(),
                            sy.toInt(),
                            (-vx).toInt(),
                            (-vy).toInt(),
                            0,
                            maxX().toInt(),
                            0,
                            maxScroll().toInt(),
                        )
                        postInvalidateOnAnimation()
                        return true
                    }

                    override fun onDoubleTap(e: MotionEvent): Boolean {
                        if (overview()) openThumbnail(e.getX(), e.getY())
                        else
                            zoomTo(
                                PageZoom.next(
                                    zoom,
                                    PageZoom.preferences(context),
                                    metrics(anchorAt(e.getX(), e.getY()).page),
                                    readMode == PdfReadMode.CONTINUOUS,
                                ),
                                e.getX(),
                                e.getY(),
                            )
                        return true
                    }

                    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                        if (selection != null) {
                            clearSelection()
                            return true
                        }
                        if (overview()) openThumbnail(e.getX(), e.getY())
                        else hit(e.getX(), e.getY(), false, null)
                        return true
                    }

                    override fun onLongPress(e: MotionEvent) {
                        if (!scaling && !overview()) hit(e.getX(), e.getY(), true, null)
                    }
                },
            )
    }

    fun gap(): Int {
        return Math.round(12 * context.resources.getDisplayMetrics().density)
    }

    fun minZoom(): Float {
        return 1f / thumbnailColumns
    }

    fun overview(): Boolean {
        return "grid".equals(zoomMode)
    }

    fun left(): Float {
        return max(gap().toFloat(), (getWidth() - layout.span) / 2f)
    }

    fun pageLeft(p: Int): Float {
        return left() + layout.left[p] - sx
    }

    fun fullLeft(p: Int): Float {
        return pageLeft(p) - layout.crops[p].left * layout.fullWidth[p]
    }

    fun fullTop(p: Int): Float {
        return layout.top[p] - sy - layout.crops[p].top * layout.fullHeight[p]
    }

    fun pointX(p: Int, x: Float): Float {
        return fullLeft(p) + x * layout.fullWidth[p]
    }

    fun pointY(p: Int, y: Float): Float {
        return fullTop(p) + y * layout.fullHeight[p]
    }

    fun rebuild() {
        val columns: Int = if (overview()) thumbnailColumns else 1
        val factor: Float = if (overview()) 1f / columns else zoom
        val width: Float = max(1, getWidth() - gap() * 2 - gap() * (columns - 1)) * factor
        val paged: Boolean = readMode == PdfReadMode.PAGED && !overview()
        val spacing = if (overview() || !cropEnabled) gap().toFloat() else 0f
        val labelHeight = if (overview()) max(gap() * 1.8f, labelPaint.fontSpacing + gap() * .5f) else 0f
        layout =
            PdfPageLayout(
                pages,
                width,
                spacing,
                columns,
                if (cropEnabled) margins else null,
                paged,
                focusedPage,
                labelHeight,
                if (overview()) min(width * 1.5f, max(1f, (getHeight() - 2 * gap()) * .5f - labelHeight)) else Float.MAX_VALUE,
            )
        if (paged && layout.total < getHeight()) {
            layout.top[focusedPage] =
                max(gap().toFloat(), (getHeight() - layout.height[focusedPage]) / 2f)
            layout.rowTop[0] = layout.top[focusedPage]
        }
        // Grid columns use the same horizontal spacing even when a cropped reading strip has no
        // gap.
        wantedTiles = mutableSetOf<Tile>()
        wantedPages = mutableSetOf<Int>()
    }

    override fun resized(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        if (thumbnailTransition != null || thumbnailReflow != null) cancelZoom()
        var position: DocRef? = initial
        if (position == null && hasLayout) {
            position = DocRef("")
            save(position)
        }
        host.viewport(width, height)?.let { view ->
            orientation = view
            pages = view.sizes()
            margins = arrayOfNulls(pages.size)
            cancelPageTransition(); clearSelection()
            previews.evictAll(); tiles.evictAll(); tileKeys.clear(); pageMonochrome.evictAll()
            pending.clear(); previewPending.clear(); previewFailed.clear(); cropPending.clear()
            highlights = emptyList(); highlightPage = -1
            thumbnailPages = emptySet(); thumbnailKey = null
        }
        refreshPreset()
        rebuild()
        if (position != null) restore(position)
        initial = null
        constrain()
        invalidate()
    }

    fun rotationChanged() = resized(getWidth(), getHeight(), getWidth(), getHeight())

    fun restore(ref: DocRef) {
        focusedPage = sequence.index(ref.pdfPage, ref.pageHalf)
        if (layout.paged && layout.activePage != focusedPage) rebuild()
        val crop: PdfMargins.Bounds = layout.crops[focusedPage]
        val part = sequence.part(focusedPage)
        val x = (ref.pdfX - part.left) / part.width
        val point = if (orientation?.rotated(focusedPage) == true) ContentRotation.forward(x, ref.pdfOffset)
            else PointF(x, ref.pdfOffset)
        sy =
            (layout.top[focusedPage] +
                (PdfPageLayout.clamp(point.y, crop.top, crop.bottom) - crop.top) *
                    layout.fullHeight[focusedPage])
        sx =
            ((PdfPageLayout.clamp(point.x, crop.left, crop.right) - crop.left) *
                layout.fullWidth[focusedPage])
        constrain()
    }

    fun position(ref: DocRef) {
        host.interaction()
        unresolvedHalf = ref.copy().takeIf { it.pageHalf != 0 && sequence.isWhole(it.pdfPage.coerceIn(0, sequence.sources - 1)) }
        cancelZoom()
        zoom = PageZoom.clamp(ref.pdfZoom)
        zoomMode = if (ref.pageZoomMode.isEmpty()) "free" else ref.pageZoomMode
        focusedPage = sequence.index(ref.pdfPage, ref.pageHalf)
        if (!hasLayout) {
            initial = ref.copy()
            return
        }
        refreshPreset()
        rebuild()
        restore(ref)
        notifyPage()
        invalidate()
    }

    fun save(ref: DocRef) {
        ref.pdfZoom = zoom
        ref.pageZoomMode = zoomMode
        if (hasLayout) {
            val p: Int = currentPage()
            val part = sequence.part(p)
            ref.pdfPage = part.source
            ref.pageHalf = part.half
            ref.pageHalfOrder = p - sequence.index(part.source)
            ref.pdfOffset =
                PdfPageLayout.clamp(
                    layout.crops[p].top + (sy - layout.top[p]) / layout.fullHeight[p],
                    0f,
                    1f,
                )
            ref.pdfX = part.left + part.width * PdfPageLayout.clamp(layout.crops[p].left + sx / layout.fullWidth[p], 0f, 1f)
            if (orientation?.rotated(p) == true) {
                val point = ContentRotation.inverse((ref.pdfX - part.left) / part.width, ref.pdfOffset)
                ref.pdfX = part.left + part.width * point.x
                ref.pdfOffset = point.y
            }
        }
    }

    fun anchorAt(x: Float, y: Float): Anchor {
        val p: Int = layout.closest(sx + x - left(), sy + y)
        return Anchor(
            p,
            PdfPageLayout.clamp((x - fullLeft(p)) / layout.fullWidth[p], 0f, 1f),
            PdfPageLayout.clamp((y - fullTop(p)) / layout.fullHeight[p], 0f, 1f),
            x,
            y,
        )
    }

    fun restoreAnchor(a: Anchor) {
        focusedPage = a.page
        sx =
            ((left() +
                layout.left[a.page] +
                (a.x - layout.crops[a.page].left) * layout.fullWidth[a.page]) - a.screenX)
        sy =
            (layout.top[a.page] + (a.y - layout.crops[a.page].top) * layout.fullHeight[a.page] -
                a.screenY)
        constrain()
    }

    fun metrics(page: Int): PageZoom.Metrics {
        val p: Int = max(0, min(pages.size - 1, page))
        val b = if (cropEnabled) margins[p] ?: PdfMargins.Bounds.FULL else PdfMargins.Bounds.FULL
        val size: PdfEngine.PageSize = pages.get(p)
        val screen: DisplayMetrics = context.resources.getDisplayMetrics()
        return PageZoom.Metrics(
            size.width * b.width(),
            size.height * b.height(),
            max(1, getWidth() - 2 * gap()).toFloat(),
            max(1, getHeight() - 2 * gap()).toFloat(),
            screen.density,
            screen.xdpi,
            sourceDpi.applyAsDouble(p).toFloat(),
            rasterUnits,
        )
    }

    fun refreshPreset() {
        val mode: PageZoom.Mode? = PageZoom.Mode.from(zoomMode)
        if (mode != null && !zoomTransition.running() && getWidth() > 0 && getHeight() > 0)
            zoom = metrics(focusedPage).factor(mode)
    }

    fun cancelZoom() {
        val reflow = thumbnailReflow
        thumbnailReflow = null
        val hadTransition = thumbnailTransition != null
        if (zoomTransition.running()) {
            if (thumbnailTransition == null && reflow == null) zoomMode = "free"
            zoomTransition.cancel()
        }
        if (reflow != null) adoptReflow(reflow, reflow.nearest())
        pinching = false
        pinchAnchor = null
        pinchPath = null
        pinchReadingAnchor = null
        pinchVelocity.clear()
        pinchLayout = null
        scaling = false
        thumbnailTransition = null
        if (hadTransition || reflow != null) overviewMotion(false)
    }

    fun beginPinch(x: Float, y: Float, span: Float) {
        pinchWasGrid = overview()
        cancelZoom()
        cancelPageTransition()
        pinching = true
        pinchStartZoom = zoom
        pinchStartSpan = span.coerceAtLeast(1f)
        pinchX = x
        pinchY = y
        pinchAnchor = if (hasLayout) anchorAt(x, y) else null
        overviewFocus = pinchAnchor?.page ?: -1
        scaling = true
        draggingSelection = false
        clearSelection()
        fling.forceFinished(true)
        wantedTiles = emptySet()
        val density = context.resources.displayMetrics.density
        pinchLayout = LayoutPinch(zoom, pinchStartSpan / density,
            metrics(pinchAnchor?.page ?: focusedPage).factor(PageZoom.Mode.FIT), min(getWidth(), getHeight()) / density,
            readMode == PdfReadMode.CONTINUOUS, PageLayouts.strips(PageZoom.preferences(context)),
            PageLayouts.columns(PageZoom.preferences(context)), thumbnailColumns, if (pinchWasGrid) thumbnailColumns else null)
        if (pinchWasGrid && hasLayout) {
            val page = pinchAnchor?.page ?: focusedPage
            val centre = pageRect(page).centerY()
            val crops = layout.crops
            focusedPage = page
            thumbnailReflow = ThumbnailReflow(page, thumbnailColumns, PageLayouts.columns(PageZoom.preferences(context))) {
                reflowScene(it, page, centre, crops)
            }.also { it.update(0f) }
            overviewMotion(true)
        }
        if (!pinchWasGrid) (pinchLayout?.closing as? LayoutPinch.Target.Grid)?.let { thumbnailColumns = it.columns }
        prepareThumbnailWindow()
        if (!pinchWasGrid && pinchLayout?.closing is LayoutPinch.Target.Grid &&
            pinchLayout?.origin == zoom) capturePinchPath()
    }

    private fun capturePinchPath() {
        if (PageLayouts.columns(PageZoom.preferences(context)).isEmpty()) return
        val page = pinchAnchor?.page ?: return
        pinchReadingAnchor = anchorAt(pinchX, pinchY)
        val scene = thumbnailScene(page)
        scene.firstOrNull { it.page == page }?.let { cell ->
            pinchPath = ThumbnailTransition(page, pageRect(page), cell.content).also { it.grid = scene }
        }
    }

    private fun prepareThumbnailWindow() {
        if (PageLayouts.columns(PageZoom.preferences(context)).isEmpty()) return
        if (!hasLayout || overview() || pages.isEmpty()) return
        val page = currentPage()
        val columns = thumbnailColumns
        val width = max(1, getWidth() - gap() * 2 - gap() * (columns - 1)) / columns.toFloat()
        val label = max(gap() * 1.8f, labelPaint.fontSpacing + gap() * .5f)
        val maximum = min(width * 1.5f, max(1f, (getHeight() - 2 * gap()) * .5f - label))
        val range = ThumbnailGrid.window(page, pages.size, columns, getHeight().toFloat()) { first, end ->
            var tallest = 0f
            for (p in first until end) {
                val crop = if (cropEnabled) margins[p] ?: PdfMargins.Bounds.FULL else PdfMargins.Bounds.FULL
                tallest = max(tallest, min(maximum, width / crop.width() * pages[p].height / pages[p].width * crop.height()))
            }
            tallest + label + gap()
        }
        thumbnailPages = range.toSet()
        thumbnailKey = ThumbnailGrid.Viewport(page, pages.size, columns, getWidth(), getHeight(), cropEnabled)
        invalidate()
    }

    /** Cached previews are sufficient for the grid; reserve room for the visible reading page. */
    fun previewPixels(page: Int): Int = if (page in thumbnailPages)
        min(40000, max(1024, previews.maxSize() / max(1, thumbnailPages.size + 1) / 8)) else 40000

    private fun prepareThumbnailsWhenSettled() {
        if (overview()) { thumbnailPages = emptySet(); thumbnailKey = null; return }
        val key = ThumbnailGrid.Viewport(currentPage(), pages.size, thumbnailColumns, getWidth(), getHeight(), cropEnabled)
        if (thumbnailKey == key) return
        if (thumbnailKey != key) thumbnailPages = emptySet()
        if (!thumbnailScheduled && attachedToUi() && !touching && !scaling && fling.isFinished && !pageMotionActive) {
            thumbnailScheduled = true
            postDelayed(prepareThumbnails, 150)
        }
    }

    fun endPinch(x: Float, y: Float) {
        finishPinch(x, y, true)
    }

    private fun finishPinch(x: Float, y: Float, allowOverview: Boolean, time: Long = android.os.SystemClock.uptimeMillis()) {
        val page = pinchAnchor?.page ?: focusedPage
        val policy = pinchLayout ?: return
        val velocity = pinchVelocity.velocity(time)
        val target = policy.finish(velocity, !allowOverview)
        val overlayVelocity = policy.overlayVelocity(velocity)
        pinchVelocity.clear()
        if (pinchWasGrid && overview()) {
            pinching = false
            val reflow = thumbnailReflow
            if (target is LayoutPinch.Target.Scale) zoomTo(target.mode)
            else if (reflow != null) finishReflow(reflow,
                (target as? LayoutPinch.Target.Grid)?.columns ?: reflow.initialColumns)
            else { scaling = false; zoom = 1f / thumbnailColumns; invalidate() }
            pinchWasGrid = false
            pinchAnchor = null
            pinchPath = null
            pinchLayout = null
            return
        }
        pinching = false
        pinchAnchor = null
        scaling = false
        focusedPage = page
        val retreat = thumbnailTransition
        when (target) {
            is LayoutPinch.Target.Grid -> {
                thumbnailColumns = target.columns
                PageLayouts.rememberColumns(PageZoom.preferences(context), target.columns)
                openThumbnails(page, overlayVelocity)
            }
            is LayoutPinch.Target.Scale -> animateZoom(target.mode, x, y, page, null)
            null -> if (policy.returning) animateZoom(policy.returnMode, x, y, page, retreat,
                overlayVelocity, policy.origin)
            else {
                if (thumbnailTransition != null) { thumbnailTransition = null; overviewMotion(false) }
                host.scaleChanged(); invalidate()
            }
        }
        pinchPath = null
        pinchLayout = null
    }

    fun setZoom(value: Float, focusX: Float, focusY: Float) {
        var value: Float = value
        if (!hasLayout) return
        val grid: Boolean = overview()
        if (!pinching) overviewFocus = -1
        if (pinching && pinchWasGrid) {
            pinchLayout?.update(value)
            zoom = PageZoom.clamp(value)
            thumbnailReflow?.update(pinchLayout?.progress ?: 0f)
            invalidate()
            return
        }
        if (pinching && !grid) {
            val policy = pinchLayout ?: return
            zoomMode = "free"
            val next = policy.update(value)
            if (policy.thumbnailProgress > 0f && pinchPath == null) {
                applyZoom(policy.origin, pinchX, pinchY)
                capturePinchPath()
            }
            val locked = policy.returning
            applyZoom(next, if (locked) pinchX else focusX, if (locked) pinchY else focusY)
            updatePinchTransition()
            return
        }
        if (grid && value > minZoom() * 1.35f) {
            zoomMode = "free"
            value = metrics(currentPage()).factor(PageZoom.Mode.FIT)
        } else if (!grid && value < metrics(currentPage()).factor(PageZoom.Mode.FIT) * .72f) {
            zoomMode = "grid"
            value = minZoom()
        } else if (!grid) zoomMode = "free"
        applyZoom(value, focusX, focusY)
    }

    fun applyZoom(value: Float, focusX: Float, focusY: Float) {
        if (!hasLayout) return
        val a = pinchAnchor?.copy(screenX = focusX, screenY = focusY) ?: anchorAt(focusX, focusY)
        focusedPage = a.page
        zoom = PageZoom.clamp(value)
        fling.forceFinished(true)
        if (overview()) clearSelection()
        rebuild()
        restoreAnchor(a)
        notifyPage()
        invalidate()
    }

    fun zoomTo(mode: PageZoom.Mode) = zoomTo(mode, getWidth() / 2f, getHeight() / 2f, currentPage())

    fun zoomTo(mode: PageZoom.Mode, x: Float, y: Float) {
        if (hasLayout) zoomTo(mode, x, y, anchorAt(x, y).page)
    }

    fun zoomTo(mode: PageZoom.Mode, x: Float, y: Float, page: Int) {
        host.interaction()
        animateZoom(mode, x, y, page, null)
    }

    private fun animateZoom(mode: PageZoom.Mode, x: Float, y: Float, page: Int, retreat: ThumbnailTransition?, velocity: Float = 0f, returnZoom: Float? = null) {
        val readingAnchor = if (retreat != null) pinchReadingAnchor else null
        val origin = returnZoom ?: if (retreat != null) pinchLayout?.origin else null
        cancelZoom()
        overviewFocus = page
        if (!hasLayout) {
            zoomMode = mode.id
            return
        }
        val tapped: Anchor = anchorAt(x, y)
        val anchor: Anchor =
            readingAnchor ?: if (mode == PageZoom.Mode.FIT) Anchor(page, .5f, .5f, getWidth() / 2f, getHeight() / 2f)
            else if (tapped.page == page) tapped else Anchor(page, .5f, .5f, x, y)
        focusedPage = anchor.page
        val from: Float = zoom
        val to: Float = origin ?: metrics(focusedPage).factor(mode)
        zoomMode = if (origin == null || PageZoom.same(to, metrics(focusedPage).factor(mode))) mode.id else "free"
        clearSelection()
        scaling = true
        val returning = retreat
        val startProgress = returning?.progress ?: 0f
        if (returning != null) returning.returning = true
        if (returning != null) { thumbnailTransition = returning; overviewMotion(true) }
        val frame = Consumer { value: Float ->
            if (!closed) {
                zoom = value
                rebuild()
                restoreAnchor(anchor)
                returning?.let {
                    val fraction = if (abs(to - from) < .00001f) 1f else ((value - from) / (to - from)).coerceIn(0f, 1f)
                    it.progress = startProgress * (1f - fraction)
                }
                invalidate()
            }
        }
        val finished = Runnable {
            scaling = false
            if (returning != null) { thumbnailTransition = null; overviewMotion(false) }
            if (!closed) {
                refreshPreset()
                rebuild()
                restoreAnchor(anchor)
                notifyPage()
                host.scaleChanged()
                invalidate()
            }
        }
        if (returning != null) zoomTransition.settle(context, from, to, startProgress, frame, finished,
            -velocity * to)
        else zoomTransition.start(
            context,
            from,
            to,
            frame,
            finished,
        )
    }

    fun thumbnails() {
        openThumbnails(currentPage())
    }

    fun thumbnails(columns: Int) {
        host.interaction()
        PageLayouts.rememberColumns(PageZoom.preferences(context), columns)
        val page = currentPage()
        val from = if (overview()) pageRect(page) else null
        thumbnailColumns = columns.coerceIn(2, 5)
        openThumbnails(page, source = from)
    }

    private fun openThumbnails(page: Int, velocity: Float = 0f, source: RectF? = null) {
        val held = thumbnailTransition
        cancelZoom()
        cancelPageTransition()
        if (!hasLayout || overview() && source == null) return
        val from = source ?: pageRect(page)
        zoomMode = "grid"
        zoom = minZoom()
        clearSelection()
        focusedPage = page
        overviewFocus = page
        placeThumbnails(page)
        val motion = held ?: ThumbnailTransition(page, from, pageRect(page))
        motion.retarget(pageRect(page))
        motion.grid = thumbnailScene(page)
        thumbnailTransition = motion
        scaling = true
        overviewMotion(true)
        notifyPage()
        zoomTransition.settle(context, motion.progress, 1f, 1f - motion.progress, { motion.progress = it; invalidate() }, {
            thumbnailTransition = null
            scaling = false
            overviewMotion(false)
            if (!closed) { notifyPage(); host.scaleChanged(); invalidate() }
        }, velocity)
    }

    private fun placeThumbnails(page: Int) {
        val first = ThumbnailGrid.preferredFirst(page, thumbnailColumns)
        rebuild()
        sx = 0f
        sy = min(max(0f, layout.top[first] - gap()), max(0f, layout.total - getHeight()))
        constrain()
    }

    private fun thumbnailScene(page: Int): List<ThumbnailTransition.Cell> {
        val cells = ArrayList<ThumbnailTransition.Cell>()
        if (overview()) {
            for (p in layout.pageAt(sy)..layout.lastAt(sy + getHeight())) {
                val rect = pageRect(p)
                if (rect.bottom >= 0 && rect.top < getHeight()) cells.add(ThumbnailTransition.Cell(p, rect))
                if (cells.size >= ThumbnailGrid.PRELOAD_LIMIT) break
            }
            return cells
        }
        val columns = thumbnailColumns
        val width = max(1, getWidth() - gap() * 2 - gap() * (columns - 1)) / columns.toFloat()
        val label = max(gap() * 1.8f, labelPaint.fontSpacing + gap() * .5f)
        val maximum = min(width * 1.5f, max(1f, (getHeight() - 2 * gap()) * .5f - label))
        fun raw(p: Int): Float {
            val crop = if (cropEnabled) margins[p] ?: PdfMargins.Bounds.FULL else PdfMargins.Bounds.FULL
            return width / crop.width() * pages[p].height / pages[p].width * crop.height()
        }
        fun scale(p: Int): Float = min(1f, maximum / raw(p).coerceAtLeast(1f))
        fun rowHeight(first: Int, end: Int): Float {
            var height = 0f
            for (p in first until end) height = max(height, raw(p) * scale(p))
            return height + label + gap()
        }
        val position = ThumbnailGrid.position(page, pages.size, columns, getHeight() - gap().toFloat(), ::rowHeight)
        var row = position.first
        var y = gap() + position.top
        while (row < pages.size && y < getHeight() && cells.size < ThumbnailGrid.PRELOAD_LIMIT) {
            val end = min(pages.size, row + columns)
            for (p in row until end) {
                if (cells.size == ThumbnailGrid.PRELOAD_LIMIT) break
                val w = width * scale(p)
                val x = gap() + p % columns * (width + gap()) + (width - w) / 2
                val rect = RectF(x, y, x + w, y + raw(p) * scale(p))
                if (rect.bottom >= 0) cells.add(ThumbnailTransition.Cell(p, rect))
            }
            y += rowHeight(row, end)
            row = end
        }
        return cells
    }

    private fun reflowScene(columns: Int, page: Int, centre: Float,
        crops: Array<PdfMargins.Bounds>): ThumbnailReflow.Scene {
        val width = max(1, getWidth() - gap() * 2 - gap() * (columns - 1)) / columns.toFloat()
        val label = max(gap() * 1.8f, labelPaint.fontSpacing + gap() * .5f)
        val maximum = min(width * 1.5f, max(1f, (getHeight() - 2 * gap()) * .5f - label))
        fun local(p: Int): ThumbnailTransition.Cell {
            val crop = crops[p]
            val raw = width / crop.width() * pages[p].height / pages[p].width * crop.height()
            val factor = min(1f, maximum / raw.coerceAtLeast(1f))
            val w = width * factor
            val x = gap() + p % columns * (width + gap()) + (width - w) / 2
            return ThumbnailTransition.Cell(p, RectF(x, 0f, x + w, raw * factor))
        }
        return ThumbnailReflow.Scene(columns, pages.size, page, centre - local(page).frame.height() / 2,
            getHeight().toFloat(), gap().toFloat(), 0f, ::local, { first, end ->
                var tallest = 0f
                for (p in first until end) tallest = max(tallest, local(p).frame.height())
                tallest + label + gap()
            })
    }

    private fun adoptReflow(motion: ThumbnailReflow, target: Int) {
        val scene = motion.layout(target)
        val frame = scene.cell(motion.page).frame
        thumbnailColumns = target
        zoomMode = "grid"
        zoom = 1f / target
        focusedPage = motion.page
        overviewFocus = motion.page
        rebuild()
        sx = 0f
        sy = layout.top[motion.page] - frame.top
        constrain()
        thumbnailPages = emptySet()
        wantedPages = scene.visible.map { it.page }.toSet()
        PageLayouts.rememberColumns(PageZoom.preferences(context), target)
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
                    if (!closed) { notifyPage(); host.scaleChanged(); invalidate() }
                }
            })
    }

    private fun drawReflow(canvas: Canvas, motion: ThumbnailReflow) {
        canvas.drawColor(palette.background)
        val frames = motion.frames()
        thumbnailPages = motion.pages().toSet()
        wantedTiles = emptySet()
        wantedPages = thumbnailPages
        val cached = tiles.snapshot().entries.groupBy { it.key.page }
        for (cell in frames) {
            if (cell.frame.bottom + layout.labelHeight < 0 || cell.frame.top >= getHeight()) continue
            drawCachedPage(canvas, cell.page, cell.content, cached = cached[cell.page] ?: emptyList())
            labelPaint.color = palette.foreground
            canvas.drawText(host.pageLabel(cell.page, false) ?: (cell.page + 1).toString(), cell.content.centerX(),
                cell.content.bottom + gap() * .25f - labelPaint.fontMetrics.ascent, labelPaint)
        }
        for (page in thumbnailPages.sortedBy { abs(it - motion.page) }) {
            if (previews.get(page) == null && page !in previewFailed && previewPending.size < 64 && previewPending.add(page))
                host.preview(page)
        }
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
        canvas.drawColor(palette.background)
        for (cell in motion.grid) if (cell.page != motion.page) {
            drawCachedPage(canvas, cell.page, cell.content)
            labelPaint.color = palette.foreground
            canvas.drawText(host.pageLabel(cell.page, false) ?: (cell.page + 1).toString(), cell.content.centerX(),
                cell.content.bottom + gap() * .25f - labelPaint.fontMetrics.ascent, labelPaint)
        }
        canvas.drawColor((palette.background and 0x00ffffff) or (motion.backgroundAlpha shl 24))
        for (cell in motion.reading) if (cell.page != motion.page)
            drawCachedPage(canvas, cell.page, cell.content, motion.backgroundAlpha)
        drawCachedPage(canvas, motion.page, motion.rect())
    }

    fun pageRect(page: Int): RectF = RectF(pageLeft(page), layout.top[page] - sy,
        pageLeft(page) + layout.pageWidth[page], layout.top[page] - sy + layout.height[page])

    fun fit() {
        zoomTo(PageZoom.Mode.FIT)
    }

    fun columns(count: Int) {
        PageLayouts.rememberColumns(PageZoom.preferences(context), count)
        cancelZoom()
        val position = DocRef("")
        save(position)
        thumbnailColumns = max(2, min(6, count))
        zoom = if (overview()) minZoom() else zoom
        if (hasLayout) {
            rebuild()
            restore(position)
            notifyPage()
            invalidate()
        }
    }

    fun crop(enabled: Boolean) {
        cancelZoom()
        if (cropEnabled == enabled) return
        val a: Anchor? = if (!hasLayout) null else anchorAt(getWidth() / 2f, getHeight() / 2f)
        cropEnabled = enabled
        refreshPreset()
        if (hasLayout) {
            rebuild()
            restoreAnchor(a!!)
            notifyPage()
            invalidate()
        }
    }

    fun mode(mode: PdfReadMode) {
        host.interaction()
        cancelZoom()
        if (readMode == mode) return
        val position = DocRef("")
        save(position)
        readMode = mode
        if (mode == PdfReadMode.PAGED && PageZoom.Mode.from(zoomMode) in PageZoom.stripModes) {
            zoomMode = PageZoom.Mode.FIT.id
            position.pageZoomMode = zoomMode
        }
        clearSelection()
        if (hasLayout) {
            rebuild()
            restore(position)
            notifyPage()
            invalidate()
        }
    }

    @JvmOverloads
    fun go(page: Int, fraction: Float, userCommand: Boolean = true) {
        if (userCommand) host.interaction()
        val page = page.coerceIn(0, pages.size - 1)
        cancelZoom()
        if (kotlin.math.abs(page - focusedPage) == 1) {
            if (readMode == PdfReadMode.PAGED && !overview())
                beginDirectPageTransition(page.compareTo(focusedPage)) {
                    dragPrevious = focusedPage
                    dragPreviousRect = pageRect(focusedPage)
                }
            else beginPageTransition()
        } else cancelPageTransition()
        focusedPage = page
        overviewFocus = if (overview()) page else -1
        if (!hasLayout) {
            val part = sequence.part(page)
            initial!!.pdfPage = part.source
            initial!!.pageHalf = part.half
            initial!!.pageHalfOrder = page - sequence.index(part.source)
            initial!!.pdfOffset = fraction
            return
        }
        fling.forceFinished(true)
        if (layout.paged && layout.activePage != page) rebuild()
        val crop: PdfMargins.Bounds = layout.crops[page]
        sy =
            (layout.top[page] +
                (PdfPageLayout.clamp(fraction, crop.top, crop.bottom) - crop.top) *
                    layout.fullHeight[page])
        constrain()
        notifyPage()
        invalidate()
    }

    fun turn(delta: Int) {
        val p: Int = currentPage() + delta
        if (p >= 0 && p < pages.size) host.openPage(p)
    }

    fun openThumbnail(x: Float, y: Float) {
        val page: Int = layout.hit(x + sx - left(), y + sy)
        if (page < 0) return
        focusedPage = page
        zoomMode = "free"
        rebuild()
        host.openPage(page)
        zoomTo(PageZoom.Mode.FIT, getWidth() / 2f, getHeight() / 2f, page)
    }

    fun scroll(dx: Float, dy: Float) {
        if (!hasLayout) return
        overviewFocus = -1
        sx += dx
        sy += dy
        constrain()
        notifyPage()
        invalidate()
    }

    fun maxX(): Float {
        return max(0f, layout.span + gap() * 2 - getWidth())
    }

    fun maxScroll(): Float {
        if (overview()) return max(0f, layout.total - getHeight())
        return max(layout.total - getHeight(), layout.rowTop[layout.rowTop.size - 1])
    }

    fun constrain() {
        if (hasLayout) {
            sx = PdfPageLayout.clamp(sx, 0f, maxX())
            sy = PdfPageLayout.clamp(sy, 0f, maxScroll())
        }
    }

    fun currentPage(): Int {
        if (!hasLayout) return focusedPage
        pinchAnchor?.takeIf { pinching }?.let { return it.page }
        if (overviewFocus in pages.indices) {
            val rect = pageRect(overviewFocus)
            if (rect.bottom > 0 && rect.top < getHeight()) return overviewFocus
        }
        if (layout.paged) return layout.activePage
        val first: Int = layout.pageAt(sy + (if (overview() || !cropEnabled) gap() else 0))
        return if (
            focusedPage >= first &&
                focusedPage <= layout.lastAt(sy + (if (overview() || !cropEnabled) gap() else 0))
        )
            focusedPage
        else first
    }

    fun notifyPage() {
        val p: Int = currentPage()
        if (p != visiblePage) {
            visiblePage = p
            setContentDescription(
                host.pageLabel(p, true) ?: context.resources.getString(R.string.pdf_page_of, p + 1, pages.size)
            )
            host.pageChanged(p)
        }
    }

    override fun computeScroll() {
        if (fling.computeScrollOffset()) {
            sx = fling.getCurrX().toFloat()
            sy = fling.getCurrY().toFloat()
            notifyPage()
            postInvalidateOnAnimation()
        }
    }

    fun rasterWidth(p: Int): Int {
        return max(1, min(65536, ceil(layout.fullWidth[p] / 64).toInt() * 64))
    }

    fun rasterHeight(p: Int, width: Int): Int {
        return max(
            1,
            Math.round(min(16000000f, width.toFloat() * pages[p].height / pages[p].width)),
        )
    }

    override fun draw(canvas: Canvas) {
        if (!hasLayout || closed || !foreground) { canvas.drawColor(palette.background); return }
        thumbnailReflow?.let { drawReflow(canvas, it); return }
        val motion = thumbnailTransition
        val hidden = if (motion != null) canvas.save().also { canvas.clipRect(0f, 0f, 0f, 0f) } else -1
        val reading = if (motion != null && (pinching || motion.returning)) ArrayList<ThumbnailTransition.Cell>() else null
        canvas.drawColor(palette.background)
        notifyPage()
        prepareThumbnailsWhenSettled()
        val previewRequests: MutableList<Int> = ArrayList<Int>()
        val cropRequests: MutableList<Int> = ArrayList<Int>()
        val tileRequests: MutableList<Tile> = ArrayList<Tile>()
        val demand: MutableSet<Tile> = HashSet<Tile>()
        val pageDemand: MutableSet<Int> = HashSet<Int>()
        val firstPage: Int = layout.pageAt(sy)
        val lastPage: Int = layout.lastAt(sy + getHeight())
        val cachedPages: MutableMap<Int, MutableList<Map.Entry<Tile, Bitmap>>> =
            HashMap<Int, MutableList<Map.Entry<Tile, Bitmap>>>()
        for (entry in tiles.snapshot().entries) {
            val page: Int = entry.key.page
            if (page >= firstPage && page <= lastPage)
                cachedPages
                    .computeIfAbsent(page) { ignored: Int -> ArrayList<Map.Entry<Tile, Bitmap>>() }
                    .add(entry)
        }
        for (p in firstPage..lastPage) {
            val oldTiles = cachedPages[p]?.sortedBy { it.key.width } ?: emptyList()
            var fullPageCached: Boolean = false
            for (entry in oldTiles) {
                val tile: Tile = entry.key
                if (
                    tile.x == 0 &&
                        tile.y == 0 &&
                        tile.w == tile.width &&
                        tile.h == tile.height &&
                        !entry.value.isRecycled
                )
                    fullPageCached = true
            }
            val x: Float = pageLeft(p)
            val y: Float = layout.top[p] - sy
            val visible: RectF = RectF(x, y, x + layout.pageWidth[p], y + layout.height[p])
            if (y > getHeight() || visible.bottom + layout.labelHeight < 0) continue
            if (reading != null && reading.size < ThumbnailGrid.PRELOAD_LIMIT) reading.add(ThumbnailTransition.Cell(p, RectF(visible)))
            pageDemand.add(p)
            val preview: Bitmap? = previews.get(p)
            if (
                preview == null &&
                    (!fullPageCached || pageColors != null && pageMonochrome.get(p) == null) &&
                    !previewFailed.contains(p) &&
                    previewPending.size < 64 &&
                    previewPending.add(p)
            )
                previewRequests.add(p)
            if (cropEnabled && margins[p] == null && cropPending.size < 32 && cropPending.add(p))
                cropRequests.add(p)
            if (thumbnailTransition?.page == p) continue
            paint.setColorFilter(null)
            paint.setColor(colors(p)?.background ?: Color.WHITE)
            canvas.drawRect(visible, paint)
            val saved: Int = canvas.save()
            canvas.clipRect(visible)
            paint.setColorFilter(colors(p)?.filter)
            if (preview != null && !preview.isRecycled)
                canvas.drawBitmap(
                    preview,
                    null,
                    RectF(
                        fullLeft(p),
                        fullTop(p),
                        fullLeft(p) + layout.fullWidth[p],
                        fullTop(p) + layout.fullHeight[p],
                    ),
                    paint,
                )
            val width: Int = rasterWidth(p)
            val height: Int = rasterHeight(p, width)
            // Keep the last rendered image visible across zoom levels until replacement tiles
            // arrive.
            for (entry in oldTiles) if (
                entry.key.page == p && (overview() || entry.key.width != width) && !entry.value.isRecycled
            )
                drawTile(canvas, entry.key, entry.value)
            val viewport: RectF = RectF(visible)
            if (!overview() && viewport.intersect(0f, 0f, getWidth().toFloat(), getHeight().toFloat())) {
                val x0: Int =
                    max(
                        0,
                        ((viewport.left - fullLeft(p)) / layout.fullWidth[p] * width).toInt() /
                            TILE,
                    )
                val x1: Int =
                    min(
                        (width - 1) / TILE,
                        max(
                            x0,
                            ceil((viewport.right - fullLeft(p)) / layout.fullWidth[p] * width)
                                .toInt() - 1,
                        ) / TILE,
                    )
                val y0: Int =
                    max(
                        0,
                        ((viewport.top - fullTop(p)) / layout.fullHeight[p] * height).toInt() /
                            TILE,
                    )
                val y1: Int =
                    min(
                        (height - 1) / TILE,
                        max(
                            y0,
                            ceil((viewport.bottom - fullTop(p)) / layout.fullHeight[p] * height)
                                .toInt() - 1,
                        ) / TILE,
                    )
                for (ty in y0..y1) for (tx in x0..x1) {
                    val tile: Tile =
                        tile(
                            p,
                            width,
                            height,
                            tx * TILE,
                            ty * TILE,
                            min(TILE, width - tx * TILE),
                            min(TILE, height - ty * TILE),
                        )
                    val image: Bitmap? = tiles.get(tile)
                    if (image != null && !image.isRecycled) drawTile(canvas, tile, image)
                    if (!scaling) {
                        demand.add(tile)
                        if (image == null && pending.size < 48 && pending.add(tile))
                            tileRequests.add(tile)
                    }
                }
            }
            canvas.restoreToCount(saved)
            if (overview()) {
                labelPaint.setColor(palette.foreground)
                canvas.drawText(
                    host.pageLabel(p, false) ?: (p + 1).toString(),
                    x + layout.pageWidth[p] / 2,
                    visible.bottom + gap() * .25f - labelPaint.getFontMetrics().ascent,
                    labelPaint,
                )
            }
        }
        // Warm only small previews of the future grid, after requests for the reading viewport.
        val visiblePages = pageDemand.toSet()
        for (p in thumbnailPages) {
            pageDemand.add(p)
            if (previews.get(p) == null && p !in previewFailed && previewPending.size < 64 && previewPending.add(p))
                previewRequests.add(p)
            if (cropEnabled && margins[p] == null && cropPending.size < 32 && cropPending.add(p)) cropRequests.add(p)
        }
        // Publish immutable demand before any worker can start a newly enqueued render.
        wantedTiles = Collections.unmodifiableSet<Tile>(demand)
        wantedPages = Collections.unmodifiableSet<Int>(pageDemand)
        for (page in previewRequests) if (page in visiblePages) host.preview(page)
        for (tile in tileRequests) host.tile(tile)
        for (page in previewRequests) if (page !in visiblePages) host.preview(page)
        for (page in cropRequests) host.crop(page)
        paint.setColorFilter(null)
        if (!overview()) {
            drawBounds(canvas, highlightPage, highlights, (palette.accent and 0x00ffffff) or 0x77000000)
            val selection = selection
            if (selection != null && (!layout.paged || layout.activePage == selection.page)) {
                drawBounds(canvas, selection.page, selection.bounds, 0x776E98FF)
                paint.setColor(palette.accent)
                if (!selection.bounds.isEmpty()) {
                    val a: RectF = selection.bounds.get(0)
                    val b: RectF = selection.bounds.get(selection.bounds.size - 1)
                    canvas.drawCircle(
                        pointX(selection.page, a.left),
                        pointY(selection.page, a.bottom),
                        gap() * .65f,
                        paint,
                    )
                    canvas.drawCircle(
                        pointX(selection.page, b.right),
                        pointY(selection.page, b.bottom),
                        gap() * .65f,
                        paint,
                    )
                }
            }
        }
        if (motion != null) {
            if (reading != null) motion.reading = reading
            canvas.restoreToCount(hidden)
            drawThumbnailTransition(canvas, motion)
        }
    }

    fun drawTile(canvas: Canvas, tile: Tile, bitmap: Bitmap) {
        val p: Int = tile.page
        canvas.drawBitmap(
            bitmap,
            null,
            RectF(
                fullLeft(p) + tile.x / tile.width.toFloat() * layout.fullWidth[p],
                fullTop(p) + tile.y / tile.height.toFloat() * layout.fullHeight[p],
                fullLeft(p) + (tile.x + tile.w) / tile.width.toFloat() * layout.fullWidth[p],
                fullTop(p) + (tile.y + tile.h) / tile.height.toFloat() * layout.fullHeight[p],
            ),
            paint,
        )
    }

    fun tile(page: Int, width: Int, height: Int, x: Int, y: Int, w: Int, h: Int): Tile {
        val key: Long =
            (page.toLong() shl 50) or
                (width.toLong() shl 32) or
                ((x / TILE).toLong() shl 23) or
                (y / TILE).toLong()
        var result: Tile? = tileKeys.get(key)
        if (result == null || result.height != height || result.w != w || result.h != h) {
            if (tileKeys.size() >= 512) tileKeys.clear()
            result = Tile(page, width, height, x, y, w, h)
            tileKeys.put(key, result)
        }
        return result
    }

    fun drawBounds(canvas: Canvas, page: Int, bounds: List<RectF>, color: Int) {
        if (page < 0 || page >= pages.size || (layout.paged && layout.activePage != page)) return
        paint.setColor(color)
        val save: Int = canvas.save()
        canvas.clipRect(
            pageLeft(page),
            layout.top[page] - sy,
            pageLeft(page) + layout.pageWidth[page],
            layout.top[page] - sy + layout.height[page],
        )
        for (r in bounds) canvas.drawRect(
            pointX(page, r.left),
            pointY(page, r.top),
            pointX(page, r.right),
            pointY(page, r.bottom),
            paint,
        )
        canvas.restoreToCount(save)
    }

    override fun pageTransitionReady(): Boolean = previews.get(focusedPage) != null ||
        previewFailed.contains(focusedPage) || tiles.snapshot().keys.any { it.page == focusedPage }

    override fun preparePageDrag(direction: Int): Boolean {
        dragPage = -1
        val page = host.swipeTarget(focusedPage, direction) ?: return false
        if (page !in pages.indices) return false
        dragPage = page
        dragPrevious = focusedPage
        dragPreviousRect = pageRect(focusedPage)
        requestDragPreview()
        return true
    }

    private fun requestDragPreview() {
        val page = dragPage
        if (page >= 0 && previews.get(page) == null && page !in previewFailed &&
            previewPending.size < 64 && previewPending.add(page)) host.preview(page)
    }

    override fun pageDragCommand(direction: Int): Runnable? =
        if (dragPage in pages.indices) host.swipeCommand(dragPage) else null

    override fun pageDragFinished() { dragPage = -1; dragPrevious = -1 }

    override fun drawPreviousPage(canvas: Canvas) {
        canvas.drawColor(palette.background)
        if (dragPrevious in pages.indices) drawCachedPage(canvas, dragPrevious, dragPreviousRect)
    }

    override fun drawPageNeighbor(canvas: Canvas) {
        val page = dragPage
        if (page !in pages.indices || !hasLayout) return
        requestDragPreview()
        canvas.drawColor(palette.background)
        val crop = layout.crops[page]
        val height = layout.height[page]
        val left = max(gap().toFloat(), (getWidth() - layout.width) / 2f)
        val spacing = if (cropEnabled) 0f else gap().toFloat()
        val total = height + spacing * 2
        val top = if (total < getHeight()) max(gap().toFloat(), (getHeight() - height) / 2f)
            else spacing - min(spacing, max(0f, total - getHeight()))
        drawCachedPage(canvas, page, RectF(left, top, left + layout.width, top + height))
    }

    private fun drawCachedPage(canvas: Canvas, page: Int, rect: RectF, alpha: Int = 255,
        cached: List<Map.Entry<Tile, Bitmap>>? = null) {
        val previousAlpha = paint.alpha
        val crop = layout.crops[page]
        val fullWidth = rect.width() / crop.width()
        val fullHeight = rect.height() / crop.height()
        val x = rect.left - crop.left * fullWidth
        val y = rect.top - crop.top * fullHeight
        val saved = canvas.save()
        canvas.clipRect(rect)
        paint.colorFilter = null
        paint.color = colors(page)?.background ?: Color.WHITE
        paint.alpha = alpha
        canvas.drawRect(rect, paint)
        paint.colorFilter = colors(page)?.filter
        previews.get(page)?.takeUnless { it.isRecycled }?.let { image ->
            canvas.drawBitmap(image, null, RectF(x, y, x + fullWidth, y + fullHeight), paint)
        }
        for ((tile, image) in (cached ?: tiles.snapshot().entries.filter { it.key.page == page }).sortedBy { it.key.width }) {
            if (!image.isRecycled) canvas.drawBitmap(image, null, RectF(
                x + tile.x / tile.width.toFloat() * fullWidth,
                y + tile.y / tile.height.toFloat() * fullHeight,
                x + (tile.x + tile.w) / tile.width.toFloat() * fullWidth,
                y + (tile.y + tile.h) / tile.height.toFloat() * fullHeight), paint)
        }
        paint.colorFilter = null
        paint.alpha = previousAlpha
        canvas.restoreToCount(saved)
    }

    fun tileReady(tile: Tile, bitmap: Bitmap?) {
        pending.remove(tile)
        if (!wanted(tile)) {
            bitmap?.recycle()
            // Freeing an obsolete slot must let the current viewport enqueue its tiles.
            if (!closed && wantedTiles.any { it !in pending && tiles.get(it) == null }) invalidate()
            return
        }
        if (bitmap != null) tiles.put(tile, bitmap)
        invalidate()
    }

    @JvmOverloads
    fun previewReady(page: Int, bitmap: Bitmap?, failed: Boolean, monochrome: Boolean = false) {
        previewPending.remove(page)
        if (!pageWanted(page)) {
            bitmap?.recycle()
            if (dragPage >= 0 && previews.get(dragPage) == null) invalidate()
            return
        }
        if (bitmap != null) { previews.put(page, bitmap); pageMonochrome.put(page, monochrome) }
        if (failed) previewFailed.add(page)
        invalidate()
    }

    fun cropReady(page: Int, bounds: PdfMargins.Bounds?) {
        cropPending.remove(page)
        if (closed) return
        if (bounds != null) {
            val prepared = !overview() && page in thumbnailPages && margins[page] != bounds
            val position: Anchor? =
                if (!hasLayout) null else anchorAt(getWidth() / 2f, getHeight() / 2f)
            margins[page] = bounds
            if (cropEnabled && position != null && thumbnailReflow == null) {
                if (overview() && overviewFocus in pages.indices) {
                    placeThumbnails(overviewFocus)
                    thumbnailTransition?.let { motion ->
                        motion.retarget(pageRect(overviewFocus))
                        motion.grid = thumbnailScene(motion.page)
                    }
                } else {
                    rebuild()
                    restoreAnchor(position)
                }
                notifyPage()
            }
            if (prepared) prepareThumbnailWindow()
        }
        invalidate()
    }

    fun wanted(tile: Tile): Boolean {
        return !closed && wantedTiles.contains(tile)
    }

    fun pageWanted(page: Int): Boolean {
        return !closed && (wantedPages.contains(page) || page in thumbnailPages || dragPage == page)
    }

    @JvmOverloads
    fun highlight(page: Int, bounds: List<RectF>, reveal: Boolean = true) {
        highlightPage = page
        highlights = bounds
        if (reveal && !bounds.isEmpty() && hasLayout) {
            if (overview()) {
                focusedPage = page
                setZoom(1f, getWidth() / 2f, getHeight() / 2f)
            }
            go(page, bounds.get(0).top, false)
            // Near the page head, context must not move the active result onto the prior page.
            sy = max(layout.top[page], sy - getHeight() * .25f)
            constrain()
            notifyPage()
        }
        invalidate()
    }

    fun clearSelection() {
        selection = null
        anchor = null
        host.selectionCleared()
        invalidate()
    }

    fun hit(x: Float, y: Float, select: Boolean, anchor: Int?) {
        if (!hasLayout) return
        val p: Int = layout.hit(x + sx - left(), y + sy)
        if (p < 0) return
        val nx: Float = (x - fullLeft(p)) / layout.fullWidth[p]
        val ny: Float = (y - fullTop(p)) / layout.fullHeight[p]
        if (select) host.select(p, nx, ny, anchor) else host.tap(p, nx, ny)
    }

    override fun touch(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) host.interaction()
        if (event.actionMasked == MotionEvent.ACTION_DOWN) cancelPageTransition()
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            touching = true
            removeCallbacks(prepareThumbnails)
            thumbnailScheduled = false
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) touching = false
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN && zoomTransition.running())
            cancelZoom()
        if (closed) return false
        if (event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN) {
            draggingSelection = false
            val cancel: MotionEvent = MotionEvent.obtain(event)
            cancel.setAction(MotionEvent.ACTION_CANCEL)
            gestures.onTouchEvent(cancel)
            cancel.recycle()
        }
        val selection = selection
        if (
            event.getActionMasked() == MotionEvent.ACTION_DOWN &&
                selection != null &&
                hasLayout &&
                !selection.bounds.isEmpty() &&
                !overview()
        ) {
            val a: RectF = selection.bounds.get(0)
            val b: RectF = selection.bounds.get(selection.bounds.size - 1)
            val threshold: Float = gap() * 2.5f
            if (
                hypot(
                    event.getX() - pointX(selection.page, a.left),
                    event.getY() - pointY(selection.page, a.bottom),
                ) < threshold
            ) {
                draggingSelection = true
                anchor = selection.end - 1
            } else if (
                hypot(
                    event.getX() - pointX(selection.page, b.right),
                    event.getY() - pointY(selection.page, b.bottom),
                ) < threshold
            ) {
                draggingSelection = true
                anchor = selection.start
            }
        }
        if (draggingSelection && event.getPointerCount() == 1) {
            if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                val now: Long = android.os.SystemClock.uptimeMillis()
                if (now - lastSelection > 70) {
                    lastSelection = now
                    hit(event.getX(), event.getY(), true, anchor)
                }
                if (event.getY() < gap() * 3) scroll(0f, -gap().toFloat())
                if (event.getY() > getHeight() - gap() * 3) scroll(0f, gap().toFloat())
            }
            if (
                event.getActionMasked() == MotionEvent.ACTION_UP ||
                    event.getActionMasked() == MotionEvent.ACTION_CANCEL
            )
                draggingSelection = false
            return true
        }
        scale.onTouchEvent(event)
        if (pinching && pinchStartSpan > 0 && event.pointerCount == 2 &&
            (event.actionMasked == MotionEvent.ACTION_MOVE || event.actionMasked == MotionEvent.ACTION_POINTER_UP)) {
            val span = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
            setZoom(pinchStartZoom * span / pinchStartSpan,
                (event.getX(0) + event.getX(1)) / 2, (event.getY(0) + event.getY(1)) / 2)
            pinchVelocity.sample(event.eventTime, pinchLayout?.distance ?: 0f)
        }
        // The detector may end below its minimum span while both fingers still touch the screen.
        if (pinching && ((event.actionMasked == MotionEvent.ACTION_POINTER_UP && event.pointerCount <= 2) ||
                event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL))
            finishPinch(scale.focusX, scale.focusY, event.actionMasked != MotionEvent.ACTION_CANCEL, event.eventTime)
        if (handlePageDrag(event, hasLayout && layout.paged && zoom <= 1.02f && !scaling, gestures)) return true
        if (
            !scaling &&
                event.getPointerCount() == 1 &&
                event.getActionMasked() != MotionEvent.ACTION_POINTER_UP
        )
            gestures.onTouchEvent(event)
        return true
    }

    fun active(value: Boolean) {
        if (foreground == value) return
        foreground = value
        if (!value) {
            cancelPageTransition()
            cancelZoom()
            fling.forceFinished(true)
            touching = false
            removeCallbacks(prepareThumbnails)
            thumbnailScheduled = false
        } else invalidate()
    }

    override fun detached() {
        thumbnailPages = emptySet()
        thumbnailKey = null
        thumbnailScheduled = false
        touching = false
        wantedPages = emptySet()
        cancelZoom()
        fling.forceFinished(true)
    }

    override fun accessibilityTurn(direction: Int): Boolean {
        if (hasLayout && layout.paged) turn(direction)
        else scroll(0f, direction * getHeight() * .8f)
        return true
    }

    override fun close() {
        cancelZoom()
        super.close()
        closed = true
        zoomTransition.close()
        fling.forceFinished(true)
        wantedTiles = mutableSetOf<Tile>()
        wantedPages = mutableSetOf<Int>()
        tiles.evictAll()
        previews.evictAll()
        tileKeys.clear()
        pending.clear()
        previewPending.clear()
        cropPending.clear()
        clearSelection()
    }

    fun projectionIdle(): Boolean = !closed && !touching && !scaling && fling.isFinished &&
        !pageMotionActive && thumbnailTransition == null && !zoomTransition.running()

    /** Rebase demanded geometry without losing the source point or unchanged cached pages. */
    fun reproject(next: PageSequence, sizes: List<PdfEngine.PageSize>, rotation: RotatedPdfEngine? = null) {
        val before = sequence
        val previousRotation = orientation
        val gridAnchor = if (hasLayout && overview()) pageRect(currentPage()).let { anchorAt(it.centerX(), it.centerY()) } else null
        val saved = DocRef("")
        if (hasLayout) save(saved) else initial?.let(saved::copyProgress)
        unresolvedHalf?.let { original ->
            if (original.pdfPage == saved.pdfPage && saved.pageHalf == 0 && !next.isWhole(saved.pdfPage)) {
                saved.pageHalf = original.pageHalf
                saved.pdfX = original.pdfX
            }
            if (!next.isWhole(original.pdfPage) || original.pdfPage != saved.pdfPage) unresolvedHalf = null
        }
        fun mapped(page: Int): Int? {
            if (page !in 0 until before.size) return null
            val part = before.part(page)
            val index = next.index(part.source, part.half)
            val changed = next.part(index)
            return index.takeIf { changed.half == part.half && kotlin.math.abs(changed.cut - part.cut) < .00002f &&
                (previousRotation?.rotated(page) == true) == (rotation?.rotated(index) == true) }
        }
        val oldPreviews = previews.snapshot()
        val oldTiles = tiles.snapshot()
        val oldColors = pageMonochrome.snapshot()
        val oldMargins = margins
        cancelZoom()
        cancelPageTransition()
        clearSelection()
        sequence = next
        orientation = rotation
        pages = sizes
        margins = arrayOfNulls(sizes.size)
        for (page in oldMargins.indices) mapped(page)?.let { margins[it] = oldMargins[page] }
        previews.evictAll(); tiles.evictAll(); tileKeys.clear(); pageMonochrome.evictAll()
        pending.clear(); previewPending.clear(); previewFailed.clear(); cropPending.clear()
        oldPreviews.forEach { (page, bitmap) ->
            mapped(page)?.let { previews.put(it, bitmap) }
            // A new pair can immediately use the already displayed whole-page preview.
            if (mapped(page) == null && before.part(page).half == 0 && previousRotation?.rotated(page) != true) {
                val source = before.part(page).source
                if (!next.isWhole(source)) for (half in 1..2) {
                    val index = next.index(source, half)
                    if (rotation?.rotated(index) == true) continue
                    val part = next.part(index)
                    val left = (part.left * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
                    val right = ((part.left + part.width) * bitmap.width).toInt().coerceIn(left + 1, bitmap.width)
                    val preview = Bitmap.createBitmap(bitmap, left, 0, right - left, bitmap.height)
                    previews.put(index, preview)
                    pageMonochrome.put(index, PageColors.monochrome(preview))
                }
            }
        }
        oldTiles.forEach { (tile, image) -> mapped(tile.page)?.let { tiles.put(tile.copy(page = it), image) } }
        oldColors.forEach { (page, color) -> mapped(page)?.let { pageMonochrome.put(it, color) } }
        focusedPage = next.index(saved.pdfPage, saved.pageHalf)
        overviewFocus = if (overview()) focusedPage else -1
        refreshPreset()
        thumbnailPages = emptySet(); thumbnailKey = null
        if (hasLayout) {
            rebuild()
            if (gridAnchor != null) {
                val old = before.part(gridAnchor.page)
                val oldPoint = if (previousRotation?.rotated(gridAnchor.page) == true)
                    ContentRotation.inverse(gridAnchor.x, gridAnchor.y) else PointF(gridAnchor.x, gridAnchor.y)
                val globalX = old.left + old.width * oldPoint.x
                val side = if (old.half != 0) old.half else if (globalX < next.cut(old.source)) 1 else 2
                val page = next.index(old.source, side)
                val part = next.part(page)
                val x = ((globalX - part.left) / part.width).coerceIn(0f, 1f)
                val point = if (rotation?.rotated(page) == true) ContentRotation.forward(x, oldPoint.y) else PointF(x, oldPoint.y)
                restoreAnchor(Anchor(page, point.x, point.y,
                    gridAnchor.screenX, gridAnchor.screenY))
            } else restore(saved)
            if (overview()) overviewFocus = focusedPage
            visiblePage = -1
            notifyPage()
        } else initial = saved
        invalidate()
    }

    fun colors(value: PageColors?) {
        pageColors = value
        cancelPageTransition()
        invalidate()
    }

    companion object {
        const val TILE: Int = 512
    }
}
