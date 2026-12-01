package app.reader404.storage

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

/** One binary ordering for SQLite and the UI, including arbitrarily long digit runs. */
internal object NaturalOrder {
    @JvmStatic
    fun key(name: String): ByteArray {
        val text = name.lowercase(Locale.ROOT)
        val out = ByteArrayOutputStream(text.length * 2)
        var at = 0
        while (at < text.length) {
            var cp = text.codePointAt(at)
            if (Character.digit(cp, 10) >= 0) {
                val digits = StringBuilder()
                while (at < text.length) {
                    cp = text.codePointAt(at)
                    val digit = Character.digit(cp, 10)
                    if (digit < 0) break
                    digits.append(('0'.code + digit).toChar())
                    at += Character.charCount(cp)
                }
                var first = 0
                while (first < digits.length - 1 && digits[first] == '0') first++
                out.write(1)
                integer(out, digits.length - first)
                for (i in first until digits.length) out.write(digits[i].code)
                out.write(0)
                integer(out, digits.length)
            } else {
                out.write(2)
                val bytes = String(Character.toChars(cp)).toByteArray(StandardCharsets.UTF_8)
                out.write(bytes, 0, bytes.size)
                out.write(0)
                at += Character.charCount(cp)
            }
        }
        return out.toByteArray()
    }

    private fun integer(out: ByteArrayOutputStream, value: Int) {
        for (shift in 24 downTo 0 step 8) out.write((value ushr shift) and 255)
    }

    @JvmStatic
    fun compare(a: String, b: String): Int {
        val left = key(a)
        val right = key(b)
        var value = 0
        for (i in 0 until minOf(left.size, right.size)) {
            if (left[i] != right[i]) {
                value = (left[i].toInt() and 255).compareTo(right[i].toInt() and 255)
                break
            }
        }
        if (value == 0) value = left.size.compareTo(right.size)
        return if (value != 0) value else a.compareTo(b)
    }
}
