package app.reader404.ui

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import app.reader404.MainActivity
import app.reader404.formats.SpreadPdfEngineTest
import app.reader404.library.PortableSettings
import app.reader404.reader.DocumentLoader
import app.reader404.reader.ExternalOpening
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], shadows = [ActivityTest.Workers::class])
internal class ExternalOpeningTest {
    @get:Rule val readerUi = ReaderUiRule()
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(5)
        }
        fail("External opening did not settle")
    }
    private fun picture(): File = File(RuntimeEnvironment.getApplication().filesDir, "external-picture.png").apply {
        val bitmap = Bitmap.createBitmap(20, 30, Bitmap.Config.ARGB_8888)
        try { outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
        finally { bitmap.recycle() }
    }

    @Test fun groupsHaveIndependentDefaultsAndAreIncludedInThePortableProfile() {
        val preferences = RuntimeEnvironment.getApplication().getSharedPreferences("preferences", 0)
        assertEquals(ExternalOpening.TEXT, ExternalOpening.key("book.epub", "application/epub+zip"))
        assertEquals(ExternalOpening.TEXT, ExternalOpening.key("script.js", "text/javascript"))
        assertEquals(ExternalOpening.DOCUMENTS, ExternalOpening.key("scan.djvu", "image/vnd.djvu"))
        assertEquals(ExternalOpening.DOCUMENTS, ExternalOpening.key("scan", "application/pdf"))
        assertEquals(ExternalOpening.IMAGES, ExternalOpening.key("comic.cbz", "application/vnd.comicbook+zip"))
        assertEquals(ExternalOpening.IMAGES, ExternalOpening.key("still.webp", "image/webp"))
        assertEquals(ExternalOpening.MEDIA, ExternalOpening.key("animated.webp", "image/webp", true))
        assertEquals(ExternalOpening.MEDIA, ExternalOpening.key("clip.mp4", "video/mp4"))
        assertEquals(ExternalOpening.WEB, ExternalOpening.key("help.chm", "application/vnd.ms-htmlhelp"))
        preferences.edit().putBoolean(ExternalOpening.DOCUMENTS, true).apply()
        assertTrue(ExternalOpening.fullscreen(preferences, "scan.pdf", "application/pdf", false))
        assertFalse(ExternalOpening.fullscreen(preferences, "photo.png", "image/png", false))
        val formats = PortableSettings.profile(preferences).getJSONObject("formats")
        for (key in ExternalOpening.keys) assertTrue(formats.has(key))
    }

    @Test fun aColdExternalLaunchUsesTheFormatPreferenceAndRecreationPreservesAManualExit() {
        val image = picture()
        RuntimeEnvironment.getApplication().getSharedPreferences("preferences", 0).edit()
            .putBoolean(ExternalOpening.IMAGES, true).commit()
        val controller = Robolectric.buildActivity(MainActivity::class.java,
            Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(image), "image/png")).setup()
        try {
            val app = controller.get()
            await { app.ready && app.readerSession is ImageReaderSession }
            assertTrue(app.display.active())
            app.display.set(false)
            controller.recreate()
            await { controller.get().ready }
            assertFalse(controller.get().display.active())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun aNewExternalIntentResetsToNormalWhileInternalOpeningPreservesTheChosenMode() {
        val image = picture()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val app = controller.get()
            app.pdfFactory = DocumentLoader.PdfFactory { _, _ -> SpreadPdfEngineTest.Source() }
            app.prefs.edit().putBoolean(ExternalOpening.IMAGES, true).putBoolean(ExternalOpening.DOCUMENTS, false).apply()
            controller.newIntent(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(image), "image/png"))
            await { app.ready && app.readerSession is ImageReaderSession }
            assertTrue(app.display.active())
            val pdf = File(app.filesDir, "external-document.pdf").apply { writeText("%PDF-1.7 fixture") }
            app.panelsHidden = true
            controller.newIntent(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(pdf), "application/pdf"))
            await { app.ready && app.readerSession is PdfReaderSession }
            assertFalse(app.display.active())
            assertFalse(app.panelsHidden)
            app.prefs.edit().putBoolean(ExternalOpening.IMAGES, false).apply()
            app.display.set(true)
            app.openUri(Uri.fromFile(image), "image/png")
            await { app.ready && app.readerSession is ImageReaderSession }
            assertTrue(app.display.active())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun enteringAPdfPasswordRetainsTheExternalPresentationRequest() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val app = controller.get()
            app.prefs.edit().putBoolean(ExternalOpening.DOCUMENTS, true).apply()
            app.pdfFactory = DocumentLoader.PdfFactory { _, password ->
                if (password != "opened") throw java.io.IOException("pdf_password")
                SpreadPdfEngineTest.Source()
            }
            val pdf = File(app.filesDir, "protected.pdf").apply { writeText("%PDF-1.7 fixture") }
            controller.newIntent(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(pdf), "application/pdf"))
            await { app.prompt is ReaderModal.Password }
            (app.prompt as ReaderModal.Password).submit("opened")
            await { app.ready && app.readerSession is PdfReaderSession }
            assertTrue(app.display.active())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun animationDetectionSeparatesAnimatedAndStaticWebpExternalFiles() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val app = controller.get()
            app.prefs.edit().putBoolean(ExternalOpening.IMAGES, false).putBoolean(ExternalOpening.MEDIA, true).apply()
            val animated = File(app.filesDir, "external-animation.webp").apply {
                writeBytes(File("../testdata/images/16-animated.webp").readBytes())
            }
            controller.newIntent(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(animated), "image/webp"))
            await { app.ready && app.current?.uri == Uri.fromFile(animated).toString() }
            assertTrue(app.display.active())
            val still = File(app.filesDir, "external-still.webp").apply {
                writeBytes(File("../testdata/images/12.webp").readBytes())
            }
            controller.newIntent(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(still), "image/webp"))
            await { app.ready && app.current?.uri == Uri.fromFile(still).toString() }
            assertFalse(app.display.active())
        } finally { controller.pause().stop().destroy() }
    }
}
