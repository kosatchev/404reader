package app.reader404.ui

import app.reader404.reader.WebAccess
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.*
import androidx.core.net.toUri
import app.reader404.formats.BookContent
import app.reader404.formats.BookScroll
import app.reader404.formats.BookResources
import app.reader404.formats.ChmLayout
import app.reader404.formats.SiteServer
import app.reader404.formats.TextCodec
import app.reader404.reader.BookTextSource
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

/** One nonvisual browser per active search profile, reused chapter by chapter.
 * No Activity reference, Java bridge, bitmap, media playback or permanent polling.
 * The document owner fences both its pending result and intercepted book reads.
 */
internal class BookTextRenderer(
    context: Context,
    private val book: BookContent,
    override val profile: String,
    private val width: Int,
    private val height: Int,
    private val textZoom: Int,
    private val paged: Boolean,
    private val scrollMode: Boolean,
    private val scrollCss: String,
    private val fit: Boolean,
    private val network: WebAccess,
    javascript: Boolean,
    private val power: WebViewPower,
) : BookTextSource {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val presentation = book.presentation()
    private val resources = BookResources(this.context, book, network, { javascript }, presentation = { presentation })
    private val finder = context.assets.open("reader/find.js").bufferedReader().use { it.readText() }
    private val scroll = if (scrollMode) context.assets.open("reader/scroll.js").bufferedReader().use { it.readText() } else ""
    private val pages = if (paged) context.assets.open("reader/pages.js").bufferedReader().use { it.readText() } else ""
    private val gate = Any()
    private val permits = Semaphore(2)
    private var active: Request? = null
    private var browser: WebView? = null
    private var running: Request? = null
    private var work: AutoCloseable? = null
    private var closed = false
    private var destroyed = false
    private var readers = 0
    override val released = CompletableFuture<Void>()
    private class Request(val path: String) {
        val token = UUID.randomUUID().toString()
        val result = CompletableFuture<String>()
        val text = StringBuilder()
        val bytes = AtomicLong()
        var exporting = false
        var port: WebMessagePort? = null
        @Volatile var resourceError: String? = null
    }
    private val timeout = Runnable { running?.let { finish(it, IOException("search_render_timeout")) } }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post(action)
    }

    override fun read(path: String): String {
        check(Looper.myLooper() != Looper.getMainLooper())
        val request = Request(path)
        synchronized(gate) {
            if (closed || active != null) throw IOException("search_renderer_closed_or_busy")
            active = request
        }
        main.post {
            try { start(request) }
            catch (failure: RuntimeException) {
                finish(request, IOException("search_renderer_start", failure), false)
                discardBrowser()
            } catch (_: OutOfMemoryError) {
                finish(request, IOException("search_renderer_memory"), false)
                discardBrowser()
            }
        }
        try { return request.result.get() }
        catch (failure: InterruptedException) {
            cancel(); Thread.currentThread().interrupt(); throw java.util.concurrent.CancellationException()
        } catch (failure: ExecutionException) {
            throw IOException(failure.cause?.message ?: "search_render_failed", failure.cause)
        }
    }

    private fun start(request: Request) {
        if (synchronized(gate) { closed || active !== request }) return
        running = request
        val web = browser ?: WebView(context).also { view ->
            browser = view
            ReaderWebSettings.apply(view, network.enabled)
            view.settings.apply {
                defaultTextEncodingName = "UTF-8"
                this.textZoom = this@BookTextRenderer.textZoom
            }
            view.webChromeClient = object : WebChromeClient() {
                override fun onJsAlert(web: WebView, url: String, message: String, result: JsResult): Boolean {
                    result.confirm(); return true
                }
                override fun onJsConfirm(web: WebView, url: String, message: String, result: JsResult): Boolean {
                    result.cancel(); return true
                }
                override fun onJsPrompt(web: WebView, url: String, message: String, value: String, result: JsPromptResult): Boolean {
                    result.confirm("")
                    return true
                }
            }
            view.measure(View.MeasureSpec.makeMeasureSpec(width.coerceAtLeast(1), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height.coerceAtLeast(1), View.MeasureSpec.EXACTLY))
            view.layout(0, 0, width.coerceAtLeast(1), height.coerceAtLeast(1))
        }
        web.webViewClient = Client(request)
        work = power.work(web)
        web.onResume()
        main.postDelayed(timeout, 20000)
        web.loadUrl(Uri.parse(book.url(BookContent.Target(if (scroll.isEmpty()) request.path else BookScroll.PATH, "")))
            .buildUpon().appendQueryParameter("readerIndex", request.token).build().toString())
    }

    private fun owns(request: Request, uri: Uri): Boolean =
        uri.scheme == "https" && uri.host == book.host &&
            uri.path == (if (scroll.isEmpty()) request.path else BookScroll.PATH) &&
            uri.getQueryParameter("readerIndex") == request.token

    // The IME may resize the reading view and retire this renderer mid-export.
    // Never block the shared WebView process waiting for a synchronous JS dialog.
    private fun connect(view: WebView, request: Request) {
        if (view !== browser || running !== request || request.result.isDone) return
        val (local, remote) = view.createWebMessageChannel()
        request.port = local
        local.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(port: WebMessagePort, message: WebMessage) {
                if (running !== request || request.port !== local || request.result.isDone) return
                val value = message.data
                if (value == null || value.length > 200000) {
                    finish(request, IOException("search_render_message"))
                    return
                }
                try {
                    val data = JSONObject(value)
                    if (data.has("error")) finish(request, IOException(data.getString("error")))
                    else if (data.optBoolean("done")) finish(request, null)
                    else if (data.has("chunk")) {
                        val chunk = data.getString("chunk")
                        if (request.text.length + chunk.length > 300000) finish(request, IOException("chm_index_page_limit"))
                        else request.text.append(chunk)
                    }
                } catch (failure: org.json.JSONException) {
                    finish(request, IOException("search_render_message", failure))
                }
            }
        })
        view.postWebMessage(WebMessage(request.token, arrayOf(remote)), "https://${book.host}".toUri())
    }

    private fun finish(request: Request, failure: IOException?, reset: Boolean = true) {
        if (running !== request) return
        running = null
        request.port?.close()
        request.port = null
        main.removeCallbacks(timeout)
        if (reset) browser?.let { it.stopLoading(); it.loadUrl("about:blank"); it.onPause() }
        work?.close(); work = null
        synchronized(gate) { if (active === request) active = null }
        val error = failure ?: request.resourceError?.let(::IOException)
        if (error == null) request.result.complete(request.text.toString()) else request.result.completeExceptionally(error)
    }

    override fun cancel() {
        val previous = synchronized(gate) { active.also { active = null } }
        previous?.result?.completeExceptionally(IOException("search_render_cancelled"))
        onMain { running?.takeIf { it === previous }?.let { finish(it, IOException("search_render_cancelled")) } }
    }

    override fun close() {
        synchronized(gate) { if (closed) return; closed = true }
        cancel()
        onMain {
            discardBrowser()
            synchronized(gate) { destroyed = true; completeRelease() }
        }
    }

    private fun completeRelease() { if (destroyed && readers == 0) released.complete(null) }

    private fun discardBrowser() {
        browser?.let { power.forget(it); it.stopLoading(); it.destroy() }; browser = null
    }

    private inner class Client(private val owner: Request) : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val current = synchronized(gate) {
                if (closed || active !== owner ||
                    request.isForMainFrame && !owns(owner, request.url)) return SiteServer.denied()
                readers++; owner
            }
            var acquired = false
            try {
                permits.acquire(); acquired = true
                if (current.result.isDone) return SiteServer.denied()
                val response = if (scroll.isNotEmpty() && request.url.scheme == "https" && request.url.host == book.host && request.url.path == BookScroll.PATH) {
                    val html = BookScroll.html(book, current.path, JSONObject().put("path", current.path),
                        scroll, "white", scrollCss, listOf(current.path))
                    WebResourceResponse("text/html", "UTF-8", 200, "OK", mapOf("Cache-Control" to "no-store", "Content-Security-Policy" to
                        "default-src 'none';frame-src 'self';style-src 'unsafe-inline';script-src 'nonce-${book.readerNonce}'"),
                        ByteArrayInputStream(html.toByteArray(Charsets.UTF_8)))
                } else resources.intercept(request.url) ?: return null
                val bytes = response.data?.use { TextCodec.read(it, 8 * 1024 * 1024) } ?: ByteArray(0)
                if (current.bytes.addAndGet(bytes.size.toLong()) > 32L * 1024 * 1024) throw IOException("search_resource_limit")
                response.data = ByteArrayInputStream(bytes)
                return response
            } catch (failure: Exception) {
                current.resourceError = failure.message ?: "search_resource_failed"
                return SiteServer.denied()
            } catch (_: OutOfMemoryError) {
                current.resourceError = "search_resource_memory"
                return SiteServer.denied()
            } finally {
                if (acquired) permits.release()
                synchronized(gate) { readers--; completeRelease() }
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            val request = running ?: return
            if (view !== browser || request !== owner || request.exporting || !owns(request, Uri.parse(url)) || request.result.isDone) return
            request.exporting = true
            // A nonvisual renderer has no display vsync. Its layout helpers still
            // need frame callbacks, on the explicitly owned, cancellable job clock.
            val clock = "(function(){function clock(w){w.requestAnimationFrame=f=>w.setTimeout(()=>f(w.performance.now()),16);w.cancelAnimationFrame=id=>w.clearTimeout(id)};clock(window);" +
                (if (scrollMode) "var d=ReaderScroll.findDocument(${JSONObject.quote(request.path)});if(d)clock(d.defaultView);" else "") + "})()"
            view.evaluateJavascript(clock + ";" + pages + ";" + (if (fit) ChmLayout.FIT else "") + ";" + finder +
                ";ReaderTextFind.exportText(${JSONObject.quote(request.token)},${JSONObject.quote(request.path)})") {
                connect(view, request)
            }
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (view === browser && running === owner && request.isForMainFrame && owns(owner, request.url))
                finish(owner, IOException("search_page_load_failed"))
        }
        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (view === browser && running === owner && request.isForMainFrame && owns(owner, request.url))
                finish(owner, IOException("search_page_http_${response.statusCode}"))
        }
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            if (view !== browser) return true
            running?.let { finish(it, IOException("search_renderer_process_gone"), false) }
            power.forget(view); view.destroy(); browser = null
            return true
        }
    }
}
