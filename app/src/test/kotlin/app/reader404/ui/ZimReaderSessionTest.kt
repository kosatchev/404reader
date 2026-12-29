package app.reader404.ui

import android.content.Intent
import android.net.Uri
import android.os.Looper
import app.reader404.MainActivity
import app.reader404.R
import app.reader404.fixtures.ZimFixture
import app.reader404.formats.ZimCatalog
import app.reader404.reader.DocumentButtons
import app.reader404.reader.ReadingTheme
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], shadows = [ActivityTest.Workers::class])
internal class ZimReaderSessionTest {
    @get:Rule val readerUi = ReaderUiRule()

    private fun await(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("ZIM navigation did not settle")
    }

    private fun withArchive(modern: Boolean, block: (MainActivity, ZimReaderSession) -> Unit) {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        val app = activity.get()
        val file = File.createTempFile("reader-", ".zim", app.filesDir)
        try {
            ZimFixture.write(file, modern, modern)
            app.prefs.edit().putBoolean("network", true).putBoolean("javascript", true).apply()
            app.handleIntent(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(file), "application/x-zim"))
            await { app.readerSession is ZimReaderSession }
            val session = app.readerSession as ZimReaderSession
            finish(session)
            assertTrue(app.ready)
            block(app, session)
        } finally {
            activity.pause().stop().destroy()
            file.delete()
        }
    }

    private fun finish(session: ZimReaderSession) {
        session.view.webViewClient.onPageFinished(session.view, requireNotNull(session.view.url))
    }

    @Test fun explicitLinksAnchorsAndHistoryStayInOneDocument() = withArchive(true) { app, session ->
        val view = session.view
        val id = app.current!!.id()
        assertTrue(view.settings.blockNetworkLoads)
        assertFalse(view.settings.allowContentAccess)
        assertFalse(view.settings.allowFileAccess)
        assertFalse(view.settings.javaScriptEnabled)
        assertFalse(session.sourceAvailable())
        assertFalse(app.documentTools().any { it.documentAction == DocumentButtons.Action.SOURCE })
        assertFalse(app.canMoveInDocument(-1))
        val current = Uri.parse(view.url)
        val link = current.buildUpon().path("/alias").clearQuery().fragment("part").build()
        session.follow(link)
        await { app.current!!.chmPath == "C/" + ZimFixture.SECOND }
        finish(session)
        assertEquals("part", app.current!!.fragment)
        assertEquals(id, app.current!!.id())
        assertTrue(app.canMoveInDocument(-1))
        assertFalse(app.canMoveInDocument(1))
        app.moveInDocument(-1)
        finish(session)
        assertEquals("C/dir/home.html", app.current!!.chmPath)
        assertTrue(app.canMoveInDocument(1))
        app.moveInDocument(1)
        finish(session)
        assertEquals("part", app.current!!.fragment)
        session.follow(Uri.parse("file:///etc/hosts"))
        session.follow(Uri.parse("https://example.invalid/"))
        assertEquals("C/" + ZimFixture.SECOND, app.current!!.chmPath)
        app.startSearch(false)
        app.onBackPressedDispatcher.onBackPressed()
        assertFalse(app.finding)
        assertEquals("C/" + ZimFixture.SECOND, app.current!!.chmPath)
        session.home()
        finish(session)
        assertEquals("C/dir/home.html", app.current!!.chmPath)
        assertEquals("", app.current!!.fragment)
        app.prefs.edit().putBoolean(ReadingTheme.WEB, true).apply()
        ReadingThemeUi.refresh(app)
        finish(session)
        assertTrue(app.canMoveInDocument(-1))
        assertFalse(view.settings.javaScriptEnabled)
    }

    @Test fun indexIsReachableFromToolsAndBackReturnsToTheLibrary() = withArchive(false) { app, session ->
        assertEquals(ZimCatalog.INDEX, app.current!!.chmPath)
        session.follow(Uri.parse(session.view.url).buildUpon().path("/A/dir/home.html").clearQuery().build())
        await { app.current!!.chmPath == "A/dir/home.html" }
        finish(session)
        val instruments = app.documentTools().first { it.documentAction == DocumentButtons.Action.TOOLS }
        assertTrue(instruments.children.first { it.id == R.string.zim_articles }.activate())
        finish(session)
        assertEquals(ZimCatalog.INDEX, app.current!!.chmPath)
        app.returnScreen = "history"
        app.onBackPressedDispatcher.onBackPressed()
        assertEquals("history", app.screen)
        assertEquals(ZimCatalog.INDEX, app.current!!.chmPath)
    }
}
