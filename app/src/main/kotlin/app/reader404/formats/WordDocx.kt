package app.reader404.formats

import app.reader404.reader.DocumentKind

import java.io.*
import java.util.*
import org.jsoup.nodes.*

internal class WordDocx(val book: EbookBook) {
    @JvmRecord data class Rel(val target: String, val type: String, val external: Boolean)

    @JvmRecord
    data class Numbering(val id: String, val level: Int, val format: String, val start: Int)

    @JvmRecord data class Style(val paragraph: Element?, val run: Element?, val basedOn: String)

    val relationships: MutableMap<String, MutableMap<String, WordDocx.Rel>> =
        HashMap<String, MutableMap<String, WordDocx.Rel>>()
    val styles: MutableMap<String, WordDocx.Style> = HashMap<String, WordDocx.Style>()
    val numbering: MutableMap<String, MutableMap<Int, WordDocx.Numbering>> =
        HashMap<String, MutableMap<Int, WordDocx.Numbering>>()
    val notes: MutableMap<String, Element> = LinkedHashMap<String, Element>()
    val usedNotes: MutableSet<String> = HashSet<String>()
    val cellLists: MutableMap<Element, WordBuilder.Lists> =
        IdentityHashMap<Element, WordBuilder.Lists>()
    lateinit var writer: WordBuilder
    var defaultParagraph: Element? = null
    var defaultRun: Element? = null
    lateinit var main: String
    var normalStyle = ""
    var unique: Int = 0
    var visited: Int = 0

    @Throws(IOException::class)
    fun read(file: File) {
        if (WordDoc.compound(file)) {
            if (WordDoc.encrypted(file)) throw IOException("word_password")
            WordDoc(book).read(file)
            return
        }
        book.encoding = "UTF-8"
        book.openZip(file)
        if (book.entry("/[Content_Types].xml") == null) throw IOException("word_invalid")
        main = "/word/document.xml"
        for (relation in relations("/").values) if (
            relation.type.endsWith("/officeDocument") && !relation.external
        )
            main = relation.target
        if (book.entry(main) == null) throw IOException("word_invalid")
        val types = xml("/[Content_Types].xml")
        for (e in types.getAllElements()) {
            if (local(e).equals("Override")) {
                val path = attr(e, "PartName")
                val mime = attr(e, "ContentType")
                if (mime.contains("macroEnabled")) throw IOException("word_unsupported")
                book.mediaTypes.put(BookContent.key(path), mime)
            }
        }
        val defaults: MutableMap<String, String> = HashMap<String, String>()
        for (e in types.getAllElements()) if (local(e).equals("Default"))
            defaults.put(attr(e, "Extension").lowercase(Locale.ROOT), attr(e, "ContentType"))
        for (entry in book.entries.values) {
            val mime = defaults.get(DocumentKind.extension(entry.path))
            if (mime != null) book.mediaTypes.putIfAbsent(BookContent.key(entry.path), mime)
        }
        metadata()
        val rels: MutableMap<String, WordDocx.Rel> = relations(main)
        for (r in rels.values) {
            if (r.external) continue
            if (r.type.endsWith("/styles")) readStyles(r.target)
            else if (r.type.endsWith("/numbering")) readNumbering(r.target)
            else if (r.type.endsWith("/footnotes")) readNotes(r.target, "f")
            else if (r.type.endsWith("/endnotes")) readNotes(r.target, "e")
        }
        val document = xml(main)
        val body = first(document, "body")
        if (body == null) throw IOException("word_invalid")
        writer = WordBuilder(book)
        for (block in body.children()) block(block, null, main, 0)
        writer.finish()
        writeNotes()
    }

    @Throws(IOException::class)
    fun xml(path: String): Document {
        val bytes: ByteArray = book.read(path, BookContent.MEMBER_LIMIT)
        val content = TextCodec.decode(bytes, TextCodec.encoding(bytes))
        if (content.uppercase(Locale.ROOT).contains("<!DOCTYPE")) throw IOException("word_invalid")
        return EbookBook.xml(content)
    }

