package app.reader404.ui

import android.content.SharedPreferences
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.reader404.R
import app.reader404.library.DocumentPreviews
import app.reader404.library.DocumentSnapshot
import app.reader404.library.ListCoverMode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@Composable
internal fun listCoverMode(prefs: SharedPreferences): ListCoverMode {
    var mode by remember(prefs) { mutableStateOf(ListCoverMode.selected(prefs)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == ListCoverMode.KEY) mode = ListCoverMode.selected(prefs)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return mode
}

/** The filename and dimensions are present before asynchronous metadata/cover loading. */
@Composable
internal fun DocumentListRow(
    snapshot: DocumentSnapshot, filename: String, icon: String, mode: ListCoverMode,
    previews: DocumentPreviews, revision: Long, tag: String, modifier: Modifier = Modifier,
    selected: Boolean = false, compactHeight: Dp = 56.dp,
    containerColor: Color = Color.Transparent,
    onClick: () -> Unit, onLongClick: (() -> Unit)? = null,
    prefix: (@Composable () -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val info by produceState<DocumentPreviews.Item?>(null, snapshot, filename, mode, revision, lifecycle) {
        value = null
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(100) // Short-lived rows from a fast fling never open a document.
            value = previews.load(snapshot, mode)
        }
    }
    val large = mode == ListCoverMode.LARGE
    val preview = info?.preview
    val name = filename.ifEmpty { info?.name.orEmpty().ifEmpty {
        android.net.Uri.decode(android.net.Uri.parse(snapshot.restore().uri).lastPathSegment.orEmpty()).substringAfterLast('/')
    } }
    val progress = info?.progress()
    val ref = info?.saved?.restore()
    val title = preview?.title.orEmpty().takeIf { it != name }.orEmpty()
    val format = info?.format.orEmpty()
    val position = when {
        preview != null && preview.pages > 0 && ref != null && ref.readingPositionKnown -> {
            val half = when (ref.pageHalf) { 1 -> "L"; 2 -> "R"; else -> "" }
            stringResource(R.string.list_page_progress, "${ref.pdfPage.coerceIn(0, preview.pages - 1) + 1}$half", preview.pages)
        }
        preview != null && preview.pages > 0 -> stringResource(R.string.list_page_count, preview.pages)
        preview != null && preview.chapters.isNotEmpty() -> {
            val index = preview.chapters.indexOfFirst { it.first == ref?.chmPath }
            if (ref?.readingPositionKnown == true && index >= 0)
                stringResource(R.string.list_chapter_progress, index + 1, preview.chapters.size)
            else stringResource(R.string.list_chapter_count, preview.chapters.size)
        }
        else -> ""
    }
    val details = listOf(format, position, progress?.let { "${(it * 100).roundToInt()}%" }.orEmpty())
        .filter { it.isNotEmpty() }.joinToString(" · ")
    Surface(color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = .12f) else containerColor) {
        Row(modifier.fillMaxWidth().heightIn(min = compactHeight * if (large) 2 else 1)
            .semantics { this.selected = selected }
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .testTag(tag).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            prefix?.invoke()
            Box(Modifier.size(if (large) 56.dp else 24.dp, if (large) 80.dp else 32.dp), contentAlignment = Alignment.Center) {
                val bitmap = preview?.bitmap.takeIf { mode != ListCoverMode.NONE }
                if (bitmap == null) ReaderGlyph(icon)
                else Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (large) 2.dp else 0.dp)) {
                if (large && title.isNotEmpty()) Text(title, style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(name, style = if (large && title.isNotEmpty()) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                    maxLines = 1, overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.testTag("filename:$tag"))
                if (large) {
                    preview?.author?.takeIf { it.isNotEmpty() }?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (details.isNotEmpty()) Text(details, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (progress != null) LinearProgressIndicator(progress = { progress },
                        modifier = Modifier.fillMaxWidth().height(2.dp).testTag("progress:$tag"))
                }
            }
            trailing()
        }
    }
}
