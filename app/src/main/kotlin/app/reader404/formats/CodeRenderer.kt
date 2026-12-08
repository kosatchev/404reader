package app.reader404.formats

import app.reader404.reader.AppPalette

import java.io.IOException
import java.lang.InterruptedException
import java.lang.StringBuilder
import java.lang.Thread
import java.nio.charset.StandardCharsets

internal object CodeRenderer {
    fun pageText(text: String, palette: AppPalette): String {
        val display = text.replace("\r\n", "\n").replace('\r', '\n')
        if (display.count { it == '\n' } >= 20000) throw IOException("limit")
        val lines = StringBuilder(display.length + 256)
        display.split('\n').forEachIndexed { index, line ->
            checkpoint(0)
            if (index > 0) lines.append('\n')
            lines.append("<span class='line'>").append(escape(line)).append("</span>")
        }
        return "<!doctype html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>" +
        "<style>body{margin:0;padding:16px;background:${AppPalette.css(palette.codeBackground)};color:${AppPalette.css(palette.codeText)}}" +
        "pre{margin:0;white-space:pre;overflow-wrap:normal;font:16px/1.5 sans-serif}body.code-wrap pre{white-space:pre-wrap;overflow-wrap:anywhere}.line{white-space:inherit}.line:empty{display:inline-block;height:1.5em}</style></head><body class='code-wrap'><pre>" +
        lines + "</pre></body></html>"
    }

    private val keywords = setOf("const", "let", "var", "function", "return", "if", "else",
        "true", "false", "null", "class", "import", "export", "new", "async", "await")

    private fun checkpoint(index: Int) {
        if (index and 1023 == 0 && Thread.interrupted()) throw InterruptedException()
    }

    private fun StringBuilder.escaped(text: CharSequence, from: Int, end: Int) {
        for (i in from until end) {
            checkpoint(i)
            when (val c = text[i]) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(c)
            }
        }
    }

    /** Each source character is visited a bounded number of times, including unfinished tokens. */
    internal fun highlightedLine(text: CharSequence): String {
        val out = StringBuilder(text.length)
        var at = 0
        fun starts(value: String): Boolean = at + value.length <= text.length &&
            value.indices.all { text[at + it] == value[it] }
        fun word(c: Char) = c.isLetterOrDigit() || c == '_' || c == '$'
        fun tag(c: Char) = c.isLetterOrDigit() || c == '_' || c == ':' || c == '-'
        fun delimited(prefix: Int, closing: String) {
            at += prefix
            while (at < text.length) {
                checkpoint(at)
                if (starts(closing)) { at += closing.length; return }
                at++
            }
        }
        while (at < text.length) {
            checkpoint(at)
            val start = at
            val c = text[at]
            var token = true
            when {
                starts("<!--") -> delimited(4, "-->")
                starts("/*") -> delimited(2, "*/")
                starts("//") -> at = text.length
                c == '"' || c == '\'' -> {
                    at++
                    while (at < text.length) {
                        checkpoint(at)
                        val next = text[at++]
                        if (next == '\\' && at < text.length) { checkpoint(at); at++ }
                        else if (next == c) break
                    }
                }
                c == '<' -> {
                    at++
                    if (at < text.length && text[at] == '/') at++
                    val name = at
                    while (at < text.length && tag(text[at])) { checkpoint(at); at++ }
                    if (at == name) { at = start + 1; token = false }
                }
                c in '0'..'9' -> {
                    while (at < text.length && text[at] in '0'..'9') { checkpoint(at); at++ }
                    if (at + 1 < text.length && text[at] == '.' && text[at + 1] in '0'..'9') {
                        at++
                        while (at < text.length && text[at] in '0'..'9') { checkpoint(at); at++ }
                    }
                    if (at < text.length && word(text[at])) {
                        while (at < text.length && word(text[at])) { checkpoint(at); at++ }
                        token = false
                    }
                }
                word(c) -> {
                    do { checkpoint(at); at++ } while (at < text.length && word(text[at]))
                    token = text.subSequence(start, at).toString() in keywords
                }
                else -> { at++; token = false }
            }
            if (token) out.append("<span class='token'>")
            out.escaped(text, start, at)
            if (token) out.append("</span>")
        }
        return out.toString()
    }

    @JvmStatic
    fun escape(s: String): String {
        return s.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")
    }

    @Throws(InterruptedException::class, IOException::class)
    @JvmStatic
    fun render(source: String, dark: Boolean): String {
        return CodeRenderer.render(source, AppPalette.forMode(dark))
    }

    @Throws(InterruptedException::class, IOException::class)
    @JvmStatic
    fun render(source: String, palette: AppPalette): String {
        checkpoint(0)
        val display: String = source.replace("\r\n", "\n").replace("\r", "\n")
        val lines: Long =
            display
                .chars()
                .filter(java.util.function.IntPredicate { c: Int -> c == '\n'.code })
                .count() + 1
        if (lines > 20000) throw IOException("limit")
        val highlight: Boolean =
            source.toByteArray(StandardCharsets.UTF_8).size <= TextCodec.HIGHLIGHT_LIMIT &&
                lines <= 4000
        val b: StringBuilder = StringBuilder(source.length * 2)
        b.append(
                "<!doctype html><html><head><meta charset='utf-8'><meta name='viewport'" +
                    " content='width=device-width,initial-scale=1'><style>"
            )
            .append("body{margin:0;background:")
            .append(AppPalette.css(palette.codeBackground))
            .append(";color:")
            .append(AppPalette.css(palette.codeText))
            .append(
                (";font:14px/1.65 monospace;--code-digits:" +
                    lines.toString().length +
                    "ch}pre{margin:0;padding:12px 16px 40px calc(var(--code-digits,5ch) +" +
                    " 32px);counter-reset:line;tab-size:4;min-width:max-content}" +
                    " .line{display:block;min-height:1.65em;position:relative;counter-increment:line}.line:before{content:counter(line);position:absolute;right:calc(100%" +
                    " + 16px);width:var(--code-digits,5ch);white-space:nowrap!important;overflow-wrap:normal!important;word-break:normal!important;text-align:right;color:")
            )
            .append(AppPalette.css(palette.codeLine))
            .append(";user-select:none;-webkit-user-select:none} .token{color:")
            .append(AppPalette.css(palette.codeToken))
            .append("}::selection{background:")
            .append(AppPalette.css(palette.selectionBackground))
            .append(";color:")
            .append(AppPalette.css(palette.selectionText))
            .append("}")
            .append(CodeStyles.CSS)
            .append("</style></head><body><pre>")
        // Text stays literal; generated markup cannot execute source content.
        for (line in display.split('\n')) {
            if (Thread.interrupted()) throw InterruptedException()
            b.append("<span class='line'>")
            if (highlight) b.append(highlightedLine(line)) else b.escaped(line, 0, line.length)
            b.append("</span>")
        }
        return b.append("</pre></body></html>").toString()
    }
}
