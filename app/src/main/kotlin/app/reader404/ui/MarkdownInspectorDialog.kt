package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.View
import android.webkit.WebView
import androidx.activity.ComponentDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/** One window owns both WebViews: toggling the toolbar never reconstructs either document. */
internal class MarkdownInspectorDialog(
    private val app: MainActivity,
    val rendered: WebView,
    val source: WebView,
    private val sourceText: String,
) : ComponentDialog(app, android.R.style.Theme_Material_Light_NoActionBar) {
    var showingSource by mutableStateOf(false)
        private set

    private var released = false

    init {
        val palette = app.palette
        setContentView(
            ComposeView(app).apply {
                setViewCompositionStrategy(
                    ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
                )
                setContent {
                    ReaderTheme(palette) {
                        Column(
                            Modifier.fillMaxSize()
                                .background(Color(palette.background))
                                .systemBarsPadding()
                        ) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                TextButton(
                                    onClick = { dismiss() },
                                    modifier = Modifier.weight(1f).testTag("md-inspector-close"),
                                ) {
                                    Text(stringResource(R.string.close), maxLines = 1)
                                }
                                if (!app.fullscreenReading()) TextButton(
                                    onClick = { toggleSource() },
                                    modifier = Modifier.weight(1f).testTag("md-inspector-source"),
                                ) {
                                    Text(stringResource(R.string.md_source), maxLines = 1)
                                }
                                TextButton(
                                    onClick = { copySource() },
                                    modifier = Modifier.weight(1f).testTag("md-inspector-copy"),
                                ) {
                                    Text(stringResource(R.string.copy), maxLines = 1)
                                }
                            }
                            Box(Modifier.fillMaxWidth().weight(1f)) {
                                AndroidView(
                                    factory = { rendered },
                                    modifier = Modifier.fillMaxSize(),
                                    update = {
                                        it.visibility =
                                            if (showingSource) View.GONE else View.VISIBLE
                                    },
                                )
                                AndroidView(
                                    factory = { source },
                                    modifier = Modifier.fillMaxSize(),
                                    update = {
                                        it.visibility =
                                            if (showingSource) View.VISIBLE else View.GONE
                                    },
                                )
                            }
                        }
                    }
                }
            }
        )
        // Dialog.onStart runs before isShowing becomes true.
        setOnShowListener { app.syncWebActivity() }
        setOnDismissListener { release() }
    }

    fun powerViews(): List<WebView> = if (isShowing && !released) listOf(rendered, source) else emptyList()

    fun toggleSource() {
        if (app.display.active()) return
        showingSource = !showingSource
        app.syncWebActivity()
    }

    fun hideSource() {
        if (!showingSource) return
        showingSource = false
        app.syncWebActivity()
    }

    fun copySource() {
        (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(
            ClipData.newPlainText("404reader", sourceText)
        )
        app.toast(R.string.copied)
    }

    private fun release() {
        if (released) return
        released = true
        app.syncWebActivity()
        for (view in listOf(rendered, source)) {
            WrapTransition.cancel(view)
            view.stopLoading()
            view.destroy()
        }
    }
}
