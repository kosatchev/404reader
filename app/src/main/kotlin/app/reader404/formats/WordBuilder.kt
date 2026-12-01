package app.reader404.formats

import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/** Bounded chapter writer shared by OOXML and binary Word. */
internal class WordBuilder(@JvmField val book: EbookBook) {
    @JvmRecord
    data class ListSpec(
        val id: String,
        val level: Int,
        val ordered: Boolean,
        val start: Int,
        val type: String,
    )

    @JvmField val counters = HashMap<String, Int>()
    @JvmField var page = Document.createShell("")
    @JvmField var lists = Lists(page.body(), counters)
    @JvmField var number = 1
    @JvmField var heading = 0
    @JvmField var textSize = 0
    @JvmField var blocks = 0
    @JvmField var images = 0
    @JvmField var label: String = book.title

    fun path(): String = String.format(Locale.ROOT, "/word-part-%05d.html", number)

    @Throws(IOException::class)
    fun before(headingLevel: Int) {
        BookContent.check()
        if (
            page.body().children().isNotEmpty() &&
                (headingLevel in 1..2 || textSize > 160000 || blocks >= 256 || images >= 32)
        )
            flush()
    }

    @Throws(IOException::class)
    fun add(block: Element, headingLevel: Int, list: ListSpec?) {
        BookContent.check()
        if (headingLevel > 0) {
            val text = block.text()
            if (text.isNotBlank()) {
                if (page.body().children().isEmpty()) label = text
                val id = block.id().ifEmpty { "word-heading-" + ++heading }
                block.id(id)
                book.contents.add(
                    BookContent.Topic(
                        text,
                        BookContent.Target(path(), id),
                        minOf(5, headingLevel - 1),
                    )
                )
            }
        }
        blocks++
        images += block.getElementsByTag("img").size
        lists.add(block, list)
        textSize += block.text().length + 1
        if (textSize > BookContent.HTML_LIMIT || book.contents.size > 20000)
            throw IOException("word_limit")
    }

    fun bookmark(name: String, id: String) {
        if (name.isNotEmpty()) book.wordTargets.putIfAbsent(name, BookContent.Target(path(), id))
    }

    @Throws(IOException::class)
    fun flush() {
        if (page.body().children().isEmpty()) return
        page.outputSettings().prettyPrint(false)
        book.page(
            path(),
            label,
            "<div class='word-document'>" + page.body().html() + "</div>",
            null,
        )
        number++
        page = Document.createShell("")
        lists = Lists(page.body(), counters)
        textSize = 0
        blocks = 0
        images = 0
        label = book.title + " · " + number
    }

    @Throws(IOException::class)
    fun finish() {
        if (book.chapters.isEmpty() && page.body().children().isEmpty())
            page.body().appendElement("p").text("\u00a0")
        flush()
    }

    class Lists(private val root: Element, private val counters: MutableMap<String, Int>) {
        private val levels = ArrayList<Element>()
        private var identity = ""

        fun add(block: Element, spec: ListSpec?) {
            if (spec == null) {
                levels.clear()
                identity = ""
                root.appendChild(block)
                return
            }
            val depth = spec.level.coerceIn(0, 8)
            if (identity != spec.id) {
                levels.clear()
                identity = spec.id
            }
            while (levels.size > depth + 1) levels.removeAt(levels.lastIndex)
            while (levels.size <= depth) {
                val parent =
                    if (levels.isEmpty()) root
                    else {
                        val previous = levels.last()
                        previous.children().last()?.takeIf { it.normalName() == "li" }
                            ?: previous.appendElement("li").attr("style", "list-style:none")
                    }
                val list = parent.appendElement(if (spec.ordered) "ol" else "ul")
                if (spec.ordered) {
                    val start = counters[spec.id + ":" + levels.size] ?: spec.start.coerceAtLeast(1)
                    if (start != 1) list.attr("start", start.toString())
                    if (spec.type in setOf("1", "a", "A", "i", "I")) list.attr("type", spec.type)
                }
                levels.add(list)
            }
            levels[depth].appendElement("li").appendChild(block)
            val key = spec.id + ":" + depth
            counters[key] = (counters[key] ?: spec.start.coerceAtLeast(1)) + 1
            for (i in depth + 1 until 9) counters.remove(spec.id + ":" + i)
        }
    }

    companion object {
        @JvmStatic
        fun safeLink(value: String): String {
            val link = value.trim()
            if (link.startsWith("#")) return link
            try {
                val scheme = URI(link).scheme
                if (
                    scheme != null &&
                        scheme.lowercase(Locale.ROOT) in setOf("http", "https", "mailto", "tel")
                )
                    return link
            } catch (_: URISyntaxException) {}
            return ""
        }

        @JvmStatic
        fun clean(text: String): String =
            buildString(text.length) {
                for (c in text) {
                    when {
                        c == '\t' -> append("\u00a0\u00a0\u00a0\u00a0")
                        c == '\u000b' || c == '\u000c' -> append('\n')
                        c.code >= 32 && c.code != 0x7f || c == '\n' -> append(c)
                    }
                }
            }

        const val CSS =
            ".word-document table{border-collapse:collapse;margin-block:1em}" +
                ".word-document td,.word-document th{border:1px solid currentColor;padding:.3em .5em;vertical-align:top}" +
                ".word-document p{white-space:pre-wrap;overflow-wrap:anywhere}.word-document img{max-width:100%;height:auto}" +
                ".word-document .word-note{font-size:.85em}.word-document .word-missing-image{font-style:italic}"
    }
}
