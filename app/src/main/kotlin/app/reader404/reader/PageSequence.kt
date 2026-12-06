package app.reader404.reader

/** Immutable page projection. One bit per source page; no decoded images or UI state. */
internal class PageSequence private constructor(
    val sources: Int, val mode: Mode, private val whole: LongArray,
    private val boundaries: Map<Int, ShortArray> = emptyMap(),
) {
    enum class Mode(val id: Int) { OFF(0), LEFT_FIRST(1), RIGHT_FIRST(2);
        companion object { fun from(id: Int) = entries.firstOrNull { it.id == id } ?: OFF }
    }
    data class Part(val source: Int, val half: Int, val cut: Float = .5f) {
        val left: Float get() = if (half == 2) cut else 0f
        val width: Float get() = when (half) { 1 -> cut; 2 -> 1f - cut; else -> 1f }
    }
    private val prefix = if (mode == Mode.OFF) IntArray(0) else IntArray(whole.size + 1).also { sums ->
        for (block in whole.indices) sums[block + 1] = sums[block] +
            2 * minOf(64, sources - block * 64) - java.lang.Long.bitCount(whole[block])
    }
    val size: Int = if (mode == Mode.OFF) sources else prefix.last()
    val storageBytes: Int get() = whole.size * 8 + prefix.size * 4 + boundaries.size * 2048
    fun cut(source: Int): Float {
        val value = boundaries[source ushr 10]?.get(source and 1023)?.toInt()?.and(65535) ?: 0
        return if (value == 0) .5f else value / 65535f
    }

    fun part(index: Int): Part {
        require(index in 0 until size)
        if (mode == Mode.OFF) return Part(index, 0)
        var lo = 0
        var hi = whole.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (prefix[mid] <= index) lo = mid else hi = mid - 1
        }
        var remaining = index - prefix[lo]
        for (offset in 0 until minOf(64, sources - lo * 64)) {
            val single = whole[lo] and (1L shl offset) != 0L
            val count = if (single) 1 else 2
            if (remaining < count) return Part(lo * 64 + offset,
                if (single) 0 else if ((remaining == 0) == (mode == Mode.LEFT_FIRST)) 1 else 2, cut(lo * 64 + offset))
            remaining -= count
        }
        error("page projection")
    }

    fun index(source: Int, half: Int = 0): Int {
        if (sources == 0) return 0
        val page = source.coerceIn(0, sources - 1)
        if (mode == Mode.OFF) return page
        val block = page ushr 6
        val offset = page and 63
        val before = if (offset == 0) 0L else (1L shl offset) - 1
        val first = prefix[block] + 2 * offset - java.lang.Long.bitCount(whole[block] and before)
        val split = whole[block] and (1L shl offset) == 0L
        return first + if (split && half != 0 && (half == 1) != (mode == Mode.LEFT_FIRST)) 1 else 0
    }

    fun isWhole(source: Int): Boolean = mode == Mode.OFF ||
        whole[source ushr 6] and (1L shl (source and 63)) != 0L

    fun keepingWhole(source: Int): PageSequence {
        return withWhole(source, true)
    }

    fun withWhole(source: Int, keep: Boolean): PageSequence {
        if (mode == Mode.OFF || isWhole(source) == keep) return this
        val bits = whole.copyOf()
        val bit = 1L shl (source and 63)
        bits[source ushr 6] = if (keep) bits[source ushr 6] or bit else bits[source ushr 6] and bit.inv()
        return PageSequence(sources, mode, bits, boundaries)
    }

    /** Copy only the touched 1024-page boundary block; normalized geometry stays source based. */
    fun withCut(source: Int, cut: Float?): PageSequence {
        require(source in 0 until sources)
        require(cut == null || cut.isFinite() && cut in .3f.. .7f)
        val split = withWhole(source, cut == null)
        if (cut == null || kotlin.math.abs(split.cut(source) - cut) < .00002f) return split
        val chunks = split.boundaries.toMutableMap()
        val block = (chunks[source ushr 10] ?: ShortArray(1024)).copyOf()
        block[source and 1023] = (cut * 65535f).toInt().coerceIn(1, 65535).toShort()
        chunks[source ushr 10] = block
        return PageSequence(sources, mode, split.whole, chunks)
    }

    class Builder internal constructor(private val sources: Int, private val mode: Mode) {
        private val bits = if (mode == Mode.OFF) LongArray(0) else LongArray((sources + 63) / 64)
        private var sealed = false
        fun whole(source: Int) {
            check(!sealed)
            require(source in 0 until sources)
            if (mode != Mode.OFF) bits[source ushr 6] = bits[source ushr 6] or (1L shl (source and 63))
        }
        fun allWhole() {
            check(!sealed)
            bits.fill(-1L)
            if (bits.isNotEmpty() && sources and 63 != 0) bits[bits.lastIndex] = (1L shl (sources and 63)) - 1
        }
        fun split(source: Int) {
            check(!sealed)
            require(source in 0 until sources)
            if (mode != Mode.OFF) bits[source ushr 6] = bits[source ushr 6] and (1L shl (source and 63)).inv()
        }
        internal fun finish(): PageSequence { sealed = true; return PageSequence(sources, mode, bits) }
    }

    companion object {
        // The full projection stays below 2 MiB, even for ten million source files.
        const val MAX_SOURCES = 10_000_000
        fun build(sources: Int, mode: Mode, configure: (Builder) -> Unit): PageSequence {
            require(sources in 0..MAX_SOURCES) { "page sequence limit" }
            return Builder(sources, mode).also(configure).finish()
        }
        fun create(sources: Int, mode: Mode, configure: ((Int) -> Boolean)? = null): PageSequence {
            require(sources in 0..MAX_SOURCES) { "page sequence limit" }
            val bits = if (mode == Mode.OFF) LongArray(0) else LongArray((sources + 63) / 64)
            if (mode != Mode.OFF && configure != null) for (page in 0 until sources) {
                if (configure(page)) bits[page ushr 6] = bits[page ushr 6] or (1L shl (page and 63))
            }
            return PageSequence(sources, mode, bits)
        }
    }
}
