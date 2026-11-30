package app.reader404;

import android.content.SharedPreferences;

/** Only reader-controlled values enter CSS; authored source is retained separately. */
final class BookStyle {
  static String css(SharedPreferences prefs, AppPalette palette, boolean book) {
    palette = ReadingTheme.selected(prefs).palette(palette);
    String[] fonts = {"inherit", "sans-serif", "serif", "monospace"};
    int family = Math.max(0, Math.min(3, prefs.getInt("book_font", book ? 2 : 0)));
    int margin = Math.max(0, Math.min(48, prefs.getInt("book_margin", book ? 16 : 8))),
        height = Math.max(120, Math.min(220, prefs.getInt("book_line_height", book ? 165 : 150)));
    String color =
        book
            ? "html,body{background:"
                + AppPalette.css(palette.background())
                + "!important;color:"
                + AppPalette.css(palette.foreground())
                + "!important}body"
                + " *{background-color:transparent!important;color:inherit!important}body a{color:"
                + AppPalette.css(palette.accent())
                + "!important}"
            : "";
    String font =
        family > 0
            ? "body,body p,body li,body td,body th,body h1,body h2,body h3,body h4,body h5,body"
                + " h6{font-family:"
                + fonts[family]
                + "!important}pre,code{font-family:monospace!important}"
            : "";
    return color
        + font
        + "body{margin:"
        + margin
        + "px!important;line-height:"
        + (height / 100f)
        + "!important;"
        + (family > 0 ? "font-family:" + fonts[family] + "!important;" : "")
        + "}p,li{line-height:"
        + (height / 100f)
        + "!important}p{text-align:"
        + (prefs.getBoolean("book_justify", false) ? "justify" : "start")
        + "!important;text-indent:"
        + (prefs.getBoolean("book_indent", false) ? "1.2em" : "0")
        + "!important}img,svg,video{max-width:100%;height:auto}pre{overflow:auto;white-space:pre}table{max-width:100%;display:block;overflow:auto}.plain-text"
        + " p{white-space:pre-wrap;overflow-wrap:anywhere}.stanza{white-space:pre-line}blockquote{margin-inline:1em}sup{line-height:0}";
  }
}
