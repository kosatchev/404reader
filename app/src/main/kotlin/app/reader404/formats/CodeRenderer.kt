package app.reader404.formats

import app.reader404.reader.AppPalette

import java.io.IOException
import java.lang.InterruptedException
import java.lang.StringBuilder
import java.lang.Thread
import java.nio.charset.StandardCharsets
import java.util.regex.Pattern
import kotlin.math.*

internal object CodeRenderer {
    fun pageText(text: String, palette: AppPalette): String =
        "<!doctype html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>" +
        "<style>body{margin:0;padding:16px;background:${AppPalette.css(palette.codeBackground)};color:${AppPalette.css(palette.codeText)}}" +
        "pre{margin:0;white-space:pre;overflow-wrap:normal;font:16px/1.5 sans-serif}body.code-wrap pre{white-space:pre-wrap;overflow-wrap:anywhere}</style></head><body class='code-wrap'><pre>" +
        escape(text) + "</pre></body></html>"

    @JvmField
    val TOKENS: Pattern =
        Pattern.compile(
            ("(&lt;!--.*?--&gt;|/\\*.*?\\*/|//[^\\r" +
                "\\n" +
                "]*|&quot;.*?&quot;|&#39;.*?&#39;|&lt;/?[\\w:-]+|\\b(?:const|let|var|function|return|if|else|true|false|null|class|import|export|new|async|await)\\b|\\b\\d+(?:\\.\\d+)?\\b)"),
            Pattern.DOTALL,
        )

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
            var text: String = CodeRenderer.escape(line)
            if (highlight)
                text = CodeRenderer.TOKENS.matcher(text).replaceAll("<span class='token'>$1</span>")
            b.append("<span class='line'>").append(text).append("</span>")
        }
        return b.append("</pre></body></html>").toString()
    }
}
