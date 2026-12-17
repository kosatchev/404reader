package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.formats.PdfMargins
import app.reader404.formats.PdfEngine
import app.reader404.formats.SpreadPdfEngineTest
import app.reader404.media.ImageCodec
import app.reader404.reader.ContentRotation
import app.reader404.reader.DocumentLoader
import app.reader404.storage.DocRef
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], shadows = [ActivityTest.Workers::class])
internal class ContentRotationTest {
    @get:Rule val readerUi = ReaderUiRule()
    private lateinit var controller: org.robolectric.android.controller.ActivityController<MainActivity>
    private val app get() = controller.get()
    @Before fun setup() { controller = Robolectric.buildActivity(MainActivity::class.java).setup() }
    @After fun close() { controller.pause().stop().destroy() }

    private fun open(name: String, animated: Boolean = false): ImageReaderSession {
        val ref = DocRef("file:///rotation/$name").apply { this.name = name; mime = if (name.endsWith("mp4")) "video/mp4" else "image/png" }
        app.current = ref
        val reader = ImageReaderSession(app, ref)
        app.readerSession = reader; app.ready = true
        reader.active(false)
        reader.photos.put(ref.uri, ImageReaderSession.Photo(ImageCodec.Metadata(1200, 800, 1, animated, "test"), PdfMargins.Bounds.FULL, ""))
        reader.canvas.resize(400, 700)
        return reader
    }

    private fun rotationItem(entries: List<ReaderToolEntry>): ReaderToolEntry =
        requireNotNull(ReaderToolEntry.find(entries, R.string.document_view))
            .children.single { it.id == R.string.content_auto_rotate }

    @Test fun viewMenuFollowsTheCurrentImageOrAnimationAndSharesFormatSettings() {
        val reader = open("landscape.png")
        val item = rotationItem(reader.tools())
        assertEquals(false, item.checked)
        assertTrue(item.activate())
        assertTrue(reader.canvas.rotated(0))
        assertEquals(true, rotationItem(reader.tools()).checked)
        reader.photos.put(app.current!!.uri, ImageReaderSession.Photo(
            ImageCodec.Metadata(1200, 800, 1, true, "gif"), PdfMargins.Bounds.FULL, ""))
        val animation = rotationItem(reader.tools())
        assertEquals(false, animation.checked)
        assertTrue(animation.activate())
        assertTrue(reader.canvas.rotated(0))
        assertTrue(app.prefs.getBoolean(ContentRotation.IMAGES, false))
        assertTrue(app.prefs.getBoolean(ContentRotation.MEDIA, false))
        assertFalse(app.prefs.getBoolean(ContentRotation.DOCUMENTS, false))
    }

    @Test fun formatSwitchesUseSpecificIconsAndMatchViewCommands() {
        for (toggle in FormatSettingsSnapshot.read(app).toggles) {
            assertNotEquals(toggle.key, "settings", settingGlyph(toggle.title))
        }
        for ((title, glyph) in viewGlyphs) assertEquals(glyph, settingGlyph(title))
        assertEquals("rotate", settingGlyph(R.string.content_auto_rotate))
    }

    @Test fun imagesRotateWithoutEnablingRotationForAnimationOrVideo() {
        app.prefs.edit().putBoolean(ContentRotation.IMAGES, true).putBoolean(ContentRotation.MEDIA, false).apply()
        val reader = open("landscape.png")
        assertTrue(reader.canvas.rotated(0))
        assertEquals(1.5f, reader.canvas.ratio(0), .0001f)
        reader.canvas.resize(700, 400)
        assertFalse(reader.canvas.rotated(0))
        assertEquals(2f / 3f, reader.canvas.ratio(0), .0001f)
        reader.canvas.resize(400, 700)
        reader.photos.put(app.current!!.uri, ImageReaderSession.Photo(ImageCodec.Metadata(1200, 800, 1, true, "gif"), PdfMargins.Bounds.FULL, ""))
        assertFalse(reader.canvas.rotated(0))
        app.prefs.edit().putBoolean(ContentRotation.MEDIA, true).apply()
        assertTrue(reader.canvas.rotated(0))
    }

    @Test fun videoRotationUsesItsOwnPreferenceAndPublishesTheRotatedSurfaceGeometry() {
        app.prefs.edit().putBoolean(ContentRotation.IMAGES, false).putBoolean(ContentRotation.MEDIA, true).apply()
        val reader = open("landscape.mp4")
        assertTrue(reader.canvas.rotated(0))
        assertEquals(true, rotationItem(reader.tools()).checked)
        reader.video.bind(reader.row(0), android.graphics.RectF(0f, 0f, 400f, 600f), false, 10000)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(reader.video.viewState.rotated)
        assertTrue(reader.video.viewState.renderWidth > reader.video.viewState.renderHeight)
    }

    @Test fun resizingAndDisablingPdfRotationPreserveTheOriginalPageAndSourcePosition() {
        app.prefs.edit().putBoolean(ContentRotation.DOCUMENTS, true).apply()
        app.pdfFactory = DocumentLoader.PdfFactory { _, _ -> SpreadPdfEngineTest.Source() }
        val file = java.io.File(app.filesDir, "rotated.pdf").apply { writeText("%PDF-1.7 fixture") }
        app.openUri(android.net.Uri.fromFile(file), "application/pdf")
        val deadline = System.nanoTime() + 15_000_000_000L
        while (!app.ready && System.nanoTime() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        val reader = app.readerSession as PdfReaderSession
        val canvas = reader.canvas
        canvas.resize(400, 700)
        assertEquals(PdfEngine.PageSize(800, 1200), canvas.pages[0])
        assertEquals(PdfEngine.PageSize(600, 800), canvas.pages[1])
        canvas.resize(700, 400)
        assertEquals(PdfEngine.PageSize(800, 600), canvas.pages[1])
        val original = app.current!!.copy().apply {
            pdfPage = 1; pdfOffset = .35f; pdfX = .5f; pdfZoom = 4f; pageZoomMode = "free"
        }
        canvas.position(original)
        val before = DocRef("").also(canvas::save)
        canvas.resize(400, 700)
        val after = DocRef("").also(canvas::save)
        assertEquals(before.pdfPage, after.pdfPage)
        assertEquals(before.pdfOffset, after.pdfOffset, .0001f)
        assertEquals(before.pdfX, after.pdfX, .0001f)
        canvas.resize(700, 400)
        val rotated = DocRef("").also(canvas::save)
        app.prefs.edit().putBoolean(ContentRotation.DOCUMENTS, false).apply()
        ViewerSettingsUi.preferenceChanged(app, ContentRotation.DOCUMENTS)
        assertEquals(PdfEngine.PageSize(600, 800), canvas.pages[1])
        val normal = DocRef("").also(canvas::save)
        assertEquals(rotated.pdfOffset, normal.pdfOffset, .0001f)
        assertEquals(rotated.pdfX, normal.pdfX, .0001f)
    }
}