    @Throws(IOException::class)
    fun relations(part: String): MutableMap<String, WordDocx.Rel> {
        val cached = relationships.get(part)
        if (cached != null) return cached
        val path =
            if (part.equals("/")) "/_rels/.rels"
            else
                part.substring(0, part.lastIndexOf('/') + 1) +
                    "_rels/" +
                    part.substring(part.lastIndexOf('/') + 1) +
                    ".rels"
        val result: MutableMap<String, WordDocx.Rel> = HashMap<String, WordDocx.Rel>()
        relationships.put(part, result)
        if (book.entry(path) == null) return result
        for (e in EbookBook.all(xml(path), "Relationship")) {
            val id = attr(e, "Id")
            var target = attr(e, "Target")
            val external: Boolean = attr(e, "TargetMode").equals("External", ignoreCase = true)
            if (!external) {
                try {
                    target = book.resolve(target, part)
                } catch (invalid: IOException) {
                    continue
                }
            }
            if (!id.isEmpty()) result.put(id, WordDocx.Rel(target, attr(e, "Type"), external))
        }
        return result
    }

    @Throws(IOException::class)
    fun metadata() {
        var core = "/docProps/core.xml"
        for (relation in relations("/").values) if (
            relation.type.endsWith("/metadata/core-properties") && !relation.external
        )
            core = relation.target
        if (book.entry(core) == null) return
        val doc = xml(core)
        val title = first(doc, "title")
        val creator = first(doc, "creator")
        if (title != null && !title.text().isBlank()) book.title = title.text()
        if (creator != null) book.author = creator.text()
    }

    @Throws(IOException::class)
    fun readStyles(path: String) {
        val doc = xml(path)
        val defaults = first(doc, "docDefaults")
        if (defaults != null) {
            val p = first(defaults, "pPrDefault")
            val r = first(defaults, "rPrDefault")
            defaultParagraph = if (p == null) null else child(p, "pPr")
            defaultRun = if (r == null) null else child(r, "rPr")
        }
        for (e in EbookBook.all(doc, "style")) {
            val id = attr(e, "styleId")
            styles.put(
                id,
                WordDocx.Style(child(e, "pPr"), child(e, "rPr"), `val`(child(e, "basedOn"))),
            )
            if (attr(e, "type").equals("paragraph") && on(e, "default")) normalStyle = id
        }
    }

    @Throws(IOException::class)
    fun readNumbering(path: String) {
        val doc = xml(path)
        val abstractLists: MutableMap<String, MutableMap<Int, WordDocx.Numbering>> =
            HashMap<String, MutableMap<Int, WordDocx.Numbering>>()
        for (a in EbookBook.all(doc, "abstractNum")) {
            val levels: MutableMap<Int, WordDocx.Numbering> = HashMap<Int, WordDocx.Numbering>()
            for (level in a.children()) if (local(level).equals("lvl")) {
                val n: Int = integer(attr(level, "ilvl"), 0, 8)
                levels.put(
                    n,
                    WordDocx.Numbering(
                        "",
                        n,
                        `val`(child(level, "numFmt")),
                        integer(`val`(child(level, "start")), 1, 1000000),
                    ),
                )
            }
            abstractLists.put(attr(a, "abstractNumId"), levels)
        }
        for (n in EbookBook.all(doc, "num")) {
            val id = attr(n, "numId")
            val levels: MutableMap<Int, WordDocx.Numbering> =
                HashMap<Int, WordDocx.Numbering>(
                    abstractLists.getOrDefault(
                        `val`(child(n, "abstractNumId")),
                        mutableMapOf<Int, WordDocx.Numbering>(),
                    )
                )
            for (override in n.children()) if (local(override).equals("lvlOverride")) {
                val level: Int = integer(attr(override, "ilvl"), 0, 8)
                val before: WordDocx.Numbering =
                    levels.getOrDefault(level, WordDocx.Numbering(id, level, "decimal", 1))
                val full = child(override, "lvl")
                val start = child(override, "startOverride")
                val format = if (full == null) before.format else `val`(child(full, "numFmt"))
                levels.put(
                    level,
                    WordDocx.Numbering(
                        id,
                        level,
                        format,
                        if (start != null) integer(`val`(start), 1, 1000000) else before.start,
                    ),
                )
            }
            numbering.put(id, levels)
        }
    }

