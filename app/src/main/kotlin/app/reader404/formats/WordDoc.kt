package app.reader404.formats

import app.reader404.reader.DocumentLoader

import java.io.*
import java.util.*
import java.util.regex.Matcher
import java.util.regex.Pattern
import org.apache.poi.EncryptedDocumentException
import org.apache.poi.hwpf.*
import org.apache.poi.hwpf.usermodel.*
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import org.jsoup.nodes.Element

internal class WordDoc(val book: EbookBook) {
    val pictures: MutableSet<Int> = HashSet<Int>()
    val fields: Deque<WordDoc.Field> = ArrayDeque<WordDoc.Field>()
    lateinit var document: HWPFDocument
    lateinit var writer: WordBuilder
    var units: Int = 0
    var imageNumber: Int = 0

    class Field {
        val instruction: StringBuilder = StringBuilder()
        var result: Boolean = false
        var link: String = ""
    }

    @Throws(IOException::class)
    fun read(file: File) {
        if (file.length() > INPUT_LIMIT) throw IOException("word_limit")
        if (!compound(file)) {
            FileInputStream(file).use { `in` ->
                val header: ByteArray = DocumentLoader.readHead(`in`, 4)
                if (
                    header.size >= 2 &&
                        header[0] == 'P'.code.toByte() &&
                        header[1] == 'K'.code.toByte()
                ) {
                    WordDocx(book).read(file)
                    return
                }
            }
            throw IOException("word_invalid")
        }
        book.encoding = "UTF-8"
        HWPFDocumentCore.setMaxRecordLength(32 * 1024 * 1024)
        try {
            POIFSFileSystem(file, true).use { fs ->
                if (
                    fs.getRoot().hasEntry("EncryptedPackage") ||
                        fs.getRoot().hasEntry("EncryptionInfo")
                )
                    throw IOException("word_password")
                HWPFDocument(fs).use { doc ->
                    document = doc
                    if (doc.getText().length > 16 * 1024 * 1024) throw IOException("word_limit")
                    if (doc.getSummaryInformation() != null) {
                        val title: String? = doc.getSummaryInformation().getTitle()
                        val author: String? = doc.getSummaryInformation().getAuthor()
                        if (title != null && !title.isBlank()) book.title = title
                        if (author != null) book.author = author
                    }
                    writer = WordBuilder(book)
                    range(doc.getRange(), null, -1, 0)
                    // Floating raster pictures have no inline character; retain them in a final
                    // section.
                    var caption: Boolean = false
                    for (picture in doc.getPicturesTable().getAllPictures()) {
                        if (pictures.contains(picture.getStartOffset())) continue
                        val image: Element? = picture(picture)
                        if (image == null) continue
                        if (!caption) {
                            writer.before(1)
                            writer.add(
                                Element("h1").text(WordDocx.label("Изображения", "Images")),
                                1,
                                null,
                            )
                            caption = true
                        }
                        writer.add(Element("p").appendChild(image), 0, null)
                    }
                    writer.finish()
                    writeNotes()
                }
            }
        } catch (encrypted: EncryptedDocumentException) {
            throw IOException("word_password", encrypted)
        } catch (old: OldWordFileFormatException) {
            readOld(file)
        } catch (invalid: IllegalArgumentException) {
            throw IOException("word_invalid", invalid)
        } catch (invalid: IndexOutOfBoundsException) {
            throw IOException("word_invalid", invalid)
        }
    }

