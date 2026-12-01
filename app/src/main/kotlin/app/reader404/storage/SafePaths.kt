package app.reader404.storage

import java.util.ArrayDeque

internal object SafePaths {
    @JvmStatic
    fun normalize(path: String): String {
        val parts = ArrayDeque<String>()
        for (part in path.replace('\\', '/').split('/')) {
            when (part) {
                "",
                "." -> Unit
                ".." -> {
                    require(parts.isNotEmpty()) { "outside root" }
                    parts.removeLast()
                }
                else -> {
                    require('\u0000' !in part) { "invalid path" }
                    parts.add(part)
                }
            }
        }
        return parts.joinToString("/")
    }

    @JvmStatic
    fun parent(path: String): String {
        val index = path.lastIndexOf('/')
        return if (index < 0) "" else path.substring(0, index)
    }
}
