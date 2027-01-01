package app.reader404.formats

import app.reader404.reader.DocumentKind
import app.reader404.reader.DocumentLoader
import app.reader404.storage.DocRef

import java.io.*
import java.nio.charset.*
import java.nio.file.Files
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Function
import java.util.zip.*
import org.jsoup.Jsoup
import org.jsoup.nodes.*

internal class EbookBook
@JvmOverloads
@Throws(IOException::class)
constructor(
    file: File,
    name: String,
    format: String,
    preference: Function<String, String?>,
    @JvmField val neighbours: Neighbours?,
    originalFingerprint: String? = null,
) : BookContent(file, name, format, preference, originalFingerprint) {
    @JvmField val data: File
    @JvmField val files: MutableMap<String, File> = LinkedHashMap<String, File>()
    @JvmField val sources: MutableMap<String, File> = HashMap<String, File>()
    @JvmField val zipped: MutableMap<String, ZipEntry> = LinkedHashMap<String, ZipEntry>()
    @JvmField val noteText: MutableMap<String, String> = ConcurrentHashMap<String, String>()
    @JvmField val noteTargets: MutableSet<String> = ConcurrentHashMap.newKeySet<String>()
    @JvmField val externalPaths: MutableMap<String, String> = ConcurrentHashMap<String, String>()
    @JvmField
    val wordTargets: MutableMap<String, BookContent.Target> = HashMap<String, BookContent.Target>()
    @JvmField
    val markdownTargets: MutableMap<String, BookContent.Target> =
        HashMap<String, BookContent.Target>()
    @JvmField val markdownIds: MutableSet<String> = HashSet<String>()
    @JvmField val searchPages: MutableList<String> = ArrayList<String>()
    @JvmField val fontKeys: MutableMap<String, ByteArray> = HashMap<String, ByteArray>()
    @JvmField val fontLimits: MutableMap<String, Int> = HashMap<String, Int>()
    @JvmField val pagePaths: MutableSet<String> = HashSet<String>()
    @JvmField val mediaTypes: MutableMap<String, String> = HashMap<String, String>()
    @JvmField
    val kindleTargets: MutableMap<String, BookContent.Target> =
        HashMap<String, BookContent.Target>()
    @JvmField val kindleOriginals: MutableMap<String, String> = HashMap<String, String>()
    @JvmField val kindle: Boolean
    @JvmField var zip: ZipFile? = null
    @JvmField var generatedBytes: Long = 0

    interface Neighbours {
        @Throws(IOException::class) fun open(path: String): InputStream

        @Throws(IOException::class) fun document(path: String): DocRef?

        fun remoteBase(): String {
            return ""
        }
    }

    init {
        kindle = originalFingerprint != null
        val parent = file.toPath().toAbsolutePath().parent ?: throw IOException("book_invalid")
        data = Files.createTempDirectory(parent, "book-data-").toFile()
        try {
            when (format) {
                "rtf" -> RtfBook(this).read(file)
                "odt",
                "fodt" -> OdtBook(this).read(file)
                "docx" -> WordDocx(this).read(file)
                "doc" -> WordDoc(this).read(file)
                "txt" -> text(file)
                "md" -> markdown(file)
                "fb2" -> fb2(TextCodec.read(FileInputStream(file), 32 * 1024 * 1024))
                "fb2zip" -> {
                    openZip(file)
                    val books: MutableList<String> = ArrayList<String>()
                    for (e in zipped.entries) if (
                        DocumentKind.extension(e.value.getName()).equals("fb2")
                    )
                        books.add(e.key)
                    if (books.size != 1)
                        throw IOException(if (books.isEmpty()) "book_invalid" else "book_multiple")
                    fb2(read(books.get(0), 32 * 1024 * 1024))
                }
                "epub" -> {
                    openZip(file)
                    epub()
                    if (kindle) KindleChapters(this).prepare()
                }
                else -> throw IOException("book_invalid")
            }
            if (chapters.isEmpty()) throw IOException("book_no_pages")
            if (chapters.size > 20000 || contents.size > 20000) throw IOException("book_limit")
            home = chapters.get(0)
            if (contents.isEmpty())
                for (chapter in chapters) contents.add(
                    BookContent.Topic(label(chapter), BookContent.Target(chapter, ""), 0)
                )
            BookContent.check()
        } catch (failure: IOException) {
            close()
            throw failure
        } catch (failure: RuntimeException) {
            close()
            throw failure
        } catch (failure: Error) {
            close()
            throw failure
        }
    }

    override fun mime(path: String): String {
        return mediaTypes.getOrDefault(BookContent.key(path), super.mime(path))
    }

    override fun isPage(path: String): Boolean {
        return pagePaths.contains(BookContent.key(path)) || super.isPage(path)
    }

    override fun searchChapters(): List<String> {
        return if (searchPages.isEmpty()) chapters else searchPages
    }

    override fun searchIdentity(): String {
        return format + ":" + super.searchIdentity()
    }

    @Synchronized
    @Throws(IOException::class)
    fun put(path: String, bytes: ByteArray) {
        var path = path
        BookContent.check()
        path = BookContent.normalize(path)
        if (bytes.size > BookContent.MEMBER_LIMIT || generatedBytes + bytes.size > EXPANDED_LIMIT)
            throw IOException("book_limit")
        val f = File.createTempFile("member-", ".data", data)
        Files.write(f.toPath(), bytes)
        files.put(BookContent.key(path), f)
        entries.put(BookContent.key(path), BookContent.Entry(path, bytes.size.toLong()))
        generatedBytes += bytes.size.toLong()
    }

    @Throws(IOException::class)
    fun page(path: String, label: String, body: String, source: String?) {
        if (chapters.size >= 20000) throw IOException("book_limit")
        val html =
            ("<!doctype html><html><head><meta charset='utf-8'><title>" +
                CodeRenderer.escape(label) +
                "</title></head><body>" +
                body +
                "</body></html>")
        if (html.toByteArray(StandardCharsets.UTF_8).size > BookContent.HTML_LIMIT)
            throw IOException("book_limit")
        put(path, html.toByteArray(StandardCharsets.UTF_8))
        chapters.add(path)
        labels.put(BookContent.key(path), label)
        if (source != null) {
            val f = File.createTempFile("source-", ".data", data)
            val bytes = source.toByteArray(StandardCharsets.UTF_8)
            if (generatedBytes + bytes.size > EXPANDED_LIMIT) throw IOException("book_limit")
            Files.write(f.toPath(), bytes)
            sources.put(BookContent.key(path), f)
            generatedBytes += bytes.size.toLong()
        }
    }

    @Synchronized
    @Throws(IOException::class)
    override fun read(path: String, limit: Int): ByteArray {
        BookContent.check()
        if (closed) throw IOException("closed")
        val e = entry(path)
        if (e == null) throw FileNotFoundException(path)
        if (e.length > limit) throw IOException("book_limit")
        val f = files.get(BookContent.key(e.path))
        if (f != null) return TextCodec.read(FileInputStream(f), limit)
        val z = zipped.get(BookContent.key(e.path))
        if (z != null)
            return unmask(e.path, TextCodec.read(requireNotNull(zip).getInputStream(z), limit))
        if (neighbours != null) return TextCodec.read(neighbours.open(externalPath(e.path)), limit)
        throw FileNotFoundException(path)
    }

    @Synchronized
    @Throws(IOException::class)
    override fun stream(path: String): InputStream {
        if (closed) throw IOException("closed")
        val e = entry(path)
        if (e == null) throw FileNotFoundException(path)
        if (e.length > BookContent.MEMBER_LIMIT) throw IOException("book_limit")
        val f = files.get(BookContent.key(e.path))
        if (f != null) return FileInputStream(f)
        val z = zipped.get(BookContent.key(e.path))
        if (z != null)
            return bounded(
                fontStream(e.path, requireNotNull(zip).getInputStream(z)),
                BookContent.MEMBER_LIMIT,
            )
        if (neighbours != null)
            return bounded(neighbours.open(externalPath(e.path)), BookContent.MEMBER_LIMIT)
        throw FileNotFoundException(path)
    }

    override fun entry(path: String): BookContent.Entry? {
        val entry = super.entry(path)
        if (entry != null || neighbours == null || !(format.equals("md") || format.equals("txt")))
            return entry
        try {
            val safe = BookContent.normalize(path)
            if (DocumentKind.extension(safe).matches("md|markdown".toRegex()))
                return BookContent.Entry(safe, 0)
            neighbours.open(externalPath(safe)).use { return BookContent.Entry(safe, 0) }
        } catch (ignored: IOException) {}
        return null
    }

    @Throws(IOException::class)
    fun linkedDocument(target: BookContent.Target): DocRef? {
        if (!externalDocument(target)) return null
        return neighbours!!.document(externalPath(target.path))?.takeIf {
            DocumentKind.supported(it.name, it.mime)
        }
    }

    /** Only user-followed links leave a Markdown/text document; embedded resources stay streams. */
    fun externalDocument(target: BookContent.Target): Boolean =
        format in setOf("md", "txt") && neighbours != null &&
            !files.containsKey(BookContent.key(target.path)) && !zipped.containsKey(BookContent.key(target.path))

    fun externalPath(path: String): String {
        return externalPaths.getOrDefault(BookContent.key(path), path)
    }

    fun initialFragment(fragment: String): BookContent.Target? {
        return if (format.equals("md")) markdownTargets.get(fragment) else null
    }

    fun kindleTarget(target: BookContent.Target?): BookContent.Target? {
        if (target == null) return null
        var path = target.path
        if (!target.fragment.isEmpty())
            path = kindleOriginals.getOrDefault(BookContent.key(path), path)
        val found = kindleTargets.get(BookContent.key(path) + "#" + target.fragment)
        if (found != null) return found
        val first = kindleTargets.get(BookContent.key(path) + "#")
        return if (first == null) target else BookContent.Target(first.path, target.fragment)
    }

    @Throws(IOException::class)
    override fun target(address: String, from: String): BookContent.Target? {
        return kindleTarget(super.target(address, from))
    }

    @Throws(IOException::class)
    override fun decode(bytes: ByteArray): String {
        // libmobi already converts text flows to UTF-8; old HTML charset tags can remain.
        return if (
            kindle || format.equals("doc") || format.equals("docx") || OfficeDocument.format(format)
        )
            TextCodec.decode(bytes, "UTF-8")
        else super.decode(bytes)
    }

    @Throws(IOException::class)
    override fun source(path: String): String {
        val f = sources.get(BookContent.key(path))
        return if (f == null) super.source(path)
        else TextCodec.decode(TextCodec.read(FileInputStream(f), TextCodec.SOURCE_LIMIT), "UTF-8")
    }

    @Throws(IOException::class)
    override fun html(path: String): String {
        return if (files.containsKey(BookContent.key(path)))
            TextCodec.decode(read(path, BookContent.HTML_LIMIT), "UTF-8")
        else super.html(path)
    }

    override fun isNote(target: BookContent.Target): Boolean {
        return noteTargets.contains(target.path + "#" + target.fragment)
    }

    @Throws(IOException::class)
    override fun note(target: BookContent.Target): String? {
        val k = target.path + "#" + target.fragment
        val text = noteText.get(k)
        if (text != null) return text
        val element = Jsoup.parse(html(target.path)).getElementById(target.fragment)
        return if (element == null) null else element.text()
    }

    @Throws(IOException::class)
    override fun decorate(doc: Document, path: String) {
        if (format.equals("md")) MarkdownAssets.decorate(doc, this)
        if (format.equals("docx") || format.equals("doc") || OfficeDocument.format(format)) {
            doc.head().appendElement("style").text(WordBuilder.CSS)
            for (link in doc.select("a[href^=#]")) {
                val destination = wordTargets.get(unescape(link.attr("href").substring(1)))
                if (destination != null) link.attr("href", url(destination))
            }
        }
        if (kindle)
            for (link in doc.select("a[href],area[href]")) {
                val target = target(link.attr("href"), path)
                if (target != null) link.attr("href", url(target))
            }
        if (format.equals("md"))
            for (a in doc.select("a[href^=#]")) {
                val target = markdownTargets.get(unescape(a.attr("href").substring(1)))
                if (target != null) a.attr("href", url(target))
            }
        if (format.equals("md"))
            for (element in doc.select("[src],[href]")) for (attribute in
                mutableListOf<String>("src", "href")) {
                if (!element.hasAttr(attribute)) continue
                val ref = element.attr(attribute)
                val uri: android.net.Uri = android.net.Uri.parse(ref)
                if (ref.startsWith("#") || ref.startsWith("//") || uri.getScheme() != null) continue
                if (neighbours != null && !neighbours.remoteBase().isEmpty()) {
                    element.attr(
                        attribute,
                        java.net.URL(java.net.URL(neighbours.remoteBase()), ref).toString(),
                    )
                    continue
                }
                var raw = uri.getEncodedPath()
                if (raw == null || raw.isEmpty()) continue
                raw = unescape(raw).replace('\\', '/')
                val name = raw.substring(raw.lastIndexOf('/') + 1)
                if (name.isEmpty()) continue
                val virtual = "/_external/" + SiteServer.treeHost(raw) + "/" + name
                externalPaths.put(BookContent.key(virtual), raw)
                element.attr(
                    attribute,
                    url(
                        BookContent.Target(
                            virtual,
                            if (uri.getFragment() == null) "" else uri.getFragment().orEmpty(),
                        )
                    ),
                )
            }
        if (format.equals("epub"))
            for (a in doc.select("a[href]")) {
                if (
                    a.attr("epub:type").contains("noteref") || a.attr("role").equals("doc-noteref")
                ) {
                    val t = target(a.attr("href"), path)
                    if (t != null) noteTargets.add(t.path + "#" + t.fragment)
                }
            }
    }

    fun unmask(path: String, data: ByteArray): ByteArray {
        val key = fontKeys.get(BookContent.key(path))
        if (key != null)
            for (i in
                0 until minOf(data.size, requireNotNull(fontLimits[BookContent.key(path)]))) data[
                i] = (data[i].toInt() xor key[i % key.size].toInt()).toByte()
        return data
    }

    fun fontStream(path: String, `in`: InputStream): InputStream {
        val key = fontKeys.get(BookContent.key(path))
        if (key == null) return `in`
        val limit: Int = requireNotNull(fontLimits[BookContent.key(path)])
        return object : FilterInputStream(`in`) {
            var position: Int = 0

            @Throws(IOException::class)
            override fun read(): Int {
                var b: Int = super.read()
                if (b >= 0) {
                    if (position < limit) b = b xor (key[position % key.size].toInt() and 255)
                    position++
                }
                return b
            }

            @Throws(IOException::class)
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n: Int = super.read(b, off, len)
                var i: Int = 0
                while (i < n) {
                    if (position < limit)
                        b[off + i] =
                            (b[off + i].toInt() xor key[position % key.size].toInt()).toByte()
                    i++
                    position++
                }
                return n
            }
        }
    }

    @Throws(IOException::class)
    fun openZip(file: File) {
        try {
            zip = ZipFile(file)
        } catch (invalidNames: ZipException) {
            zip = ZipFile(file, Charset.forName("IBM866"))
        }
        var total: Long = 0
        var count: Int = 0
        val list: Enumeration<out ZipEntry> = requireNotNull(zip).entries()
        while (list.hasMoreElements()) {
            BookContent.check()
            val e = list.nextElement()
            if (++count > 20000) throw IOException("book_limit")
            val path = BookContent.normalize("/" + e.getName())
            if (e.isDirectory()) continue
            if (
                e.getSize() < 0 ||
                    e.getSize() > BookContent.MEMBER_LIMIT ||
                    (e.getSize().let {
                        total += it
                        total
                    }) > EXPANDED_LIMIT
            )
                throw IOException("book_limit")
            if (zipped.putIfAbsent(BookContent.key(path), e) != null)
                throw IOException("book_invalid")
            entries.put(BookContent.key(path), BookContent.Entry(path, e.getSize()))
        }
    }

    @Throws(IOException::class)
    fun resolve(path: String, from: String): String {
        val t = target(path, from)
        if (t == null) throw IOException("book_invalid")
        return t.path
    }

    @Throws(IOException::class)
    fun epub() {
        if (
            !String(read("/mimetype", 100), StandardCharsets.US_ASCII)
                .trim { it <= ' ' }
                .equals("application/epub+zip")
        )
            throw IOException("book_invalid")
        val container = xml(decode(read("/META-INF/container.xml", 1024 * 1024)))
        val roots: MutableList<Element> = all(container, "rootfile")
        if (roots.isEmpty()) throw IOException("book_invalid")
        val opf = resolve(roots.get(0).attr("full-path"), "/")
        val pkg = xml(decode(read(opf, 4 * 1024 * 1024)))
        val packages: MutableList<Element> = all(pkg, "package")
        if (packages.isEmpty()) throw IOException("book_invalid")
        val pack = packages.get(0)
        val meta = child(pack, "metadata")
        val manifest = child(pack, "manifest")
        val spine = child(pack, "spine")
        if (meta == null || manifest == null || spine == null) throw IOException("book_invalid")
        val named = value(meta, "title")
        if (!named.isEmpty()) title = named
        val authors: MutableList<String> = ArrayList<String>()
        for (e in all(meta, "creator")) authors.add(e.text())
        author = authors.joinToString(", ")
        for (e in all(meta, "meta")) if (
            e.attr("property").equals("rendition:layout") && e.text().equals("pre-paginated")
        )
            throw IOException("book_fixed_layout")
        val ids: MutableMap<String, String> = LinkedHashMap<String, String>()
        var navigation = ""
        var ncx = ""
        for (item in manifest.children()) if (local(item).equals("item")) {
            val path = resolve(item.attr("href"), opf)
            ids.put(item.attr("id"), path)
            mediaTypes.put(BookContent.key(path), item.attr("media-type"))
            if (
                item.attr("media-type").equals("application/xhtml+xml") ||
                    item.attr("media-type").equals("text/html")
            )
                pagePaths.add(BookContent.key(path))
            val props = " " + item.attr("properties") + " "
            if (props.contains(" nav ")) navigation = path
            if (props.contains(" cover-image ")) cover = path
            if (item.attr("media-type").equals("application/x-dtbncx+xml")) ncx = path
        }
        if (cover.isEmpty())
            for (e in all(meta, "meta")) if (e.attr("name").equals("cover", ignoreCase = true))
                cover = ids.getOrDefault(e.attr("content"), "")
        for (ref in spine.children()) if (
            local(ref).equals("itemref") && !ref.attr("linear").equals("no")
        ) {
            if (ref.attr("properties").contains("rendition:layout-pre-paginated"))
                throw IOException("book_fixed_layout")
            val path = ids.get(ref.attr("idref"))
            if (path == null || entry(path) == null || !pagePaths.contains(BookContent.key(path)))
                throw IOException("book_invalid")
            chapters.add(path)
        }
        if (entry("/META-INF/encryption.xml") != null) {
            val enc = xml(decode(read("/META-INF/encryption.xml", 1024 * 1024)))
            var unique = ""
            for (id in all(meta, "identifier")) if (id.id().equals(pack.attr("unique-identifier")))
                unique = id.text().replace("\\s".toRegex(), "")
            for (encrypted in all(enc, "EncryptedData")) {
                val methods: MutableList<Element> = all(encrypted, "EncryptionMethod")
                val refs: MutableList<Element> = all(encrypted, "CipherReference")
                if (methods.size != 1 || refs.size != 1) throw IOException("book_drm")
                val algorithm = methods.get(0).attr("Algorithm")
                val path = resolve(refs.get(0).attr("URI"), "/")
                if (!DocumentKind.extension(path).matches("ttf|otf|woff|woff2".toRegex()))
                    throw IOException("book_drm")
                val key: ByteArray
                val limit: Int
                try {
                    if (
                        algorithm.equals("http://www.idpf.org/2008/embedding") && !unique.isEmpty()
                    ) {
                        key =
                            java.security.MessageDigest.getInstance("SHA-1")
                                .digest(unique.toByteArray(StandardCharsets.UTF_8))
                        limit = 1040
                    } else if (algorithm.equals("http://ns.adobe.com/pdf/enc#RC")) {
                        val id: UUID =
                            UUID.fromString(unique.replaceFirst("(?i)^urn:uuid:".toRegex(), ""))
                        key =
                            java.nio.ByteBuffer.allocate(16)
                                .putLong(id.getMostSignificantBits())
                                .putLong(id.getLeastSignificantBits())
                                .array()
                        limit = 1024
                    } else throw IOException("book_drm")
                } catch (invalid: java.security.NoSuchAlgorithmException) {
                    throw IOException("book_drm", invalid)
                } catch (invalid: IllegalArgumentException) {
                    throw IOException("book_drm", invalid)
                }
                fontKeys.put(BookContent.key(path), key)
                fontLimits.put(BookContent.key(path), limit)
            }
        }
        if (!navigation.isEmpty()) {
            val nav = Jsoup.parse(html(navigation))
            for (n in nav.select("nav")) {
                val type = n.attr("epub:type")
                if (!type.contains("toc") && !n.attr("role").equals("doc-toc")) continue
                for (a in n.select("a[href]")) {
                    val t = target(a.attr("href"), navigation)
                    if (t == null || entry(t.path) == null) continue
                    var depth: Int = 0
                    for (p in a.parents()) if (p.tagName().equals("ol") || p.tagName().equals("ul"))
                        depth++
                    contents.add(BookContent.Topic(a.text(), t, maxOf(0, depth - 1)))
                    labels.putIfAbsent(BookContent.key(t.path), a.text())
                }
                break
            }
        }
        if (contents.isEmpty() && !ncx.isEmpty()) {
            val toc = xml(decode(read(ncx, 4 * 1024 * 1024)))
            for (point in all(toc, "navPoint")) {
                val label = child(point, "navLabel")
                val content = child(point, "content")
                if (label == null || content == null) continue
                val t = target(content.attr("src"), ncx)
                if (t == null || entry(t.path) == null) continue
                var depth: Int = 0
                for (p in point.parents()) if (local(p).equals("navPoint")) depth++
                contents.add(BookContent.Topic(label.text(), t, depth))
                labels.putIfAbsent(BookContent.key(t.path), label.text())
            }
        }
        searchPages.addAll(chapters)
        for (path in ids.values) if (
            pagePaths.contains(BookContent.key(path)) &&
                !path.equals(navigation) &&
                !searchPages.contains(path)
        )
            searchPages.add(path)
        for (path in chapters) if (!labels.containsKey(BookContent.key(path))) {
            val text =
                if (kindle && requireNotNull(entry(path)).length > BookContent.HTML_LIMIT) ""
                else Jsoup.parse(html(path)).title()
            labels.put(
                BookContent.key(path),
                if (text.isEmpty()) path.substring(path.lastIndexOf('/') + 1) else text,
            )
        }
    }

    @Throws(IOException::class)
    fun text(file: File) {
        if (file.length() > 64L * 1024 * 1024) throw IOException("book_limit")
        val head: ByteArray
        FileInputStream(file).use { `in` ->
            head = DocumentLoader.readHead(`in`, 32768)
        }
        var charset =
            if (!forcedEncoding.isEmpty()) forcedEncoding
            else ChmTextCodec.detect(head, "windows-1252")
        if (TextCodec.bom(head)) charset = TextCodec.encoding(head)
        if (file.length() > head.size && charset.equals("windows-1252", ignoreCase = true)) {
            var cut: Int = 1
            while (cut <= 3 && cut < head.size) {
                try {
                    TextCodec.decode(head.copyOf(head.size - cut), "UTF-8")
                    charset = "UTF-8"
                    break
                } catch (ignored: IOException) {}
                cut++
            }
        }
        InputStreamReader(FileInputStream(file), charset).use { reader ->
            val block: CharArray = CharArray(8192)
            val pending: StringBuilder = StringBuilder()
            var n: Int
            var part: Int = 0
            while ((reader.read(block).also { n = it }) != -1) {
                BookContent.check()
                pending.append(block, 0, n)
                while (pending.length >= 60000) {
                    var end: Int = pending.lastIndexOf("\n", 60000)
                    if (end < 30000) end = 60000
                    if (
                        end < pending.length &&
                            end > 0 &&
                            Character.isHighSurrogate(pending[end - 1]) &&
                            Character.isLowSurrogate(pending[end])
                    )
                        end--
                    writeText(++part, pending.substring(0, end))
                    pending.delete(0, end)
                }
            }
            if (pending.length > 0 || part == 0) writeText(++part, pending.toString())
        }
    }

    @Throws(IOException::class)
    fun writeText(number: Int, text: String) {
        var text = text
        if (text.startsWith("\uFEFF")) text = text.substring(1)
        var body = CodeRenderer.escape(text.replace("\r\n", "\n").replace('\r', '\n'))
        val paragraphs: StringBuilder = StringBuilder("<div class='plain-text'>")
        for (paragraph in body.split("\n\\s*\n".toRegex()).toTypedArray()) paragraphs
            .append("<p>")
            .append(paragraph)
            .append("</p>")
        body = paragraphs.append("</div>").toString()
        val path = String.format(Locale.ROOT, "/part-%05d.html", number)
        page(path, title + " · " + number, body, text)
    }

    @Throws(IOException::class)
    fun markdown(file: File) {
        MarkdownBook.read(this, decode(TextCodec.read(FileInputStream(file), 8 * 1024 * 1024)))
    }

    @Throws(IOException::class)
    fun markdownPage(number: Int, label: String, body: String, source: String) {
        val path = String.format(Locale.ROOT, "/chapter-%05d.html", number)
        val doc = Jsoup.parseBodyFragment(body)
        val used: MutableSet<String> = markdownIds
        for (h in doc.select("h1,h2,h3,h4,h5,h6")) {
            val headingText = MarkdownBook.visibleText(h)
            var slug =
                headingText
                    .lowercase(Locale.ROOT)
                    .replace("[^\\p{L}\\p{N}_ -]".toRegex(), "")
                    .replace(' ', '-')
            if (slug.isEmpty()) slug = "section"
            var id = slug
            var suffix: Int = 1
            while (!used.add(id)) id = slug + "-" + suffix++
            h.attr("id", id)
            markdownTargets.putIfAbsent(id, BookContent.Target(path, id))
            contents.add(
                BookContent.Topic(
                    headingText,
                    BookContent.Target(path, id),
                    h.tagName().substring(1).toInt() - 1,
                )
            )
        }
        MarkdownBook.blocks(doc)
        for (element in doc.select("[id]")) markdownTargets.putIfAbsent(
            element.id(),
            BookContent.Target(path, element.id()),
        )
        for (note in doc.select("[data-footnotes] li[id]")) {
            noteTargets.add(path + "#" + note.id())
            val copy = note.clone()
            copy.select("a[data-footnote-backref]").remove()
            noteText.put(path + "#" + note.id(), copy.text())
        }
        page(path, label, doc.body().html(), source)
    }

    @Throws(IOException::class)
    fun fb2(bytes: ByteArray) {
        val doc = xml(decode(bytes))
        val roots: MutableList<Element> = all(doc, "FictionBook")
        if (roots.isEmpty()) throw IOException("book_invalid")
        val root = roots.get(0)
        val description = child(root, "description")
        val info = if (description == null) null else child(description, "title-info")
        if (info != null) {
            val name = value(info, "book-title")
            if (!name.isEmpty()) title = name
            val names: MutableList<String> = ArrayList<String>()
            for (a in info.children()) if (local(a).equals("author")) {
                var nameText =
                    (value(a, "first-name") +
                            " " +
                            value(a, "middle-name") +
                            " " +
                            value(a, "last-name"))
                        .trim { it <= ' ' }
                        .replace(" +".toRegex(), " ")
                if (nameText.isEmpty()) nameText = value(a, "nickname")
                names.add(nameText)
            }
            author = names.joinToString(", ")
        }
        val images: MutableMap<String, String> = HashMap<String, String>()
        var imageNumber: Int = 0
        for (binary in all(root, "binary")) {
            BookContent.check()
            val mime = binary.attr("content-type")
            val extension =
                if (mime.contains("png")) "png"
                else if (mime.contains("svg")) "svg" else if (mime.contains("gif")) "gif" else "jpg"
            val path = "/images/" + (++imageNumber) + "." + extension
            val image: ByteArray
            try {
                image = Base64.getMimeDecoder().decode(binary.text())
            } catch (bad: IllegalArgumentException) {
                throw IOException("book_invalid", bad)
            }
            put(path, image)
            images.put(binary.id(), path)
        }
        if (info != null) {
            val cp = child(info, "coverpage")
            if (cp != null)
                for (img in all(cp, "image")) {
                    cover = images.getOrDefault(href(img).replaceFirst("^#".toRegex(), ""), "")
                    break
                }
        }
        val introductions: MutableMap<Element, MutableList<Element>> =
            IdentityHashMap<Element, MutableList<Element>>()
        val sections: MutableList<Element> = ArrayList<Element>()
        val notes: MutableList<Element> = ArrayList<Element>()
        for (body in root.children()) if (local(body).equals("body")) {
            val note: Boolean =
                body.attr("name").equals("notes", ignoreCase = true) ||
                    body.attr("name").equals("comments", ignoreCase = true)
            val children: MutableList<Element> = ArrayList<Element>()
            for (child in body.children()) if (local(child).equals("section")) children.add(child)
            if (children.isEmpty()) children.add(body)
            else if (!note) {
                val intro: MutableList<Element> = ArrayList<Element>()
                for (e in body.children()) if (!local(e).equals("section")) intro.add(e)
                introductions.put(children.get(0), intro)
            }
            (if (note) notes else sections).addAll(children)
        }
        val ids: MutableMap<String, BookContent.Target> = HashMap<String, BookContent.Target>()
        val paths: MutableMap<Element, String> = IdentityHashMap<Element, String>()
        var number: Int = 0
        for (section in sections) {
            val path = String.format(Locale.ROOT, "/chapter-%05d.html", ++number)
            paths.put(section, path)
            for (e in section.getAllElements()) if (!e.id().isEmpty())
                ids.put(e.id(), BookContent.Target(path, e.id()))
        }
        var noteNumber: Int = 0
        for (section in notes) {
            val path = "/note-" + (++noteNumber) + ".html"
            paths.put(section, path)
            for (e in section.getAllElements()) if (!e.id().isEmpty()) {
                val t = BookContent.Target(path, e.id())
                ids.put(e.id(), t)
                noteTargets.add(path + "#" + e.id())
                noteText.put(path + "#" + e.id(), section.text())
            }
        }
        for (section in sections) {
            val path = requireNotNull(paths[section])
            var label = value(section, "title")
            if (label.isEmpty()) label = title + " · " + (chapters.size + 1)
            val intro: StringBuilder = StringBuilder()
            for (e in introductions.getOrDefault(section, mutableListOf<Element>())) intro.append(
                fbHtml(e, images, ids, 0)
            )
            page(
                path,
                label,
                intro.toString() + fbHtml(section, images, ids, 0),
                section.outerHtml(),
            )
            for (sub in all(section, "section")) {
                val subTitle = value(sub, "title")
                if (!subTitle.isEmpty()) {
                    var depth: Int = 0
                    for (parent in sub.parents()) {
                        if (parent === section) break
                        if (local(parent).equals("section")) depth++
                    }
                    contents.add(
                        BookContent.Topic(
                            subTitle,
                            BookContent.Target(path, sub.id()),
                            if (sub === section) 0 else depth + 1,
                        )
                    )
                }
            }
        }
        for (note in notes) {
            val path = requireNotNull(paths[note])
            val body = fbHtml(note, images, ids, 0)
            put(
                path,
                ("<html><meta charset='utf-8'><body>" + body + "</body></html>").toByteArray(
                    StandardCharsets.UTF_8
                ),
            )
        }
    }

    @Throws(IOException::class)
    fun fbHtml(
        node: Node,
        images: MutableMap<String, String>,
        ids: MutableMap<String, BookContent.Target>,
        depth: Int,
    ): String {
        if (depth > 64) throw IOException("book_limit")
        if (node is TextNode) return CodeRenderer.escape(node.text())
        if (node !is Element) return ""
        BookContent.check()
        val tag = local(node)
        val mapped =
            when (tag) {
                "section",
                "body" -> "section"
                "title",
                "subtitle" -> "h2"
                "p" -> "p"
                "emphasis" -> "em"
                "strong" -> "strong"
                "strikethrough" -> "s"
                "cite",
                "epigraph" -> "blockquote"
                "code" -> "code"
                "sup",
                "sub",
                "table",
                "tr",
                "td",
                "th" -> tag
                "a" -> "a"
                else -> "div"
            }
        if (tag.equals("image")) {
            val src = images.get(href(node).replaceFirst("^#".toRegex(), ""))
            return if (src == null) "" else "<img src='" + CodeRenderer.escape(src) + "' alt=''>"
        }
        if (tag.equals("empty-line")) return "<br>"
        if (tag.equals("title") || tag.equals("subtitle"))
            return ("<h2" +
                (if (node.id().isEmpty()) "" else " id='" + CodeRenderer.escape(node.id()) + "'") +
                ">" +
                CodeRenderer.escape(node.text()) +
                "</h2>")
        val out: StringBuilder = StringBuilder("<" + mapped)
        if (!node.id().isEmpty())
            out.append(" id='").append(CodeRenderer.escape(node.id())).append("'")
        if (tag.equals("a")) {
            val ref = href(node)
            val t = if (ref.startsWith("#")) ids.get(ref.substring(1)) else null
            out.append(" href='")
                .append(CodeRenderer.escape(if (t == null) ref else url(t)))
                .append("'")
        }
        for (attr in mutableListOf<String>("colspan", "rowspan")) if (
            node.attr(attr).matches("[1-9][0-9]?".toRegex())
        )
            out.append(" ").append(attr).append("='").append(node.attr(attr)).append("'")
        out.append('>')
        for (child in node.childNodes()) out.append(fbHtml(child, images, ids, depth + 1))
        return out.append("</").append(mapped).append('>').toString()
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        if (zip != null)
            try {
                zip?.close()
            } catch (ignored: IOException) {}
        delete(data)
    }

    companion object {
        const val EXPANDED_LIMIT: Long = 128L * 1024 * 1024

        @JvmStatic
        fun format(name: String, mime: String): String {
            val ext = DocumentKind.extension(name)
            if (DocumentKind.richText(name, mime)) {
                if (
                    ext.equals("rtf") ||
                        mime.equals("application/rtf") ||
                        mime.equals("text/rtf") ||
                        mime.equals("application/x-rtf")
                )
                    return "rtf"
                return if (
                    ext.equals("fodt") ||
                        mime.equals("application/vnd.oasis.opendocument.text-flat-xml")
                )
                    "fodt"
                else "odt"
            }
            if (DocumentKind.word(name, mime))
                return if (
                    ext.equals("docx") ||
                        mime.equals(
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                        )
                )
                    "docx"
                else "doc"
            if (ext.equals("epub") || mime.equals("application/epub+zip")) return "epub"
            if (ext.equals("fb2") || mime.equals("application/x-fictionbook+xml")) return "fb2"
            if (ext.equals("zip") || ext.equals("fbz")) return "fb2zip"
            if (ext.equals("md") || ext.equals("markdown") || mime.equals("text/markdown"))
                return "md"
            return "txt"
        }

        @JvmStatic
        fun bounded(`in`: InputStream, limit: Int): InputStream {
            return object : FilterInputStream(`in`) {
                var remaining: Int = limit

                @Throws(IOException::class)
                override fun read(): Int {
                    BookContent.check()
                    val b: Int = super.read()
                    if (b >= 0 && --remaining < 0) throw IOException("book_limit")
                    return b
                }

                @Throws(IOException::class)
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    BookContent.check()
                    val n: Int = super.read(b, off, minOf(len, maxOf(1, remaining)))
                    if (
                        n > 0 &&
                            (n.let {
                                remaining -= it
                                remaining
                            }) < 0
                    )
                        throw IOException("book_limit")
                    return n
                }
            }
        }

        @JvmStatic
        @Throws(IOException::class)
        fun xml(content: String): Document {
            if (content.uppercase(Locale.ROOT).contains("<!ENTITY"))
                throw IOException("book_invalid")
            val doc = Jsoup.parse(content, "", org.jsoup.parser.Parser.xmlParser())
            if (doc.getAllElements().size > 100000) throw IOException("book_limit")
            return doc
        }

        @JvmStatic
        fun local(e: Element): String {
            val n = e.tagName()
            return n.substring(n.indexOf(':') + 1)
        }

        @JvmStatic
        fun all(root: Element, name: String): MutableList<Element> {
            val out: MutableList<Element> = ArrayList<Element>()
            for (e in root.getAllElements()) if (local(e).equals(name, ignoreCase = true))
                out.add(e)
            return out
        }

        @JvmStatic
        fun child(root: Element, name: String): Element? {
            for (e in root.children()) if (local(e).equals(name, ignoreCase = true)) return e
            return null
        }

        @JvmStatic
        fun value(root: Element, name: String): String {
            val e = child(root, name)
            return if (e == null) "" else e.text()
        }

        @JvmStatic
        fun href(e: Element): String {
            for (a in e.attributes()) if (a.key.equals("href") || a.key.endsWith(":href"))
                return a.value
            return ""
        }

        @JvmStatic
        fun plainHeading(h: org.commonmark.node.Node): String {
            val b: StringBuilder = StringBuilder()
            h.accept(
                object : org.commonmark.node.AbstractVisitor() {
                    override fun visit(text: org.commonmark.node.Text) {
                        b.append(text.getLiteral())
                    }

                    override fun visit(code: org.commonmark.node.Code) {
                        b.append(code.getLiteral())
                    }
                }
            )
            return b.toString()
        }

        @JvmStatic
        fun delete(dir: File) {
            val files = dir.listFiles()
            if (files != null) for (f in files) if (f.isFile()) f.delete()
            dir.delete()
        }
    }
}