    @Throws(IOException::class)
    fun readNotes(path: String, prefix: String) {
        for (e in EbookBook.all(xml(path), if (prefix.equals("f")) "footnote" else "endnote")) {
            val id = attr(e, "id")
            if (!id.startsWith("-") && !id.equals("0") && id.matches("[0-9]{1,8}".toRegex())) {
                e.attr("data-word-part", path)
                notes.put(prefix + id, e)
            }
        }
    }

    @Throws(IOException::class)
    fun writeNotes() {
        if (usedNotes.isEmpty()) return
        val path = "/word-notes.html"
        val doc = Document.createShell("")
        doc.body().appendElement("h1").text(label("Примечания", "Notes"))
        for (entry in notes.entries) {
            if (!usedNotes.contains(entry.key)) continue
            val note = doc.body().appendElement("section").id(entry.key)
            note.appendElement("h2").text(entry.key.substring(1))
            for (block in entry.value.children()) block(
                block,
                note,
                entry.value.attr("data-word-part"),
                0,
            )
            cellLists.remove(note)
            book.noteTargets.add(path + "#" + entry.key)
            book.noteText.put(path + "#" + entry.key, note.text())
        }
        doc.outputSettings().prettyPrint(false)
        book.page(path, label("Примечания", "Notes"), doc.body().html(), null)
    }

    fun properties(id: String?, run: Boolean): MutableList<Element> {
        var id: String? = id
        val found: MutableList<Element> = ArrayList<Element>()
        val seen: MutableSet<String> = HashSet<String>()
        var i: Int = 0
        while (i < 32 && id != null && !id.isEmpty() && seen.add(id)) {
            val style: WordDocx.Style? = styles.get(id)
            if (style == null) break
            val value = if (run) style.run else style.paragraph
            if (value != null) found.add(value)
            id = style.basedOn
            i++
        }
        Collections.reverse(found)
        return found
    }

    fun paragraphProperties(paragraph: Element): MutableList<Element> {
        val direct = child(paragraph, "pPr")
        val id = if (direct == null) "" else `val`(child(direct, "pStyle"))
        val result: MutableList<Element> = ArrayList<Element>()
        if (defaultParagraph != null) result.add(requireNotNull(defaultParagraph))
        result.addAll(properties(if (id.isEmpty()) normalStyle else id, false))
        if (direct != null) result.add(direct)
        return result
    }

    fun heading(properties: MutableList<Element>, paragraph: Element): Int {
        val outline = property(properties, "outlineLvl")
        if (outline != null) {
            val level: Int = integer(`val`(outline), 0, 9)
            return if (level < 6) level + 1 else 0
        }
        val style = `val`(property(properties, "pStyle"))
        if (style.lowercase(Locale.ROOT).matches("heading[1-6]".toRegex()))
            return style[style.length - 1].code - '0'.code
        return 0
    }

