package app.reader404.formats

import com.rtfparserkit.parser.RtfListenerAdaptor
import com.rtfparserkit.parser.RtfStreamSource
import com.rtfparserkit.parser.standard.StandardRtfParser
import com.rtfparserkit.rtf.Command
import com.rtfparserkit.rtf.CommandType
import java.io.*
import java.util.ArrayDeque
import java.util.regex.Pattern
import org.jsoup.nodes.Element

/** Parser Kit decodes RTF characters; this listener writes bounded reflowable chapters. */
internal class RtfBook(private val book: EbookBook) : RtfListenerAdaptor() {
    private class Field(var instruction: String = "")

    private class Picture(
        var type: String = "",
        val hex: StringBuilder = StringBuilder(),
        var binary: ByteArrayOutputStream? = null,
    )

    private class ListDef(
        var id: Int = -1,
        val formats: MutableList<Int> = ArrayList(),
        val starts: MutableList<Int> = ArrayList(),
    )

    private class ListOverride(var id: Int = -1, var list: Int = -1)

    private data class State(
        var destination: String = "text",
        var captureType: String = "",
        var link: String = "",
        var align: String = "",
        var bold: Boolean = false,
        var italic: Boolean = false,
        var underline: Boolean = false,
        var strike: Boolean = false,
        var hidden: Boolean = false,
        var deleted: Boolean = false,
        var inTable: Boolean = false,
        var vertical: Int = 0,
        var outline: Int = 9,
        var style: Int = -1,
        var list: Int = -1,
        var level: Int = 0,
        var capture: StringBuilder? = null,
        var field: Field? = null,
        var picture: Picture? = null,
        var definition: ListDef? = null,
        var listOverride: ListOverride? = null,
    )

    private val stack = ArrayDeque<State>()
    private val outlineStyles = HashMap<Int, Int>()
    private val listOverrides = HashMap<Int, Int>()
    private val definitions = HashMap<Int, ListDef>()
    private val notes = LinkedHashMap<String, Element>()
    private val pending = StringBuilder()
    private var state = State()
    private var chapterWriter: WordBuilder? = null
    private var paragraph: Element? = null
    private var table: Element? = null
    private var row: Element? = null
    private var cell: Element? = null
    private var paragraphHeading = 0
    private var paragraphList = -1
    private var paragraphLevel = 0
    private var paragraphAlign = ""
    private var events = 0
    private var textCharacters = 0
    private var unique = 0
    private var imageNumber = 0
    private var cells = 0
    private var tableRows = 0

    @Throws(IOException::class)
    fun read(file: File) {
        if (file.length() > OfficeDocument.INPUT_LIMIT) throw IOException("document_limit")
        val bytes = TextCodec.read(FileInputStream(file), OfficeDocument.INPUT_LIMIT)
        validate(bytes)
        book.encoding = "UTF-8"
        try {
            StandardRtfParser().parse(RtfStreamSource(ByteArrayInputStream(bytes)), this)
            flushText()
            finishParagraph()
            finishTable()
            writer().finish()
            OfficeDocument.notes(book, notes)
        } catch (failure: UncheckedIOException) {
            throw failure.cause!!
        } catch (invalid: IllegalArgumentException) {
            throw IOException("document_invalid", invalid)
        } catch (invalid: NoSuchElementException) {
            throw IOException("document_invalid", invalid)
        }
    }

    private inline fun perform(action: () -> Unit) {
        try {
            if (++events > 4_000_000) throw IOException("document_limit")
            BookContent.check()
            action()
        } catch (failure: IOException) {
            throw UncheckedIOException(failure)
        }
    }

    private fun writer(): WordBuilder =
        chapterWriter ?: WordBuilder(book).also { chapterWriter = it }

    override fun processGroupStart() = perform {
        flushText()
        stack.push(state)
        state = state.copy()
    }

    override fun processGroupEnd() = perform {
        flushText()
        if (stack.isEmpty()) throw IOException("document_invalid")
        val parent = stack.pop()
        state.capture
            ?.takeIf { it !== parent.capture }
            ?.let { capture(state.captureType, it.toString()) }
        state.picture?.takeIf { it !== parent.picture }?.let(::picture)
        if (state.destination == "stylesheet" && state.style >= 0 && state.style != parent.style)
            outlineStyles[state.style] = state.outline
        state.definition
            ?.takeIf { it !== parent.definition && it.id >= 0 }
            ?.let { definitions[it.id] = it }
        state.listOverride
            ?.takeIf { it !== parent.listOverride && it.id >= 0 }
            ?.let { listOverrides[it.id] = it.list }
        state = parent
    }