    @Throws(IOException::class)
    fun readOld(file: File) {
        // Word 6/95 exposes text through HWPFOldDocument, without reliable modern layout
        // properties.
        try {
            POIFSFileSystem(file, true).use { fs ->
                HWPFOldDocument(fs).use { old ->
                    val text: String = old.getDocumentText()
                    if (text.length > 16 * 1024 * 1024) throw IOException("word_limit")
                    writer = WordBuilder(book)
                    for (paragraph in
                        text.split("\\r".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()) {
                        writer.before(0)
                        writer.add(
                            Element("p").text(WordBuilder.clean(Range.stripFields(paragraph))),
                            0,
                            null,
                        )
                    }
                    writer.finish()
                }
            }
        } catch (encrypted: EncryptedDocumentException) {
            throw IOException("word_password", encrypted)
        }
    }

    @Throws(IOException::class)
    fun range(range: Range, container: Element?, tableLevel: Int, depth: Int) {
        check(depth)
        val count: Int = range.numParagraphs()
        if (count > 100000) throw IOException("word_limit")
        val lists: WordBuilder.Lists? =
            if (container == null) null else WordBuilder.Lists(container, writer.counters)
        var i: Int = 0
        while (i < count) {
            check(depth)
            val p: Paragraph = range.getParagraph(i)
            if (p.isInTable() && p.getTableLevel() > tableLevel) {
                val table: Table = range.getTable(p)
                if (container == null) writer.before(0)
                val html: Element = table(table, depth + 1)
                if (container == null) writer.add(html, 0, null) else lists!!.add(html, null)
                val end: Int = table.getEndOffset()
                while (i + 1 < count && range.getParagraph(i + 1).getStartOffset() < end) i++
            } else {
                val heading: Int =
                    if (container == null && p.getLvl() >= 0 && p.getLvl() <= 5) p.getLvl() + 1
                    else 0
                if (container == null) writer.before(heading)
                val paragraph: Element = Element(if (heading > 0) "h" + heading else "p")
                bookmark(p, paragraph, container == null)
                runs(p, paragraph)
                if (paragraph.childNodeSize() == 0) paragraph.appendText("\u00a0")
                if (container == null) writer.add(paragraph, heading, list(p))
                else lists!!.add(paragraph, list(p))
            }
            i++
        }
    }

    fun list(p: Paragraph): WordBuilder.ListSpec? {
        if (!p.isInList()) return null
        val level: Int = maxOf(0, minOf(8, p.getIlvl().toInt()))
        var format: Int = 0
        var start: Int = 1
        try {
            val list: HWPFList = p.getList()
            format = list.getNumberFormat(level.toChar())
            start = maxOf(1, list.getStartAt(level.toChar()))
        } catch (ignored: IllegalArgumentException) {} catch (ignored: IllegalStateException) {}
        val type: String =
            when (format) {
                1 -> "I"
                2 -> "i"
                3 -> "A"
                4 -> "a"
                else -> "1"
            }
        return WordBuilder.ListSpec(p.getIlfo().toString(), level, format != 23, start, type)
    }

    fun bookmark(paragraph: Paragraph, target: Element, main: Boolean) {
        val bookmarks: Bookmarks? = document.getBookmarks()
        if (!main || bookmarks == null) return
        val found: MutableMap<Int, MutableList<Bookmark>> =
            bookmarks.getBookmarksStartedBetween(
                paragraph.getStartOffset(),
                paragraph.getEndOffset(),
            )
        for (at in found.values) for (bookmark in at) {
            val id: String = "word-doc-bookmark-" + bookmark.getStart()
            target.appendElement("span").id(id)
            writer.bookmark(bookmark.getName(), id)
        }
    }

    @Throws(IOException::class)
    fun table(table: Table, depth: Int): Element {
        check(depth)
        if (table.numRows() > 20000) throw IOException("word_limit")
        val html: Element = Element("table")
        val vertical: MutableMap<Int, Element> = HashMap<Int, Element>()
        for (r in 0 until table.numRows()) {
            val row: TableRow = table.getRow(r)
            if (row.numCells() > 1024) throw IOException("word_limit")
            val tr: Element = html.appendElement("tr")
            var previous: Element? = null
            val continued: MutableSet<Element> = HashSet<Element>()
            for (c in 0 until row.numCells()) {
                val cell: TableCell = row.getCell(c)
                if (cell.isMerged() && !cell.isFirstMerged() && previous != null) {
                    previous.attr(
                        "colspan",
                        (WordDocx.integer(previous.attr("colspan"), 1, 1024) + 1).toString(),
                    )
                    continue
                }
                val above: Element? = vertical.get(c)
                if (cell.isVerticallyMerged() && !cell.isFirstVerticallyMerged() && above != null) {
                    if (continued.add(above))
                        above.attr(
                            "rowspan",
                            (WordDocx.integer(above.attr("rowspan"), 1, 20000) + 1).toString(),
                        )
                    continue
                }
                val td: Element = tr.appendElement("td")
                if (cell.isFirstVerticallyMerged()) vertical.put(c, td) else vertical.remove(c)
                range(cell, td, table.getTableLevel(), depth + 1)
                previous = td
            }
        }
        return html
    }

    @Throws(IOException::class)
    fun picture(picture: Picture): Element? {
        pictures.add(picture.getStartOffset())
        val extension: String = picture.suggestFileExtension().lowercase(Locale.ROOT)
        if (!mutableListOf<String>("png", "jpg", "jpeg", "gif", "bmp").contains(extension))
            return null
        val data: ByteArray = picture.getContent()
        if (data.size == 0) return null
        val path: String = "/word-images/" + (++imageNumber) + "." + extension
        book.put(path, data)
        return Element("img")
            .attr("loading", "lazy")
            .attr("decoding", "async")
            .attr("src", path)
            .attr("alt", WordDocx.label("Рисунок", "Image"))
    }

    @Throws(IOException::class)
    fun runs(p: Paragraph, target: Element) {
        if (p.numCharacterRuns() > 100000) throw IOException("word_limit")
        for (n in 0 until p.numCharacterRuns()) {
            check(0)
            val run: CharacterRun = p.getCharacterRun(n)
            if (run.isMarkedDeleted() || run.isVanished()) continue
            if (document.getPicturesTable().hasPicture(run)) {
                val picture: Picture? = document.getPicturesTable().extractPicture(run, true)
                if (picture != null) {
                    val image: Element? = picture(picture)
                    if (image != null) target.appendChild(image)
                }
            }
            val css: StringBuilder = StringBuilder()
            if (run.isBold()) css.append("font-weight:bold;")
            if (run.isItalic()) css.append("font-style:italic;")
            if (run.isStrikeThrough() || run.isDoubleStrikeThrough())
                css.append("text-decoration:line-through;")
            else if (run.getUnderlineCode().toInt() != 0) css.append("text-decoration:underline;")
            if (run.isSmallCaps()) css.append("font-variant:small-caps;")
            if (run.isCapitalized()) css.append("text-transform:uppercase;")
            val sub: Int = run.getSubSuperScriptIndex().toInt()
            if (sub == 1 || sub == 2)
                css.append("vertical-align:")
                    .append(if (sub == 1) "super" else "sub")
                    .append(";font-size:.75em;")
            else
                css.append("font-size:")
                    .append(maxOf(12, minOf(192, run.getFontSize())) / 2f)
                    .append("pt;")
            val styled: Element = target.appendElement("span").attr("style", css.toString())
            val text: String = run.text()
            var destination: Element = styled
            var lastLink: String = ""
            val visible: StringBuilder = StringBuilder()
            for (i in 0 until text.length) {
                val ch: Char = text[i]
                if (ch.code == 0x13) {
                    flush(visible, destination)
                    if (fields.size > 64) throw IOException("word_limit")
                    fields.push(WordDoc.Field())
                    continue
                }
                if (ch.code == 0x14) {
                    flush(visible, destination)
                    if (!fields.isEmpty()) {
                        val f: WordDoc.Field = fields.peek()
                        f.result = true
                        f.link = fieldLink(f.instruction.toString())
                    }
                    continue
                }
                if (ch.code == 0x15) {
                    flush(visible, destination)
                    if (!fields.isEmpty()) fields.pop()
                    continue
                }
                if (!fields.isEmpty() && !fields.peek().result) {
                    if (fields.peek().instruction.length < 4096)
                        fields.peek().instruction.append(ch)
                    continue
                }
                var link: String = ""
                for (f in fields) if (f.result && !f.link.isEmpty()) {
                    link = f.link
                    break
                }
                if (!link.equals(lastLink)) {
                    flush(visible, destination)
                    destination =
                        if (link.isEmpty()) styled else styled.appendElement("a").attr("href", link)
                    lastLink = link
                }
                if (ch.code == 2) {
                    flush(visible, destination)
                    val note: String = noteId(run.getStartOffset() + i)
                    if (!note.isEmpty())
                        destination
                            .appendElement("a")
                            .attr("href", "/word-notes.html#" + note)
                            .appendElement("sup")
                            .text(note.substring(1))
                } else if (ch == '\u000b' || ch == '\u000c') {
                    flush(visible, destination)
                    destination.appendElement("br")
                } else if (ch == '\t') visible.append("\u00a0\u00a0\u00a0\u00a0")
                else if (ch.code == 0x1e) visible.append("\u2011")
                else if (ch.code == 0x1f) visible.append("\u00ad")
                else if (ch.code >= 32 && ch.code != 0x7f) visible.append(ch)
            }
            flush(visible, destination)
        }
    }

    fun noteId(anchor: Int): String {
        var index: Int = document.getFootnotes().getNoteIndexByAnchorPosition(anchor)
        if (index >= 0) return "f" + (index + 1)
        index = document.getEndnotes().getNoteIndexByAnchorPosition(anchor)
        return if (index < 0) "" else "e" + (index + 1)
    }

    @Throws(IOException::class)
    fun writeNotes() {
        if (document.getFootnotes().getNotesCount() + document.getEndnotes().getNotesCount() == 0)
            return
        val body: Element = Element("div")
        val label: String = WordDocx.label("Примечания", "Notes")
        val path: String = "/word-notes.html"
        body.appendElement("h1").text(label)
        for (foot in booleanArrayOf(true, false)) {
            val notes: Notes = if (foot) document.getFootnotes() else document.getEndnotes()
            val all: Range = if (foot) document.getFootnoteRange() else document.getEndnoteRange()
            if (notes.getNotesCount() > 20000) throw IOException("word_limit")
            for (i in 0 until notes.getNotesCount()) {
                val id: String = (if (foot) "f" else "e") + (i + 1)
                val note: Element = body.appendElement("section").id(id)
                note.appendElement("h2").text((i + 1).toString())
                fields.clear()
                range(
                    Range(
                        all.getStartOffset() + notes.getNoteTextStartOffset(i),
                        all.getStartOffset() + notes.getNoteTextEndOffset(i),
                        document,
                    ),
                    note,
                    -1,
                    0,
                )
                book.noteTargets.add(path + "#" + id)
                book.noteText.put(path + "#" + id, note.text())
            }
        }
        book.page(path, label, body.html(), null)
    }

    @Throws(IOException::class)
    fun check(depth: Int) {
        BookContent.check()
        if (depth > 32 || ++units > 500000) throw IOException("word_limit")
    }

    companion object {
        const val INPUT_LIMIT: Long = 64L * 1024 * 1024

        @JvmStatic
        @Throws(IOException::class)
        fun compound(file: File): Boolean {
            FileInputStream(file).use { `in` ->
                val header: ByteArray = DocumentLoader.readHead(`in`, 8)
                return header.contentEquals(
                    byteArrayOf(
                        0xd0.toByte(),
                        0xcf.toByte(),
                        0x11,
                        0xe0.toByte(),
                        0xa1.toByte(),
                        0xb1.toByte(),
                        0x1a,
                        0xe1.toByte(),
                    )
                )
            }
        }

        @JvmStatic
        @Throws(IOException::class)
        fun encrypted(file: File): Boolean {
            POIFSFileSystem(file, true).use { fs ->
                return fs.getRoot().hasEntry("EncryptedPackage") ||
                    fs.getRoot().hasEntry("EncryptionInfo")
            }
        }

        @JvmStatic
        fun flush(text: StringBuilder, destination: Element) {
            if (text.length > 0) {
                destination.appendText(text.toString())
                text.setLength(0)
            }
        }

        @JvmStatic
        fun fieldLink(instruction: String): String {
            if (!instruction.trim { it <= ' ' }.uppercase(Locale.ROOT).startsWith("HYPERLINK"))
                return ""
            val local: Matcher = Pattern.compile("(?i)\\\\l\\s+\"([^\"]+)\"").matcher(instruction)
            if (local.find()) return "#" + local.group(1)
            val external: Matcher =
                Pattern.compile("(?i)HYPERLINK\\s+(?:\"([^\"]+)\"|(\\S+))").matcher(instruction)
            return if (external.find())
                WordBuilder.safeLink(
                    if (external.group(1) == null) external.group(2) else external.group(1)
                )
            else ""
        }
    }
}
