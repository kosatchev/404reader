package app.reader404.formats

import java.io.IOException
import java.io.UncheckedIOException
import java.util.Locale
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor

/** Splits Kindle single-flow books without losing styles, anchors or resources. */
internal class KindleChapters(private val book: EbookBook) {
    private var serial = 0

    @Throws(IOException::class)
    fun prepare() {
        val chapters = ArrayList<String>()
        for (path in book.chapters.toList()) {
            BookContent.check()
            val html = book.decode(book.read(path, BookContent.MEMBER_LIMIT))
            val single = book.chapters.size == 1
            if (
                html.length < 180000 &&
                    !html.lowercase(Locale.ROOT).contains("mbp:pagebreak") &&
                    !(single && Jsoup.parse(html).select("h1,h2").size > 1)
            ) {
                chapters.add(path)
                continue
            }
            val document = Jsoup.parse(html)
            val split = Split(path, document, single)
            try {
                NodeTraversor.traverse(split, document.body())
                split.finish()
            } catch (failure: UncheckedIOException) {
                throw failure.cause!!
            }
            if (split.parts.isEmpty()) {
                chapters.add(path)
                continue
            }
            book.kindleTargets[BookContent.key(path) + "#"] =
                BookContent.Target(split.parts.first(), "")
            chapters.addAll(split.parts)
            val search = book.searchPages.indexOf(path)
            if (search >= 0) {
                book.searchPages.removeAt(search)
                book.searchPages.addAll(search, split.parts)
            }
        }
        book.chapters.clear()
        book.chapters.addAll(chapters)
        for (i in book.contents.indices) {
            val topic = book.contents[i]
            val target = book.kindleTarget(topic.target)
            book.contents[i] = BookContent.Topic(topic.title, target, topic.depth)
            if (target != null) book.labels.putIfAbsent(BookContent.key(target.path), topic.title)
        }
    }

    private inner class Split(
        val original: String,
        val template: Document,
        val headings: Boolean,
    ) : NodeVisitor {
        val parts = ArrayList<String>()
        val ancestors = ArrayList<Element>()
        val copies = ArrayList<Element>()
        lateinit var current: Document
        lateinit var path: String
        var label = ""
        var characters = 0
        var meaningful = false

        init {
            start()
        }

        fun start() {
            if (book.chapters.size + serial > 20000)
                throw UncheckedIOException(IOException("book_limit"))
            val directory = original.substring(0, original.lastIndexOf('/') + 1)
            do {
                path = directory + "reader404-part-" + ++serial + ".xhtml"
            } while (book.entry(path) != null)
            current = Document.createShell("")
            current.outputSettings().prettyPrint(false).charset(Charsets.UTF_8)
            current.head().html(template.head().html())
            current.body().attributes().addAll(template.body().attributes())
            copies.clear()
            for (ancestor in ancestors) {
                val clone = ancestor.shallowClone()
                parent().appendChild(clone)
                copies.add(clone)
            }
            characters = 0
            meaningful = false
            label = ""
        }

        fun parent(): Element = copies.lastOrNull() ?: current.body()

        fun boundary() {
            if (meaningful) {
                finish()
                start()
            }
        }

        fun finish() {
            if (!meaningful) return
            val title = label.ifEmpty { book.label(original) + " · " + (parts.size + 1) }
            current.title(title)
            val bytes = current.outerHtml().toByteArray(Charsets.UTF_8)
            if (bytes.size > BookContent.HTML_LIMIT)
                throw UncheckedIOException(IOException("book_limit"))
            try {
                book.put(path, bytes)
            } catch (failure: IOException) {
                throw UncheckedIOException(failure)
            }
            book.kindleOriginals[BookContent.key(path)] = original
            book.pagePaths.add(BookContent.key(path))
            book.mediaTypes[BookContent.key(path)] = "application/xhtml+xml"
            book.labels[BookContent.key(path)] = title
            parts.add(path)
        }

        fun anchor(id: String) {
            if (id.isNotEmpty())
                book.kindleTargets.putIfAbsent(
                    BookContent.key(original) + "#" + id,
                    BookContent.Target(path, id),
                )
        }

        override fun head(node: Node, depth: Int) {
            BookContent.check()
            if (node === template.body()) return
            if (depth > 256) throw UncheckedIOException(IOException("book_limit"))
            when (node) {
                is Element -> {
                    val tag = node.normalName()
                    if (
                        tag == "mbp:pagebreak" ||
                            headings && (tag == "h1" || tag == "h2") ||
                            characters >= 180000 &&
                                (tag == "p" || tag.matches(Regex("h[1-6]|div|li|pre")))
                    )
                        boundary()
                    val clone = node.shallowClone()
                    parent().appendChild(clone)
                    ancestors.add(node)
                    copies.add(clone)
                    anchor(node.id())
                    anchor(node.attr("name"))
                    if (tag == "img" || tag == "svg") meaningful = true
                    if (label.isEmpty() && tag.matches(Regex("h[1-6]"))) {
                        val text = node.text()
                        label = text.substring(0, minOf(text.length, 160))
                    }
                }
                is TextNode -> {
                    val value = node.wholeText
                    var at = 0
                    while (at < value.length) {
                        if (characters >= 180000) boundary()
                        var end = minOf(value.length, at + 45000)
                        if (end < value.length && Character.isHighSurrogate(value[end - 1])) end--
                        val piece = value.substring(at, end)
                        parent().appendChild(TextNode(piece))
                        characters += piece.length
                        if (piece.trim { it <= ' ' }.isNotEmpty()) meaningful = true
                        at = end
                    }
                }
                else -> parent().appendChild(node.clone())
            }
        }

        override fun tail(node: Node, depth: Int) {
            if (node is Element && node !== template.body()) {
                ancestors.removeAt(ancestors.lastIndex)
                copies.removeAt(copies.lastIndex)
            }
        }
    }
}
