package app.reader404.reader

import app.reader404.R
import app.reader404.formats.BookContent

import android.content.SharedPreferences

/** Page colours are independent of chrome; authored styles are overridden per format. */
internal enum class ReadingTheme(
    @JvmField val id: String,
    @JvmField val label: Int,
    @JvmField val bg: Int,
    @JvmField val fg: Int,
    @JvmField val link: Int,
    @JvmField val muted: Int,
    @JvmField val code: Int,
) {
    APP("app", R.string.reading_theme_app, 0, 0, 0, 0, 0),
    PAPER_BLUE(
        "paper_blue",
        R.string.reading_theme_paper_blue,
        0xffFAF3E7.toInt(),
        0xff20334D.toInt(),
        0xff375C89.toInt(),
        0xff5E6A78.toInt(),
        0xffF0E8DB.toInt(),
    ),
    PAPER_BROWN(
        "paper_brown",
        R.string.reading_theme_paper_brown,
        0xffFAF3E7.toInt(),
        0xff402B20.toInt(),
        0xff795036.toInt(),
        0xff756151.toInt(),
        0xffEFE4D5.toInt(),
    ),
    BLACK_WHITE(
        "black_white",
        R.string.reading_theme_black_white,
        0xffFFFFFF.toInt(),
        0xff000000.toInt(),
        0xff164EA6.toInt(),
        0xff626262.toInt(),
        0xffF2F2F2.toInt(),
    ),
    NIGHT_WARM(
        "night_warm",
        R.string.reading_theme_night_warm,
        0xff221A15.toInt(),
        0xffEFE0C8.toInt(),
        0xffDFC29A.toInt(),
        0xffC2AD92.toInt(),
        0xff2A2019.toInt(),
    ),
    NIGHT_BLUE(
        "night_blue",
        R.string.reading_theme_night_blue,
        0xff142132.toInt(),
        0xffDEE8F2.toInt(),
        0xffACCEEF.toInt(),
        0xffADBCCB.toInt(),
        0xff192A3D.toInt(),
    );

    fun palette(chrome: AppPalette): AppPalette {
        if (this == APP) return chrome
        val night = this == NIGHT_WARM || this == NIGHT_BLUE
        val base = AppPalette.forMode(night)
        val outline =
            when (this) {
                PAPER_BLUE -> 0xffCBD3DF.toInt()
                BLACK_WHITE -> 0xffCCCCCC.toInt()
                NIGHT_BLUE -> 0xff3C526A.toInt()
                else -> base.outline
            }
        val selection =
            when (this) {
                PAPER_BLUE -> 0xffD4DFF0.toInt()
                BLACK_WHITE -> 0xffCCE0FF.toInt()
                NIGHT_BLUE -> 0xff354D67.toInt()
                else -> base.selectionBackground
            }
        val selectedText =
            if (this == NIGHT_BLUE) 0xffF0F4F9.toInt() else if (night) base.selectionText else fg
        return AppPalette(
            bg,
            bg,
            fg,
            muted,
            link,
            outline,
            code,
            code,
            code,
            fg,
            muted,
            link,
            selection,
            selectedText,
        )
    }

    companion object {
        const val KEY = "reading_theme"

        @JvmStatic
        fun selected(prefs: SharedPreferences): ReadingTheme {
            val id = prefs.getString(KEY, "app")
            return entries.firstOrNull { it.id == id } ?: APP
        }

        @JvmStatic
        fun group(book: BookContent): String =
            when (book.format) {
                "chm" -> "chm"
                "epub" -> "ebooks"
                "doc",
                "docx",
                "rtf",
                "odt",
                "fodt" -> "office"
                else -> ""
            }

        @JvmStatic fun key(group: String): String = "reading_override_$group"

        @JvmStatic
        fun defaultOverride(group: String): Boolean = group == "ebooks" || group == "office"

        @JvmStatic
        fun override(prefs: SharedPreferences, group: String): Boolean =
            group.isEmpty() || prefs.getBoolean(key(group), defaultOverride(group))


    }
}
