package app.reader404.formats

import android.net.Uri
import app.reader404.fixtures.ZimFixture
import app.reader404.library.BookCover
import app.reader404.library.LibraryStore
import app.reader404.reader.AppPalette
import app.reader404.reader.DocumentKind
import app.reader404.reader.DocumentLoader
import app.reader404.reader.ExternalOpening
import app.reader404.reader.ReadingStyle
import app.reader404.storage.DocRef
import app.reader404.storage.StorageAccess
import java.io.File
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.runBlocking
import org.jsoup.Jsoup
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class ZimSiteTest {
    private val context = RuntimeEnvironment.getApplication()
    private val store = LibraryStore(context)
    private val loader = DocumentLoader(context, StorageAccess(context), store, { _, _ -> error("PDF") })
    private val file = File.createTempFile("reader-", ".ZIM", context.cacheDir)

    @After fun cleanup() {
        store.close()
        file.delete()
    }

    private fun open(modern: Boolean = true, home: Boolean = true, indexed: Boolean = true,
        block: (ZimSite, ZimDocument, DocRef) -> Unit) {
        ZimFixture.write(file, modern, home, indexed)
        val ref = DocRef(Uri.fromFile(file).toString())
        val prepared = loader.prepare(ref, 1, null)
        try {
            val zim = requireNotNull(prepared.zim)
            assertNull(prepared.chm)
            assertNull(prepared.cache)
            ZimSite(zim, "Статьи", "Назад", "Вперёд", null).use { block(it, zim, prepared.ref) }
        } finally {
            prepared.discard()
        }
    }

    @Test fun extensionMimeTreeAndSignatureSelectZimWithoutFallingThroughToHtml() {
        assertTrue(DocumentKind.supported(file.name))
        assertTrue(DocumentKind.supported("unnamed", "application/x-zim"))
        assertEquals("application/x-zim", DocumentKind.mime(file.name))
        assertFalse(DocumentKind.ebook(file.name, "text/plain"))
        assertEquals(ExternalOpening.WEB, ExternalOpening.key(file.name, "text/plain"))
        assertFalse(DocumentKind.supported("book.zimaa"))
        file.writeText("a misleading filename")
        val error = assertThrows(IOException::class.java) {
            loader.prepare(DocRef(Uri.fromFile(file).toString()), 1, null)
        }
        assertEquals("zim_invalid", error.message)
        ZimFixture.write(file, true, true)
        val ref = DocRef(Uri.fromFile(file).toString()).apply {
            tree = Uri.fromFile(file.parentFile).toString()
            path = file.name
            chmPath = "C/gone"
            fragment = "old"
            y = 124f
            bookProgress = .7f
            overallProgress = .7f
        }
        val prepared = loader.prepare(ref, 2, null)
        try {
            assertEquals("C/dir/home.html", prepared.ref.chmPath)
            assertEquals("", prepared.ref.fragment)
            assertTrue(prepared.missingZimPosition)
            assertEquals(0f, prepared.ref.y)
            assertEquals(0f, prepared.ref.overallProgress)
            assertEquals("ZIM тест", prepared.ref.title)
            assertEquals("404reader QA", prepared.ref.author)
            assertTrue(BookCover.file(context, prepared.ref.cover)?.isFile == true)
        } finally { prepared.discard() }
    }

    private fun resolve(base: Uri, link: String) = Uri.parse(URI(base.toString()).resolve(link).toString())

    @Test fun prefixesUseTitleOrderAliasesAndBoundedCaseVariants() {
        for (modern in listOf(true, false)) open(modern, home = false) { _, zim, _ ->
            val ns = if (modern) "C/" else "A/"
            fun find(text: String) = runBlocking { requireNotNull(zim.searchTitles(text)) }
            assertEquals("Café", find("cafe\u0301").items.single().title)
            assertTrue(find("cafe").items.isEmpty())
            assertEquals("Ёлка", find("ЁЛ").items.single().title)
            assertEquals("empty", find("emp").items.single().title)
            assertEquals(ZimDocument.Hit("Статья по ссылке", ns + ZimFixture.SECOND), find("ста").items.single())
            assertTrue(find("font").items.isEmpty())
            assertTrue(find("  ").items.isEmpty())
            assertTrue(find("Item").limited)
            assertEquals(32, find("item").items.size)
        }
    }

    @Test fun noTitleIndexDoesNotDisableReading() = open(indexed = false) { site, zim, ref ->
        assertNull(runBlocking { zim.searchTitles("home") })
        assertEquals(200, site.intercept(site.url(ref.chmPath), true, "GET").statusCode)
    }

    @Test fun bothNamespaceSchemesServeRelativeResourcesAndEncodedRedirects() {
        for (modern in listOf(false, true)) open(modern) { site, _, ref ->
            val home = site.url(ref.chmPath)
            val page = site.intercept(home, true, "GET")
            assertEquals(200, page.statusCode)
            assertEquals("UTF-8", page.encoding)
            assertEquals("text/html", page.mimeType)
            val dom = Jsoup.parse(page.data.bufferedReader().use { it.readText() })
            assertEquals("ZIM home", dom.title())
            val css = resolve(home, dom.selectFirst("link")!!.attr("href"))
            site.intercept(css, false, "GET").run {
                assertEquals("text/css", mimeType)
                assertTrue(data.bufferedReader().use { it.readText() }.contains("padding"))
            }
            val image = resolve(home, dom.selectFirst("img")!!.attr("src"))
            site.intercept(image, false, "GET").run {
                assertEquals("image/png", mimeType)
                assertEquals(137, data.use { it.read() })
            }
            site.intercept(resolve(home, "../font.woff2"), false, "GET").run {
                assertEquals("font/woff2", mimeType)
                assertArrayEquals(byteArrayOf(1, 2, 3), data.use { it.readBytes() })
            }
            val alias = resolve(home, dom.selectFirst("#local")!!.attr("href"))
            val key = requireNotNull(site.page(alias))
            assertEquals((if (modern) "C/" else "A/") + ZimFixture.SECOND, key)
            val url = site.url(key, alias.fragment.orEmpty())
            assertEquals("part", url.fragment)
            assertTrue(url.toString().contains("%2B%2050%25%20%231"))
            assertEquals(key, site.page(url))
            assertTrue(site.intercept(url, true, "GET").data.bufferedReader().use { it.readText() }
                .contains("ZimSecondNeedle"))
            assertEquals(404, site.intercept(resolve(home, "absent.png"), false, "GET").statusCode)
            assertEquals(ref.chmPath, site.page(home))
        }
    }

    @Test fun onlyLocalGetIsAllowedAndResourcesCannotBecomeActiveContent() = open { site, zim, ref ->
        val home = site.url(ref.chmPath)
        val other = ZimSite(zim, "Index", "Back", "Next", null)
        val origin = "https://" + home.host
        for (url in listOf("https://example.invalid/", "content://other/doc", "file:///android_asset/index.html",
            "data:text/html,test", "javascript:alert(1)", "$origin.evil/x", "$origin@evil/x",
            "$origin:443/x", other.url(ref.chmPath).toString())) {
            val uri = Uri.parse(url)
            assertNull(site.page(uri))
            assertEquals(403, site.intercept(uri, false, "GET").statusCode)
        }
        other.close()
        assertNull(site.page(Uri.parse("$origin/%2e%2e/dir/home.html")))
        assertNull(site.page(Uri.parse("$origin/%5cdir/home.html")))
        assertEquals(403, site.intercept(home, true, "POST").statusCode)
        assertEquals(403, site.intercept(home, false, "GET").statusCode)
        assertEquals(403, site.intercept(resolve(home, "../bad.js"), false, "GET").statusCode)
        val response = site.intercept(home, true, "GET")
        assertTrue(response.responseHeaders["Content-Security-Policy"]!!.contains("script-src 'none'"))
        val dom = Jsoup.parse(response.data.bufferedReader().use { it.readText() })
        assertTrue(dom.select("script,iframe,meta[http-equiv]").isEmpty())
        assertEquals(2, dom.select("a[href]").size)
        assertEquals("?anchor#bottom", dom.selectFirst("#hash")!!.attr("href"))
        val held = site.intercept(resolve(home, "../I/pic.png"), false, "GET").data
        site.close()
        assertThrows(IOException::class.java) { held.read() }
        assertEquals(403, site.intercept(home, true, "GET").statusCode)
        assertNotNull(zim.mainPage())
    }

    @Test fun missingHomeUsesEscapedBoundedIndexWithNextAndPreviousWindows() = open(home = false) { site, _, ref ->
        assertEquals(ZimCatalog.INDEX, ref.chmPath)
        fun list(key: String) = Jsoup.parse(site.intercept(site.url(key), true, "GET")
            .data.bufferedReader().use { it.readText() })
        val first = list(ref.chmPath)
        assertEquals("Статьи", first.title())
        assertTrue(first.select("li").size in 1..128)
        val article = first.select("li a").first { it.text() == "Second <&>" }
        assertEquals("C/" + ZimFixture.SECOND, site.page(Uri.parse(article.attr("href"))))
        val next = requireNotNull(site.page(Uri.parse(first.selectFirst("p a")!!.attr("href"))))
        assertEquals("@/128", next)
        val last = list(next)
        assertTrue(last.select("li").isNotEmpty())
        assertEquals("@/0", site.page(Uri.parse(last.selectFirst("p a")!!.attr("href"))))
    }

    @Test fun readingStyleAppliesToPresentationWithoutChangingTheArticle() = open { site, _, ref ->
        fun body() = Jsoup.parse(site.intercept(site.url(ref.chmPath), true, "GET")
            .data.bufferedReader().use { it.readText() }).body()
        assertEquals("", body().attr("style"))
        site.style = ReadingStyle(context.getSharedPreferences("preferences", 0), AppPalette.forMode(true), false)
        assertTrue(body().attr("style").contains("background-color"))
        site.style = null
        assertEquals("", body().attr("style"))
    }
}
