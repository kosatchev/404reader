package app.reader404.formats

import app.reader404.R

import java.io.IOException
import java.nio.charset.Charset
import java.util.regex.Matcher
import java.util.regex.Pattern
import kotlin.math.*

internal object ChmTextCodec {
    @JvmField
    val OPTIONS: Array<String> =
        arrayOf<String>("", "windows-1251", "UTF-8", "windows-1252", "KOI8-R", "IBM866")
    private val WORD: Pattern = Pattern.compile("[А-Яа-яЁё]{3,}")
    private val PAIR: Pattern =
        Pattern.compile(
            "ст|но|то|на|ен|ов|ни|ра|во|ко|ро|по|пр|ер|ре|ос|го|ал|ли|та|ор|от|ть|ла|ка|ва|ле|ми|ки|че|де|те|ри|ан|ол|ло|мо|ск|кн|иг"
        )

    @JvmStatic
    fun option(encoding: String?): String {
        if (encoding != null)
            for (value in ChmTextCodec.OPTIONS) if (value.equals(encoding, ignoreCase = true))
                return value
        return ""
    }

    @JvmStatic
    fun western(encoding: String): Boolean {
        val name: String = Charset.forName(encoding).name()
        return name.equals("windows-1252", ignoreCase = true) ||
            name.equals("ISO-8859-1", ignoreCase = true) ||
            name.equals("US-ASCII", ignoreCase = true)
    }

    @JvmStatic
    fun detect(bytes: ByteArray, fallback: String): String {
        if (TextCodec.bom(bytes)) return TextCodec.encoding(bytes)
        val declared: String? = TextCodec.declaredEncoding(bytes)
        if (declared != null) {
            try {
                TextCodec.decode(bytes, declared)
                return declared
            } catch (ignored: IOException) {}
        }
        try {
            TextCodec.decode(bytes, "UTF-8")
            return "UTF-8"
        } catch (ignored: IOException) {}
        // Accented Latin words have isolated high bytes. Russian prose has whole Cyrillic words.
        // Keep a conservative threshold and only override a Western fallback, never other locales.
        if (ChmTextCodec.western(fallback) && ChmTextCodec.russian1251(bytes)) return "windows-1251"
        return fallback
    }

    @JvmStatic
    fun russian1251(bytes: ByteArray): Boolean {
        val sample: String =
            String(bytes, 0, min(bytes.size, 32768), Charset.forName("windows-1251"))
        val words: Matcher = ChmTextCodec.WORD.matcher(sample)
        var count: Int = 0
        var letters: Int = 0
        var pairs: Int = 0
        while (words.find()) {
            val word: String = words.group().lowercase()
            count++
            letters += word.length
            val pair: Matcher = ChmTextCodec.PAIR.matcher(word)
            while (pair.find()) pairs++
        }
        return letters >= 8 && count >= 2 && pairs >= 2
    }

    @Throws(IOException::class)
    @JvmStatic
    fun decode(bytes: ByteArray, fallback: String, forced: String): String {
        if (TextCodec.bom(bytes)) return TextCodec.decode(bytes)
        if (!forced.isEmpty()) return String(bytes, Charset.forName(forced))
        return TextCodec.decode(bytes, ChmTextCodec.detect(bytes, fallback))
    }
}
