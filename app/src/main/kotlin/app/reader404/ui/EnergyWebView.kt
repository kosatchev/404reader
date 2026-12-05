package app.reader404.ui

import android.content.Context
import android.view.MotionEvent
import android.webkit.JsPromptResult
import android.webkit.ValueCallback
import android.webkit.WebView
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
        if (!fragmentOnly) {
            token = UUID.randomUUID().toString()
            installed = false
            idleReported = false
        }
        wake()
        super.loadUrl(url)
    }
    override fun reload() {
        token = UUID.randomUUID().toString()
        installed = false
        idleReported = false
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
        if (value == 100 && settings.javaScriptEnabled) {
            installed = true
            super.evaluateJavascript(controller.replace("__READER_ENERGY_TOKEN__", token) +
                ";window.ReaderEnergy&&ReaderEnergy.images(" + JSONObject(imageMotions) + ")", null)
        }
        wake()
    }
    fun prompt(message: String, payload: String, result: JsPromptResult): Boolean {
        if (message != MESSAGE) return false
        result.confirm("")
        if (closed || payload.length > 256) return true
        try {
            val data = JSONObject(payload)
            val current = token
            if (data.optString("token") != current) return true
            val idle = data.optBoolean("idle", false)
            idleReported = idle
            val work = revision
            post { if (!closed && token == current && revision == work) power.idle(this, idle) }
        } catch (_: org.json.JSONException) { /* A malformed message cannot put the page to sleep. */ }
        return true
    }
    override fun destroy() {
        closed = true
        removeCallbacks(check)
        power.forget(this)
        super.destroy()
    }
    companion object {
        const val MESSAGE = "reader404-energy-v1"
        private const val QUIET_MS = 250L
    }
}
