package app.reader404.reader

import app.reader404.formats.OcrPdfEngine
import app.reader404.formats.OcrProfile

import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal data class OcrWork(
    val run: Int = 0,
    val visible: Boolean = false,
    val active: Boolean = false,
    val cancelling: Boolean = false,
    val profile: OcrProfile = OcrProfile.FAST,
    val first: Int = 0,
    val page: Int = 0,
    val total: Int = 0,
    val percent: Int = 0,
    val completedThrough: Int = -1,
    val outcome: OcrPdfEngine.Outcome? = null,
) {
    val progress
        get() = if (total == 0) 0 else (((page - first) * 100 + percent) / total).coerceIn(0, 100)
}

/** Native OCR work and its progress belong to a loaded document, with no reference to its UI. */
internal class DocumentOcr(private val engine: OcrPdfEngine) : Closeable {
    private val closed = AtomicBoolean(false)
    private val serial = AtomicInteger()
    private val state = MutableStateFlow(OcrWork())
    val changes = state.asStateFlow()

    @Synchronized
    fun begin(first: Int, last: Int, skip: Boolean) {
        if (closed.get() || engine.busy()) return
        require(first >= 0 && last >= first && last < engine.sizes().size)
        val token = serial.incrementAndGet()
        state.value =
            OcrWork(
                token,
                visible = true,
                active = true,
                profile = engine.profile(),
                first = first,
                page = first,
                total = last - first + 1,
                completedThrough = first - 1,
            )
        engine.recognize(
            first,
            last,
            skip,
            object : OcrPdfEngine.Listener {
                override fun progress(completed: Int, total: Int, page: Int, percent: Int) {
                    if (closed.get() || token != serial.get()) return
                    state.update { previous ->
                        if (previous.run != token || closed.get()) previous
                        else
                            previous.copy(
                                page = page,
                                total = total,
                                percent = percent,
                                completedThrough =
                                    if (percent == 100) page else previous.completedThrough,
                            )
                    }
                }

                override fun finished(outcome: OcrPdfEngine.Outcome) {
                    if (closed.get() || token != serial.get()) return
                    state.update {
                        if (it.run != token || closed.get()) it
                        else it.copy(active = false, cancelling = false, outcome = outcome)
                    }
                }
            },
        )
    }

    fun cancel() {
        if (!closed.get() && engine.busy()) {
            state.update { it.copy(cancelling = true) }
            engine.cancel()
        }
    }

    fun profile(profile: OcrProfile) {
        if (closed.get()) return
        cancel()
        engine.profile(profile)
    }

    fun dismiss() {
        if (!state.value.active) state.update { it.copy(visible = false) }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        serial.incrementAndGet()
        engine.cancel()
    }
}