    fun list(properties: MutableList<Element>): WordBuilder.ListSpec? {
        var id = ""
        var level: Int = 0
        for (p in properties) {
            val num = child(p, "numPr")
            if (num == null) continue
            val numId = child(num, "numId")
            val depth = child(num, "ilvl")
            if (numId != null) id = `val`(numId)
            if (depth != null) level = integer(`val`(depth), 0, 8)
        }
        if (id.isEmpty() || id.equals("0")) return null
        val n: WordDocx.Numbering =
            numbering
                .getOrDefault(id, mutableMapOf<Int, WordDocx.Numbering>())
                .getOrDefault(level, WordDocx.Numbering(id, level, "decimal", 1))
        val ordered: Boolean = !n.format.equals("bullet") && !n.format.equals("none")
        val type =
            when (n.format) {
                "lowerLetter" -> "a"
                "upperLetter" -> "A"
                "lowerRoman" -> "i"
                "upperRoman" -> "I"
                else -> "1"
            }
        return WordBuilder.ListSpec(id, level, ordered, n.start, type)
    }

    @Throws(IOException::class)
    fun block(source: Element, container: Element?, part: String, depth: Int) {
        check(depth)
        val name = local(source)
        if (name.equals("p")) {
            val props: MutableList<Element> = paragraphProperties(source)
            val heading: Int = if (container == null) heading(props, source) else 0
            if (container == null) writer.before(heading)
            val paragraph = Element(if (heading == 0) "p" else "h" + heading)
            val align = `val`(property(props, "jc"))
            if (
                mutableListOf<String>("left", "right", "center", "both", "start", "end")
                    .contains(align)
            )
                paragraph.attr(
                    "style",
                    "text-align:" + (if (align.equals("both")) "justify" else align),
                )
            val run: MutableList<Element> = ArrayList<Element>()
            if (defaultRun != null) run.add(requireNotNull(defaultRun))
            val direct = child(source, "pPr")
            val style = if (direct == null) "" else `val`(child(direct, "pStyle"))
            run.addAll(properties(if (style.isEmpty()) normalStyle else style, true))
            inline(source, paragraph, part, run, depth + 1)
            if (paragraph.childNodeSize() == 0) paragraph.appendText("\u00a0")
            if (container == null) writer.add(paragraph, heading, list(props))
            else
                cellLists
                    .computeIfAbsent(container) { c: Element ->
                        WordBuilder.Lists(c, writer.counters)
                    }
                    .add(paragraph, list(props))
        } else if (name.equals("tbl")) {
            if (container == null) writer.before(0)
            val table = table(source, part, depth + 1)
            if (container == null) writer.add(table, 0, null)
            else
                cellLists
                    .computeIfAbsent(container) { c: Element ->
                        WordBuilder.Lists(c, writer.counters)
                    }
                    .add(table, null)
        } else if (name.equals("sdt")) {
            val content = child(source, "sdtContent")
            if (content != null) for (e in content.children()) block(e, container, part, depth + 1)
        } else if (mutableListOf<String>("customXml", "ins", "sdtContent").contains(name)) {
            for (e in source.children()) block(e, container, part, depth + 1)
        }
    }

    @Throws(IOException::class)
    fun table(source: Element, part: String, depth: Int): Element {
        check(depth)
        val table = Element("table")
        val vertical: MutableMap<Int, Element> = HashMap<Int, Element>()
        for (row in source.children()) if (local(row).equals("tr")) {
            check(depth)
            val tr = table.appendElement("tr")
            val header: Boolean =
                child(row, "trPr") != null && child(child(row, "trPr"), "tblHeader") != null
            var column: Int = 0
            val continued: MutableSet<Element> = HashSet<Element>()
            for (cell in row.children()) if (local(cell).equals("tc")) {
                val props = child(cell, "tcPr")
                val span: Int =
                    if (props == null) 1 else integer(`val`(child(props, "gridSpan")), 1, 64)
                val merge = if (props == null) null else child(props, "vMerge")
                val previous = vertical.get(column)
                if (merge != null && !`val`(merge).equals("restart") && previous != null) {
                    if (continued.add(previous))
                        previous.attr(
                            "rowspan",
                            (integer(previous.attr("rowspan"), 1, 100000) + 1).toString(),
                        )
                    column += span
                    continue
                }
                val td = tr.appendElement(if (header) "th" else "td")
                if (span > 1) td.attr("colspan", span.toString())
                for (i in column until column + span) {
                    if (merge != null && `val`(merge).equals("restart")) vertical.put(i, td)
                    else vertical.remove(i)
                }
                for (content in cell.children()) block(content, td, part, depth + 1)
                cellLists.remove(td)
                column += span
                if (column > 1024) throw IOException("word_limit")
            }
        }
        return table
    }