    override fun processString(text: String) = perform {
        textCharacters += text.length
        if (textCharacters > 16 * 1024 * 1024) throw IOException("document_limit")
        val capture = state.capture
        val picture = state.picture
        when {
            capture != null -> {
                capture.append(text)
                if (capture.length > 1_000_000) throw IOException("document_limit")
            }
            picture != null -> {
                picture.hex.append(text)
                if (picture.hex.length > OfficeDocument.IMAGE_LIMIT * 2L + 100_000)
                    throw IOException("document_limit")
            }
            state.destination == "text" && !state.hidden && !state.deleted -> {
                pending.append(text)
                if (pending.length > 4096 && !Character.isHighSurrogate(pending.last())) flushText()
            }
        }
    }

    override fun processBinaryBytes(data: ByteArray) = perform {
        val picture = state.picture ?: return@perform
        val output = picture.binary ?: ByteArrayOutputStream().also { picture.binary = it }
        if (output.size() + data.size > OfficeDocument.IMAGE_LIMIT)
            throw IOException("document_limit")
        output.write(data)
    }

    override fun processCommand(
        command: Command,
        value: Int,
        hasParameter: Boolean,
        optional: Boolean,
    ) = perform { command(command, value, hasParameter, optional) }

    private fun command(command: Command, n: Int, parameter: Boolean, optional: Boolean) {
        val name = command.commandName
        flushText()
        if (name == "*") {
            state.destination = "skip"
            return
        }
        if (state.destination == "skip") return
        if (command.commandType == CommandType.Destination || optional) {
            when (name) {
                "rtf",
                "shppict" -> {}
                "info" -> state.destination = "info"
                "title",
                "author" ->
                    if (state.destination == "info") captureStart(name)
                    else state.destination = "skip"
                "stylesheet" -> state.destination = "stylesheet"
                "listtable" -> state.destination = "listtable"
                "listoverridetable" -> state.destination = "overrides"
                "list" -> if (state.destination == "listtable") state.definition = ListDef()
                "listlevel" ->
                    state.definition
                        ?.takeIf { it.formats.size < 9 }
                        ?.let {
                            it.formats.add(0)
                            it.starts.add(1)
                        }
                "listoverride" ->
                    if (state.destination == "overrides") state.listOverride = ListOverride()
                "field" -> if (state.destination == "text") state.field = Field()
                "fldinst" ->
                    if (state.field != null) captureStart("instruction")
                    else state.destination = "skip"
                "fldrslt" -> state.field?.let { state.link = hyperlink(it.instruction) }
                "pict" ->
                    if (state.destination == "text") {
                        state.picture = Picture()
                        state.destination = "picture"
                    }
                "bkmkstart" -> if (state.destination == "text") captureStart("bookmark")
                "footnote" ->
                    if (state.destination == "text") {
                        val id = "n" + ++unique
                        ensureParagraph()
                            .appendElement("a")
                            .attr("href", "/office-notes.html#" + id)
                            .appendElement("sup")
                            .text(unique.toString())
                        captureStart("note:" + id)
                    }
                else -> state.destination = "skip"
            }
            return
        }
        if (state.destination == "stylesheet") {
            if (name == "s") state.style = n else if (name == "outlinelevel") state.outline = n
            return
        }
        if (state.destination == "listtable" || state.destination == "overrides") {
            when (name) {
                "listid" -> {
                    state.definition?.id = n
                    state.listOverride?.list = n
                }
                "ls" -> state.listOverride?.id = n
                else ->
                    state.definition
                        ?.takeIf { it.formats.isNotEmpty() }
                        ?.let {
                            val last = it.formats.lastIndex
                            if (name == "levelnfc") it.formats[last] = n
                            else if (name == "levelstartat") it.starts[last] = n.coerceAtLeast(1)
                        }
            }
            return
        }
        state.picture?.let {
            if (name == "pngblip") it.type = "png" else if (name == "jpegblip") it.type = "jpg"
            return
        }
        state.capture?.let {
            if (name == "par" || name == "line") it.append('\n')
            else if (name == "tab") it.append('\t')
            return
        }
        if (state.destination != "text") return
        val on = !parameter || n != 0
        when (name) {
            "nonshppict" -> state.destination = "skip"
            "b" -> state.bold = on
            "i" -> state.italic = on
            "ul",
            "ulw",
            "uld",
            "uldb" -> state.underline = on
            "ulnone" -> state.underline = false
            "strike",
            "striked" -> state.strike = on
            "v" -> state.hidden = on
            "deleted" -> state.deleted = on
            "super" -> state.vertical = 1
            "sub" -> state.vertical = -1
            "nosupersub" -> state.vertical = 0
            "plain" -> {
                state.bold = false
                state.italic = false
                state.underline = false
                state.strike = false
                state.hidden = false
                state.deleted = false
                state.vertical = 0
            }
            "pard" -> {
                state.outline = 9
                state.list = -1
                state.level = 0
                state.inTable = false
                state.align = ""
            }
            "s" -> state.outline = outlineStyles[n] ?: 9
            "outlinelevel" -> state.outline = n
            "ql" -> state.align = "left"
            "qr" -> state.align = "right"
            "qc" -> state.align = "center"
            "qj" -> state.align = "justify"
            "ls" -> state.list = n
            "ilvl" -> state.level = n.coerceIn(0, 8)
            "par",
            "sect",
            "page" -> finishParagraph()
            "line" -> ensureParagraph().appendElement("br")
            "tab" -> pending.append("\u00a0\u00a0\u00a0\u00a0")
            "intbl" -> state.inTable = on
            "trowd" -> {
                finishParagraph()
                if (row != null) finishRow()
                if (table == null) {
                    writer().before(0)
                    table = Element("table")
                    tableRows = 0
                }
                row = Element("tr")
                state.inTable = true
            }
            "cell",
            "nestcell" -> finishCell()
            "row",
            "nestrow" -> finishRow()
        }
    }

