package app.reader404.formats

import app.reader404.reader.DocumentKind
import app.reader404.reader.DocumentLoader

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.Base64
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

/** ODT packages and FODT XML become bounded reflowable book chapters. */
internal class OdtBook(private val book: EbookBook) {
    private data class Style(val parent: String, val paragraph: Element?, val text: Element?)

    private val styles = HashMap<String, Style>()
    private val listStyles = HashMap<String, Element>()
    private val notes = LinkedHashMap<String, Element>()
    private val images = HashMap<String, String>()
    private lateinit var writer: WordBuilder
    private var visited = 0
    private var unique = 0
    private var listNumber = 0
    private var imageNumber = 0

    @Throws(IOException::class)
    fun read(file: File) {
        if (file.length() > OfficeDocument.INPUT_LIMIT) throw IOException("document_limit")
        book.encoding = "UTF-8"
        val doc =
            FileInputStream(file).use { input ->
                val head = DocumentLoader.readHead(input, 2)
                if (
                    head.size == 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
                ) {
                    book.openZip(file)
                    if (
                        book.entry("/mimetype") == null ||
                            book.read("/mimetype", 256).toString(Charsets.US_ASCII).trim {
                                it <= ' '
                            } != "application/vnd.oasis.opendocument.text"
                    )
                        throw IOException("document_invalid")
                    if (book.entry("/META-INF/manifest.xml") != null) {
                        val manifest = xml("/META-INF/manifest.xml")
                        if (first(manifest, "encryption-data") != null)
                            throw IOException("document_password")
                        for (entry in EbookBook.all(manifest, "file-entry")) {
                            val path = attr(entry, "full-path")
                            if (path.isNotEmpty() && path != "/")
                                book.mediaTypes[BookContent.key(book.resolve(path, "/"))] =
                                    attr(entry, "media-type")
                        }
                    }
                    if (book.entry("/content.xml") == null) throw IOException("document_invalid")
                    if (book.entry("/styles.xml") != null) readStyles(xml("/styles.xml"))
                    if (book.entry("/meta.xml") != null) metadata(xml("/meta.xml"))
                    xml("/content.xml")
                } else
                    OfficeDocument.xml(
                        TextCodec.read(FileInputStream(file), OfficeDocument.INPUT_LIMIT)
                    )
            }
        val root = doc.children().first()
        val type = root?.let(::local) ?: ""
        if (type != "document" && type != "document-content") throw IOException("document_invalid")
        val mime = attr(root, "mimetype")
        if (mime.isNotEmpty() && mime != "application/vnd.oasis.opendocument.text")
            throw IOException("document_unsupported")
        val text = child(child(root, "body"), "text") ?: throw IOException("document_unsupported")
        readStyles(doc)
        metadata(doc)
        writer = WordBuilder(book)
        for (element in text.children()) block(element, null, 0)
        writer.finish()
        OfficeDocument.notes(book, notes)
    }

    private fun xml(path: String): Document =
        OfficeDocument.xml(book.read(path, BookContent.MEMBER_LIMIT))

    private fun check(depth: Int) {
        BookContent.check()
        if (depth > 48 || ++visited > 500_000) throw IOException("document_limit")
    }

    private fun metadata(doc: Element) {
        val meta = first(doc, "meta") ?: return
        val title = child(meta, "title")
        val creator = child(meta, "initial-creator") ?: child(meta, "creator")
        if (title != null && title.text().isNotBlank()) book.title = title.text()
        if (creator != null) book.author = creator.text()
    }

    private fun readStyles(doc: Element) {
        for (element in doc.allElements) {
            when (local(element)) {
                "style" -> {
                    if (styles.size >= 10000) throw IOException("document_limit")
                    styles[attr(element, "family") + ":" + attr(element, "name")] =
                        Style(
                            attr(element, "parent-style-name"),
                            child(element, "paragraph-properties"),
                            child(element, "text-properties"),
                        )
                }
                "list-style" -> listStyles[attr(element, "name")] = element
            }
        }
    }

