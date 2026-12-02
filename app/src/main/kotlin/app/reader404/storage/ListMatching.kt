package app.reader404.storage

import java.util.Locale

internal object ListMatching {
        @JvmStatic
        fun matches(query: String, vararg fields: String?): Boolean {
            val needle = query.trim().lowercase(Locale.ROOT)
            return needle.isEmpty() ||
                fields.any { it?.lowercase(Locale.ROOT)?.contains(needle) == true }
        }
}
