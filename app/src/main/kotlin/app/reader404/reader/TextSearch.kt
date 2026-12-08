package app.reader404.reader

internal interface TextSearch : AutoCloseable {
    fun interface Result {
        fun update(current: Int, total: Int, busy: Boolean)
    }

    fun query(text: String)

    fun next(forward: Boolean)

    override fun close()

    companion object {
        // ECMAScript whitespace, matching the browser stream and pasted queries.
        private val whitespace = Regex("[\\s\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]+")
        @JvmStatic fun normalized(value: String): String = value.replace(whitespace, " ").trim(' ')
    }
}