    private fun style(element: Element, family: String): String {
        val chain = ArrayList<Style>()
        val seen = HashSet<String>()
        var name = attr(element, "style-name")
        for (i in 0 until 32) {
            if (name.isEmpty() || !seen.add(name)) break
            val style = styles[family + ":" + name] ?: break
            chain.add(style)
            name = style.parent
        }
        chain.reverse()
        val properties = LinkedHashMap<String, String>()
        for (style in chain) {
            style.text?.let {
                css(properties, "font-weight", attr(it, "font-weight"), "bold|normal|[1-9]00")
                css(properties, "font-style", attr(it, "font-style"), "italic|normal|oblique")
                val underline = attr(it, "text-underline-style")
                val strike = attr(it, "text-line-through-style")
                if (underline.isNotEmpty() || strike.isNotEmpty())
                    properties["text-decoration"] =
                        (if (underline.isEmpty() || underline == "none") "" else "underline ") +
                            (if (strike.isEmpty() || strike == "none") "" else "line-through")
                val position = attr(it, "text-position")
                if (position.startsWith("super")) properties["vertical-align"] = "super"
                else if (position.startsWith("sub")) properties["vertical-align"] = "sub"
            }
            style.paragraph?.let {
                css(
                    properties,
                    "text-align",
                    attr(it, "text-align"),
                    "left|right|center|justify|start|end",
                )
            }
        }
        return buildString {
            for ((key, value) in properties) if (value.isNotBlank())
                append(key).append(':').append(value.trim { it <= ' ' }).append(';')
        }
    }

    private fun block(element: Element, container: Element?, depth: Int) {
        check(depth)
        when (val name = local(element)) {
            "p",
            "h" -> {
                val heading =
                    if (name == "h")
                        OfficeDocument.number(attr(element, "outline-level"), 1, 6).coerceAtLeast(1)
                    else 0
                if (container == null) writer.before(heading)
                val paragraph = Element(if (heading > 0) "h" + heading else "p")
                val css = style(element, "paragraph")
                if (css.isNotEmpty()) paragraph.attr("style", css)
                inline(element, paragraph, depth + 1)
                if (paragraph.childNodeSize() == 0) paragraph.text("\u00a0")
                if (container == null) writer.add(paragraph, heading, null)
                else container.appendChild(paragraph)
            }
            "table" -> {
                if (container == null) writer.before(0)
                val table = table(element, depth + 1)
                if (container == null) writer.add(table, 0, null) else container.appendChild(table)
            }
            "list" -> {
                if (container == null) writer.before(0)
                list(
                    element,
                    container,
                    0,
                    attr(element, "style-name"),
                    "odt-list-" + ++listNumber,
                    depth + 1,
                )
            }
            "frame" -> {
                if (container == null) writer.before(0)
                val paragraph = Element("div")
                frame(element, paragraph, depth + 1)
                if (container == null) writer.add(paragraph, 0, null)
                else container.appendChild(paragraph)
            }
            "section",
            "list-item",
            "list-header",
            "text-box",
            "table-header-rows",
            "table-rows" -> element.children().forEach { block(it, container, depth + 1) }
        }
    }

    private fun list(
        element: Element,
        container: Element?,
        level: Int,
        inherited: String,
        id: String,
        depth: Int,
    ) {
        check(depth)
        val name = attr(element, "style-name").ifEmpty { inherited }
        val rule =
            listStyles[name]?.children()?.firstOrNull {
                OfficeDocument.number(attr(it, "level"), 1, 32) == level + 1
            }
        val ordered = rule != null && local(rule) == "list-level-style-number"
        val format =
            (rule?.let { attr(it, "num-format") } ?: "1").takeIf {
                it in setOf("1", "a", "A", "i", "I")
            } ?: "1"
        var start =
            rule?.let {
                OfficeDocument.number(attr(it, "start-value"), 1, 1_000_000).coerceAtLeast(1)
            } ?: 1
        val counter = "odt:" + name + ":" + level
        if (attr(element, "continue-numbering") == "true") start = writer.counters[counter] ?: start
        val out = container?.appendElement(if (ordered) "ol" else "ul")
        if (out != null && ordered) out.attr("start", start.toString()).attr("type", format)
        var count = start
        for (item in element.children()) {
            if (local(item) == "list-header") {
                item.children().forEach { block(it, container, depth + 1) }
                continue
            }
            if (local(item) != "list-item") continue
            count =
                OfficeDocument.number(attr(item, "start-value"), count, 1_000_000).coerceAtLeast(1)
            val li = out?.appendElement("li") ?: Element("div")
            if (out != null && ordered && attr(item, "start-value").isNotEmpty())
                li.attr("value", count.toString())
            for (child in item.children()) {
                if (local(child) == "list") list(child, li, level + 1, name, id, depth + 1)
                else block(child, li, depth + 1)
            }
            if (container == null) {
                writer.before(0)
                writer.add(li, 0, WordBuilder.ListSpec(id, level, ordered, count, format))
            }
            count++
        }
        writer.counters[counter] = count
    }

