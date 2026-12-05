package app.reader404.ui

import app.reader404.R
import app.reader404.formats.PdfEngine
import app.reader404.formats.PdfMargins
import app.reader404.formats.PdfPageLayout
import app.reader404.formats.PdfReadMode
import app.reader404.reader.AppPalette
import app.reader404.reader.PageZoom
import app.reader404.storage.DocRef

import android.content.Context
import android.graphics.*
import android.util.DisplayMetrics
import android.util.LongSparseArray
import android.util.LruCache
import android.view.*
import android.widget.OverScroller
import java.util.*
import java.util.function.*
import kotlin.math.*

/** Virtual PDF/DjVu geometry, gestures and bounded tile cache; rendered by Compose Canvas. */
internal class PdfCanvas(
    context: Context,
    @JvmField val pages: List<PdfEngine.PageSize>,
    initial: DocRef,
    @JvmField val palette: AppPalette,
    @JvmField val host: Host,
    columns: Int,
    crop: Boolean,
    mode: PdfReadMode,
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
        fun tile(tile: Tile)

        fun preview(page: Int)

        fun crop(page: Int)

        fun openPage(page: Int)

        fun pageChanged(page: Int)

        fun tap(page: Int, x: Float, y: Float)

        fun select(page: Int, x: Float, y: Float, anchor: Int?)

        fun selectionCleared() {}

        fun scaleChanged() {}

        fun bookmarkTurn(direction: Int): Boolean = false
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
    @JvmField val margins = arrayOfNulls<PdfMargins.Bounds>(pages.size)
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
    @JvmField var sx = 0f
    @JvmField var sy = 0f
    @JvmField var zoomMode: String
    @JvmField var rasterUnits = false
    @JvmField var sourceDpi = IntToDoubleFunction { 160.0 }
    @JvmField val zoomTransition = ZoomTransition()
    @JvmField var cropEnabled: Boolean
    @JvmField var night = false
    @JvmField var scaling = false
    @JvmField var draggingSelection = false
    @JvmField var anchor: Int? = null
    @JvmField var selection: PdfEngine.Selection? = null
    @JvmField var highlights: List<RectF> = emptyList()
    private var initial: DocRef? = initial.copy()
    private var lastSelection = 0L

    init {
        thumbnailColumns = max(2, min(6, columns))
        cropEnabled = crop
        readMode = mode
        focusedPage = max(0, min(pages.size - 1, initial.pdfPage))

        zoom = PageZoom.clamp(initial.pdfZoom)
        zoomMode = if (initial.pageZoomMode.isEmpty()) "free" else initial.pageZoomMode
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
        labelPaint.setTextSize(12 * context.resources.getDisplayMetrics().scaledDensity)
        labelPaint.setTextAlign(Paint.Align.CENTER)
        fling = OverScroller(context)

        scale =
            ScaleGestureDetector(
                context,
                object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
                        cancelZoom()
                        scaling = true
                        draggingSelection = false
                        clearSelection()
                        fling.forceFinished(true)
                        wantedTiles = mutableSetOf<Tile>()
                        return true
                    }

                    override fun onScale(d: ScaleGestureDetector): Boolean {
                        setZoom(zoom * d.getScaleFactor(), d.getFocusX(), d.getFocusY())
                        return true
                    }

                    override fun onScaleEnd(d: ScaleGestureDetector) {
                        scaling = false
                        if (overview()) zoom = minZoom()
                        else if (zoom < metrics(focusedPage).factor(PageZoom.Mode.FIT))
                            setZoom(
                                metrics(focusedPage).factor(PageZoom.Mode.FIT),
                                d.getFocusX(),
                                d.getFocusY(),
                            )
                        host.scaleChanged()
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
                        if (
                            !overview() &&
                                zoom <= 1.02f &&
                                first != null &&
                                abs(vx) > abs(vy) * 1.3f &&
                                abs(e.getX() - first.getX()) > max(gap() * 3f, getWidth() * .12f)
                        ) {
                            turn(if (vx < 0) 1 else -1)
                            return true
                        }
                        if (layout.paged && zoom <= 1.02f && first != null) {
                            if (
                                abs(vx) > abs(vy) * 1.25f &&
                                    abs(e.getX() - first.getX()) > gap() * 3
                            ) {
                                turn(if (vx < 0) 1 else -1)
                                return true
                            }
                            if (
                                abs(vy) > abs(vx) * 1.5f &&
                                    abs(e.getY() - first.getY()) > gap() * 4 &&
                                    ((vy < 0 && sy >= maxScroll() - 1) || (vy > 0 && sy <= 1))
                            ) {
                                turn(if (vy < 0) 1 else -1)
                                return true
                            }
                        }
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
        layout =
            PdfPageLayout(
                pages,
                width,
                spacing,
                columns,
                if (cropEnabled) margins else null,
                paged,
                focusedPage,
                if (overview()) max(gap() * 1.8f, labelPaint.getFontSpacing() + gap() * .5f)
                else 0f,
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
        var position: DocRef? = initial
        if (position == null && hasLayout) {
            position = DocRef("")
            save(position)
        }
        refreshPreset()
        rebuild()
        if (position != null) restore(position)
        initial = null
        constrain()
        invalidate()
    }

    fun restore(ref: DocRef) {
        focusedPage = max(0, min(pages.size - 1, ref.pdfPage))
        if (layout.paged && layout.activePage != focusedPage) rebuild()
        val crop: PdfMargins.Bounds = layout.crops[focusedPage]
        sy =
            (layout.top[focusedPage] +
                (PdfPageLayout.clamp(ref.pdfOffset, crop.top, crop.bottom) - crop.top) *
                    layout.fullHeight[focusedPage])
        sx =
            ((PdfPageLayout.clamp(ref.pdfX, crop.left, crop.right) - crop.left) *
                layout.fullWidth[focusedPage])
        constrain()
    }

    fun position(ref: DocRef) {
        cancelZoom()
        zoom = PageZoom.clamp(ref.pdfZoom)
        zoomMode = if (ref.pageZoomMode.isEmpty()) "free" else ref.pageZoomMode
        focusedPage = max(0, min(pages.size - 1, ref.pdfPage))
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
            ref.pdfPage = p
            ref.pdfOffset =
                PdfPageLayout.clamp(
                    layout.crops[p].top + (sy - layout.top[p]) / layout.fullHeight[p],
                    0f,
                    1f,
                )
            ref.pdfX = PdfPageLayout.clamp(layout.crops[p].left + sx / layout.fullWidth[p], 0f, 1f)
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
        if (zoomTransition.running()) {
            zoomMode = "free"
            zoomTransition.cancel()
        }
        scaling = false
    }

    fun setZoom(value: Float, focusX: Float, focusY: Float) {
        var value: Float = value
        if (!hasLayout) return
        val grid: Boolean = overview()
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
        val a: Anchor = anchorAt(focusX, focusY)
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
        cancelZoom()
        if (!hasLayout) {
            zoomMode = mode.id
            return
        }
        val tapped: Anchor = anchorAt(x, y)
        val anchor: Anchor =
            if (mode == PageZoom.Mode.FIT) Anchor(page, .5f, .5f, getWidth() / 2f, getHeight() / 2f)
            else if (tapped.page == page) tapped else Anchor(page, .5f, .5f, x, y)
        focusedPage = anchor.page
        val from: Float = zoom
        val to: Float = metrics(focusedPage).factor(mode)
        zoomMode = mode.id
        clearSelection()
        scaling = true
        zoomTransition.start(
            context,
            from,
            to,
            Consumer { value: Float ->
                if (closed) return@Consumer
                zoom = value
                rebuild()
                restoreAnchor(anchor)
                invalidate()
            },
            Runnable {
                scaling = false
                if (!closed) {
                    refreshPreset()
                    rebuild()
                    restoreAnchor(anchor)
                    notifyPage()
                    host.scaleChanged()
                    invalidate()
                }
            },
        )
    }

    fun thumbnails() {
        cancelZoom()
        if (!hasLayout) return
        val a: Anchor = anchorAt(getWidth() / 2f, getHeight() / 2f)
        zoomMode = "grid"
        zoom = minZoom()
        clearSelection()
        rebuild()
        restoreAnchor(a)
        notifyPage()
        invalidate()
    }

    fun fit() {
        zoomTo(PageZoom.Mode.FIT)
    }

    fun columns(count: Int) {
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
        if (readMode == mode) return
        val position = DocRef("")
        save(position)
        readMode = mode
        clearSelection()
        if (hasLayout) {
            rebuild()
            restore(position)
            notifyPage()
            invalidate()
        }
    }

    fun go(page: Int, fraction: Float) {
        var page: Int = page
        cancelZoom()
        if (kotlin.math.abs(page - focusedPage) == 1) beginPageTransition() else cancelPageTransition()
        page = max(0, min(pages.size - 1, page))
        focusedPage = page
        if (!hasLayout) {
            initial!!.pdfPage = page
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
        if (host.bookmarkTurn(delta)) return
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
                context.resources.getString(R.string.pdf_page_of, p + 1, pages.size)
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
        canvas.drawColor(palette.background)
        if (!hasLayout || closed) return
        notifyPage()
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
            val visible: RectF = RectF(x, y, x + layout.width, y + layout.height[p])
            if (y > getHeight() || visible.bottom + layout.labelHeight < 0) continue
            pageDemand.add(p)
            val preview: Bitmap? = previews.get(p)
            if (
                preview == null &&
                    !fullPageCached &&
                    !previewFailed.contains(p) &&
                    previewPending.size < 64 &&
                    previewPending.add(p)
            )
                previewRequests.add(p)
            if (cropEnabled && margins[p] == null && cropPending.size < 32 && cropPending.add(p))
                cropRequests.add(p)
            paint.setColorFilter(null)
            paint.setColor(if (night) palette.codeBackground else Color.WHITE)
            canvas.drawRect(visible, paint)
            val saved: Int = canvas.save()
            canvas.clipRect(visible)
            paint.setColorFilter(if (night) NIGHT_FILTER else null)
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
                entry.key.page == p && entry.key.width != width && !entry.value.isRecycled
            )
                drawTile(canvas, entry.key, entry.value)
            val viewport: RectF = RectF(visible)
            if (viewport.intersect(0f, 0f, getWidth().toFloat(), getHeight().toFloat())) {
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
                    (p + 1).toString(),
                    x + layout.width / 2,
                    visible.bottom + gap() * .25f - labelPaint.getFontMetrics().ascent,
                    labelPaint,
                )
            }
        }
        // Publish immutable demand before any worker can start a newly enqueued render.
        wantedTiles = Collections.unmodifiableSet<Tile>(demand)
        wantedPages = Collections.unmodifiableSet<Int>(pageDemand)
        for (page in previewRequests) host.preview(page)
        for (page in cropRequests) host.crop(page)
        for (tile in tileRequests) host.tile(tile)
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
            pageLeft(page) + layout.width,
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

    fun previewReady(page: Int, bitmap: Bitmap?, failed: Boolean) {
        previewPending.remove(page)
        if (!pageWanted(page)) {
            bitmap?.recycle()
            return
        }
        if (bitmap != null) previews.put(page, bitmap)
        if (failed) previewFailed.add(page)
        invalidate()
    }

    fun cropReady(page: Int, bounds: PdfMargins.Bounds?) {
        cropPending.remove(page)
        if (closed) return
        if (bounds != null) {
            val position: Anchor? =
                if (!hasLayout) null else anchorAt(getWidth() / 2f, getHeight() / 2f)
            margins[page] = bounds
            if (cropEnabled && position != null) {
                rebuild()
                restoreAnchor(position)
                notifyPage()
            }
        }
        invalidate()
    }

    fun wanted(tile: Tile): Boolean {
        return !closed && wantedTiles.contains(tile)
    }

    fun pageWanted(page: Int): Boolean {
        return !closed && wantedPages.contains(page)
    }

    fun highlight(page: Int, bounds: List<RectF>) {
        highlightPage = page
        highlights = bounds
        if (!bounds.isEmpty() && hasLayout) {
            if (overview()) {
                focusedPage = page
                setZoom(1f, getWidth() / 2f, getHeight() / 2f)
            }
            go(page, bounds.get(0).top)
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
        if (event.actionMasked == MotionEvent.ACTION_DOWN) cancelPageTransition()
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
        if (
            !scaling &&
                event.getPointerCount() == 1 &&
                event.getActionMasked() != MotionEvent.ACTION_POINTER_UP
        )
            gestures.onTouchEvent(event)
        return true
    }

    override fun detached() {
        cancelZoom()
        fling.forceFinished(true)
    }

    override fun accessibilityTurn(direction: Int): Boolean {
        if (hasLayout && layout.paged) turn(direction)
        else scroll(0f, direction * getHeight() * .8f)
        return true
    }

    override fun close() {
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

    companion object {
        @JvmField
        val NIGHT_FILTER =
            ColorMatrixColorFilter(
                floatArrayOf(
                    -.7882353f,
                    0f,
                    0f,
                    0f,
                    222f,
                    0f,
                    -.7921569f,
                    0f,
                    0f,
                    229f,
                    0f,
                    0f,
                    -.7960784f,
                    0f,
                    242f,
                    0f,
                    0f,
                    0f,
                    1f,
                    0f,
                )
            )
        const val TILE: Int = 512
    }
}
