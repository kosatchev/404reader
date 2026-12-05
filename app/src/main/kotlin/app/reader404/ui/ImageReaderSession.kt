package app.reader404.ui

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
    @JvmField var relocating: Boolean = false
    @JvmField var skipPreviousSave: Boolean = false
    @JvmField val settled: java.lang.Runnable = { this.persistSettled() }

    fun persistSettled() {
        if (!closed && a.ready) {
            a.savePosition()
            a.libraryState.persist(document, true)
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
        if (comic == null)
            rows.put(
                0,
                DirectoryIndex.Row(0, 0, initial.name, initial.mime, initial.uri, false, -1),
            )
        else {
            count = comic.pages.size
            focused = max(0, min(count - 1, initial.pdfPage))
            rows.put(focused, comic.row(focused))
        }
        canvas = GalleryCanvas(this, initial)
        refreshPageTheme()
        video = GalleryVideo(this)
        animationsEnabled = a.prefs.getBoolean(ImageSettings.AUTO_ANIMATION, true)

        updateLabel()
        if (comic == null) scan(false) else canvas.reindex(focused, count, false)
    }

    @androidx.compose.runtime.Composable
    override fun Content() {

        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).clipToBounds()) {
                ReaderCanvas(canvas)
                GalleryVideoSurface(video)
            }
            ReaderFooter(
                footer,
                ReaderFooterActions(
                    { turn(-1) },
                    { turn(1) },
                    { a.bookmarks.show(a.bookmarks.mode()) },
                    {},
                    { menuExpanded = true },
                ),
            ) {
                ReaderDocumentMenu(tools(), menuExpanded, { menuExpanded = false })
            }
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

    override fun documentProgress(): DocumentProgress? =
        DocumentProgress.pages(canvas.currentPage(), count)

    fun row(page: Int): DirectoryIndex.Row? {
        return rows.get(page)
    }

    fun findNextVideo(after: Int, wrap: Boolean, found: (Int?) -> Unit) {
        val source = index ?: return
        if (closed) return
        decoder.execute {
            val next = try { source.nextVideo(after, wrap) } catch (_: Exception) { null }
            ui.post { if (!closed && source === index) found(next) }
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

    fun region(page: Int): ImageCodec.Raster? {
        val r: DirectoryIndex.Row? = row(page)
        if (r == null) return null
        val key: ImageReaderSession.Key? = display.get(r.uri)
        return if (key == null) null else regions.get(key)
    }

    fun wanted(requests: List<ImageReaderSession.Want>, center: Int) {
        if (closed || relocating) return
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
                    var row: DirectoryIndex.Row?
                    synchronized(this@ImageReaderSession) {
                        if (batchEpoch != dataEpoch) break
                        row = rows.get(want.page)
                        val source: DirectoryIndex? = index
                        if (row == null && source != null) {
                            for (entry in
                                source.window(
                                    java.lang.Math.max(0, want.page - 16),
                                    64,
                                    true,
                                    "",
                                    null,
                                )) rows.put(entry.imagePosition, entry)
                            row = rows.get(want.page)
                        }
                    }
                    if (row == null && comic != null) {
                        row = comic.row(want.page)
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
                            if (comic != null) uri = comic.extract(want.page)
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
                                ImageReaderSession.Photo(meta, PdfMargins.detect(poster.bitmap), "", monochrome = PageColors.monochrome(poster.bitmap))
                            photos.put(entry.uri, photo)
                            revisions.put(entry.uri, revision)
                            posters.put(entry.uri, poster)
                            ui.post({
                                if (!closed && batchEpoch == dataEpoch) canvas.dataChanged()
                            })
                        }
                        if (
                            photo.error.isEmpty() &&
                                want.visible &&
                                want.pixels > 160000 &&
                                wantedNow(want.page)
                        ) {
                            val key: ImageReaderSession.Key =
                                ImageReaderSession.Companion.key(
                                    entry.uri,
                                    want.area,
                                    want.pixels,
                                    revision,
                                )
                            if (!regionWanted(want.page, key)) continue
                            if (regions.get(key) == null && failedRegions.get(key) == null) {
                                if (comic != null) uri = comic.extract(want.page)
                                if (!accepts(want.page, batchEpoch, revision) || !regionWanted(want.page, key)) continue
                                val raster = codec.decode(uri, photo.metadata, key.area(), key.pixels)
                                if (!accepts(want.page, batchEpoch, revision) || !regionWanted(want.page, key)) {
                                    raster.bitmap.recycle()
                                    continue
                                }
                                regions.put(key, raster)
                            }
                            if (regionWanted(want.page, key)) display.put(entry.uri, key)
                        }
                    } catch (failure: java.lang.Exception) {
                        if (photo != null && posters.get(entry.uri) != null)
                            failedRegions.put(
                                ImageReaderSession.Companion.key(
                                    entry.uri,
                                    want.area,
                                    want.pixels,
                                    revision,
                                ),
                                true,
                            )
                        // Keep a usable poster if a high-resolution region fails.
                        if (photo == null || refreshing || posters.get(entry.uri) == null)
                            photos.put(
                                entry.uri,
                                ImageReaderSession.Photo(
                                    ImageCodec.Metadata(800, 1100, 1, false, ""),
                                    PdfMargins.Bounds.FULL,
                                    "image_invalid",
                                ),
                            )
                    } catch (failure: java.lang.LinkageError) {
                        if (photo != null && posters.get(entry.uri) != null)
                            failedRegions.put(
                                ImageReaderSession.Companion.key(
                                    entry.uri,
                                    want.area,
                                    want.pixels,
                                    revision,
                                ),
                                true,
                            )
                        if (photo == null || refreshing || posters.get(entry.uri) == null)
                            photos.put(
                                entry.uri,
                                ImageReaderSession.Photo(
                                    ImageCodec.Metadata(800, 1100, 1, false, ""),
                                    PdfMargins.Bounds.FULL,
                                    "image_invalid",
                                ),
                            )
                    } catch (failure: java.lang.OutOfMemoryError) {
                        if (photo != null && posters.get(entry.uri) != null)
                            failedRegions.put(
                                ImageReaderSession.Companion.key(
                                    entry.uri,
                                    want.area,
                                    want.pixels,
                                    revision,
                                ),
                                true,
                            )
                        if (photo == null || refreshing || posters.get(entry.uri) == null)
                            photos.put(
                                entry.uri,
                                ImageReaderSession.Photo(
                                    ImageCodec.Metadata(800, 1100, 1, false, ""),
                                    PdfMargins.Bounds.FULL,
                                    "image_invalid",
                                ),
                            )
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
                    if (comic == null) android.net.Uri.parse(row.uri) else comic.extract(page),
                    photo.metadata,
                )
            ui.post({
                if (
                    closed ||
                        revision != imageRevision ||
                        !foreground ||
                        !animationsEnabled ||
                        animationPage != page ||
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
            document.pdfPage = page
            updateLabel()
            if (changed) positionChanged()
            return
        }
        val r: DirectoryIndex.Row? = rows.get(page)
        if (r == null) return
        if (document.uri.equals(r.uri)) {
            focused = page
            if (!document.name.equals(r.name)) {
                document.name = r.name
                a.updateHeader()
            }
            updateLabel()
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
        a.current = next
        a.libraryState.remember(next)
        positionLookup?.cancel()
        positionLookup = positionScope.launch {
            val saved = a.libraryState.library.document(r.uri)?.restore()
            if (!closed && a.current === next && saved != null) {
                next.videoPosition = if (playback.running) 0 else saved.videoPosition
                if (!playback.running && VideoKinds.supported(next.name, next.mime)) video.position(saved.videoPosition)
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
                        "${r?.name ?: document.name} · ${canvas.currentPage() + 1} / $count"
                    ),
                bookmarks = marks,
                previous = if (marks) a.bookmarks.canStep(-1) else canvas.currentPage() > 0,
                next = if (marks) a.bookmarks.canStep(1) else canvas.currentPage() + 1 < count,
                previousLabel =
                    if (marks) R.string.bookmark_previous else R.string.pdf_previous_page,
                nextLabel = if (marks) R.string.bookmark_next else R.string.pdf_next_page,
            )
        a.display.hint(positionLabel())
    }

    fun go(page: Int) {
        if (page < 0 || page >= count) return
        playback.cancel()
        a.savePosition()
        canvas.go(page)
        updateLabel()
    }

    fun pageDialog() {
        if (count > 0)
            modal =
                ReaderModal.Number(a.s(R.string.pdf_go_page), canvas.currentPage() + 1, count, ::go)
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
        view.add(ReaderToolEntry(6000, a.s(R.string.zoom_menu), action = {
            PageZoomCommands.choose(a, true, canvas.mode == PdfReadMode.CONTINUOUS, canvas::zoomTo, canvas::thumbnails)
        }))
        view.add(ReaderToolEntry(R.string.reading_theme, a.s(R.string.reading_theme),
            action = { ReadingThemeUi.choose(a) }))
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
                    a.getString(R.string.reading_screen, page + 1),
                    "",
                    0,
                    { go(page) },
                )
            }
        }
    }

    override fun openBookmark(mark: ReadingBookmark): Boolean {
        playback.cancel()
        if (comic == null && !document.id().equals(mark.ref.id())) return false
        if (comic != null) canvas.go(mark.ref.pdfPage)
        canvas.zoom = mark.ref.pdfZoom
        canvas.zoomMode = mark.ref.pageZoomMode
        canvas.startOffset = mark.ref.pdfOffset
        canvas.panX = mark.ref.pdfX * max(1, canvas.getWidth())
        canvas.restoring = true
        document.pdfPage = if (comic == null) 0 else mark.ref.pdfPage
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
                ui.post({
                    if (closed || epoch != scanEpoch) {
                        next.close()
                        return@post
                    }
                    val selectedPage: Int = next.imagePosition(document.uri)
                    if (!refresh && selectedPage < 0) {
                        next.close()
                        updateLabel()
                        return@post
                    }
                    val position: Int =
                        if (selectedPage >= 0) selectedPage
                        else min(max(0, next.images - 1), canvas.currentPage())
                    val saved: DocRef = document.copy()
                    canvas.save(saved)
                    val selectedRow: DirectoryIndex.Row? =
                        if (next.images == 0) null else next.image(position)
                    val previous: DirectoryIndex?
                    synchronized(this@ImageReaderSession) {
                        previous = index
                        index = next
                        ++dataEpoch
                        rows.evictAll()
                        if (selectedRow != null) rows.put(position, selectedRow)
                        count = next.images
                        relocating = false
                        if (selectedPage >= 0) skipPreviousSave = false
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
                    if (refresh && selectedPage >= 0) canvas.restorePosition(saved.pdfOffset)
                    updateLabel()
                    if (count == 0) footer = footer.copy(title = a.s(R.string.empty_directory))
                })
            } catch (e: java.lang.Exception) {
                ui.post({
                    if (!closed) playback.cancel()
                    if (!closed && !scanning.isCanceled())
                        footer = footer.copy(title = a.s(R.string.image_folder_unavailable))
                })
            }
        })
    }

    fun fileRelocated(old: String, next: DocRef) {
        playback.cancel()
        relocating = true
        skipPreviousSave = true
        ui.removeCallbacks(settled)
        video.reset()
        stopAnimation()
        a.current = next.copy()
    }

    fun refresh() {
        if (comic != null && !closed) {
            a.open(document.copy(), false, false, false)
            return
        }
        if (!closed) {
            if (tree.isEmpty() && relocating) {
                a.open(document.copy(), false, false, false)
                return
            }
            synchronized(this) {
                ++imageRevision
                ++dataEpoch
            }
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
        if (!foreground) a.libraryState.persist(ref, true)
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
                rows.evictAll()
                photos.evictAll()
                posters.evictAll()
                regions.evictAll()
            } finally {
                signal.complete(Unit)
            }
        }
        decoder.shutdown()
    }

    fun key(uri: String, area: android.graphics.RectF, pixels: Int) =
        key(uri, area, pixels, imageRevision)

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