    private fun table(element: Element, depth: Int): Element {
        check(depth)
        return Element("table").also { rows(element, it, false, depth + 1, intArrayOf(0, 0)) }
    }

    private fun rows(
        element: Element,
        table: Element,
        header: Boolean,
        depth: Int,
        budget: IntArray,
    ) {
        check(depth)
        for (child in element.children()) {
            val name = local(child)
            if (name == "table-row") {
                repeat(repeats(child, "number-rows-repeated")) {
                    check(depth)
                    if (++budget[1] > 10000) throw IOException("document_limit")
                    val row = table.appendElement("tr")
                    for (cell in child.children()) {
                        if (local(cell) != "table-cell") continue
                        repeat(repeats(cell, "number-columns-repeated")) {
                            check(depth)
                            if (++budget[0] > 10000) throw IOException("document_limit")
                            val td = row.appendElement(if (header) "th" else "td")
                            for (span in listOf("columns", "rows")) {
                                val value = attr(cell, "number-" + span + "-spanned")
                                if (value.isNotEmpty())
                                    td.attr(
                                        if (span == "columns") "colspan" else "rowspan",
                                        OfficeDocument.number(value, 1, 1024)
                                            .coerceAtLeast(1)
                                            .toString(),
                                    )
                            }
                            cell.children().forEach { block(it, td, depth + 1) }
                            if (td.children().isEmpty() && attr(cell, "string-value").isNotEmpty())
                                td.text(attr(cell, "string-value"))
                        }
                    }
                }
            } else if (name in setOf("table-header-rows", "table-rows", "table-row-group"))
                rows(child, table, header || name == "table-header-rows", depth + 1, budget)
        }
    }

    private fun repeats(element: Element, key: String): Int {
        val value = attr(element, key)
        if (value.isEmpty()) return 1
        try {
            val n = value.toInt()
            if (n !in 1..512) throw IOException("document_limit")
            return n
        } catch (invalid: NumberFormatException) {
            throw IOException("document_limit", invalid)
        }
    }

    private fun inline(source: Element, target: Element, depth: Int) {
        check(depth)
        for (node in source.childNodes()) {
            if (node is TextNode) {
                target.appendText(node.wholeText)
                continue
            }
            if (node !is Element) continue
            when (local(node)) {
                "s" ->
                    target.appendText(
                        " ".repeat(OfficeDocument.number(attr(node, "c"), 1, 4096).coerceAtLeast(1))
                    )
                "tab" -> target.appendText("\u00a0\u00a0\u00a0\u00a0")
                "line-break" -> target.appendElement("br")
                "span" -> {
                    val span = target.appendElement("span")
                    val css = style(node, "text")
                    if (css.isNotEmpty()) span.attr("style", css)
                    inline(node, span, depth + 1)
                }
                "a" -> {
                    val link = WordBuilder.safeLink(attr(node, "href"))
                    inline(
                        node,
                        if (link.isEmpty()) target
                        else target.appendElement("a").attr("href", link),
                        depth + 1,
                    )
                }
                "bookmark",
                "bookmark-start",
                "reference-mark",
                "reference-mark-start" -> {
                    val id = "odt-anchor-" + ++unique
                    target.appendElement("span").id(id)
                    writer.bookmark(attr(node, "name"), id)
                }
                "note" -> note(node, target, depth + 1)
                "frame" -> frame(node, target, depth + 1)
                "soft-page-break",
                "bookmark-end",
                "reference-mark-end",
                "annotation",
                "annotation-end",
                "change",
                "change-start",
                "change-end",
                "tracked-changes" -> {}
                else -> inline(node, target, depth + 1)
            }
        }
    }

