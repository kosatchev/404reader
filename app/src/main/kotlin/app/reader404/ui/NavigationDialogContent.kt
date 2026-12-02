package app.reader404.ui

import app.reader404.R
import app.reader404.library.LibraryBookmark
import app.reader404.storage.ListMatching

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

@Composable
internal fun NavigationDialogContent(
    model: BookmarkNavigationDialog,
    controller: BookmarkController,
    dismiss: () -> Unit,
) {
    var renaming by remember { mutableStateOf<LibraryBookmark?>(null) }
    val filterable =
        model.bookmarks ||
            model.sectionTitle !in setOf(R.string.bookmark_pages, R.string.bookmark_lines) ||
            model.sections.size <= 5000
    val sections =
        remember(model.sections, model.chapterQuery) {
            if (model.chapterQuery.isEmpty()) model.sections
            else
                model.sections.filter {
                    ListMatching.matches(model.chapterQuery, it.title, it.detail)
                }
        }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(model.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * .6f).dp)) {
                PrimaryTabRow(selectedTabIndex = if (model.bookmarks) 1 else 0) {
                    Tab(
                        !model.bookmarks,
                        { model.select(false) },
                        Modifier.testTag("navigation-chapters-tab"),
                        text = { Text(stringResource(model.sectionTitle)) },
                        icon = { ReaderGlyph("chapters") },
                    )
                    Tab(
                        model.bookmarks,
                        { model.select(true) },
                        Modifier.testTag("navigation-bookmarks-tab"),
                        text = { Text(stringResource(R.string.bookmarks)) },
                        icon = { ReaderGlyph("bookmark") },
                    )
                }
                if (filterable)
                    OutlinedTextField(
                        model.query,
                        model::filter,
                        modifier =
                            Modifier.fillMaxWidth()
                                .padding(vertical = 8.dp)
                                .testTag("navigation-filter"),
                        singleLine = true,
                        label = { Text(stringResource(R.string.chm_filter)) },
                    )
                Box(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 340.dp)) {
                    if (model.bookmarks)
                        WindowedLibraryList(
                            model.marks,
                            model.scroll,
                            "navigation-items",
                            R.string.empty_bookmarks,
                            { it.id },
                            { _, _ -> },
                            {},
                        ) { mark ->
                            var menu by remember(mark.id) { mutableStateOf(false) }
                            ListItem(
                                headlineContent = {
                                    Text(mark.title, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent = {
                                    Text(
                                        mark.detail,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                leadingContent = { ReaderGlyph("bookmark") },
                                trailingContent = {
                                    Box {
                                        IconButton(
                                            { menu = true },
                                            Modifier.testTag("navigation-more:${mark.id}"),
                                        ) {
                                            ReaderGlyph("more", stringResource(R.string.menu))
                                        }
                                        DropdownMenu(menu, { menu = false }) {
                                            DropdownMenuItem(
                                                text = {
                                                    Text(stringResource(R.string.file_rename))
                                                },
                                                onClick = {
                                                    menu = false
                                                    renaming = mark
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = {
                                                    Text(stringResource(R.string.remove_bookmark))
                                                },
                                                onClick = {
                                                    menu = false
                                                    controller.remove(mark.restore()) {
                                                        model.refresh()
                                                    }
                                                },
                                            )
                                        }
                                    }
                                },
                                modifier =
                                    Modifier.testTag("navigation-bookmark:${mark.id}").clickable {
                                        dismiss()
                                        controller.open(mark.restore())
                                    },
                            )
                        }
                    else
                        LazyColumn(Modifier.fillMaxSize().testTag("navigation-items")) {
                            items(sections.size) { index ->
                                val section = sections[index]
                                ListItem(
                                    headlineContent = {
                                        Text(
                                            section.title,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    supportingContent =
                                        if (section.detail.isEmpty()) null
                                        else {
                                            {
                                                Text(
                                                    section.detail,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        },
                                    modifier =
                                        Modifier.padding(
                                                start = (section.depth.coerceIn(0, 12) * 10).dp
                                            )
                                            .testTag("navigation-section:$index")
                                            .clickable {
                                                dismiss()
                                                section.open.run()
                                            },
                                )
                            }
                        }
                }
            }
        },
        confirmButton = { TextButton(dismiss) { Text(stringResource(R.string.close)) } },
        dismissButton = {
            if (model.bookmarks)
                TextButton(
                    { controller.add { model.refresh() } },
                    Modifier.testTag("navigation-add"),
                ) {
                    Text(stringResource(R.string.add_reading_bookmark))
                }
        },
    )
    renaming?.let { mark ->
        var title by remember(mark.id) { mutableStateOf(mark.title) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(stringResource(R.string.file_rename)) },
            text = {
                OutlinedTextField(
                    title,
                    { title = it },
                    singleLine = true,
                    modifier = Modifier.testTag("bookmark-name"),
                )
            },
            confirmButton = {
                TextButton(
                    {
                        controller.app.lifecycleScope.launch {
                            controller.app.libraryState.library.renameBookmark(
                                mark.id,
                                title.trim(),
                            )
                            controller.changed()
                            model.refresh()
                        }
                        renaming = null
                    },
                    enabled = title.isNotBlank(),
                    modifier = Modifier.testTag("bookmark-name-save"),
                ) {
                    Text(stringResource(android.R.string.ok))
                }
            },
            dismissButton = {
                TextButton({ renaming = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}
