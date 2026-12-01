package app.reader404.formats

import java.io.IOException
import java.util.Locale
import java.util.regex.Pattern
import org.commonmark.Extension
import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.footnotes.FootnotesExtension
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.node.*
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser
import org.commonmark.parser.SourceLine
import org.commonmark.parser.beta.*
import org.commonmark.parser.beta.Scanner
import org.commonmark.parser.block.*
import org.commonmark.renderer.NodeRenderer
import org.commonmark.renderer.html.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

/** Literal Markdown source and escaped notation for the packaged renderers. */
internal object MarkdownBook {
    const val SOURCE_LIMIT = 2 * 1024 * 1024
    const val MATH_LIMIT = 32768
    const val BLOCK_LIMIT = 65536

    @JvmStatic
    @Throws(IOException::class)
    fun read(book: EbookBook, source: String) {
        if (source.length > SOURCE_LIMIT) throw IOException("book_limit")
        for (line in source.split('\n')) {
            var nesting = 0
            for (c in line) {
                if (c == '>') nesting++ else if (c != ' ' && c != '\t') break
            }
            if (nesting > 64) throw IOException("book_limit")
        }
        val extensions: List<Extension> =
            listOf(
                TablesExtension.create(),
                StrikethroughExtension.create(),
                TaskListItemsExtension.create(),
                AutolinkExtension.create(),
                FootnotesExtension.create(),
            )
        val parser =
            Parser.builder()
                .extensions(extensions)
                .includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES)
                .customInlineContentParserFactory(MathInlineFactory())
                .customBlockParserFactory(MathBlockFactory())
                .build()
        val root = parser.parse(source)
        var nodes = 0
        var depth = 0
        var cursor: Node? = root
        while (cursor != null) {
            BookContent.check()
            if (++nodes > 100000 || depth > 64) throw IOException("book_limit")
            if (cursor.firstChild != null) {
                cursor = cursor.firstChild
                depth++
            } else {
                while (cursor != null && cursor.next == null) {
                    cursor = cursor.parent
                    depth--
                }
                if (cursor != null) cursor = cursor.next
            }
        }
        val lines = ArrayList<Int>()
        lines.add(0)
        for (i in source.indices) if (source[i] == '\n') lines.add(i + 1)
        val renderer =
            HtmlRenderer.builder()
                .extensions(extensions)
                .attributeProviderFactory {
                    AttributeProvider { node, _, attrs ->
                        val spans = node.sourceSpans
                        if (node.parent === root && spans.isNotEmpty())
                            attrs["data-md-line"] = spans.first().lineIndex.toString()
                        if (node is TableBlock && spans.isNotEmpty()) {
                            val last = spans.last()
                            val begin = lines[spans.first().lineIndex]
                            val end = lines[last.lineIndex] + last.columnIndex + last.length
                            if (end - begin <= BLOCK_LIMIT)
                                attrs["data-md-table-source"] = source.substring(begin, end)
                        }
                    }
                }
                .nodeRendererFactory { MathRenderer(it) }
                .build()
        val rendered = renderer.render(root)
        if (rendered.length > BookContent.HTML_LIMIT) throw IOException("book_limit")
        val dom = Jsoup.parseBodyFragment(rendered)
        val body = StringBuilder()
        var part = 1
        var start = 0
        var label = book.title
        for (child in dom.body().children().toList()) {
            BookContent.check()
            val heading = child.normalName().matches(Regex("h[12]"))
            if (
                body.isNotEmpty() &&
                    (heading || body.length > 180000 && !child.hasAttr("data-footnotes"))
            ) {
                var end = source.length
                try {
                    end = lines[child.attr("data-md-line").toInt()]
                } catch (_: Exception) {}
                end = maxOf(start, minOf(source.length, end))
                book.markdownPage(part++, label, body.toString(), source.substring(start, end))
                body.setLength(0)
                start = end
            }
            if (heading) {
                label = visibleText(child)
                if (part == 1 && body.isEmpty()) book.title = label
            }
            body.append(child.outerHtml())
        }
        book.markdownPage(part, label, body.toString(), source.substring(start))
    }

    @JvmStatic
    fun visibleText(element: Element): String =
        element
            .clone()
            .apply {
                select("[hidden],.md-toolbar").remove()
            }
            .text()

    @JvmStatic
    fun blocks(doc: org.jsoup.nodes.Document) {
        for (quote in doc.select("blockquote")) {
            val paragraph = quote.children().first() ?: continue
            if (paragraph.normalName() != "p" || paragraph.childNodeSize() == 0) continue
            val text = paragraph.childNode(0) as? TextNode ?: continue
            val match =
                Pattern.compile(
                        "^\\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)\\](?:\\s|$)",
                        Pattern.CASE_INSENSITIVE,
                    )
                    .matcher(text.wholeText)
            if (match.find()) {
                val type = match.group(1)!!.lowercase(Locale.ROOT)
                text.text(text.wholeText.substring(match.end()))
                quote.addClass("md-callout").addClass("md-" + type)
                quote
                    .prependElement("strong")
                    .addClass("md-callout-title")
                    .attr("data-md-callout", type)
                    .text(type.uppercase(Locale.ROOT))
            }
        }
        for (table in doc.select("table").toList()) {
            val source = table.attr("data-md-table-source")
            table.removeAttr("data-md-table-source")
            val wrap =
                Element("section")
                    .addClass("md-block")
                    .addClass("md-table")
                    .attr("data-md-kind", "table")
            table.before(wrap)
            wrap.appendElement("div").addClass("md-view").appendChild(table)
            raw(wrap, source.ifEmpty { table.text() })
        }
        for (pre in doc.select("pre").toList()) {
            if (pre.closest(".md-block") != null) continue
            val code = pre.selectFirst("code") ?: continue
            val wrap =
                Element("section")
                    .addClass("md-block")
                    .addClass("md-code")
                    .attr("data-md-kind", "code")
                    .attr(
                        "data-md-language",
                        code.className().replaceFirst(Regex(".*language-([^ ]+).*"), "$1"),
                    )
            pre.before(wrap)
            wrap.appendElement("div").addClass("md-view").appendChild(pre)
            raw(wrap, code.wholeText())
        }
        for ((id, block) in doc.select(".md-block").withIndex()) {
            block.attr("data-md-id", id.toString())
            val bar =
                Element(if (block.normalName() == "span") "span" else "div").addClass("md-toolbar")
            bar.appendElement("button")
                .attr("type", "button")
                .attr("data-md-action", "open")
                .attr("data-md-label", "open")
                .text("Open")
            bar.appendElement("button")
                .attr("type", "button")
                .attr("data-md-action", "copy")
                .attr("data-md-label", "copy")
                .text("Copy")
            if (block.hasClass("md-code"))
                bar.appendElement("button")
                    .attr("type", "button")
                    .attr("data-md-wrap", "true")
                    .attr("data-md-label", "wrap")
                    .text("Wrap")
            block.appendChild(bar)
        }
    }

    private fun raw(block: Element, source: String) {
        block
            .appendElement("textarea")
            .addClass("md-raw")
            .attr("hidden", "")
            .text("\u2060" + source)
    }

    private fun math(
        context: HtmlNodeRendererContext,
        source: String,
        display: Boolean,
        node: Node,
        kind: String,
    ) {
        val out = context.writer
        val inline = node is MathInline
        val tag = if (inline) "span" else "section"
        val attrs =
            linkedMapOf(
                "class" to ("md-block md-" + kind + if (display) "" else " md-inline"),
                "data-md-kind" to kind,
                "data-md-display" to display.toString(),
            )
        out.tag(tag, context.extendAttributes(node, tag, attrs))
        out.tag(if (inline) "span" else "div", mapOf("class" to "md-view"))
        out.tag(if (display && !inline) "pre" else "code")
        out.text(source)
        out.tag(if (display && !inline) "/pre" else "/code")
        out.tag(if (inline) "/span" else "/div")
        out.tag("textarea", mapOf("class" to "md-raw", "hidden" to ""))
        out.text("\u2060" + source)
        out.tag("/textarea")
        out.tag("/" + tag)
    }

    private class MathRenderer(private val context: HtmlNodeRendererContext) : NodeRenderer {
        override fun getNodeTypes(): Set<Class<out Node>> =
            setOf(MathInline::class.java, MathBlock::class.java, FencedCodeBlock::class.java)

        override fun render(node: Node) {
            when (node) {
                is MathInline -> math(context, node.expression, node.display, node, "math")
                is MathBlock ->
                    math(
                        context,
                        (if (node.closed) "" else "$$\n") + node.expression,
                        true,
                        node,
                        if (node.closed) "math" else "code",
                    )
                is FencedCodeBlock -> {
                    val language =
                        node.info
                            .trim { it <= ' ' }
                            .split(Regex("\\s+"), 2)[0]
                            .lowercase(Locale.ROOT)
                    if (language == "math" || language == "mermaid")
                        math(context, node.literal, true, node, language)
                    else {
                        val out = context.writer
                        out.tag("pre", context.extendAttributes(node, "pre", LinkedHashMap()))
                        out.tag(
                            "code",
                            if (language.isEmpty()) emptyMap()
                            else mapOf("class" to "language-" + language),
                        )
                        out.text(node.literal)
                        out.tag("/code")
                        out.tag("/pre")
                        out.line()
                    }
                }
            }
        }
    }

    // Delimiter rules adapted from TUInk CommonmarkMarkdownParser (Apache-2.0), 2026-11-30.
    // No TUInk runtime is required; 404reader owns the document and UI.
    private class MathInline(val expression: String, val display: Boolean) : CustomNode()

    private class MathInlineFactory : InlineContentParserFactory {
        private var work = 0

        override fun getTriggerCharacters(): Set<Char> = setOf('$')

        override fun create(): InlineContentParser = InlineContentParser { state ->
            val scanner = state.scanner()
            scanner.next()
            val display = scanner.peek() == '$'
            if (display) scanner.next()
            val body = scanner.position()
            if (
                !display &&
                    (Character.isWhitespace(scanner.peek()) || scanner.peek() == Scanner.END)
            )
                return@InlineContentParser ParsedInline.none()
            var braces = 0
            var steps = 0
            while (scanner.peek() != Scanner.END) {
                if (++steps > MATH_LIMIT || ++work > SOURCE_LIMIT * 16)
                    return@InlineContentParser ParsedInline.none()
                BookContent.check()
                val c = scanner.peek()
                if (!display && (c == '\n' || c == '`'))
                    return@InlineContentParser ParsedInline.none()
                if (c == '\\') {
                    scanner.next()
                    if (scanner.peek() != Scanner.END) scanner.next()
                    continue
                }
                if (c == '{') braces++ else if (c == '}' && braces > 0) braces--
                if (c == '$' && braces == 0) {
                    val end = scanner.position()
                    val previous = scanner.peekPreviousCodePoint()
                    scanner.next()
                    if (display) {
                        if (scanner.peek() != '$') continue
                        scanner.next()
                    } else if (
                        Character.isWhitespace(previous) ||
                            Character.isDigit(scanner.peekCodePoint())
                    )
                        return@InlineContentParser ParsedInline.none()
                    val expression = scanner.getSource(body, end).content
                    if (expression.isEmpty()) return@InlineContentParser ParsedInline.none()
                    return@InlineContentParser ParsedInline.of(
                        MathInline(expression, display),
                        scanner.position(),
                    )
                }
                scanner.next()
            }
            ParsedInline.none()
        }
    }

    private class MathBlock : CustomBlock() {
        val expression = StringBuilder()
        var closed = false
    }

    private class MathBlockFactory : AbstractBlockParserFactory() {
        override fun tryStart(state: ParserState, matched: MatchedBlockParser): BlockStart? {
            val i = state.nextNonSpaceIndex
            val line = state.line.content.toString()
            if (state.indent >= 4 || line.substring(i).trim { it <= ' ' } != "$$")
                return BlockStart.none()
            return BlockStart.of(MathBlockParser()).atIndex(line.length)
        }
    }

    private class MathBlockParser : AbstractBlockParser() {
        private val block = MathBlock()
        private var opening = true
        private var lines = 0

        override fun getBlock(): Block = block

        override fun tryContinue(state: ParserState): BlockContinue {
            BookContent.check()
            val line = state.line.content.toString()
            if (line.substring(state.nextNonSpaceIndex).trim { it <= ' ' } == "$$") {
                block.closed = true
                return BlockContinue.finished()
            }
            return BlockContinue.atIndex(state.index)
        }

        override fun addLine(line: SourceLine) {
            if (opening) {
                opening = false
                return
            }
            if (lines++ > 0) block.expression.append('\n')
            block.expression.append(line.content)
        }
    }
}
