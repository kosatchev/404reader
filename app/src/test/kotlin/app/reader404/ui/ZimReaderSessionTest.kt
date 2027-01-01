package app.reader404.ui

import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.webkit.WebResourceRequest
import app.reader404.MainActivity
import app.reader404.R
import app.reader404.fixtures.ZimFixture
import app.reader404.formats.ZimCatalog
import app.reader404.library.ReadingBookmark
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

    private fun withArchive(
        modern: Boolean,
        oversize: Boolean = false,
        searchable: Boolean = false,
        home: Boolean = modern,
        beforeOpen: (MainActivity) -> Unit = {},
        block: (MainActivity, ZimReaderSession) -> Unit,
    ) {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        val app = activity.get()
        val file = File.createTempFile("reader-", ".zim", app.filesDir)
        try {
            ZimFixture.write(file, modern, home, true, oversize, searchable)
            app.prefs.edit().putBoolean("network", true).putBoolean("local_network", true).putBoolean("javascript", true).apply()
            beforeOpen(app)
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

    @Test fun anExternalArchiveReplacesThePreviousOpeningErrorBeforeSearch() =
        withArchive(true, beforeOpen = { app ->
            app.openUri(Uri.fromFile(File(app.filesDir, "missing.zim")), "application/x-zim")
            await { app.prompt is ReaderModal.Message }
        }) { app, _ ->
            assertNull(app.prompt)
            app.startSearch(false)
            assertTrue(app.finding)
            app.onBackPressedDispatcher.onBackPressed()
            assertFalse(app.finding)
            assertEquals("C/dir/home.html", app.current!!.chmPath)
        }

    @Test fun openingAnArchiveKeepsUnrelatedConfirmations() {
        var confirmation: ReaderModal? = null
        withArchive(true, beforeOpen = { app ->
            app.confirm("Confirm", "Keep this question", R.string.delete) { fail("Unexpected confirmation") }
            confirmation = app.prompt
        }) { app, _ ->
            assertNotNull(confirmation)
            assertSame(confirmation, app.prompt)
        }
    }

    @Test fun fullTextModeKeepsQueryAndNavigatesToAnArticleWithAnUnrelatedTitle() =
        withArchive(true, searchable = true) { app, session ->
            session.showTitles("temperature degrees")
            readerUi.choose(app.s(R.string.zim_by_text))
            shadowOf(Looper.getMainLooper()).idleFor(250, java.util.concurrent.TimeUnit.MILLISECONDS)
            await { session.titleSearch?.items?.singleOrNull()?.title == "Café" }
            assertEquals("temperature degrees", session.titleSearch?.query)
            assertTrue(requireNotNull(session.titleSearch).fullText)
            readerUi.choose("Café")
            await { session.titleSearch == null && app.loading }
            finish(session)
            assertEquals("C/cafe", app.current!!.chmPath)
            assertTrue(app.canMoveInDocument(-1))
        }

    @Test fun onlyFullTextLoadsSnippetsAndSwitchingQueriesOrLeavingThePageDropsThem() =
        withArchive(true, searchable = true) { _, session ->
            fun results(text: String, byText: Boolean): ZimTitleSearch {
                session.showTitles(text, byText)
                shadowOf(Looper.getMainLooper()).idleFor(250, java.util.concurrent.TimeUnit.MILLISECONDS)
                await { session.titleSearch?.items?.isNotEmpty() == true }
                return requireNotNull(session.titleSearch)
            }
            val initial = results("temperature degrees", true)
            assertTrue(initial.snippets.isEmpty())
            readerUi.idle()
            shadowOf(Looper.getMainLooper()).idleFor(250, java.util.concurrent.TimeUnit.MILLISECONDS)
            await { initial.snippets["C/cafe"] != null }
            assertEquals(2, initial.snippets.getValue("C/cafe")!!.highlights().size)
            val title = results("caf", false)
            assertTrue(title.snippets.isEmpty())
            val replaced = results("temperature", true)
            session.showTitles("Caf", false)
            shadowOf(Looper.getMainLooper()).idleFor(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            assertTrue(replaced.snippets.isEmpty())
            val leaving = results("temperature", true)
            session.home()
            assertNull(session.titleSearch)
            shadowOf(Looper.getMainLooper()).idleFor(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            assertTrue(leaving.snippets.isEmpty())
            finish(session)
        }

    @Test fun scrollingLoadsOnlyTheVisibleResultsAndReturningReusesTheQueryCache() =
        withArchive(true, searchable = true, home = false) { app, session ->
            val zim = requireNotNull(app.libraryState.reading?.prepared?.zim)
            fun settle() {
                readerUi.idle()
                shadowOf(Looper.getMainLooper()).idleFor(250, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            // Repeating the same request during debounce must replace the pending job.
            session.showTitles("signal", fullText = true)
            session.showTitles("signal", fullText = true)
            settle()
            await { session.titleSearch?.items?.size == 32 }
            val results = requireNotNull(session.titleSearch)
            val indexBytes = zim.bytesRead
            settle()
            await { results.items.first().key in results.snippets }
            val first = results.snippets.keys.toSet()
            assertTrue(first.size in 1..8)
            assertFalse(results.items.last().key in first)
            readerUi.scrollTo("zim-title-results", 31)
            settle()
            await { results.items.last().key in results.snippets }
            val afterScroll = zim.bytesRead
            assertTrue(afterScroll > indexBytes)
            assertFalse(results.items[16].key in results.snippets)
            readerUi.scrollTo("zim-title-results", 0)
            settle()
            await { first.all { it in results.snippets } }
            assertEquals(afterScroll, zim.bytesRead)
            session.dismissTitles()
            assertNull(session.titleSearch)
        }

    @Test fun unavailableFullTextIndexLeavesTitleModeUsable() = withArchive(true) { app, session ->
        session.showTitles("Home", fullText = true)
        shadowOf(Looper.getMainLooper()).idleFor(250, java.util.concurrent.TimeUnit.MILLISECONDS)
        await { session.titleSearch?.message == R.string.zim_no_text }
        readerUi.choose(app.s(R.string.zim_by_title))
        shadowOf(Looper.getMainLooper()).idleFor(250, java.util.concurrent.TimeUnit.MILLISECONDS)
        await { session.titleSearch?.items?.singleOrNull()?.title == "Home" }
        assertFalse(requireNotNull(session.titleSearch).fullText)
        session.dismissTitles()
    }

    @Test fun changingPrefixDiscardsOldResultsAndSelectingOneNavigates() = withArchive(true) { app, session ->
        val tools = app.documentTools().single { it.documentAction == DocumentButtons.Action.TOOLS }
        assertTrue(tools.children.single { it.id == R.string.zim_find_title }.activate())
        session.showTitles("home")
        session.showTitles("ста")
        shadowOf(Looper.getMainLooper()).idleFor(200, java.util.concurrent.TimeUnit.MILLISECONDS)
        await { session.titleSearch?.items?.singleOrNull()?.title == "Статья по ссылке" }
        readerUi.choose("Статья по ссылке")
        await { session.titleSearch == null && app.loading }
        finish(session)
        assertEquals("C/" + ZimFixture.SECOND, app.current!!.chmPath)
        assertTrue(app.canMoveInDocument(-1))
        session.showTitles("no results")
        shadowOf(Looper.getMainLooper()).idleFor(200, java.util.concurrent.TimeUnit.MILLISECONDS)
        await { session.titleSearch?.message == R.string.no_matches }
        session.showTitles("ho")
        app.onBackPressedDispatcher.onBackPressed()
        assertNull(session.titleSearch)
        assertEquals("C/" + ZimFixture.SECOND, app.current!!.chmPath)
    }

    @Test fun bookmarkPreservesArticleFragmentAndMissingArticleDoesNotReplaceCurrentPage() =
        withArchive(true) { app, session ->
            val link = Uri.parse(session.view.url).buildUpon().path("/alias").clearQuery().fragment("part").build()
            session.follow(link)
            await { app.loading }
            finish(session)
            assertEquals("C/" + ZimFixture.SECOND, app.current!!.chmPath)
            lateinit var mark: ReadingBookmark
            app.bookmarks.capture { mark = it }
            assertEquals("part", mark.ref.fragment)
            assertEquals(app.current!!.chmPath, mark.ref.chmPath)
            assertFalse(mark.source)
            session.home()
            finish(session)
            assertTrue(session.openBookmark(mark))
            await { app.loading }
            finish(session)
            assertEquals(mark.ref.chmPath, app.current!!.chmPath)
            val stale = mark.copy(ref = mark.ref.copy().apply { chmPath = "C/disappeared" })
            assertTrue(session.openBookmark(stale))
            await { org.robolectric.shadows.ShadowToast.getTextOfLatestToast() == app.s(R.string.zim_missing) }
            assertTrue(app.ready)
            assertEquals(mark.ref.chmPath, app.current!!.chmPath)
        }

    @Test fun oversizedArticleRestoresLastPageWithoutDiscardingForwardHistory() =
        withArchive(true, oversize = true) { app, session ->
            val view = session.view
            fun follow(path: String, fragment: String? = null) {
                session.follow(Uri.parse(view.url).buildUpon().path(path).clearQuery().fragment(fragment).build())
                await { app.loading }
            }
            follow("/alias", "part")
            finish(session)
            app.moveInDocument(-1)
            finish(session)
            assertTrue(app.canMoveInDocument(1))
            follow("/oversize")
            val client = view.webViewClient
            val pending = Uri.parse(view.url)
            val request = object : WebResourceRequest {
                override fun getUrl() = pending
                override fun isForMainFrame() = true
                override fun isRedirect() = false
                override fun hasGesture() = false
                override fun getMethod() = "GET"
                override fun getRequestHeaders() = emptyMap<String, String>()
            }
            assertEquals(413, client.shouldInterceptRequest(view, request)!!.statusCode)
            await { app.prompt is ReaderModal.Message }
            assertEquals(app.s(R.string.zim_limit), (app.prompt as ReaderModal.Message).message)
            assertEquals("/dir/home.html", Uri.parse(view.url).path)
            client.onPageFinished(view, pending.toString())
            assertFalse(app.ready)
            finish(session)
            app.dismissPrompt()
            assertTrue(app.ready)
            assertEquals("C/dir/home.html", app.current!!.chmPath)
            assertFalse(app.canMoveInDocument(-1))
            assertTrue(app.canMoveInDocument(1))
            app.moveInDocument(1)
            assertNull(Uri.parse(view.url).fragment)
            finish(session)
            assertEquals("part", app.current!!.fragment)
            assertEquals("C/" + ZimFixture.SECOND, app.current!!.chmPath)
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
        await { app.loading }
        finish(session)
        assertEquals("C/" + ZimFixture.SECOND, app.current!!.chmPath)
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
        await { app.loading }
        finish(session)
        assertEquals("A/dir/home.html", app.current!!.chmPath)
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
