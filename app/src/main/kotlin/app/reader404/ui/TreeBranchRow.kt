package app.reader404.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import app.reader404.R

@Composable
internal fun TreeBranchRow(
    title: String, depth: Int, icon: String, expanded: Boolean, tag: String,
    toggle: () -> Unit, detail: String = "", trailing: @Composable () -> Unit = {},
    selected: Boolean = false, hold: (() -> Unit)? = null,
) {
    val status = stringResource(if (expanded) R.string.collapse else R.string.expand)
    Surface(color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = .12f) else MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().testTag(tag).semantics { stateDescription = status; this.selected = selected }
            .combinedClickable(onClick = toggle, onLongClick = hold)
            .padding(start = (12 + depth.coerceAtMost(8) * 12).dp, end = 8.dp)
            .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TreeExpansionGlyph(expanded)
            Box(Modifier.size(20.dp)) { ReaderGlyph(icon) }
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            trailing()
        }
    }
}

@Composable
internal fun TreeExpansionGlyph(expanded: Boolean) {
    val collapsed = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 90f else -90f
    val rotation by animateFloatAsState(if (expanded) 0f else collapsed,
        MaterialTheme.motionScheme.defaultSpatialSpec(), label = "tree-expansion")
    Box(Modifier.size(24.dp).graphicsLayer { rotationZ = rotation }) { ReaderGlyph("down") }
}
