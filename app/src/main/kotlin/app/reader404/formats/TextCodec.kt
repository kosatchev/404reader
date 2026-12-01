package app.reader404.formats

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.lang.Exception
import java.lang.Thread
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.regex.Matcher
import java.util.regex.Pattern
import kotlin.math.*

internal object TextCodec {
    @JvmField val SOURCE_LIMIT: Int = 2 * 1024 * 1024
    @JvmField val HIGHLIGHT_LIMIT: Int = 128 * 1024
    @JvmField val ARCHIVE_LIMIT: Int = 32 * 1024 * 1024

    @JvmStatic
    fun encoding(b: ByteArray): String {
        if (b.size >= 3 && b[0] == 0xef.toByte() && b[1] == 0xbb.toByte() && b[2] == 0xbf.toByte())
            return "UTF-8"
        if (b.size >= 2 && b[0] == 0xff.toByte() && b[1] == 0xfe.toByte()) return "UTF-16LE"
        if (b.size >= 2 && b[0] == 0xfe.toByte() && b[1] == 0xff.toByte()) return "UTF-16BE"
        val declared: String? = TextCodec.declaredEncoding(b)
        return if (declared == null) "UTF-8" else declared
    }

    @JvmStatic
    fun bom(b: ByteArray): Boolean {
        return b.size >= 2 &&
            ((b[0] == 0xff.toByte() && b[1] == 0xfe.toByte()) ||
                (b[0] == 0xfe.toByte() && b[1] == 0xff.toByte())) ||
            b.size >= 3 && b[0] == 0xef.toByte() && b[1] == 0xbb.toByte() && b[2] == 0xbf.toByte()
    }

    @JvmStatic
    fun declaredEncoding(b: ByteArray): String? {
        val head: String = String(b, 0, min(b.size, 8192), StandardCharsets.ISO_8859_1)
        val css: Matcher = Pattern.compile("(?is)^\\s*@charset\\s+[\"']([^\"']+)").matcher(head)
        if (css.find())
            try {
                return Charset.forName(css.group(1)).name()
            } catch (ignored: Exception) {}
        val m: Matcher =
            Pattern.compile(
                    "(?is)(?:<meta\\b[^>]*?charset\\s*=\\s*[\"']?\\s*|<\\?xml\\b[^>]*?encoding\\s*=\\s*[\"'])([a-zA-Z0-9_:-]+)"
                )
                .matcher(head)
        if (m.find())
            try {
                return Charset.forName(m.group(1)).name()
            } catch (ignored: Exception) {}
        return null
    }

    @JvmOverloads
    @Throws(IOException::class)
    @JvmStatic
    fun decode(bytes: ByteArray, declared: String? = null): String {
        try {
            val bom: Boolean =
                bytes.size >= 2 &&
                    ((bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte()) ||
                        (bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte())) ||
                    bytes.size >= 3 &&
                        bytes[0] == 0xef.toByte() &&
                        bytes[1] == 0xbb.toByte() &&
                        bytes[2] == 0xbf.toByte()
            val charset: String =
                if (declared != null && !declared.isEmpty() && !bom) declared
                else TextCodec.encoding(bytes)
            val s: String =
                Charset.forName(charset)
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            return if (s.startsWith("\uFEFF")) s.substring(1) else s
        } catch (e: Exception) {
            throw IOException("encoding", e)
        }
    }

    @Throws(IOException::class)
    @JvmStatic
    fun read(`in`: InputStream, limit: Int): ByteArray {
        `in`.use {
            ByteArrayOutputStream().use { out ->
                val b: ByteArray = ByteArray(16384)
                var n: Int
                var total: Int = 0
                while ((`in`.read(b).also { n = it }) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw InterruptedIOException()
                    total += n
                    if (total > limit) throw IOException("limit")
                    out.write(b, 0, n)
                }
                return out.toByteArray()
            }
        }
    }

    @JvmStatic
    fun isArchive(b: ByteArray): Boolean {
        val s: String = String(b, StandardCharsets.ISO_8859_1)
        var end: Int = s.indexOf("\r\n\r\n")
        if (end < 0) end = s.indexOf("\n\n")
        if (end < 0 || end > 65536) return false
        val head: String = s.substring(0, end)
        if (!Pattern.compile("(?is)content-type:\\s*multipart/related\\b").matcher(head).find())
            return false
        val m: Matcher =
            Pattern.compile("(?is)boundary\\s*=\\s*(?:\"([^\"]+)\"|([^;\\s]+))").matcher(head)
        if (!m.find()) return false
        val boundary: String = (m.group(1) ?: m.group(2))!!
        return s.contains("--" + boundary + "--") &&
            Pattern.compile("(?im)^Content-Type:\\s*(text/html|application/xhtml\\+xml)\\b")
                .matcher(s.substring(end))
                .find()
    }

    @JvmStatic
    fun localDependencies(text: String): Boolean {
        val m: Matcher =
            Pattern.compile("(?is)(?:src|href|poster)\\s*=\\s*[\"']([^\"']+)").matcher(text)
        while (m.find()) {
            val p: String = m.group(1)!!.trim { it <= ' ' }
            if (
                !p.isEmpty() &&
                    !p.startsWith("#") &&
                    !p.startsWith("//") &&
                    !p.matches("(?i)^[a-z][a-z0-9+.-]*:.*".toRegex())
            )
                return true
        }
        return false
    }
}
