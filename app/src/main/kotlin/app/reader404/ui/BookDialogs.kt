package app.reader404.ui

import app.reader404.formats.BookContent

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal sealed interface BookDialog {
    data class Choices(
        val title: String,
        val labels: List<String>,
        val selected: Int?,
        val select: (Int) -> Unit,
    ) : BookDialog

    data class Topics(val title: String, val topics: List<BookContent.Topic>) : BookDialog

    data class Text(val title: String, val text: String) : BookDialog

    data object Search : BookDialog
}