    private fun note(element: Element, target: Element, depth: Int) {
        val id = "n" + ++unique
        val citation = child(element, "note-citation")
        val body = child(element, "note-body")
        target
            .appendElement("a")
            .attr("href", "/office-notes.html#" + id)
            .appendElement("sup")
            .text(citation?.text() ?: "*")
        val note = Element("div")
        body?.children()?.forEach { block(it, note, depth + 1) }
        notes[id] = note
    }

    private fun frame(element: Element, target: Element, depth: Int) {
        check(depth)
        val image = child(element, "image")
        val alt = child(element, "title")?.text() ?: attr(element, "name")
        if (image != null) {
            val binary = child(image, "binary-data")
            val href = attr(image, "href")
            var bytes: ByteArray? = null
            var ext = ""
            var reused: Element? = null
            if (binary != null) {
                val data = binary.wholeText().replace(Regex("\\s"), "")
                if (data.length > OfficeDocument.IMAGE_LIMIT * 4L / 3 + 4)
                    throw IOException("document_limit")
                bytes =
                    try {
                        Base64.getDecoder().decode(data)
                    } catch (invalid: IllegalArgumentException) {
                        throw IOException("document_invalid", invalid)
                    }
                val mime = attr(image, "mime-type")
                ext =
                    when {
                        mime.endsWith("jpeg") -> "jpg"
                        mime.endsWith("svg+xml") -> "svg"
                        else -> mime.substringAfterLast('/')
                    }
                if (ext.isEmpty())
                    ext =
                        when {
                            bytes.size >= 4 &&
                                bytes[0] == 0x89.toByte() &&
                                bytes[1] == 'P'.code.toByte() -> "png"
                            bytes.size >= 2 &&
                                bytes[0] == 0xff.toByte() &&
                                bytes[1] == 0xd8.toByte() -> "jpg"
                            else -> ""
                        }
            } else if (href.isNotEmpty()) {
                try {
                    if (URI(href).scheme == null && !href.startsWith("//")) {
                        val path = book.resolve(href, "/content.xml")
                        val existing = images[path]
                        if (existing != null)
                            reused =
                                Element("img")
                                    .attr("src", existing)
                                    .attr("alt", alt)
                                    .attr("loading", "lazy")
                                    .attr("decoding", "async")
                        else if (book.entry(path) != null) {
                            bytes = book.read(path, OfficeDocument.IMAGE_LIMIT)
                            ext = DocumentKind.extension(path)
                            reused = OfficeDocument.image(book, bytes, ext, ++imageNumber, alt)
                            if (reused.normalName() == "img") images[path] = reused.attr("src")
                        }
                    }
                } catch (_: URISyntaxException) {}
            }
            when {
                reused != null -> target.appendChild(reused)
                bytes == null ->
                    target
                        .appendElement("span")
                        .addClass("word-missing-image")
                        .text("[" + alt.ifBlank { WordDocx.label("Рисунок", "Drawing") } + "]")
                else ->
                    target.appendChild(OfficeDocument.image(book, bytes, ext, ++imageNumber, alt))
            }
        }
        child(element, "text-box")?.children()?.forEach { block(it, target, depth + 1) }
    }

    companion object {
        private fun local(element: Element): String = EbookBook.local(element)

        private fun attr(element: Element?, name: String): String =
            if (element == null) "" else WordDocx.attr(element, name)

        private fun child(element: Element?, name: String): Element? = WordDocx.child(element, name)

        private fun first(element: Element?, name: String): Element? = WordDocx.first(element, name)

        private fun css(
            properties: MutableMap<String, String>,
            key: String,
            value: String,
            allowed: String,
        ) {
            if (value.matches(Regex(allowed))) properties[key] = value
        }
    }
}
