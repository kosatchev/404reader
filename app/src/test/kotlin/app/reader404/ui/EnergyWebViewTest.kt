package app.reader404.ui

import android.webkit.WebMessage
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class EnergyWebViewTest {
    private val page = EnergyWebView(ApplicationProvider.getApplicationContext(), WebViewPower())
    private val browser = shadowOf(page)
    private val address = "https://book.epub.reader404.invalid/chapter"

    @After fun close() {
        val ports = browser.createdPorts.map { it.first() }
        page.destroy()
        assertTrue(ports.all { it.isClosed })
    }

    private fun install(url: String = address) {
        page.settings.javaScriptEnabled = true
        page.loadUrl(url)
        page.progress(100)
        assertFalse(browser.lastEvaluatedJavascript.contains("window.prompt"))
        browser.lastEvaluatedJavascriptCallback.onReceiveValue("null")
    }

    @Test fun onlyAnIdleSignalFromTheCurrentChannelRequiresAWake() {
        install()
        val (local, remote) = browser.createdPorts.single()
        val controller = browser.lastEvaluatedJavascript
        remote.postMessage(WebMessage("unexpected"))
        page.visibilityChanged()
        assertEquals(controller, browser.lastEvaluatedJavascript)
        remote.postMessage(WebMessage("idle"))
        remote.postMessage(WebMessage("busy"))
        page.visibilityChanged()
        assertEquals(controller, browser.lastEvaluatedJavascript)
        remote.postMessage(WebMessage("idle"))
        page.visibilityChanged()
        assertTrue(browser.lastEvaluatedJavascript.endsWith("ReaderEnergy.wake()"))
        page.loadUrl("$address#anchor")
        page.progress(100)
        assertFalse(local.isClosed)
        assertEquals(1, browser.createdPorts.size)
        page.reload()
        assertTrue(local.isClosed)
    }

    @Test fun aReplacedDocumentCannotConnectOrSendLateSignals() {
        page.settings.javaScriptEnabled = true
        page.loadUrl(address)
        page.progress(100)
        val late = browser.lastEvaluatedJavascriptCallback
        install("$address-2")
        late.onReceiveValue("null")
        val old = browser.createdPorts.single().first()
        val queued = old.webMessageCallback
        install("$address-3")
        assertTrue(old.isClosed)
        val current = browser.lastEvaluatedJavascript
        queued.onMessage(old, WebMessage("idle"))
        page.visibilityChanged()
        assertEquals(current, browser.lastEvaluatedJavascript)
    }

    @Test fun aForeignPageGetsNoPort() {
        install("https://book.epub.reader404.invalid.example.org/chapter")
        assertTrue(browser.createdPorts.isEmpty())
    }
}
