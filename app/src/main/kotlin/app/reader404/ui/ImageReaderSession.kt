package app.reader404.ui
import app.reader404.reader.ContentRotation

import app.reader404.reader.ReadingHint

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.formats.ComicArchive
import app.reader404.formats.PdfMargins
import app.reader404.formats.PdfReadMode
import app.reader404.library.ReadingBookmark
import app.reader404.media.ImageCodec
import app.reader404.media.ImageSettings
import app.reader404.media.VideoCodec
import app.reader404.media.VideoKinds
import app.reader404.reader.PageZoom
import app.reader404.reader.PageSequence
import app.reader404.reader.SpreadSettings
import app.reader404.reader.PageColors
import app.reader404.reader.PageThemeScope
import app.reader404.reader.TextSearch
import app.reader404.storage.DirectoryIndex
import app.reader404.storage.DocRef
import app.reader404.storage.SafePaths

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import kotlin.math.*
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

internal class ImageReaderSession
@JvmOverloads
constructor(activity: MainActivity, initial: DocRef, archive: ComicArchive? = null) :
    ReaderSession {
    @JvmRecord
    data class Photo
    @JvmOverloads
    constructor(
        val metadata: ImageCodec.Metadata,
        val margins: PdfMargins.Bounds,
        val error: String,
        val duration: Long = 0,
        val monochrome: Boolean = false,
        val leftMargins: PdfMargins.Bounds? = null,
        val rightMargins: PdfMargins.Bounds? = null,
        val leftMonochrome: Boolean = monochrome,
        val rightMonochrome: Boolean = monochrome,
        val split: Float? = .5f,
    )

    @JvmRecord
    data class Key(
        val uri: String,
        val version: Int,
        val pixels: Int,
        val l: Int,
        val t: Int,
        val r: Int,
        val b: Int,
    ) {
        fun area() = android.graphics.RectF(l / 32f, t / 32f, r / 32f, b / 32f)
    }

    @JvmRecord
    data class Want(
        val page: Int,
        val area: android.graphics.RectF,
        val pixels: Int,
        val visible: Boolean,
    )

    @JvmField val a: MainActivity
    private val document: DocRef
        get() = requireNotNull(a.current)

    @JvmField val canvas: GalleryCanvas
    @JvmField val video: GalleryVideo
    val playback = GalleryPlayback(this)
    var footer by mutableStateOf(ReaderFooterState(toolsLabel = R.string.image_tools))
        private set

    private var menuExpanded by mutableStateOf(false)
    private var modal by mutableStateOf<ReaderModal?>(null)
    @JvmField val codec: ImageCodec
    @JvmField val tree: String
    @JvmField val path: String
    @JvmField val comic: ComicArchive?
    val spreadIdentity: String
    private val spreadConfig: SpreadSettings.Configuration
    private val spreadMode: PageSequence.Mode
    private val analyzer by lazy { app.reader404.reader.SpreadAnalyzer(a) }
    private var analyzerUsed = false
    private val spreadForced: Set<String>
    private val spreadExceptions: Set<String>
    @Volatile @JvmField var sequence = PageSequence.create(1, PageSequence.Mode.OFF)
    private var restoreHalf = initial.pageHalf
    private var restoreSource = initial.pdfPage
    private var restoreUri = initial.uri
    private var singleRow: DirectoryIndex.Row? = null
    @JvmField
    val decoder: java.util.concurrent.ExecutorService =
        java.util.concurrent.Executors.newSingleThreadExecutor()
    @JvmField val ui: android.os.Handler = android.os.Handler(android.os.Looper.getMainLooper())
    @JvmField val scanning: android.os.CancellationSignal = android.os.CancellationSignal()
    @JvmField
    val draining: java.util.concurrent.atomic.AtomicBoolean =
        java.util.concurrent.atomic.AtomicBoolean()
    @JvmField
    val rows: android.util.LruCache<Int, DirectoryIndex.Row> =
        android.util.LruCache<Int, DirectoryIndex.Row>(512)
    @JvmField
    val photos: android.util.LruCache<String, ImageReaderSession.Photo> =
        android.util.LruCache<String, ImageReaderSession.Photo>(512)
    @JvmField
    val resolutions: android.util.LruCache<String, Float> =
        android.util.LruCache<String, Float>(512)
    @JvmField
    val revisions: android.util.LruCache<String, Int> = android.util.LruCache<String, Int>(512)
    @Volatile @JvmField var imageRevision: Int = 0
    @JvmField
    val posters: android.util.LruCache<String, ImageCodec.Raster> =
        object : android.util.LruCache<String, ImageCodec.Raster>(12 * 1024 * 1024) {
            override fun sizeOf(k: String, v: ImageCodec.Raster): Int {
                return v.bitmap.getAllocationByteCount()
            }
        }
    @JvmField
    val regions: android.util.LruCache<ImageReaderSession.Key, ImageCodec.Raster> =
        object :
            android.util.LruCache<ImageReaderSession.Key, ImageCodec.Raster>(16 * 1024 * 1024) {
            override fun sizeOf(k: ImageReaderSession.Key, v: ImageCodec.Raster): Int {
                return v.bitmap.getAllocationByteCount()
            }
        }
    @JvmField
    val failedRegions: android.util.LruCache<ImageReaderSession.Key, Boolean> =
        android.util.LruCache<ImageReaderSession.Key, Boolean>(256)
    @JvmField
    val display: android.util.LruCache<String, ImageReaderSession.Key> =
        android.util.LruCache<String, ImageReaderSession.Key>(256)
    @Volatile @JvmField var index: DirectoryIndex? = null
    @Volatile
    @JvmField
    var wants: List<ImageReaderSession.Want> = mutableListOf<ImageReaderSession.Want>()
    private val releaseSignal = kotlinx.coroutines.CompletableDeferred<Unit>()
    override val released: kotlinx.coroutines.Deferred<Unit>
        get() = releaseSignal

    @Volatile @JvmField var closed: Boolean = false
    @Volatile @JvmField var foreground: Boolean = true
    @Volatile @JvmField var animationsEnabled: Boolean = true
    var contentAnimated by mutableStateOf(false)
        private set
    @JvmField
    val unavailableVideoPosters: android.util.LruCache<String, Int> =
        android.util.LruCache<String, Int>(512)
    @Volatile @JvmField var animationPage: Int = -1
    @Volatile @JvmField var animationIdentity: String = ""
    @Volatile @JvmField var animationAttempt: String = ""
    @JvmField var animation: ImageCodec.Animation? = null
    @Volatile @JvmField var scanEpoch: Int = 0
    @Volatile @JvmField var dataEpoch: Int = 0
    @JvmField var count: Int = 1
    @JvmField var focused: Int = 0
    private val positionScope =
        kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate
        )
    private var positionLookup: kotlinx.coroutines.Job? = null
    fun cancelPositionRestore() {
        positionLookup?.cancel()
        positionLookup=null
    }
    @JvmField var relocating: Boolean = false
    @JvmField var skipPreviousSave: Boolean = false
    @JvmField val settled: java.lang.Runnable = { this.persistSettled() }

    fun persistSettled() {
        if (!closed && foreground && a.ready) {
            a.savePosition(true)
            a.prefs.edit().putString("last", document.id()).apply()
        }
    }

    init {
        comic = archive
        a = activity
        foreground = a.resumed && a.screen.equals("home")
        codec = ImageCodec(a, a.storage)
        tree = initial.tree
        path = if (initial.tree.isEmpty()) "" else SafePaths.parent(initial.path)
        spreadIdentity = if (comic != null || tree.isEmpty()) initial.id() else "folder\n$tree\n$path"
        spreadConfig = SpreadSettings.configuration(a.prefs, SpreadSettings.IMAGES, spreadIdentity)
        spreadMode = spreadConfig.mode
        spreadForced = SpreadSettings.forced(a.prefs, spreadIdentity)
        spreadExceptions = SpreadSettings.exceptions(a.prefs, spreadIdentity)
        sequence = PageSequence.create(comic?.pages?.size ?: 1, spreadMode) { source ->
            val key = if (comic == null) initial.uri else source.toString()
            (comic == null && VideoKinds.supported(initial.name, initial.mime)) || key in spreadExceptions ||
                spreadConfig.method == SpreadSettings.Method.AUTO && key !in spreadForced
        }
        count = sequence.size
        focused = sequence.index(if (comic == null) 0 else initial.pdfPage, initial.pageHalf)
        if (comic == null)
            rows.put(
                focused,
                DirectoryIndex.Row(0, 0, initial.name, initial.mime, initial.uri, false, -1),
            )
        else {
            rows.put(focused, comic.row(sequence.part(focused).source))
        }
        if (comic == null) singleRow = rows.get(focused)
        canvas = GalleryCanvas(this, initial)
        refreshPageTheme()
        video = GalleryVideo(this)
        animationsEnabled = a.prefs.getBoolean(ImageSettings.AUTO_ANIMATION, true)

        updateLabel()
        canvas.reindex(focused, count, false)
        if (comic == null) scan(false)
    }

    @androidx.compose.runtime.Composable
    override fun Content() {

        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).clipToBounds()) {
                ReaderCanvas(canvas)
                GalleryVideoSurface(video)
            }
            ReaderDocumentFooter(a,
                footer,
                ReaderFooterActions(
                    { turn(-1) },
                    { turn(1) },
                    { a.bookmarks.show(a.bookmarks.mode()) },
                    {},
                    { menuExpanded = true },
                ),
                entries = ::tools, expanded = menuExpanded, dismiss = { menuExpanded = false })
        }
        ReaderModalContent(modal, { modal = null })
    }

    override fun fullscreen(on: Boolean) {
        footer = footer.copy(visible = !on)
        if (on) menuExpanded = false
    }

    override fun positionLabel(): String {
        return footer.title
    }

    override fun hintData(): ReadingHint = ReadingHint(
        file = if (comic != null) document.name else row(canvas.currentPage())?.name.orEmpty(),
        page = if (count > 0) pageLabel(canvas.currentPage(), true) else "",
        progress = documentProgress()?.let { DocumentProgress.percent(it.fraction).label }.orEmpty(),
    )

    override fun documentProgress(): DocumentProgress? =
        if (spreadConfig.method == SpreadSettings.Method.AUTO) SpreadUi.progress(a, sequence, canvas.currentPage())
        else DocumentProgress.pages(canvas.currentPage(), count)

    fun row(page: Int): DirectoryIndex.Row? {
        return rows.get(page)
    }

    fun findNextVideo(after: Int, wrap: Boolean, found: (Int?) -> Unit) {
        val source = index ?: return
        val projection = sequence
        if (closed) return
        decoder.execute {
            val next = try { source.nextVideo(projection.part(after).source, wrap)?.let { projection.index(it) } } catch (_: Exception) { null }
            ui.post { if (!closed && source === index && projection === sequence) found(next) }
        }
    }

    fun photo(page: Int): ImageReaderSession.Photo? {
        val r: DirectoryIndex.Row? = row(page)
        return if (r == null) null else photos.get(r.uri)
    }

    fun poster(page: Int): ImageCodec.Raster? {
        val r: DirectoryIndex.Row? = row(page)
        return if (r == null) null else posters.get(r.uri)
    }

    private fun displayKey(page: Int, uri: String): String {
        val projection = sequence
        val half = if (page in 0 until projection.size) projection.part(page).half else 0
        return if (half == 0) uri else "$uri\nhalf:$half"
    }

    fun pageBounds(page: Int, crop: Boolean): PdfMargins.Bounds {
        val part = sequence.part(page)
        val area = PdfMargins.Bounds(part.left, 0f, part.left + part.width, 1f)
        val photo = photo(page) ?: return area
        if (!crop || isVideo(page)) return area
        return when (part.half) {
            1 -> photo.leftMargins ?: area
            2 -> photo.rightMargins ?: area
            else -> photo.margins
        }
    }

    fun pageMonochrome(page: Int, photo: Photo): Boolean = when (sequence.part(page).half) {
        1 -> photo.leftMonochrome
        2 -> photo.rightMonochrome
        else -> photo.monochrome
    }

    private fun makePhoto(meta: ImageCodec.Metadata, bitmap: android.graphics.Bitmap, source: String): Photo {
        val full = PdfMargins.detect(bitmap)
        val mono = PageColors.monochrome(bitmap)
        if (spreadMode == PageSequence.Mode.OFF || meta.animated) return Photo(meta, full, "", monochrome = mono)
        val cut = when {
            source in spreadExceptions -> null
            source in spreadForced -> .5f
            spreadConfig.method == SpreadSettings.Method.AUTO -> { analyzerUsed = true; analyzer.analyze(bitmap).cut }
            else -> .5f
        } ?: return Photo(meta, full, "", monochrome = mono, split = null)
        val left = PdfMargins.Bounds(0f, 0f, cut, 1f)
        val right = PdfMargins.Bounds(cut, 0f, 1f, 1f)
        return Photo(meta, full, "", monochrome = mono,
            leftMargins = PdfMargins.detect(bitmap, left), rightMargins = PdfMargins.detect(bitmap, right),
            leftMonochrome = PageColors.monochrome(bitmap, android.graphics.RectF(0f, 0f, cut, 1f)),
            rightMonochrome = PageColors.monochrome(bitmap, android.graphics.RectF(cut, 0f, 1f, 1f)), split = cut)
    }

    /** Unknown animated WebP/APNG is resolved when decoded; the visible source stays anchored. */
    private fun eligibility(page: Int, photo: Photo): Boolean {
        val projection = sequence
        if (spreadMode == PageSequence.Mode.OFF || page !in 0 until projection.size) return false
        if (canvas.touching || canvas.scaling || canvas.pageMotionActive || canvas.thumbnailTransition != null ||
            canvas.playbackMoving || !canvas.scroller.isFinished()) return false
        val row = row(page) ?: return false
        val part = projection.part(page)
        val current = projection.part(canvas.currentPage())
        if (playback.running && part.source != current.source) return false
        val excluded = (if (comic == null) row.uri else part.source.toString()) in spreadExceptions
        val next = projection.withCut(part.source, if (excluded || photo.metadata.animated || VideoKinds.supported(row.name, row.mime)) null else photo.split)
        if (next === projection) return false
        val currentRow = row(canvas.currentPage())
        val saved = document.copy()
        val gridTop = if (canvas.grid()) canvas.cells.firstOrNull { it.page == canvas.currentPage() }?.rect?.top?.minus(canvas.gap() / 2) else null
        canvas.save(saved)
        val continuing = playback.reindex(projection, next)
        val side = if (current.half == 0 && (if (comic == null) currentRow?.uri == restoreUri else current.source == restoreSource) && restoreHalf != 0) restoreHalf else current.half
        val target = next.index(current.source, side)
        if (!next.isWhole(current.source)) restoreHalf = 0
        synchronized(this) {
            sequence = next
            ++dataEpoch
            wants = emptyList()
            rows.evictAll()
            if (currentRow != null) rows.put(target, currentRow)
            count = next.size
            focused = target
            animationPage = if (canvas.grid()) -1 else target
        }
        canvas.reindex(target, count, true)
        if (gridTop != null) canvas.restoreGridRow(gridTop) else canvas.restorePosition(saved.pdfOffset)
        updateLabel()
        if (continuing) playback.projectionReady()
        return true
    }

    private fun projection(source: DirectoryIndex): PageSequence {
        if (spreadMode == PageSequence.Mode.OFF) return PageSequence.create(source.images, spreadMode)
        return PageSequence.build(source.images, spreadMode) { builder ->
            if (spreadConfig.method == SpreadSettings.Method.AUTO) {
                builder.allWhole()
                for (uri in spreadForced) {
                    val page = source.imagePosition(uri)
                    if (page >= 0) builder.split(page)
                }
            }
            source.spreadSingles().use { cursor ->
                while (cursor.moveToNext()) {
                    scanning.throwIfCanceled()
                    builder.whole(cursor.getInt(0))
                }
            }
            for (uri in spreadExceptions) {
                val page = source.imagePosition(uri)
                if (page >= 0) builder.whole(page)
            }
        }
    }

    fun region(page: Int): ImageCodec.Raster? {
        val r: DirectoryIndex.Row? = row(page)
        if (r == null) return null
        val key: ImageReaderSession.Key? = display.get(displayKey(page, r.uri))
        return if (key == null) null else regions.get(key)
    }

    fun wanted(requests: List<ImageReaderSession.Want>, center: Int) {
        if (closed || relocating) return
        for (request in requests) {
            val photo = photo(request.page)
            if (photo != null && photo.error.isEmpty() && eligibility(request.page, photo)) return
        }
        animationPage = if (canvas.grid()) -1 else center
        focus(center)
        val focusedRow: DirectoryIndex.Row? = row(center)
        val identity: String = if (focusedRow == null) "" else focusedRow.uri
        if (!identity.equals(animationIdentity)) {
            video.reset()
            stopAnimation()
            animationIdentity = identity
            animationAttempt = ""
        }
        if (animationPage < 0) {
            stopAnimation()
            animationAttempt = ""
        }
        if (wants.size != requests.size || wants.indices.any { wants[it].page != requests[it].page }) {
            // Negative results live only while their page stays in the demand window. Returning
            // later retries once through normal demand; no timer, full-cache scan or idle decoding.
            val nextPages = requests.mapTo(HashSet()) { it.page }
            val nextUris = requests.mapNotNullTo(HashSet()) { row(it.page)?.uri }
            for (old in wants) if (old.page !in nextPages) {
                val oldUri = row(old.page)?.uri ?: continue
                if (oldUri in nextUris) continue // The other half of the same spread is still wanted.
                if (photos.get(oldUri)?.error?.isNotEmpty() == true) {
                    photos.remove(oldUri)
                    revisions.remove(oldUri)
                }
                for (key in failedRegions.snapshot().keys) if (key.uri == oldUri) failedRegions.remove(key)
            }
        }
        wants = requests
        var centerCell: GalleryCanvas.Cell? = null
        for (cell in canvas.cells) if (cell.page == center) centerCell = cell
        val centerPhoto: ImageReaderSession.Photo? =
            if (focusedRow == null) null else photos.get(identity)
        video.bind(
            focusedRow,
            if (centerCell == null) null else centerCell.content,
            canvas.grid(),
            if (centerPhoto == null) 0 else centerPhoto.duration,
        )
        val settled = !canvas.touching && !canvas.scaling && !canvas.pageMotionActive &&
            !canvas.playbackMoving && canvas.scroller.isFinished()
        if (settled) video.motionEnded()
        val animated = centerPhoto?.metadata?.animated == true
        contentAnimated = animated
        val ready = centerPhoto != null && (!animated || !animationsEnabled || animation != null ||
            animationAttempt == identity && !draining.get())
        playback.presented(center, ready, animated, settled)
        if (
            missing() ||
                animationsEnabled &&
                    animationPage >= 0 &&
                    centerPhoto != null &&
                    centerPhoto.metadata.animated &&
                    !identity.equals(animationAttempt)
        )
            drain()
    }

    fun drain() {
        if (closed || !foreground || !draining.compareAndSet(false, true)) return
        decoder.execute({
            val batch: List<ImageReaderSession.Want> = wants
            val batchEpoch: Int = dataEpoch
            val revision: Int = imageRevision
            try {
                for (want in batch) {
                    if (closed || !foreground || batchEpoch != dataEpoch || revision != imageRevision) break
                    if (!wantedNow(want.page)) continue
                    val projection = sequence
                    if (want.page !in 0 until projection.size) break
                    val sourcePage = projection.part(want.page).source
                    var row: DirectoryIndex.Row?
                    synchronized(this@ImageReaderSession) {
                        if (batchEpoch != dataEpoch) break
                        row = rows.get(want.page)
                        val source: DirectoryIndex? = index
                        if (row == null && source != null) {
                            for (entry in
                                source.window(
                                    java.lang.Math.max(0, sourcePage - 16),
                                    64,
                                    true,
                                    "",
                                    null,
                                )) {
                                val first = sequence.index(entry.imagePosition)
                                rows.put(first, entry)
                                if (!sequence.isWhole(entry.imagePosition)) rows.put(first + 1, entry)
                            }
                            row = rows.get(want.page)
                        }
                    }
                    if (row == null && comic != null) {
                        row = comic.row(sourcePage)
                        if (row != null) rows.put(want.page, row)
                    }
                    if (row == null && index == null && comic == null) {
                        row = singleRow
                        if (row != null) rows.put(want.page, row)
                    }
                    val entry = row ?: continue
                    var photo: ImageReaderSession.Photo? = photos.get(entry.uri)
                    val refreshing: Boolean = revisions.get(entry.uri) != revision
                    var uri: android.net.Uri = android.net.Uri.parse(entry.uri)
                    try {
                        if (VideoKinds.supported(entry.name, entry.mime)) {
                            if (
                                photo == null ||
                                    refreshing ||
                                    posters.get(entry.uri) == null &&
                                        unavailableVideoPosters.get(entry.uri) != revision
                            ) {
                                val result: VideoCodec.Result =
                                    VideoCodec.inspect(a, uri, want.pixels)
                                if (!accepts(want.page, batchEpoch, revision)) {
                                    result.poster?.bitmap?.recycle()
                                    continue
                                }
                                photos.put(
                                    entry.uri,
                                    ImageReaderSession.Photo(
                                        result.metadata,
                                        PdfMargins.Bounds.FULL,
                                        "",
                                        result.duration,
                                    ),
                                )
                                revisions.put(entry.uri, revision)
                                if (result.poster != null) posters.put(entry.uri, result.poster)
                                else {
                                    posters.remove(entry.uri)
                                    unavailableVideoPosters.put(entry.uri, revision)
                                }
                                ui.post({
                                    if (!closed && batchEpoch == dataEpoch) canvas.dataChanged()
                                })
                            }
                            continue
                        }
                        if (
                            photo == null ||
                                refreshing ||
                                photo.error.isEmpty() && posters.get(entry.uri) == null
                        ) {
                            if (comic != null) uri = comic.extract(sourcePage)
                            val meta: ImageCodec.Metadata =
                                if (photo == null || refreshing) codec.inspect(uri, entry.name)
                                else photo.metadata
                            resolutions.put(entry.uri, codec.dpi(uri))
                            val poster: ImageCodec.Raster =
                                codec.decode(
                                    uri,
                                    meta,
                                    android.graphics.RectF(0f, 0f, 1f, 1f),
                                    java.lang.Math.min(120000, want.pixels),
                                )
                            if (!accepts(want.page, batchEpoch, revision)) {
                                poster.bitmap.recycle()
                                continue
                            }
                            photo =
                                makePhoto(meta, poster.bitmap, if (comic == null) entry.uri else sourcePage.toString())
                            photos.put(entry.uri, photo)
                            revisions.put(entry.uri, revision)
                            posters.put(entry.uri, poster)
                            ui.post({
                                if (!closed && batchEpoch == dataEpoch) {
                                    if (!eligibility(want.page, photo)) canvas.dataChanged()
                                }
                            })
                        }
                        if (
                            photo.error.isEmpty() &&
                                want.visible &&
                                want.pixels > 160000 &&
                                wantedNow(want.page)
                        ) {
                            val key: ImageReaderSession.Key =
                                rasterKey(
                                    entry.uri,
                                    want.area,
                                    want.pixels,
                                    revision,
                                )
                            if (!regionWanted(want.page, key)) continue
                            if (regions.get(key) == null && failedRegions.get(key) == null) {
                                if (comic != null) uri = comic.extract(sourcePage)
                                if (!accepts(want.page, batchEpoch, revision) || !regionWanted(want.page, key)) continue
                                val raster = codec.decode(uri, photo.metadata, key.area(), key.pixels)
                                if (!accepts(want.page, batchEpoch, revision) || !regionWanted(want.page, key)) {
                                    raster.bitmap.recycle()
                                    continue
                                }
                                regions.put(key, raster)
                            }
                            if (regionWanted(want.page, key)) display.put(displayKey(want.page, entry.uri), key)
                        }
                    } catch (failure: java.util.concurrent.CancellationException) {
                        // Cancellation is not an unreadable page and must never enter a negative cache.
                        break
                    } catch (failure: java.lang.Exception) {
                        if (!accepts(want.page, batchEpoch, revision)) continue
                        recordFailure(entry, photo.takeUnless { refreshing }, want, revision, failure)
                    } catch (failure: java.lang.LinkageError) {
                        if (!accepts(want.page, batchEpoch, revision)) continue
                        recordFailure(entry, photo.takeUnless { refreshing }, want, revision, failure)
                    } catch (failure: java.lang.OutOfMemoryError) {
                        if (!accepts(want.page, batchEpoch, revision)) continue
                        recordFailure(entry, photo.takeUnless { refreshing }, want, revision, failure)
                    }
                    revisions.put(entry.uri, revision)
                    if (want.visible)
                        ui.post({
                            if (!closed) canvas.invalidate()
                        })
                }
                prepareAnimation()
            } finally {
                draining.set(false)
                ui.post({
                    if (!closed) {
                        canvas.invalidate()
                        if (batch !== wants && missing()) drain()
                    }
                })
            }
        })
    }

    private fun recordFailure(entry: DirectoryIndex.Row, photo: Photo?, want: Want, revision: Int, failure: Throwable) {
        android.util.Log.w("404reader", "Page ${want.page + 1} load failed (${failure.javaClass.simpleName})", failure)
        if (photo != null && posters.get(entry.uri) != null) {
            // Keep the usable poster; suppress only this failed high-resolution request.
            if (regionWanted(want.page, rasterKey(entry.uri, want.area, want.pixels, revision)))
                failedRegions.put(rasterKey(entry.uri, want.area, want.pixels, revision), true)
        } else {
            val error = ComicErrors.reason(failure) ?: when {
                failure is OutOfMemoryError -> "image_limit"
                failure.message == "image_limit" -> "image_limit"
                else -> "image_invalid"
            }
            photos.put(entry.uri, Photo(ImageCodec.Metadata(800, 1100, 1, false, ""), PdfMargins.Bounds.FULL, error))
        }
    }

    private fun accepts(page: Int, epoch: Int, revision: Int) =
        !closed && foreground && dataEpoch == epoch && imageRevision == revision && wantedNow(page)

    fun regionWanted(page: Int, region: Key): Boolean {
        if (closed || !foreground || region.version != imageRevision) return false
        return wants.any { it.page == page && it.visible && it.pixels > 160000 &&
            key(region.uri, it.area, it.pixels) == region }
    }

    fun wantedNow(page: Int): Boolean {
        for (w in wants) if (w.page == page) return true
        return false
    }

    fun missing(): Boolean {
        for (w in wants) {
            val r: DirectoryIndex.Row? = rows.get(w.page)
            if (r == null) return true
            val p: ImageReaderSession.Photo? = photos.get(r.uri)
            if (p == null || revisions.get(r.uri) != imageRevision) return true
            if (VideoKinds.supported(r.name, r.mime)) {
                if (
                    posters.get(r.uri) == null &&
                        unavailableVideoPosters.get(r.uri) != imageRevision
                )
                    return true
                continue
            }
            if (!p.error.isEmpty()) continue
            if (posters.get(r.uri) == null) return true
            if (
                w.visible &&
                    w.pixels > 160000 &&
                    regions.get(key(r.uri, w.area, w.pixels)) == null &&
                    failedRegions.get(key(r.uri, w.area, w.pixels)) == null
            )
                return true
        }
        return false
    }

    fun prepareAnimation() {
        val revision: Int = imageRevision
        val page: Int = animationPage
        val row: DirectoryIndex.Row? = rows.get(page)
        if (row == null) return
        val photo: ImageReaderSession.Photo? = photos.get(row.uri)
        if (
            !animationsEnabled ||
                page < 0 ||
                photo == null ||
                (revisions.get(row.uri) != revision) ||
                !photo.error.isEmpty() ||
                !photo.metadata.animated ||
                closed ||
                !foreground
        )
            return
        synchronized(this) {
            if (row.uri.equals(animationAttempt)) return
            animationAttempt = row.uri
        }
        try {
            val next: ImageCodec.Animation? =
                codec.animation(
                    if (comic == null) android.net.Uri.parse(row.uri) else comic.extract(sequence.part(page).source),
                    photo.metadata,
                )
            ui.post({
                if (
                    closed ||
                        revision != imageRevision ||
                        !foreground ||
                        !animationsEnabled ||
                        animationPage < 0 ||
                        !row.uri.equals(animationIdentity) ||
                        next == null
                ) {
                    if (next != null) next.close()
                    return@post
                }
                stopAnimation()
                animation = next
                next.drawable.setCallback(canvas)
                next.drawable.start()
                canvas.invalidate()
            })
        } catch (ignored: java.lang.Exception) {
            /* Static poster remains available. */
        } catch (ignored: java.lang.LinkageError) {} catch (ignored: java.lang.OutOfMemoryError) {}
    }

    fun stopAnimation() {
        if (animation != null) {
            animation?.close()
            animation = null
        }
    }

    fun active(value: Boolean) {
        foreground = value && a.resumed && !closed
        canvas.active(foreground)
        if (!foreground) ui.removeCallbacks(settled)
        if (!foreground) playback.cancel()
        video.active(foreground)
        animationsEnabled = a.prefs.getBoolean(ImageSettings.AUTO_ANIMATION, true)
        if (!foreground || !animationsEnabled) stopAnimation()
        else {
            animationAttempt = ""
            canvas.invalidate()
        }
        if (foreground) canvas.invalidate()
    }

    fun rotationKey(page: Int, photo: Photo?): String =
        if (isVideo(page) || photo?.metadata?.animated == true) ContentRotation.MEDIA else ContentRotation.IMAGES

    fun isVideo(page: Int): Boolean {
        val row: DirectoryIndex.Row? = row(page)
        return row != null && VideoKinds.supported(row.name, row.mime)
    }

    fun videoSize(uri: String, width: Int, height: Int) {
        if (closed || width <= 0 || height <= 0 || width > 65536 || height > 65536) return
        val before: ImageReaderSession.Photo? = photos.get(uri)
        if (before != null && before.metadata.width == width && before.metadata.height == height)
            return
        photos.put(
            uri,
            ImageReaderSession.Photo(
                ImageCodec.Metadata(width, height, 1, false, "video"),
                PdfMargins.Bounds.FULL,
                "",
                if (before == null) 0 else before.duration,
            ),
        )
        canvas.dataChanged()
    }

    fun settingsChanged() {
        playback.settingsChanged()
        val next: Boolean = a.prefs.getBoolean(ImageSettings.AUTO_ANIMATION, true)
        if (next != animationsEnabled) {
            animationsEnabled = next
            stopAnimation()
            animationAttempt = ""
        }
        video.settingsChanged()
        canvas.invalidate()
    }

    fun focus(page: Int) {
        if (relocating) return
        if (comic != null) {
            val changed: Boolean = focused != page
            focused = page
            val part = sequence.part(page)
            document.pdfPage = part.source
            document.pageHalf = part.half
            document.pageHalfOrder = page - sequence.index(part.source)
            updateLabel()
            if (changed) positionChanged()
            return
        }
        val r: DirectoryIndex.Row? = rows.get(page)
        if (r == null) return
        if (document.uri.equals(r.uri)) {
            val changed = focused != page
            focused = page
            val part = sequence.part(page)
            document.pageHalf = part.half
            document.pageHalfOrder = page - sequence.index(part.source)
            if (!document.name.equals(r.name)) {
                document.name = r.name
                a.updateHeader()
            }
            updateLabel()
            if (changed) positionChanged()
            return
        }
        if (!skipPreviousSave) {
            video.save(document)
            canvas.save(document, focused)
            a.libraryState.persist(document)
        }
        skipPreviousSave = false
        focused = page
        val next = DocRef(r.uri)
        next.uri = r.uri
        next.name = r.name
        next.title = ""
        next.mime = r.mime
        next.tree = tree
        next.path = if (path.isEmpty()) r.name else path + "/" + r.name
        next.pdfZoom = canvas.zoom
        next.pageZoomMode = canvas.zoomMode
        val part = sequence.part(page)
        next.pageHalf = part.half
        next.pageHalfOrder = page - sequence.index(part.source)
        a.current = next
        a.libraryState.remember(next)
        cancelPositionRestore()
        positionLookup = positionScope.launch {
            val saved = a.libraryState.library.document(r.uri)?.restore()
            if (!closed && a.current === next && saved != null) {
                next.videoPosition = if (playback.running) 0 else saved.videoPosition
                if (!playback.running && VideoKinds.supported(next.name, next.mime)) video.restorePosition(next.uri,saved.videoPosition)
            }
        }
        a.navigation.update(next)
        a.updateHeader()
        updateLabel()
        ui.removeCallbacks(settled)
        ui.postDelayed(settled, 500)
    }

    fun positionChanged() {
        ui.removeCallbacks(settled)
        ui.postDelayed(settled, 500)
    }

    fun updateLabel() {
        val r: DirectoryIndex.Row? = row(canvas.currentPage())
        val marks = a.bookmarks.mode()
        footer =
            footer.copy(
                title =
                    a.bookmarks.label(
                        "${r?.name ?: document.name} · ${pageLabel(canvas.currentPage(), true)}"
                    ),
                bookmarks = marks,
                previous = if (marks) a.bookmarks.canStep(-1) else canvas.currentPage() > 0,
                next = if (marks) a.bookmarks.canStep(1) else canvas.currentPage() + 1 < count,
                previousLabel =
                    if (marks) R.string.bookmark_previous else R.string.pdf_previous_page,
                nextLabel = if (marks) R.string.bookmark_next else R.string.pdf_next_page,
            )
        a.display.hint()
    }

    fun go(page: Int) {
        if (page < 0 || page >= count) return
        playback.cancel()
        a.savePosition()
        canvas.go(page)
        updateLabel()
    }

    fun pageLabel(page: Int, total: Boolean): String =
        if (page !in 0 until sequence.size) a.getString(R.string.spread_number_total, "0", 0)
        else if (spreadConfig.method == SpreadSettings.Method.AUTO) SpreadUi.pageLabel(a, sequence, page, total)
        else if (total) "${page + 1} / $count" else (page + 1).toString()

    fun pageDialog() {
        if (count > 0) {
            val automatic = spreadConfig.method == SpreadSettings.Method.AUTO
            modal = ReaderModal.Number(a.s(R.string.pdf_go_page),
                (if (automatic) sequence.part(canvas.currentPage()).source else canvas.currentPage()) + 1,
                if (automatic) sequence.sources else count, { go(if (automatic) sequence.index(it) else it) })
        }
    }

    fun tools(): List<ReaderToolEntry> {
        val view = listOf(PdfReadMode.PAGED, PdfReadMode.CONTINUOUS).map { mode ->
            ReaderToolEntry(if (mode == PdfReadMode.PAGED) 1 else 2, a.s(mode.label),
                checked = canvas.mode == mode, exclusive = true, action = {
                    canvas.setMode(mode)
                    a.prefs.edit().putString("image_read_mode", mode.id).apply()
                })
        }.toMutableList()
        view.add(ReaderToolEntry(3, a.s(R.string.pdf_crop_margins), checked = canvas.crop, dividerBefore = true, action = {
            canvas.crop = !canvas.crop
            a.prefs.edit().putBoolean("image_crop_margins", canvas.crop).apply()
            canvas.dataChanged()
        }))
        val current = canvas.currentPage()
        view.add(ViewerSettingsUi.rotationEntry(a, rotationKey(current, photo(current))))
        view.add(ReaderToolEntry(6000, a.s(R.string.zoom_menu), action = {
            PageZoomCommands.choose(a, true, canvas.mode == PdfReadMode.CONTINUOUS, canvas::zoomTo, canvas::thumbnails)
        }))
        view.add(ReaderToolEntry(R.string.reading_theme, a.s(R.string.reading_theme),
            action = { ReadingThemeUi.choose(a) }))
        view.add(ReaderToolEntry(R.string.spread_pages, a.s(R.string.spread_pages),
            action = { SpreadUi.document(a, true, spreadIdentity) }))
        if (sequence.mode != PageSequence.Mode.OFF && count > 0) {
            val source = if (comic == null) row(current)?.uri ?: document.uri else sequence.part(current).source.toString()
            view.add(ReaderToolEntry(R.string.spread_page_rule, a.s(R.string.spread_page_rule),
                enabled = !isVideo(current) && photo(current)?.metadata?.animated != true,
                action = { SpreadUi.exception(a, spreadIdentity, source) }))
        }
        if (index?.videos?.let { it > 0 } == true || VideoKinds.supported(document.name, document.mime)) {
            view.add(ReaderToolEntry(R.string.media_loop, a.s(R.string.media_loop), dividerBefore = true,
                checked = a.prefs.getBoolean(ImageSettings.LOOP, false), action = {
                    a.prefs.edit().putBoolean(ImageSettings.LOOP, !a.prefs.getBoolean(ImageSettings.LOOP, false)).apply()
                    settingsChanged()
                }))
            view.add(ReaderToolEntry(R.string.media_continue, a.s(R.string.media_continue),
                checked = a.prefs.getBoolean(ImageSettings.CONTINUE, false), action = {
                    a.prefs.edit().putBoolean(ImageSettings.CONTINUE, !a.prefs.getBoolean(ImageSettings.CONTINUE, false)).apply()
                    settingsChanged()
                }))
        }
        return DocumentTools.menu(a,
            ReaderToolEntry(9, a.s(R.string.add_reading_bookmark), action = { a.bookmarks.add(null) }),
            view, listOf(ReaderToolEntry(R.string.pdf_go_page, a.s(R.string.pdf_go_page),
                enabled = count > 0, action = ::pageDialog)))
    }

    fun themePages(scope: PageThemeScope) {
        a.prefs.edit().putInt(PageThemeScope.IMAGES, scope.ordinal).apply()
        refreshPageTheme()
    }

    fun refreshPageTheme() {
        val scope = PageThemeScope.selected(a.prefs, PageThemeScope.IMAGES)
        canvas.colors(if (scope != PageThemeScope.OFF) PageColors(ReadingThemeUi.palette(a), scope) else null)
    }

    fun comicBookmarks() {
        a.bookmarks.show(true)
    }

    fun turn(direction: Int) {
        if (!a.bookmarks.step(direction)) go(canvas.currentPage() + direction)
    }

    fun swipeTarget(direction: Int): Int? {
        return canvas.currentPage() + direction
    }

    fun swipeCommand(page: Int): Runnable {
        return Runnable { go(page) }
    }

    override fun bookmarksChanged() {
        updateLabel()
    }

    override fun sectionTitle(): Int {
        return R.string.bookmark_pages
    }

    override fun sections(): MutableList<BookmarkController.Section> {
        val total: Int = count
        return object : java.util.AbstractList<BookmarkController.Section>() {
            override val size: Int
                get() {
                    return total
                }

            override fun get(page: Int): BookmarkController.Section {
                return BookmarkController.Section(
                    pageLabel(page, false),
                    "",
                    0,
                    { go(page) },
                )
            }
        }
    }

    override fun openBookmark(mark: ReadingBookmark): Boolean {
        if (count == 0) return false
        restoreHalf = mark.ref.pageHalf
        restoreSource = mark.ref.pdfPage
        restoreUri = if (comic == null) mark.ref.uri else row(sequence.index(mark.ref.pdfPage, mark.ref.pageHalf))?.uri.orEmpty()
        playback.cancel()
        if (comic == null && !document.id().equals(mark.ref.id())) return false
        cancelPositionRestore()
        canvas.go(sequence.index(if (comic == null) sequence.part(canvas.currentPage()).source else mark.ref.pdfPage, mark.ref.pageHalf))
        canvas.zoom = mark.ref.pdfZoom
        canvas.zoomMode = mark.ref.pageZoomMode
        canvas.startOffset = mark.ref.pdfOffset
        canvas.panX = mark.ref.pdfX * max(1, canvas.getWidth())
        canvas.restoring = true
        document.pdfPage = if (comic == null) 0 else mark.ref.pdfPage
        document.pageHalf = mark.ref.pageHalf
        document.pageHalfOrder = mark.ref.pageHalfOrder
        document.pdfZoom = mark.ref.pdfZoom
        document.pageZoomMode = mark.ref.pageZoomMode
        document.pdfOffset = mark.ref.pdfOffset
        document.pdfX = mark.ref.pdfX
        if (VideoKinds.supported(document.name, document.mime))
            video.position(mark.ref.videoPosition)
        a.libraryState.persist(document)
        canvas.invalidate()
        updateLabel()
        return true
    }

    fun scan(refresh: Boolean) {
        if (tree.isEmpty()) return
        if (refresh) playback.cancel()
        val epoch: Int = ++scanEpoch
        val selected: String = document.uri
        val fallbackSource = if (sequence.size > 0) sequence.part(canvas.currentPage()).source else 0
        a.io.execute({
            try {
                var built: DirectoryIndex =
                    DirectoryIndex.build(
                        a,
                        a.storage,
                        tree,
                        path,
                        scanning,
                        DirectoryIndex.Progress { n: Int ->
                            ui.post({
                                if (!closed && epoch == scanEpoch)
                                    footer =
                                        footer.copy(title = a.getString(R.string.files_scanned, n))
                            })
                        },
                    )
                // A newly selected file may have been added after the cached folder was built.
                if (!refresh && built.imagePosition(selected) < 0) {
                    built.close()
                    DirectoryIndex.invalidate()
                    built =
                        DirectoryIndex.build(
                            a,
                            a.storage,
                            tree,
                            path,
                            scanning,
                            DirectoryIndex.Progress { n: Int -> },
                        )
                }
                val next: DirectoryIndex = built
                val projected = projection(next)
                val selectedSource = next.imagePosition(selected)
                val fallback = fallbackSource.coerceIn(0, max(0, next.images - 1))
                val sourcePosition = if (selectedSource >= 0) selectedSource else fallback
                val selectedRow = if (next.images == 0) null else next.image(sourcePosition)
                ui.post({
                    if (closed || epoch != scanEpoch) {
                        next.close()
                        return@post
                    }
                    if (document.uri != selected) {
                        next.close()
                        scan(refresh)
                        return@post
                    }
                    if (!refresh && selectedSource < 0) {
                        next.close()
                        updateLabel()
                        return@post
                    }
                    val saved: DocRef = document.copy()
                    canvas.save(saved)
                    val position = projected.index(sourcePosition, saved.pageHalf)
                    val previous: DirectoryIndex?
                    synchronized(this@ImageReaderSession) {
                        previous = index
                        index = next
                        sequence = projected
                        ++dataEpoch
                        rows.evictAll()
                        if (selectedRow != null) rows.put(position, selectedRow)
                        count = projected.size
                        relocating = false
                        if (selectedSource >= 0) skipPreviousSave = false
                    }
                    if (previous != null) decoder.execute({ previous.close() })
                    // Publishing the sorted index can change the ordinal while the same URI is
                    // playing.
                    val keepVideo: Boolean =
                        selectedRow != null && selectedRow.uri.equals(video.uri)
                    if (!keepVideo) video.reset()
                    stopAnimation()
                    animationIdentity = if (keepVideo) selectedRow.uri else ""
                    animationAttempt = ""
                    canvas.reindex(position, count, refresh)
                    playback.indexReady()
                    if (refresh && selectedSource >= 0) canvas.restorePosition(saved.pdfOffset)
                    updateLabel()
                    if (count == 0) footer = footer.copy(title = a.s(R.string.empty_directory))
                })
            } catch (e: java.lang.Exception) {
                ui.post({
                    if (!closed && epoch == scanEpoch && !scanning.isCanceled()) {
                        playback.cancel()
                        footer = footer.copy(title = a.s(R.string.image_folder_unavailable))
                    }
                })
            }
        })
    }

    fun fileRelocated(old: String, next: DocRef) {
        if (document.id() != DocRef(old).id()) return
        val preserved = document.copy()
        video.save(preserved)
        canvas.save(preserved)
        preserved.uri = next.uri
        preserved.tree = next.tree
        preserved.path = next.path
        preserved.name = next.name
        if (next.mime.isNotEmpty()) preserved.mime = next.mime
        playback.cancel()
        relocating = true
        skipPreviousSave = true
        ui.removeCallbacks(settled)
        video.reset()
        stopAnimation()
        a.current = preserved
    }

    fun refresh() {
        if (comic != null && !closed) {
            a.open(document.copy(), false, false, true)
            return
        }
        if (!closed) {
            if (relocating && (tree.isEmpty() || tree != document.tree || path != SafePaths.parent(document.path))) {
                a.open(document.copy(), false, false, true)
                return
            }
            synchronized(this) {
                ++imageRevision
                ++dataEpoch
            }
            codec.invalidateSources()
            video.reset()
            stopAnimation()
            animationIdentity = ""
            animationAttempt = ""
            canvas.invalidate()
            scan(true)
        }
    }

    override fun savePosition(ref: DocRef) {
        video.save(ref)
        canvas.save(ref)
        a.prefs.edit().putString("last", ref.id()).apply()
    }

    override fun sourceAvailable(): Boolean {
        return false
    }

    override fun find(result: TextSearch.Result): TextSearch {
        return object : TextSearch {
            override fun query(text: String) {
                result.update(0, 0, false)
            }

            override fun next(forward: Boolean) {}

            override fun close() {}
        }
    }

    override fun close() {
        positionScope.cancel()
        if (closed) return
        closed = true
        foreground = false
        playback.close()
        modal = null
        menuExpanded = false
        canvas.close()
        video.close()
        comic?.cancelExtraction()
        scanning.cancel()
        ++scanEpoch
        stopAnimation()
        ui.removeCallbacksAndMessages(null)
        val signal = releaseSignal
        decoder.execute {
            try {
                index?.close()
                if (analyzerUsed) analyzer.close()
                rows.evictAll()
                photos.evictAll()
                posters.evictAll()
                regions.evictAll()
            } finally {
                try { codec.close() } finally { signal.complete(Unit) }
            }
        }
        decoder.shutdown()
    }

    fun key(uri: String, area: android.graphics.RectF, pixels: Int) =
        rasterKey(uri, area, pixels, imageRevision)

    private fun rasterKey(uri: String, area: android.graphics.RectF, pixels: Int, version: Int): Key {
        val kind = photos.get(uri)?.metadata?.kind
        val whole = kind != null && !ImageCodec.supportsRegions(kind)
        return key(uri, if (whole) android.graphics.RectF(0f, 0f, 1f, 1f) else area, pixels, version)
    }

    companion object {
        @JvmStatic
        fun key(
            uri: String,
            area: android.graphics.RectF,
            pixels: Int,
            version: Int,
        ): ImageReaderSession.Key {
            return ImageReaderSession.Key(
                uri,
                version,
                if (pixels >= 2000000) 2000000
                else if (pixels >= 1280000) 1280000
                else if (pixels >= 640000) 640000 else if (pixels >= 320000) 320000 else 160000,
                max(0, floor(area.left * 32).toInt()),
                max(0, floor(area.top * 32).toInt()),
                min(32, ceil(area.right * 32).toInt()),
                min(32, ceil(area.bottom * 32).toInt()),
            )
        }
    }
}
