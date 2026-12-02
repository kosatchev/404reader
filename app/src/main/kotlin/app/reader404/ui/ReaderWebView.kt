package app.reader404.ui

import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

/** The UI session retains its WebView when a tab or split panel removes its composition. */
@Composable
internal fun ReaderWebView(view: WebView, modifier: Modifier = Modifier) {
    AndroidView(
        factory = {
            // AndroidView owns its holder; the reading session owns this document instance.
            // A new holder can be inserted before the outgoing composition releases its holder.
            (view.parent as? ViewGroup)?.removeView(view)
            view
        },
        modifier = modifier,
    )
}
