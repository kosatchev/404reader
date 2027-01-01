package app.reader404.ui

import app.reader404.R
import app.reader404.library.LibraryBookmark
import app.reader404.storage.ListMatching

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun NavigationDialogContent(
    model: BookmarkNavigationDialog,
    controller: BookmarkController,
    dismiss: () -> Unit,
) {
    val pager = rememberPagerState(initialPage = if (model.bookmarks) 1 else 0, pageCount = { 2 })
    val scope = rememberCoroutineScope()
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collectLatest { page ->
            if (model.bookmarks != (page == 1)) model.select(page == 1)
        }
    }
    LaunchedEffect(model.bookmarks) {
        val page = if (model.bookmarks) 1 else 0
        if (!pager.isScrollInProgress && pager.currentPage != page) pager.scrollToPage(page)
    }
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
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        Column(Modifier.fillMaxWidth().height((LocalConfiguration.current.screenHeightDp * .85f).dp)
            .padding(horizontal = 16.dp).testTag("navigation-sheet")) {
            PrimaryTabRow(
                selectedTabIndex = pager.currentPage,
                indicator = {
                    TabRowDefaults.PrimaryIndicator(
                        width = Dp.Unspecified,
                        modifier = Modifier.tabIndicatorLayout { measurable, constraints, positions ->
                            val progress = (pager.currentPage + pager.currentPageOffsetFraction)
                                .coerceIn(0f, 1f)
                            val first = positions[0]
                            val last = positions[1]
                            val width = lerp(first.contentWidth, last.contentWidth, progress)
                                .roundToPx()
                            val left = lerp(
                                first.left + (first.width - first.contentWidth) / 2,
                                last.left + (last.width - last.contentWidth) / 2,
                                progress,
                            ).roundToPx()
                            val indicator = measurable.measure(constraints.copy(
                                minWidth = width, maxWidth = width))
                            layout(constraints.maxWidth, indicator.height) {
                                indicator.placeRelative(left, 0)
                            }
                        },
                    )
                },
            ) {
                Tab(
                    pager.currentPage == 0,
                    { scope.launch { pager.animateScrollToPage(0) } },
                    Modifier.testTag("navigation-chapters-tab"),
                    text = { Text(stringResource(model.sectionTitle)) },
                    icon = { ReaderGlyph("chapters") },
                )
                Tab(
                    pager.currentPage == 1,
                    { scope.launch { pager.animateScrollToPage(1) } },
                    Modifier.testTag("navigation-bookmarks-tab"),
                    text = { Text(stringResource(R.string.bookmarks)) },
                    icon = { ReaderGlyph("bookmark") },
                )
            }
            HorizontalPager(pager, modifier = Modifier.fillMaxWidth().weight(1f).testTag("navigation-items"),
                beyondViewportPageCount = 1) { page ->
                if (page == 1)
                    WindowedLibraryList(
                        model.marks,
                        model.scroll,
                        "navigation-bookmark-items",
                        R.string.empty_bookmarks,
                        { it.id },
                        { _, _ -> },
                        {},
                    ) { mark ->
                        var menu by remember(mark.id) { mutableStateOf(false) }
                        ListItem(
                            content = {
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
                                    ReaderTooltip(stringResource(R.string.menu)) {
                                        IconButton(
                                            { menu = true },
                                            Modifier.testTag("navigation-more:${mark.id}"),
                                        ) {
                                            ReaderGlyph("more", stringResource(R.string.menu))
                                        }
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
                    LazyColumn(Modifier.fillMaxSize().testTag("navigation-chapter-items")) {
                        items(sections.size) { index ->
                            val section = sections[index]
                            ListItem(
                                content = {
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
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (model.bookmarks)
                    TextButton(
                        { controller.add { model.refresh() } },
                        Modifier.testTag("navigation-add"),
                    ) {
                        Text(stringResource(R.string.add_reading_bookmark))
                    }
                TextButton(dismiss) { Text(stringResource(R.string.close)) }
            }
        }
    }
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
