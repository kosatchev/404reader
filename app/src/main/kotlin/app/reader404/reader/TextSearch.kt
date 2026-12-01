package app.reader404.reader

internal interface TextSearch : AutoCloseable {
    fun interface Result {
        fun update(current: Int, total: Int, busy: Boolean)
    }

    fun query(text: String)

    fun next(forward: Boolean)

    override fun close()
}