    private fun captureStart(type: String) {
        state.captureType = type
        state.capture = StringBuilder()
        state.destination = "capture"
    }

    private fun capture(type: String, text: String) {
        when (type) {
            "title" -> if (text.isNotBlank()) book.title = text.trim()
            "author" -> book.author = text.trim()
            "instruction" -> state.field?.instruction = text
            "bookmark" -> {
                val name = text.trim()
                if (name.isNotEmpty()) {
                    val id = "rtf-anchor-" + ++unique
                    ensureParagraph().appendElement("span").id(id)
                    writer().bookmark(name, id)
                }
            }
            else -> if (type.startsWith("note:")) notes[type.substring(5)] = Element("p").text(text)
        }
    }

    private fun flushText() {
        if (pending.isEmpty()) return
        var target = ensureParagraph()
        if (state.link.isNotEmpty()) target = target.appendElement("a").attr("href", state.link)
        val css =
            (if (state.bold) "font-weight:bold;" else "") +
                (if (state.italic) "font-style:italic;" else "") +
                (if (state.underline || state.strike)
                    "text-decoration:" +
                        (if (state.underline) "underline " else "") +
                        (if (state.strike) "line-through" else "") +
                        ";"
                else "")
        if (css.isNotEmpty()) target = target.appendElement("span").attr("style", css)
        if (state.vertical != 0)
            target = target.appendElement(if (state.vertical > 0) "sup" else "sub")
        target.appendText(WordBuilder.clean(pending.toString()))
        pending.setLength(0)
    }

    private fun ensureParagraph(): Element {
        paragraph?.let {
            return it
        }
        val tabular = state.inTable || row != null
        if (!tabular) finishTable()
        paragraphHeading = if (state.outline in 0..5 && !tabular) state.outline + 1 else 0
        paragraphList = state.list
        paragraphLevel = state.level
        paragraphAlign = state.align
        if (!tabular) writer().before(paragraphHeading)
        return Element(if (paragraphHeading > 0) "h" + paragraphHeading else "p").also {
            if (paragraphAlign.isNotEmpty()) it.attr("style", "text-align:" + paragraphAlign)
            paragraph = it
        }
    }

    private fun finishParagraph() {
        flushText()
        val paragraph = paragraph ?: return
        if (state.inTable || row != null) ensureCell().appendChild(paragraph)
        else {
            val list =
                if (paragraphList < 0) null
                else {
                    val definition = definitions[listOverrides[paragraphList] ?: paragraphList]
                    val format = definition?.formats?.getOrNull(paragraphLevel) ?: 0
                    val start = definition?.starts?.getOrNull(paragraphLevel) ?: 1
                    WordBuilder.ListSpec(
                        "rtf-list-" + paragraphList,
                        paragraphLevel,
                        format != 23,
                        start,
                        when (format) {
                            1 -> "I"
                            2 -> "i"
                            3 -> "A"
                            4 -> "a"
                            else -> "1"
                        },
                    )
                }
            writer().add(paragraph, paragraphHeading, list)
        }
        this.paragraph = null
    }

    private fun ensureCell(): Element {
        if (table == null) {
            writer().before(0)
            table = Element("table")
            tableRows = 0
        }
        if (row == null) row = Element("tr")
        return cell
            ?: run {
                if (++cells > 10000) throw IOException("document_limit")
                Element("td").also { cell = it }
            }
    }

