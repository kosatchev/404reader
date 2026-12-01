package app.reader404.reader

import app.reader404.ReadingTheme

import android.content.SharedPreferences
import kotlin.math.*

internal object BookStyle {
    @JvmStatic
    fun css(prefs: SharedPreferences, palette: AppPalette, book: Boolean): String {
        var palette: AppPalette = palette
        palette = ReadingTheme.selected(prefs).palette(palette)
        val fonts: Array<String> = arrayOf<String>("inherit", "sans-serif", "serif", "monospace")
        val family: Int = max(0, min(3, prefs.getInt("book_font", if (book) 2 else 0)))
        val margin: Int = max(0, min(48, prefs.getInt("book_margin", if (book) 16 else 8)))
        val height: Int =
            max(120, min(220, prefs.getInt("book_line_height", if (book) 165 else 150)))
        val color: String =
            if (book)
                ("html,body{background:" +
                    AppPalette.css(palette.background) +
                    "!important;color:" +
                    AppPalette.css(palette.foreground) +
                    "!important}body" +
                    " *{background-color:transparent!important;color:inherit!important}body a{color:" +
                    AppPalette.css(palette.accent) +
                    "!important}")
            else ""
        val font: String =
            if (family > 0)
                ("body,body p,body li,body td,body th,body h1,body h2,body h3,body h4,body h5,body" +
                    " h6{font-family:" +
                    fonts[family] +
                    "!important}pre,code{font-family:monospace!important}")
            else ""
        return (color +
            font +
            "body{margin:" +
            margin +
            "px!important;line-height:" +
            (height / 100f) +
            "!important;" +
            (if (family > 0) "font-family:" + fonts[family] + "!important;" else "") +
            "}p,li{line-height:" +
            (height / 100f) +
            "!important}p{text-align:" +
            (if (prefs.getBoolean("book_justify", false)) "justify" else "start") +
            "!important;text-indent:" +
            (if (prefs.getBoolean("book_indent", false)) "1.2em" else "0") +
            "!important}img,svg,video{max-width:100%;height:auto}pre{overflow:auto;white-space:pre}table{max-width:100%;display:block;overflow:auto}.plain-text" +
            " p{white-space:pre-wrap;overflow-wrap:anywhere}.stanza{white-space:pre-line}blockquote{margin-inline:1em}sup{line-height:0}")
    }
}