    @Throws(IOException::class)
    fun inline(
        source: Element,
        target: Element,
        part: String,
        inherited: MutableList<Element>,
        depth: Int,
    ) {
        check(depth)
        for (node in source.childNodes()) {
            if (node !is Element) continue
            val name = local(node)
            if (
                mutableListOf<String>(
                        "pPr",
                        "rPr",
                        "sdtPr",
                        "del",
                        "moveFrom",
                        "instrText",
                        "delText",
                        "fldChar",
                        "proofErr",
                    )
                    .contains(name)
            )
                continue
            when (name) {
                "r" -> {
                    val props: MutableList<Element> = ArrayList<Element>(inherited)
                    val direct = child(node, "rPr")
                    val style = if (direct == null) "" else `val`(child(direct, "rStyle"))
                    props.addAll(properties(style, true))
                    if (direct != null) props.add(direct)
                    if (enabled(property(props, "vanish")) || enabled(property(props, "webHidden")))
                        continue
                    val span = target.appendElement("span")
                    val css = runCss(props)
                    if (!css.isEmpty()) span.attr("style", css)
                    inline(node, span, part, props, depth + 1)
                }
                "t" -> target.appendText(node.wholeText())
                "tab" -> target.appendText("\u00a0\u00a0\u00a0\u00a0")
                "br",
                "cr" -> target.appendElement("br")
                "noBreakHyphen" -> target.appendText("\u2011")
                "softHyphen" -> target.appendText("\u00ad")
                "bookmarkStart" -> {
                    val bookmark = attr(node, "name")
                    val id = "word-bookmark-" + (++unique)
                    target.appendElement("span").id(id)
                    if (part.equals(main)) writer.bookmark(bookmark, id)
                    else
                        book.wordTargets.putIfAbsent(
                            bookmark,
                            BookContent.Target("/word-notes.html", id),
                        )
                }
                "hyperlink" -> {
                    var href = attr(node, "anchor")
                    if (!href.isEmpty()) href = "#" + href
                    else {
                        val relation: WordDocx.Rel? = relations(part).get(attr(node, "id"))
                        href = if (relation == null) "" else WordBuilder.safeLink(relation.target)
                    }
                    val destination =
                        if (href.isEmpty()) target else target.appendElement("a").attr("href", href)
                    inline(node, destination, part, inherited, depth + 1)
                }
                "footnoteReference",
                "endnoteReference" -> {
                    val id = (if (name.equals("footnoteReference")) "f" else "e") + attr(node, "id")
                    if (notes.containsKey(id)) {
                        usedNotes.add(id)
                        target
                            .appendElement("a")
                            .attr("href", "/word-notes.html#" + id)
                            .appendElement("sup")
                            .text(attr(node, "id"))
                    }
                }
                "footnoteRef",
                "endnoteRef" -> {}
                "drawing",
                "pict" -> image(node, target, part, inherited, depth + 1)
                "AlternateContent" -> {
                    var choice = child(node, "Choice")
                    if (choice == null) choice = child(node, "Fallback")
                    if (choice != null) inline(choice, target, part, inherited, depth + 1)
                }
                "sdt" -> {
                    val content = child(node, "sdtContent")
                    if (content != null) inline(content, target, part, inherited, depth + 1)
                }
                "oMath",
                "oMathPara" -> target.appendChild(math(node, name.equals("oMathPara")))
                "sym" -> {
                    try {
                        target.appendText((attr(node, "char").toInt(16).toChar()).toString())
                    } catch (ignored: NumberFormatException) {}
                }
                else -> inline(node, target, part, inherited, depth + 1)
            }
        }
    }

