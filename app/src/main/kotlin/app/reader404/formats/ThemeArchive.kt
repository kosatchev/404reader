package app.reader404.formats

import app.reader404.reader.ReadingStyle

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.regex.Pattern

/** Theme HTML MIME parts in a private copy, retaining binary resources byte for byte. */
internal object ThemeArchive {
    @JvmStatic
    fun header(headers: String, name: String): String {
        val match =
            Pattern.compile("(?im)^" + Pattern.quote(name) + ":[ \\t]*(.*(?:\\r?\\n[ \\t]+.*)*)")
                .matcher(headers)
        return if (match.find())
            match.group(1)!!.replace(Regex("\\r?\\n[ \\t]+"), " ").trim { it <= ' ' }
        else ""
    }

    @JvmStatic
    fun charset(type: String): String? {
        val match = Pattern.compile("(?i)charset\\s*=\\s*(?:\"([^\"]+)\"|([^;\\s]+))").matcher(type)
        return if (match.find()) match.group(1) ?: match.group(2) else null
    }

    @JvmStatic
    @Throws(IOException::class)
    fun quotedPrintable(input: String): ByteArray {
        val output = ByteArrayOutputStream()
        var i = 0
        while (i < input.length) {
            val char = input[i]
            if (char != '=') {
                output.write(char.code)
                i++
                continue
            }
            if (i + 1 < input.length && input[i + 1] == '\n') {
                i += 2
                continue
            }
            if (i + 2 < input.length && input[i + 1] == '\r' && input[i + 2] == '\n') {
                i += 3
                continue
            }
            if (i + 2 >= input.length) throw IOException("archive")
            val a = Character.digit(input[++i], 16)
            val b = Character.digit(input[++i], 16)
            if (a < 0 || b < 0) throw IOException("archive")
            output.write(a * 16 + b)
            i++
        }
        return output.toByteArray()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun apply(source: ByteArray, style: ReadingStyle): ByteArray {
        val original = String(source, StandardCharsets.ISO_8859_1)
        var headerEnd = original.indexOf("\r\n\r\n")
        if (headerEnd < 0) headerEnd = original.indexOf("\n\n")
        if (headerEnd < 0) return source
        val boundary =
            Pattern.compile("(?i)boundary\\s*=\\s*(?:\"([^\"]+)\"|([^;\\s]+))")
                .matcher(header(original.substring(0, headerEnd), "Content-Type"))
        if (!boundary.find()) return source
        val value = boundary.group(1) ?: boundary.group(2)
        val marker =
            Pattern.compile("(?m)^--" + Pattern.quote(value) + "(?:--)?[ \\t]*\\r?$")
                .matcher(original)
        val begin = ArrayList<Int>()
        val end = ArrayList<Int>()
        while (marker.find()) {
            begin.add(marker.start())
            end.add(marker.end())
        }
        val result = StringBuilder(original.length)
        var previous = 0
        for (i in 0 until begin.size - 1) {
            result.append(original, previous, end[i])
            result.append(part(original.substring(end[i], begin[i + 1]), style))
            previous = begin[i + 1]
        }
        result.append(original.substring(previous))
        return result.toString().toByteArray(StandardCharsets.ISO_8859_1)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun part(part: String, style: ReadingStyle): String {
        val skip =
            when {
                part.startsWith("\r\n") -> 2
                part.startsWith("\n") -> 1
                else -> 0
            }
        var split = part.indexOf("\r\n\r\n", skip)
        var separator = 4
        if (split < 0) {
            split = part.indexOf("\n\n", skip)
            separator = 2
        }
        if (split < 0) return part
        var headers = part.substring(skip, split)
        val type = header(headers, "Content-Type")
        if (!type.matches(Regex("(?is)^(?:text/html|application/xhtml\\+xml)(?:;.*)?$")))
            return part
        val transfer = header(headers, "Content-Transfer-Encoding").lowercase(Locale.ROOT)
        val body = part.substring(split + separator)
        try {
            val decoded =
                when (transfer) {
                    "base64" -> Base64.getMimeDecoder().decode(body)
                    "quoted-printable" -> quotedPrintable(body)
                    "",
                    "7bit",
                    "8bit",
                    "binary" -> body.toByteArray(StandardCharsets.ISO_8859_1)
                    else -> throw IOException("archive")
                }
            if (decoded.size > BookContent.HTML_LIMIT) return part
            val rendered = style.html(TextCodec.decode(decoded, charset(type)))
            headers =
                headers
                    .replace(
                        Regex("(?im)^Content-Type:[^\\r\\n]*(?:\\r?\\n[ \\t]+[^\\r\\n]*)*\\r?\\n?"),
                        "",
                    )
                    .replace(
                        Regex(
                            "(?im)^Content-Transfer-Encoding:[^\\r\\n]*(?:\\r?\\n[ \\t]+[^\\r\\n]*)*\\r?\\n?"
                        ),
                        "",
                    )
                    .trimEnd { Character.isWhitespace(it) }
            return "\r\n" +
                headers +
                "\r\nContent-Type: text/html; charset=UTF-8\r\n" +
                "Content-Transfer-Encoding: base64\r\n\r\n" +
                Base64.getMimeEncoder(76, byteArrayOf('\r'.code.toByte(), '\n'.code.toByte()))
                    .encodeToString(rendered.toByteArray(StandardCharsets.UTF_8)) +
                "\r\n"
        } catch (_: IllegalArgumentException) {
            return part
        } catch (_: IOException) {
            return part
        }
    }
}
