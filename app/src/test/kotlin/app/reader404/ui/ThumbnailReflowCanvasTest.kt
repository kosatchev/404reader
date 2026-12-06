package app.reader404.ui

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import app.reader404.MainActivity
import app.reader404.formats.PdfEngine
import app.reader404.formats.PdfMargins
import app.reader404.formats.PdfReadMode
import app.reader404.media.ImageCodec
import app.reader404.reader.AppPalette
import app.reader404.reader.PageLayouts
import app.reader404.reader.PageZoom
import app.reader404.reader.PageSequence
import app.reader404.storage.DocRef
import app.reader404.storage.DirectoryIndex
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], shadows = [ActivityTest.Workers::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class ThumbnailReflowCanvasTest {
    @get:Rule val readerUi = ReaderUiRule()
    private lateinit var controller: org.robolectric.android.controller.ActivityController<MainActivity>
    private lateinit var app: MainActivity
    private val readers = ArrayList<PdfCanvas>()
    @Before fun setup() {
        controller = Robolectric.buildActivity(MainActivity::class.java).setup(); app = controller.get()
        app.prefs.edit().putString(PageLayouts.KEY, "grid2,grid3,grid4,grid5").apply()
        durationScale(0f)
    }
    @After fun close() {
        readers.forEach { it.close() }
        controller.pause().stop().destroy()
        durationScale(1f)
    }
    private fun durationScale(value: Float) {
        ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
            .also { it.isAccessible = true }.invoke(null, value)
    }
    private fun pdf(): PdfCanvas {
        val pages = (0 until 100).map { PdfEngine.PageSize(300, if (it % 4 == 0) 210 else 600) }
        val host = object : PdfCanvas.Host {
            override fun tile(tile: PdfCanvas.Tile) { fail("No full-size tile decode during grid reflow") }
            override fun preview(page: Int) {}
            override fun crop(page: Int) {}
            override fun openPage(page: Int) {}
            override fun pageChanged(page: Int) {}
            override fun tap(page: Int, x: Float, y: Float) {}
            override fun select(page: Int, x: Float, y: Float, anchor: Int?) {}
        }
        return PdfCanvas(app, pages, DocRef("file:///reflow.pdf"), AppPalette.forMode(false), host, 3,
            false, PdfReadMode.CONTINUOUS).also { view ->
            readers.add(view); view.resize(480, 800); view.thumbnails(3); view.go(44, 0f)
            for (page in pages.indices) {
                val bitmap=Bitmap.createBitmap(12, 18, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.rgb(page * 19 % 256, page * 31 % 256, page * 43 % 256))
                view.previews.put(page, bitmap)
            }
        }
    }
    private fun frame(view: ReaderCanvasController): Bitmap =
        Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    private fun gallery(count: Int = 1_000_000): ImageReaderSession {
        val ref = DocRef("file:///reflow/0.png").apply { name="0.png"; mime="image/png" }
        app.current=ref
        val reader=ImageReaderSession(app, ref)
        app.readerSession=reader; app.ready=true; reader.active(false)
        reader.sequence=PageSequence.create(count, PageSequence.Mode.OFF)
        reader.count=count
        reader.canvas.apply {
            reindex(0, count, true); resize(480, 800)
            zoomMode="grid"; columns=3; zoom=1f/3; restoring=false
            go(count/2+3)
        }
        frame(reader.canvas).recycle()
        return reader
    }

    @Test fun pdfReflowsEveryVisiblePageWithoutRebuildingTheDocumentAndReversesUnderTheFingers() {
        val view=pdf()
        val before=frame(view)
        val layout=view.layout
        view.beginPinch(view.pageRect(44).centerX(),view.pageRect(44).centerY(), 320f * app.resources.displayMetrics.density)
        val initial=view.thumbnailReflow!!.frames().associate { it.page to it.frame }
        view.setZoom(1f/3*.84f,0f,0f)
        val motion=view.thumbnailReflow!!
        assertSame(layout,view.layout)
        assertTrue(initial.count { (p,r) -> motion.frames().any { it.page==p && it.frame!=r } }>3)
        val during=frame(view)
        assertFalse(before.sameAs(during)); during.recycle()
        assertTrue(view.wantedPages.size<=128)
        view.setZoom(1f/3,470f,790f)
        assertEquals(initial,view.thumbnailReflow!!.frames().associate { it.page to it.frame })
        assertSame(layout,view.layout)
        view.endPinch(470f,790f)
        assertNull(view.thumbnailReflow)
        assertTrue(view.overview()); assertEquals(3,view.thumbnailColumns)
        assertEquals(44,view.currentPage())
        before.recycle()
    }

    @Test fun disabledSystemAnimationsKeepDirectManipulationAndCommitExactPdfGridGeometry() {
        val view=pdf()
        val start=view.pageRect(44)
        view.beginPinch(start.centerX(),start.centerY(), 320f * app.resources.displayMetrics.density)
        view.setZoom(1f/3*.79f,start.centerX(),start.centerY())
        val expected=view.thumbnailReflow!!.layout(4).cell(44).frame
        view.endPinch(start.centerX(),start.centerY())
        assertEquals(4,view.thumbnailColumns)
        assertNull(view.thumbnailReflow); assertFalse(view.scaling); assertFalse(view.zoomTransition.running())
        assertRect(expected,view.pageRect(44))
        assertEquals(44,view.currentPage())
    }

    @Test fun hugeGalleryUsesOnlyTheTwoVisibleWindowsAndKeepsNaturalCellNumbering() {
        val reader=gallery(); val view=reader.canvas
        val selected=view.currentPage()
        val start=view.gridContentRect(selected)
        view.beginPinch(start.centerX(),start.centerY(), 320f * app.resources.displayMetrics.density)
        view.setZoom(1f/3*.62f,start.centerX(),start.centerY())
        val motion=view.thumbnailReflow!!
        assertTrue(motion.frames().size<=128)
        frame(view).recycle()
        assertTrue(reader.wants.size<=128)
        assertTrue(reader.wants.all { kotlin.math.abs(it.page-selected)<256 })
        assertTrue(reader.wants.sumOf { it.pixels.toLong() }<=2700000)
        val expected=motion.layout(4).cell(selected).content
        view.endPinch(start.centerX(),start.centerY())
        frame(view).recycle()
        assertEquals(4,view.columns); assertEquals(selected,view.currentPage())
        assertRect(expected,view.cells.first { it.page==selected }.content)
        view.cells.forEach { cell -> assertEquals((cell.page%4+.5f)*480/4,cell.rect.centerX(),.001f) }
    }

    @Test fun strongPdfPinchesMoveOneEnabledStepAndLeaveTheGridOnlyAtItsSmallestLayout() {
        val view=pdf()
        view.thumbnails(2)
        fun pinch(ratio: Float) {
            val start=view.pageRect(view.currentPage())
            view.beginPinch(start.centerX(),start.centerY(), 320f * app.resources.displayMetrics.density)
            view.setZoom(view.zoom*ratio,start.centerX(),start.centerY())
            view.endPinch(start.centerX(),start.centerY())
        }
        for (expected in listOf(3,4,5,5)) {
            pinch(.01f)
            assertTrue(view.overview()); assertEquals(expected,view.thumbnailColumns)
            assertEquals(44,view.currentPage())
        }
        for (expected in listOf(4,3,2)) {
            pinch(100f)
            assertTrue(view.overview()); assertEquals(expected,view.thumbnailColumns)
            assertEquals(44,view.currentPage())
        }
        pinch(100f)
        assertFalse(view.overview())
    }

    @Test fun strongGalleryPinchesMoveOneEnabledStepAndLeaveTheGridOnlyAtItsSmallestLayout() {
        val reader=gallery(); val view=reader.canvas
        val page=view.currentPage()
        view.thumbnails(2)
        fun pinch(ratio: Float) {
            frame(view).recycle()
            val start=view.gridContentRect(page)
            view.beginPinch(start.centerX(),start.centerY(), 320f * app.resources.displayMetrics.density)
            view.setZoom(view.zoom*ratio,start.centerX(),start.centerY())
            view.endPinch(start.centerX(),start.centerY())
        }
        for (expected in listOf(3,4,5,5)) {
            pinch(.01f)
            assertTrue(view.grid()); assertEquals(expected,view.columns)
            assertEquals(page,view.currentPage())
        }
        for (expected in listOf(4,3,2)) {
            pinch(100f)
            assertTrue(view.grid()); assertEquals(expected,view.columns)
            assertEquals(page,view.currentPage())
        }
        pinch(100f)
        assertFalse(view.grid())
    }

    @Test fun releasingTheGalleryStartsAtTheHeldPositionsAndSettlesWithoutASinglePageOverlay() {
        val reader=gallery(200); val view=reader.canvas; val selected=view.currentPage()
        val start=view.gridContentRect(selected)
        fun event(action: Int, span: Float, count: Int, time: Long) {
            val properties = Array(count) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(count) { i -> MotionEvent.PointerCoords().apply {
                x = start.centerX() + (if (i == 0) -span else span) * app.resources.displayMetrics.density / 2
                y = start.centerY(); pressure = 1f; size = 1f
            } }
            val e = MotionEvent.obtain(100, time, action, count, properties, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
            try { view.touch(e) } finally { e.recycle() }
        }
        event(MotionEvent.ACTION_DOWN, 320f, 1, 100)
        event(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 320f, 2, 120)
        event(MotionEvent.ACTION_MOVE, 280f, 2, 140)
        event(MotionEvent.ACTION_MOVE, 256f, 2, 160)
        event(MotionEvent.ACTION_MOVE, 232f, 2, 180)
        event(MotionEvent.ACTION_MOVE, 224f, 2, 200)
        val motion=view.thumbnailReflow!!
        val held=motion.frames()
        durationScale(1f)
        event(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 224f, 2, 210)
        event(MotionEvent.ACTION_UP, 224f, 1, 220)
        assertSame(motion,view.thumbnailReflow)
        assertEquals(held,motion.frames()); assertNull(view.thumbnailTransition)
        assertTrue(view.zoomTransition.running())
        view.zoomTransition.animator!!.end()
        assertNull(view.thumbnailReflow); assertFalse(view.scaling); assertEquals(4,view.columns)
        frame(view).recycle()
        assertRect(motion.layout(4).cell(selected).content,view.cells.first { it.page==selected }.content)
    }

    @Test fun cancelledPinchRestoresTheOriginalGridAndClearsTheMotionState() {
        val reader=gallery(200); val view=reader.canvas
        val start=view.gridContentRect(view.currentPage())
        view.beginPinch(start.centerX(),start.centerY(), 320f * app.resources.displayMetrics.density)
        view.setZoom(1f/3*.64f,start.centerX(),start.centerY())
        val event=MotionEvent.obtain(0,10,MotionEvent.ACTION_CANCEL,start.centerX(),start.centerY(),0)
        view.touch(event); event.recycle()
        assertNull(view.thumbnailReflow); assertFalse(view.scaling)
        assertEquals(3,view.columns); assertTrue(view.grid())
    }

    @Test fun postersLoadedDuringThePinchUseTheirTrueAspectRatioBeforeAndAfterSettling() {
        val reader=gallery(200); val view=reader.canvas; val page=view.currentPage()
        val start=view.gridContentRect(page)
        view.beginPinch(start.centerX(),start.centerY(), 320f * app.resources.displayMetrics.density)
        view.setZoom(1f/3*.79f,start.centerX(),start.centerY())
        val row=DirectoryIndex.Row(page,page,"$page.png","image/png","file:///reflow/$page.png",false,-1)
        reader.rows.put(page,row)
        reader.photos.put(row.uri,ImageReaderSession.Photo(ImageCodec.Metadata(600,300,1,false,"png"),
            PdfMargins.Bounds.FULL,""))
        frame(view).recycle()
        val held=view.cells.first { it.page==page }.content
        assertEquals(2f,held.width()/held.height(),.001f)
        view.endPinch(start.centerX(),start.centerY())
        frame(view).recycle()
        val settled=view.cells.first { it.page==page }.content
        assertEquals(2f,settled.width()/settled.height(),.001f)
        assertEquals(4,view.columns)
    }

    private fun assertRect(expected: android.graphics.RectF, actual: android.graphics.RectF) {
        assertEquals(expected.left,actual.left,.002f); assertEquals(expected.top,actual.top,.002f)
        assertEquals(expected.right,actual.right,.002f); assertEquals(expected.bottom,actual.bottom,.002f)
    }

    private fun physicalThresholds() {
        val pdf = pdf()
        val gallery = gallery(200).canvas
        val density = app.resources.displayMetrics.density
        for (width in listOf(320, 800)) for (span in listOf(160f, 400f)) {
            pdf.resize((width * density).toInt(), (600 * density).toInt())
            gallery.resize((width * density).toInt(), (600 * density).toInt())
            pdf.mode(PdfReadMode.PAGED); gallery.setMode(PdfReadMode.PAGED)
            for (distance in listOf(63f, 64f)) {
                pdf.fit(); gallery.zoomTo(PageZoom.Mode.FIT)
                frame(gallery).recycle()
                val x = width * density / 2; val y = 300 * density
                val pdfStart = pdf.zoom; val galleryStart = gallery.zoom
                pdf.beginPinch(x, y, span * density)
                gallery.beginPinch(x, y, span * density)
                pdf.setZoom(pdfStart * (1 - distance / span), x, y)
                gallery.setZoom(galleryStart * (1 - distance / span), x, y)
                assertFalse(pdf.overview()); assertFalse(gallery.grid())
                pdf.endPinch(x, y); gallery.endPinch(x, y)
                assertEquals("PDF: width=$width span=$span distance=$distance", distance == 64f, pdf.overview())
                assertEquals("Gallery: width=$width span=$span distance=$distance", distance == 64f, gallery.grid())
            }
        }
    }
    @Test @Config(qualifiers = "mdpi") fun pdfAndGalleryUseTheSamePhysicalPinchThresholdAtMdpi() = physicalThresholds()
    @Test @Config(qualifiers = "xhdpi") fun pdfAndGalleryUseTheSamePhysicalPinchThresholdAtXhdpi() = physicalThresholds()
}