    fun runCss(props: MutableList<Element>): String {
        val css: StringBuilder = StringBuilder()
        if (enabled(property(props, "b"))) css.append("font-weight:bold;")
        if (enabled(property(props, "i"))) css.append("font-style:italic;")
        val underline = property(props, "u")
        val u: Boolean =
            underline != null &&
                !mutableListOf<String>("none", "0", "false").contains(`val`(underline))
        val strike: Boolean =
            enabled(property(props, "strike")) || enabled(property(props, "dstrike"))
        if (u || strike)
            css.append("text-decoration:")
                .append(if (u) "underline " else "")
                .append(if (strike) "line-through" else "")
                .append(';')
        val vertical = `val`(property(props, "vertAlign"))
        if (vertical.equals("superscript") || vertical.equals("subscript"))
            css.append("vertical-align:")
                .append(if (vertical.equals("superscript")) "super" else "sub")
                .append(";font-size:.75em;")
        val size = property(props, "sz")
        if (size != null && !vertical.equals("superscript") && !vertical.equals("subscript"))
            css.append("font-size:").append(integer(`val`(size), 12, 192) / 2f).append("pt;")
        return css.toString()
    }

    @Throws(IOException::class)
    fun image(
        source: Element,
        target: Element,
        part: String,
        inherited: MutableList<Element>,
        depth: Int,
    ) {
        check(depth)
        var id = ""
        for (e in source.getAllElements()) {
            if (local(e).equals("blip") && !attr(e, "embed").isEmpty()) {
                id = attr(e, "embed")
                break
            }
            if (local(e).equals("imagedata") && !attr(e, "id").isEmpty()) id = attr(e, "id")
        }
        var alt = ""
        val info = first(source, "docPr")
        if (info != null) alt = attr(info, "descr")
        var shown: Boolean = false
        val relation: WordDocx.Rel? = relations(part).get(id)
        if (relation != null && !relation.external && book.entry(relation.target) != null) {
            val ext = DocumentKind.extension(relation.target)
            if (
                mutableListOf<String>("png", "jpg", "jpeg", "gif", "webp", "svg", "bmp", "avif")
                    .contains(ext)
            ) {
                shown = true
                val image =
                    target
                        .appendElement("img")
                        .attr("loading", "lazy")
                        .attr("decoding", "async")
                        .attr("src", relation.target)
                        .attr("alt", alt)
                val extent = first(source, "extent")
                if (extent != null) {
                    try {
                        val width: Double = attr(extent, "cx").toDouble() / 9525.0
                        if (width.isFinite() && width > 0)
                            image.attr(
                                "style",
                                "width:" +
                                    minOf(4096L, Math.round(width)) +
                                    "px;max-width:100%;height:auto",
                            )
                    } catch (ignored: NumberFormatException) {}
                }
            }
        }
        val boxes: MutableList<Element> = EbookBook.all(source, "txbxContent")
        if (!shown && boxes.isEmpty())
            target
                .appendElement("span")
                .addClass("word-missing-image")
                .text("[" + (if (alt.isBlank()) label("Рисунок", "Drawing") else alt) + "]")
        for (box in boxes) for (p in box.children()) if (local(p).equals("p")) {
            target.appendElement("br")
            inline(p, target, part, inherited, depth + 1)
        }
    }

    @Throws(IOException::class)
    fun math(source: Element, display: Boolean): Element {
        val root =
            Element("math")
                .attr("xmlns", "http://www.w3.org/1998/Math/MathML")
                .attr("display", if (display) "block" else "inline")
                .attr("aria-label", source.text())
        root.appendChild(mathNode(source, 0))
        return root
    }

