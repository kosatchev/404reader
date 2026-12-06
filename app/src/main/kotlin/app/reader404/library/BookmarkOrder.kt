package app.reader404.library

import app.reader404.storage.NaturalOrder

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/** A total reading order shared by SQLite windows, next/previous and the UI. */
internal object BookmarkOrder {
    private val numericAnchor = Regex("[0-9]+")

    fun key(mark: ReadingBookmark): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            val ref = mark.ref
            out.writeByte(if (mark.sequence >= 0) 0 else 1)
            if (mark.sequence >= 0) out.number(mark.sequence)
            out.natural(ref.chmPath)
            out.number(ref.pdfPage)
            val part = if (ref.pageHalf == 0) 0 else 1 + ref.pageHalfOrder
            out.writeByte(part * 2 + if (mark.source) 1 else 0)
            when {
                mark.kind == "media" -> out.writeLong(ref.videoPosition xor Long.MIN_VALUE)
                mark.source -> {
                    out.number(mark.line)
                    out.fraction(ref.codeY)
                }
                else -> {
                    val numeric = ref.bookAnchor.matches(numericAnchor)
                    out.writeByte(if (numeric) 0 else 1)
                    if (numeric) {
                        out.natural(ref.bookAnchor)
                        out.fraction(ref.bookOffset)
                    }
                    out.fraction(ref.bookProgress)
                    out.fraction(ref.y)
                    if (!numeric) {
                        out.natural(ref.bookAnchor)
                        out.fraction(ref.bookOffset)
                    }
                }
            }
        }
        return bytes.toByteArray()
    }

    fun compare(a: ReadingBookmark, b: ReadingBookmark): Int {
        val left = key(a)
        val right = key(b)
        for (i in 0 until minOf(left.size, right.size)) {
            val result = (left[i].toInt() and 255).compareTo(right[i].toInt() and 255)
            if (result != 0) return result
        }
        val length = left.size.compareTo(right.size)
        return if (length != 0) length else a.id.compareTo(b.id)
    }

    private fun DataOutputStream.number(value: Int) = writeInt(value xor Int.MIN_VALUE)

    private fun DataOutputStream.fraction(value: Float) {
        val bits = java.lang.Float.floatToIntBits(value)
        writeInt(if (bits < 0) bits.inv() else bits xor Int.MIN_VALUE)
    }

    private fun DataOutputStream.natural(value: String) {
        // Escape the bytes and terminate the component, preserving prefix order.
        for (byte in NaturalOrder.key(value)) {
            writeByte(1)
            writeByte(byte.toInt())
        }
        writeByte(0)
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            writeByte(1)
            writeByte(byte.toInt())
        }
        writeByte(0)
    }
}
