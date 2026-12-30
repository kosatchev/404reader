package app.reader404.ui

import android.content.Context
import android.view.MotionEvent
import android.webkit.ValueCallback
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebView
import androidx.core.net.toUri
import java.util.UUID
import org.json.JSONObject

/** Only generated/sanitized documents use this controller; authored HTML/CHM do not. */
internal class EnergyWebView(context: Context, private val power: WebViewPower) : WebView(context) {
    private val controller by lazy {
        context.assets.open("reader/energy.js").bufferedReader().use { it.readText() }
    }
    private val imageMotions = object : LinkedHashMap<String, Int>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > 256
    }
    fun imageMotion(url: String, kind: Int) {
        if (url.length > 8192) return
        post {
            if (!closed && imageMotions[url] != kind) {
                imageMotions[url] = kind
                if (installed) evaluateJavascript("window.ReaderEnergy&&ReaderEnergy.images(" +
                    JSONObject(mapOf(url to kind)) + ")", null)
            }
        }
    }
    private var token = UUID.randomUUID().toString()
    private var signals: WebMessagePort? = null
    private var installed = false
    private var closed = false
    private var revision = 0L
    private var idleReported = false
    private val check = Runnable {
        if (!closed && installed) super.evaluateJavascript("window.ReaderEnergy&&ReaderEnergy.check()", null)
    }
    private fun wake() {
        if (closed) return
        revision++
        power.wake(this)
        if (idleReported && installed) {
            idleReported = false
            super.evaluateJavascript("window.ReaderEnergy&&ReaderEnergy.wake()", null)
        }
        removeCallbacks(check)
        postDelayed(check, QUIET_MS)
    }
    fun visibilityChanged() { wake() }
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        wake()
        return super.dispatchTouchEvent(event)
    }
    override fun onScrollChanged(x: Int, y: Int, oldX: Int, oldY: Int) {
        super.onScrollChanged(x, y, oldX, oldY)
        if (!closed) wake()
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) wake()
    }
    override fun loadUrl(url: String) {
        val fragmentOnly = url.contains('#') && this.url != url &&
            this.url?.substringBefore('#') == url.substringBefore('#')
        if (!fragmentOnly) resetController()
        wake()
        super.loadUrl(url)
    }
    private fun resetController() {
        signals?.close()
        signals = null
        token = UUID.randomUUID().toString()
        installed = false
        idleReported = false
    }
    override fun reload() {
        resetController()
        wake()
        super.reload()
    }
    override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
        wake()
        super.evaluateJavascript(script) { value ->
            if (!closed) {
                callback?.onReceiveValue(value)
                wake()
            }
        }
    }
    fun progress(value: Int) {
        if (closed) return
        power.wake(this)
        if (value == 100 && !installed && settings.javaScriptEnabled) {
            val current = token
            installed = true
            super.evaluateJavascript(controller.replace("__READER_ENERGY_TOKEN__", current) +
                ";window.ReaderEnergy&&ReaderEnergy.images(" + JSONObject(imageMotions) + ")") {
                if (!closed && token == current) connect(current)
            }
        }
        wake()
    }
    // A synchronous window.prompt can block the shared renderer when a document
    // is replaced while its first idle notification is still in flight.
    private fun connect(current: String) {
        val address = url?.toUri() ?: return
        val host = address.host ?: return
        if (address.scheme != "https" || !host.endsWith(".reader404.invalid")) return
        val (local, remote) = createWebMessageChannel()
        signals = local
        local.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(port: WebMessagePort, message: WebMessage) {
                if (closed || signals !== local || token != current) return
                val idle = when (message.data) {
                    "idle" -> true
                    "busy" -> false
                    else -> return
                }
                idleReported = idle
                val work = revision
                post { if (!closed && token == current && revision == work) power.idle(this@EnergyWebView, idle) }
            }
        })
        postWebMessage(WebMessage(current, arrayOf(remote)), "https://$host".toUri())
    }
    override fun destroy() {
        closed = true
        removeCallbacks(check)
        resetController()
        power.forget(this)
        super.destroy()
    }
    companion object {
        private const val QUIET_MS = 250L
    }
}