    @Throws(IOException::class)
    fun mathNode(source: Element, depth: Int): Element {
        check(depth)
        val name = local(source)
        if (name.endsWith("Pr")) return Element("mrow")
        if (name.equals("t"))
            return Element(if (source.wholeText().matches("[0-9.,]+".toRegex())) "mn" else "mi")
                .text(source.wholeText())
        if (name.equals("f")) return mathPair(source, "mfrac", "num", "den", depth)
        if (name.equals("sSup")) return mathPair(source, "msup", "e", "sup", depth)
        if (name.equals("sSub")) return mathPair(source, "msub", "e", "sub", depth)
        if (name.equals("sSubSup")) {
            val out = mathPair(source, "msubsup", "e", "sub", depth)
            val sup = child(source, "sup")
            out.appendChild(if (sup == null) Element("mrow") else mathNode(sup, depth + 1))
            return out
        }
        if (name.equals("rad")) {
            val degree = child(source, "deg")
            val base = child(source, "e")
            val square: Boolean = degree == null || degree.text().isEmpty()
            val out = Element(if (square) "msqrt" else "mroot")
            out.appendChild(if (base == null) Element("mrow") else mathNode(base, depth + 1))
            if (!square) out.appendChild(mathNode(requireNotNull(degree), depth + 1))
            return out
        }
        val out = Element("mrow")
        if (name.equals("d")) out.appendElement("mo").text("(")
        for (e in source.children()) if (!local(e).endsWith("Pr"))
            out.appendChild(mathNode(e, depth + 1))
        if (name.equals("d")) out.appendElement("mo").text(")")
        return out
    }

    @Throws(IOException::class)
    fun mathPair(source: Element, tag: String, first: String, second: String, depth: Int): Element {
        val out = Element(tag)
        val a = child(source, first)
        val b = child(source, second)
        out.appendChild(if (a == null) Element("mrow") else mathNode(a, depth + 1))
        out.appendChild(if (b == null) Element("mrow") else mathNode(b, depth + 1))
        return out
    }

    @Throws(IOException::class)
    fun check(depth: Int) {
        BookContent.check()
        if (depth > 64 || ++visited > 500000) throw IOException("word_limit")
    }

    companion object {
        @JvmStatic
        fun property(properties: MutableList<Element>, name: String): Element? {
            var result: Element? = null
            for (p in properties) {
                val found = child(p, name)
                if (found != null) result = found
            }
            return result
        }

        @JvmStatic
        fun local(e: Element): String {
            return EbookBook.local(e)
        }

        @JvmStatic
        fun child(e: Element?, name: String): Element? {
            return if (e == null) null else EbookBook.child(e, name)
        }

        @JvmStatic
        fun first(e: Element?, name: String): Element? {
            if (e == null) return null
            for (candidate in e.getAllElements()) if (local(candidate).equals(name))
                return candidate
            return null
        }

        @JvmStatic
        fun attr(e: Element?, name: String): String {
            if (e == null) return ""
            for (a in e.attributes()) {
                val n = a.key
                if (n.substring(n.indexOf(':') + 1).equals(name, ignoreCase = true)) return a.value
            }
            return ""
        }

        @JvmStatic
        fun `val`(e: Element?): String {
            return attr(e, "val")
        }

        @JvmStatic
        fun on(e: Element?, attribute: String): Boolean {
            return !mutableListOf<String>("", "false", "off", "0")
                .contains(attr(e, attribute).lowercase(Locale.ROOT))
        }

        @JvmStatic
        fun enabled(e: Element?): Boolean {
            return e != null &&
                !mutableListOf<String>("false", "off", "0", "none")
                    .contains(`val`(e).lowercase(Locale.ROOT))
        }

        @JvmStatic
        fun integer(text: String, minimum: Int, maximum: Int): Int {
            try {
                return maxOf(minimum, minOf(maximum, text.toInt()))
            } catch (ignored: NumberFormatException) {
                return minimum
            }
        }

        @JvmStatic
        fun label(ru: String, en: String): String {
            return if (Locale.getDefault().getLanguage().equals("ru")) ru else en
        }
    }
}