    private fun finishCell() {
        finishParagraph()
        val finished = ensureCell()
        row!!.appendChild(finished)
        cell = null
    }

    private fun finishRow() {
        finishParagraph()
        val finished = row ?: return
        cell?.let {
            finished.appendChild(it)
            cell = null
        }
        if (++tableRows > 512) throw IOException("document_limit")
        table!!.appendChild(finished)
        row = null
        state.inTable = false
    }

    private fun finishTable() {
        val finished = table ?: return
        if (row != null) finishRow()
        table = null
        writer().before(0)
        writer().add(finished, 0, null)
    }

    private fun picture(picture: Picture) {
        val bytes =
            picture.binary?.toByteArray()
                ?: run {
                    val output = ByteArrayOutputStream()
                    var high = -1
                    for (c in picture.hex) {
                        if (Character.isWhitespace(c)) continue
                        val n = Character.digit(c, 16)
                        if (n < 0) {
                            output.reset()
                            break
                        }
                        if (high < 0) high = n
                        else {
                            output.write(high * 16 + n)
                            high = -1
                        }
                    }
                    output.toByteArray()
                }
        ensureParagraph()
            .appendChild(OfficeDocument.image(book, bytes, picture.type, ++imageNumber, ""))
    }

    companion object {
        /** Validate group depth and binary lengths before upstream allocation/recursion. */
        @JvmStatic
        @Throws(IOException::class)
        fun validate(data: ByteArray) {
            val header = String(data, 0, minOf(64, data.size), Charsets.US_ASCII).trim()
            if (!header.startsWith("{\\rtf1") || header.length > 6 && Character.isDigit(header[6]))
                throw IOException("document_invalid")
            var depth = 0
            var commands = 0
            var steps = 0
            var ended = false
            var i = 0
            fun letter(at: Int): Boolean =
                data[at].toInt() in 'a'.code..'z'.code || data[at].toInt() in 'A'.code..'Z'.code
            while (i < data.size) {
                if (++steps and 4095 == 0) BookContent.check()
                var c = data[i++].toInt() and 255
                if (ended) {
                    if (c > 32) throw IOException("document_invalid")
                    continue
                }
                when (c) {
                    '{'.code -> if (++depth > 64) throw IOException("document_limit")
                    '}'.code -> {
                        if (--depth < 0) throw IOException("document_invalid")
                        if (depth == 0) ended = true
                    }
                    '\\'.code -> {
                        if (++commands > 2_000_000 || i >= data.size)
                            throw IOException("document_limit")
                        val start = i
                        c = data[i++].toInt() and 255
                        if (c == '\''.code) {
                            if (
                                i + 2 > data.size ||
                                    Character.digit(data[i].toInt().toChar(), 16) < 0 ||
                                    Character.digit(data[i + 1].toInt().toChar(), 16) < 0
                            )
                                throw IOException("document_invalid")
                            i += 2
                        } else if (c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code) {
                            while (i < data.size && letter(i)) i++
                            if (i - start > 64) throw IOException("document_limit")
                            val command = String(data, start, i - start, Charsets.US_ASCII)
                            val negative = i < data.size && data[i].toInt() == '-'.code
                            if (negative) i++
                            var n = 0L
                            var parameter = false
                            while (i < data.size && data[i].toInt() in '0'.code..'9'.code) {
                                parameter = true
                                n = n * 10 + data[i++].toInt() - '0'.code
                                if (n > Int.MAX_VALUE) throw IOException("document_limit")
                            }
                            if (i < data.size && data[i].toInt() == ' '.code) i++
                            if (command == "bin") {
                                if (
                                    !parameter ||
                                        negative ||
                                        n > OfficeDocument.IMAGE_LIMIT ||
                                        n > data.size - i
                                )
                                    throw IOException("document_limit")
                                i += n.toInt()
                            }
                            if (command == "uc" && (negative || n > 16))
                                throw IOException("document_limit")
                        }
                    }
                }
            }
            if (depth != 0 || !ended) throw IOException("document_invalid")
        }

        @JvmStatic
        fun hyperlink(instruction: String): String {
            val matcher =
                Pattern.compile("(?is)^\\s*HYPERLINK\\s+(?:\\\\l\\s+)?(?:\"([^\"]*)\"|(\\S+))")
                    .matcher(instruction)
            if (!matcher.find()) return ""
            var target = matcher.group(1) ?: matcher.group(2) ?: return ""
            if (instruction.matches(Regex("(?is)^\\s*HYPERLINK\\s+\\\\l.*"))) target = "#" + target
            return WordBuilder.safeLink(target)
        }
    }
}
