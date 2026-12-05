package app.reader404.media

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.Base64

/** Bounded container inspection, without decoding pixels or opening the resource twice. */
internal object ImageMotion {
    enum class Kind(val code: Int) { UNKNOWN(0), STATIC(1), ANIMATED(2) }
    data class Probe(val stream: InputStream, val kind: Kind)
    const val LIMIT = 65536

    fun probe(input: InputStream): Probe {
        val buffered = BufferedInputStream(input, 4096)
        buffered.mark(LIMIT + 1)
        val kind = try { detect(Head(buffered)) } catch (_: IOException) { Kind.UNKNOWN }
        buffered.reset()
        buffered.mark(0) // The consumer never rewinds; do not retain/expand the probe buffer.
        return Probe(buffered, kind)
    }

    fun dataUri(value: String): Kind {
        val comma = value.indexOf(',')
        if (comma !in 1..128 || !value.startsWith("data:", true) ||
            !value.substring(0, comma).endsWith(";base64", true)) return Kind.UNKNOWN
        val encoded = value.substring(comma + 1, minOf(value.length, comma + 1 + LIMIT / 3 * 4))
        return try { probe(ByteArrayInputStream(Base64.getMimeDecoder().decode(encoded))).kind }
        catch (_: IllegalArgumentException) { Kind.UNKNOWN }
    }

    private class Head(val input: InputStream) {
        var used = 0
        fun bytes(size: Int): ByteArray {
            if (size < 0 || size > LIMIT - used) throw EOFException()
            val result = ByteArray(size)
            var offset = 0
            while (offset < size) {
                val count = input.read(result, offset, size - offset)
                if (count < 0) throw EOFException()
                if (count == 0) throw IOException("No input progress")
                offset += count; used += count
            }
            return result
        }
        fun byte() = bytes(1)[0].toInt() and 255
        fun tag() = String(bytes(4), Charsets.ISO_8859_1)
        fun uint(little: Boolean = false) = number(bytes(4), 0, little)
        fun skip(size: Long) {
            if (size < 0 || size > LIMIT - used) throw EOFException()
            var left = size.toInt()
            while (left > 0) { val take = minOf(4096, left); bytes(take); left -= take }
        }
    }
    private fun number(bytes: ByteArray, start: Int, little: Boolean = false): Long {
        var value = 0L
        for (i in 0..3) value = (value shl 8) or
            (bytes[start + if (little) 3 - i else i].toLong() and 255)
        return value
    }
    private fun detect(head: Head): Kind {
        val first = head.bytes(12)
        val text = String(first, Charsets.ISO_8859_1)
        return when {
            first.copyOfRange(0, 8).contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)) -> png(head, first)
            text.startsWith("GIF87a") || text.startsWith("GIF89a") -> gif(head, first)
            text.startsWith("RIFF") && text.substring(8) == "WEBP" -> webp(head)
            text.substring(4, 8) == "ftyp" -> avif(head, first)
            first[0].toInt() and 255 == 255 && first[1].toInt() and 255 == 216 -> Kind.STATIC
            text.startsWith("BM") -> Kind.STATIC
            else -> Kind.UNKNOWN
        }
    }
    // https://www.w3.org/TR/png/ : acTL precedes the first IDAT.
    private fun png(head: Head, first: ByteArray): Kind {
        if (number(first, 8) != 13L || head.tag() != "IHDR") return Kind.UNKNOWN
        head.skip(17)
        while (true) {
            val size = head.uint(); val tag = head.tag()
            when (tag) {
                "IDAT" -> return Kind.STATIC
                "acTL" -> {
                    if (size != 8L || head.uint() == 0L) return Kind.UNKNOWN
                    head.skip(8) // Play count and CRC.
                    return Kind.ANIMATED
                }
                "IEND" -> return Kind.UNKNOWN
                else -> head.skip(size + 4)
            }
        }
    }
    // https://developers.google.com/speed/webp/docs/riff_container
    private fun webp(head: Head): Kind {
        val tag = head.tag(); val size = head.uint(true)
        return when (tag) {
            "VP8X" -> if (size != 10L) Kind.UNKNOWN else
                if (head.bytes(10)[0].toInt() and 2 != 0) Kind.ANIMATED else Kind.STATIC
            "VP8 ", "VP8L" -> if (size > 0) Kind.STATIC else Kind.UNKNOWN
            else -> Kind.UNKNOWN
        }
    }
    // https://aomediacodec.github.io/av1-avif/ : avis identifies image sequences.
    private fun avif(head: Head, first: ByteArray): Kind {
        var size = number(first, 0)
        val major: String
        if (size == 1L) {
            if (number(first, 8) != 0L) return Kind.UNKNOWN
            size = head.uint()
            major = head.tag()
        } else major = String(first, 8, 4, Charsets.ISO_8859_1)
        head.skip(4) // Minor version.
        if (size < head.used || size > LIMIT || (size - head.used) % 4 != 0L) return Kind.UNKNOWN
        var image = major == "avif"
        var sequence = major == "avis"
        while (head.used < size) {
            when (head.tag()) { "avif" -> image = true; "avis" -> sequence = true }
        }
        return if (sequence) Kind.ANIMATED else if (image) Kind.STATIC else Kind.UNKNOWN
    }
    private fun gif(head: Head, first: ByteArray): Kind {
        head.skip(1) // Last logical-screen byte.
        val packed = first[10].toInt() and 255
        if (packed and 128 != 0) head.skip((3 shl ((packed and 7) + 1)).toLong())
        var frames = 0
        fun blocks() { while (true) { val size = head.byte(); if (size == 0) break; head.skip(size.toLong()) } }
        while (true) when (head.byte()) {
            0x21 -> { head.skip(1); blocks() }
            0x2c -> {
                val descriptor = head.bytes(9); val flags = descriptor[8].toInt() and 255
                if (flags and 128 != 0) head.skip((3 shl ((flags and 7) + 1)).toLong())
                head.skip(1); blocks()
                if (++frames >= 2) return Kind.ANIMATED
            }
            0x3b -> return if (frames == 1) Kind.STATIC else Kind.UNKNOWN
            else -> return Kind.UNKNOWN
        }
    }
}
