package app.reader404.formats

import app.reader404.reader.WebAccess
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.util.function.Function
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class BookResourcesTest {
    private class Book(val file: File, val source: String, val resources: Map<String, String>) :
        BookContent(file, "Rendered search", "epub", Function { null }) {
        init {
            chapters.add("/chapter.html")
            entries[key("/chapter.html")] = Entry("/chapter.html", source.length.toLong())
            resources.forEach { (name, value) -> entries[key(name)] = Entry(name, value.length.toLong()) }
        }
        override fun read(path: String, limit: Int) =
            (if (path == "/chapter.html") source else resources[path] ?: throw FileNotFoundException(path)).toByteArray()
        override fun close() { closed = true; file.delete() }
    }

    @Test fun readingAndIndexingServeTheSameSanitizedFixturesAndLocalStylesheets() {
        val fixtures = JSONArray(File("../testdata/books/search-layout.json").readText())
        val exported = JSONArray()
        for (i in 0 until fixtures.length()) {
            val fixture = fixtures.getJSONObject(i)
            val resources = fixture.getJSONObject("resources").let { json -> json.keys().asSequence().associateWith { json.getString(it) } }
            val file = File.createTempFile("resource-", ".epub").apply { writeText(fixture.toString()) }
            Book(file, fixture.getString("html"), resources).use { book ->
                val server = BookResources(RuntimeEnvironment.getApplication(), book, WebAccess(), { false })
                val response = server.intercept(android.net.Uri.parse(book.url(BookContent.Target("/chapter.html", ""))))!!
                assertEquals(200, response.statusCode)
                assertTrue(response.responseHeaders["Content-Security-Policy"]!!.contains("script-src 'none'"))
                val html = response.data.use { it.readBytes().toString(Charsets.UTF_8) }
                assertFalse(html.contains("<script>"))
                assertEquals(book.renderedHtml("/chapter.html"), html)
                for ((name, text) in resources) {
                    val css = server.intercept(android.net.Uri.parse(book.url(BookContent.Target(name, ""))))!!
                    assertEquals(text, css.data.use { it.readBytes().toString(Charsets.UTF_8) })
                }
                exported.put(org.json.JSONObject(fixture.toString()).put("html", html))
            }
        }
        val directory = File("build/reports/rendered-search")
        Files.createDirectories(directory.toPath())
        directory.resolve("fixtures.json").writeText(exported.toString(2))
    }

    @Test fun anIndexProfileKeepsItsPresentationWhileReadingSettingsChange() {
        val file = File.createTempFile("presentation-", ".epub").apply { writeText("profile snapshot") }
        Book(file, "<p class='target'>needle</p>", emptyMap()).use { book ->
            val context = RuntimeEnvironment.getApplication()
            book.readerCss = ".target{display:none}"
            val snapshot = book.presentation()
            val index = BookResources(context, book, WebAccess(), { false }, presentation = { snapshot })
            val reader = BookResources(context, book, WebAccess(), { false })
            book.readerCss = ".target{display:block}"
            val url = android.net.Uri.parse(book.url(BookContent.Target("/chapter.html", "")))
            fun html(server: BookResources) = server.intercept(url)!!.data.use { it.readBytes().toString(Charsets.UTF_8) }
            assertTrue(html(index).contains(".target{display:none}"))
            assertFalse(html(index).contains(".target{display:block}"))
            assertTrue(html(reader).contains(".target{display:block}"))
        }
    }
}
