package app.reader404.formats

import app.reader404.reader.DocumentKind

import android.graphics.BitmapFactory
import java.io.IOException
import java.io.InterruptedIOException
import java.io.StringReader
import java.util.Locale
import javax.xml.parsers.SAXParserFactory
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

/** Shared bounded RTF/OpenDocument resources without desktop APIs. */
internal object OfficeDocument {
    const val INPUT_LIMIT = 32 * 1024 * 1024
    const val IMAGE_LIMIT = 8 * 1024 * 1024

    @JvmStatic fun format(format: String): Boolean = format in setOf("rtf", "odt", "fodt")

    @JvmStatic
    @Throws(IOException::class)
    fun xml(bytes: ByteArray): Document {
        val text = TextCodec.decode(bytes, TextCodec.encoding(bytes))
        val upper = text.uppercase(Locale.ROOT)
        if ("<!DOCTYPE" in upper || "<!ENTITY" in upper) throw IOException("document_invalid")
        try {
            val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
            factory
                .newSAXParser()
                .parse(
                    InputSource(StringReader(text)),
                    object : DefaultHandler() {
                        var depth = 0
                        var nodes = 0
                        var chars = 0

                        override fun startElement(
                            uri: String,
                            local: String,
                            name: String,
                            attrs: Attributes,
                        ) {
                            depth++
                            nodes++
                            if (
                                depth > 64 ||
                                    nodes > 100_000 ||
                                    Thread.currentThread().isInterrupted
                            )
                                throw SAXException("document_limit")
                        }

                        override fun endElement(uri: String, local: String, name: String) {
                            depth--
                        }

                        override fun characters(data: CharArray, start: Int, length: Int) {
                            chars += length
                            if (chars > 16 * 1024 * 1024 || Thread.currentThread().isInterrupted)
                                throw SAXException("document_limit")
                        }

                        override fun error(error: SAXParseException) {
                            throw error
                        }

                        override fun fatalError(error: SAXParseException) {
                            throw error
                        }
                    },
                )
        } catch (invalid: Exception) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            throw IOException(
                if (invalid.message == "document_limit") "document_limit" else "document_invalid",
                invalid,
            )
        }
        return EbookBook.xml(text)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun image(
        book: EbookBook,
        bytes: ByteArray,
        extension: String,
        number: Int,
        alt: String,
    ): Element {
        if (bytes.size > IMAGE_LIMIT || number > 2048) throw IOException("document_limit")
        val ext = extension.lowercase(Locale.ROOT)
        if (ext !in setOf("png", "jpg", "jpeg", "gif", "webp", "svg")) {
            val label = alt.ifBlank { WordDocx.label("Рисунок", "Drawing") }
            return Element("span").addClass("word-missing-image").text("[" + label + "]")
        }
        if (ext != "svg") {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (
                bounds.outWidth > 0 &&
                    bounds.outHeight > 0 &&
                    bounds.outWidth.toLong() * bounds.outHeight > 64L * 1024 * 1024
            )
                throw IOException("document_limit")
        } else xml(bytes)
        val path = "/office-images/" + number + "." + ext
        book.put(path, bytes)
        book.mediaTypes[BookContent.key(path)] = DocumentKind.mime(path)
        return Element("img")
            .attr("src", path)
            .attr("alt", alt)
            .attr("loading", "lazy")
            .attr("decoding", "async")
    }

    @JvmStatic
    @Throws(IOException::class)
    fun notes(book: EbookBook, notes: Map<String, Element>) {
        if (notes.isEmpty()) return
        val path = "/office-notes.html"
        val body = Element("div").addClass("word-document")
        body.appendElement("h1").text(WordDocx.label("Примечания", "Notes"))
        for ((id, content) in notes) {
            val section = body.appendElement("section").id(id)
            section.appendChild(content)
            book.noteTargets.add(path + "#" + id)
            book.noteText[path + "#" + id] = section.text()
        }
        book.page(path, WordDocx.label("Примечания", "Notes"), body.outerHtml(), null)
    }

    @JvmStatic
    fun number(value: String, defaultValue: Int, max: Int): Int =
        try {
            maxOf(0, minOf(max, value.toInt()))
        } catch (_: NumberFormatException) {
            defaultValue
        }
}
