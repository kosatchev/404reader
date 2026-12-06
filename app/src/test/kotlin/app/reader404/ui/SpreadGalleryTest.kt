package app.reader404.ui

import android.graphics.RectF
import app.reader404.MainActivity
import app.reader404.formats.PdfMargins
import app.reader404.media.ImageCodec
import app.reader404.reader.PageSequence
import app.reader404.reader.SpreadSettings
import app.reader404.storage.DirectoryIndex
import app.reader404.storage.DocRef
import app.reader404.library.ReadingBookmark
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], shadows = [ActivityTest.Workers::class])
internal class SpreadGalleryTest {
    @get:Rule val readerUi = ReaderUiRule()
    private lateinit var controller: org.robolectric.android.controller.ActivityController<MainActivity>
    private lateinit var app: MainActivity
    @Before fun setup() { controller = Robolectric.buildActivity(MainActivity::class.java).setup(); app = controller.get() }
    @After fun close() { controller.pause().stop().destroy() }
    private fun open(): ImageReaderSession {
        app.prefs.edit().putInt(SpreadSettings.IMAGES, 1).putString("image_read_mode", "paged").apply()
        val ref = DocRef("file:///spreads/2.png").apply { name = "2.png"; mime = "image/png" }
        app.current = ref
        val reader = ImageReaderSession(app, ref)
        app.readerSession = reader; app.ready = true
        reader.active(false)
        val row = reader.row(0)!!
        reader.rows.put(1, row)
        reader.photos.put(ref.uri, ImageReaderSession.Photo(ImageCodec.Metadata(400, 300, 1, false, "png"),
            PdfMargins.Bounds.FULL, "", leftMargins = PdfMargins.Bounds(.02f, .05f, .48f, .4f),
            rightMargins = PdfMargins.Bounds(.55f, .6f, .97f, .95f), leftMonochrome = true, rightMonochrome = false))
        reader.canvas.resize(400, 700)
        return reader
    }
    @Test fun automaticDetectionRestoresTheSavedRightHalfAndUsesTheOffCentreCrop() {
        app.prefs.edit().putInt(SpreadSettings.IMAGES, 2).putInt(SpreadSettings.IMAGES + ":order", 1).apply()
        val ref = DocRef("file:///spreads/automatic.png").apply { name = "automatic.png"; mime = "image/png"; pageHalf = 2 }
        app.current = ref
        val reader = ImageReaderSession(app, ref)
        app.readerSession = reader; app.ready = true
        reader.active(false)
        assertEquals(1, reader.count)
        val row = reader.row(0)!!
        reader.photos.put(row.uri, ImageReaderSession.Photo(ImageCodec.Metadata(600, 400, 1, false, "png"),
            PdfMargins.Bounds.FULL, "", leftMargins = PdfMargins.Bounds(.04f, .1f, .52f, .9f),
            rightMargins = PdfMargins.Bounds(.60f, .1f, .96f, .9f), split = .56f))
        reader.canvas.resize(400, 700)
        reader.wanted(listOf(ImageReaderSession.Want(0, RectF(0f, 0f, 1f, 1f), 10000, true)), 0)
        assertEquals(2, reader.count)
        assertEquals(2, reader.sequence.part(reader.canvas.currentPage()).half)
        assertEquals(.56f, reader.pageBounds(0, false).left, .00002f)
        assertEquals(.60f, reader.pageBounds(0, true).left, .00002f)
        assertEquals("1R/1", reader.documentProgress()!!.label)
    }
    @Test fun detectingAnotherSpreadKeepsTheThumbnailAnchorAndFillsConsecutiveCells() {
        val reader = open()
        val bitmap = android.graphics.Bitmap.createBitmap(400, 700, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            for (columns in 2..5) for (selected in listOf(0, 4, 8)) {
                reader.sequence = PageSequence.build(9, PageSequence.Mode.LEFT_FIRST) { it.allWhole() }
                reader.count = 9
                reader.rows.evictAll(); reader.photos.evictAll()
                val sourceRows = (0..8).map { source -> DirectoryIndex.Row(source, source, "$source.png", "image/png", "file:///spreads/$source.png", false, -1) }
                sourceRows.forEachIndexed { source, row ->
                    reader.rows.put(source, row)
                    reader.photos.put(row.uri, ImageReaderSession.Photo(ImageCodec.Metadata(600, 400, 1, false, "png"),
                        PdfMargins.Bounds.FULL, "", split = if (source == 0) .56f else null))
                }
                reader.canvas.zoomMode = "grid"; reader.canvas.columns = columns
                reader.canvas.reindex(selected, 9, true)
                // Publish the detection while no gesture owns the grid.
                reader.wanted(listOf(ImageReaderSession.Want(0, RectF(0f, 0f, 1f, 1f), 10000, true)), selected)
                assertEquals(10, reader.count)
                assertEquals(selected, reader.sequence.part(reader.canvas.currentPage()).source)
                for (page in 0 until reader.count) reader.rows.put(page, sourceRows[reader.sequence.part(page).source])
                reader.canvas.draw(android.graphics.Canvas(bitmap))
                val cells = reader.canvas.cells.filter { it.rect.bottom > 0 && it.rect.top < 700 }
                assertTrue(cells.isNotEmpty())
                assertEquals(cells.map { it.page }.distinct(), cells.map { it.page })
                assertEquals((cells.first().page..cells.last().page).toList(), cells.map { it.page })
                cells.forEach { cell -> assertEquals((cell.page % columns + .5f) * 400 / columns, cell.rect.centerX(), .01f) }
            }
        } finally { bitmap.recycle() }
    }
    @Test fun bothHalvesReuseTheSameSourceAndHaveIndependentMarginsAndColourClassification() {
        val reader = open()
        assertEquals(2, reader.count)
        assertEquals(reader.row(0)!!.uri, reader.row(1)!!.uri)
        assertEquals(.5f, reader.canvas.bounds(0).right, .0001f)
        assertEquals(.5f, reader.canvas.bounds(1).left, .0001f)
        reader.canvas.crop = true
        assertTrue(reader.canvas.bounds(0).bottom < reader.canvas.bounds(1).top)
        assertTrue(reader.pageMonochrome(0, reader.photo(0)!!))
        assertFalse(reader.pageMonochrome(1, reader.photo(1)!!))
    }
    @Test fun savingAndOpeningABookmarkRestoresTheHalfOfTheOriginalImage() {
        val reader = open()
        reader.canvas.go(1)
        reader.focus(1)
        val saved = app.current!!.copy()
        reader.savePosition(saved)
        assertEquals(0, saved.pdfPage)
        assertEquals(2, saved.pageHalf)
        reader.canvas.go(0)
        val mark = ReadingBookmark("right", saved, "Right", "Right", "page", false, 0, 0, 1)
        assertTrue(reader.openBookmark(mark))
        assertEquals(1, reader.canvas.currentPage())
    }
    @Test fun aLateAnimationClassificationKeepsTheCurrentSourceAndSideInPlace() {
        val reader = open()
        reader.sequence = PageSequence.create(3, PageSequence.Mode.LEFT_FIRST)
        reader.count = 6
        val current = DirectoryIndex.Row(2, 2, "11.png", "image/png", "file:///spreads/11.png", false, -1)
        val animated = DirectoryIndex.Row(1, 1, "8.webp", "image/webp", "file:///spreads/8.webp", false, -1)
        reader.rows.put(2, animated); reader.rows.put(5, current)
        reader.photos.put(animated.uri, ImageReaderSession.Photo(ImageCodec.Metadata(400, 300, 1, true, "webp"), PdfMargins.Bounds.FULL, ""))
        reader.canvas.reindex(5, 6, true)
        reader.focus(5)
        reader.wanted(listOf(ImageReaderSession.Want(2, RectF(0f, 0f, .5f, 1f), 10000, true)), 5)
        assertEquals(5, reader.count)
        assertEquals(PageSequence.Part(2, 2), reader.sequence.part(reader.canvas.currentPage()))
        assertEquals(current.uri, reader.row(reader.canvas.currentPage())!!.uri)
        assertTrue(reader.sequence.isWhole(1))
    }
    @Test fun pendingAnimationDecodeFollowsTheSourceWhenItsSecondHalfCollapses() {
        val reader = open()
        val uri = app.current!!.uri
        reader.photos.put(uri, ImageReaderSession.Photo(ImageCodec.Metadata(400, 300, 1, true, "webp"), PdfMargins.Bounds.FULL, ""))
        reader.canvas.go(1); reader.focus(1)
        reader.animationPage = 1
        reader.animationIdentity = uri
        reader.animationAttempt = uri
        reader.wanted(listOf(ImageReaderSession.Want(1, RectF(.5f, 0f, 1f, 1f), 10000, true)), 1)
        assertEquals(1, reader.count)
        assertEquals(0, reader.animationPage)
        assertEquals(uri, reader.animationIdentity)
        assertEquals(uri, reader.animationAttempt)
        assertEquals(PageSequence.Part(0, 0), reader.sequence.part(reader.canvas.currentPage()))
    }
    @Test fun discoveringAnAnimationWaitsUntilThePinchHasFinished() {
        val reader = open()
        val uri = app.current!!.uri
        reader.photos.put(uri, ImageReaderSession.Photo(ImageCodec.Metadata(400, 300, 1, true, "webp"), PdfMargins.Bounds.FULL, ""))
        reader.canvas.scaling = true
        val wants = listOf(ImageReaderSession.Want(0, RectF(0f, 0f, .5f, 1f), 10000, true))
        reader.wanted(wants, 0)
        assertEquals(2, reader.count)
        reader.canvas.scaling = false
        reader.wanted(wants, 0)
        assertEquals(1, reader.count)
    }
}
