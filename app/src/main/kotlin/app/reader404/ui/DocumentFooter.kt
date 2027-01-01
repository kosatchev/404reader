package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import androidx.compose.runtime.*

/** HTML and standalone source files expose the same document menu as books and page readers. */
@Composable
internal fun DocumentFooter(app: MainActivity, state: ReaderWorkspaceState) {
    var expanded by remember(state.session, app.current?.id()) { mutableStateOf(false) }
    val book = state.session as? BookReaderSession
    val pdf = state.session as? PdfReaderSession
    val web = state.session as? WebReaderSession
    val zim = state.session as? ZimReaderSession
    val marks = app.bookmarks.mode()
    val code = state.standalone || state.expanded && state.sourceVisible
    val footer = if (zim != null) zim.footer else if (pdf != null) pdf.footer else if (!code && book != null) book.footer else if (code || web == null) ReaderFooterState(
        title = app.bookmarks.label(app.s(R.string.bookmark_navigation)),
        bookmarks = marks,
        previous = app.ready && marks && app.bookmarks.canStep(-1),
        next = app.ready && marks && app.bookmarks.canStep(1),
        previousLabel = R.string.bookmark_previous,
        nextLabel = R.string.bookmark_next,
        toolsLabel = R.string.document_menu,
    ) else web.footer
    ReaderDocumentFooter(app,
        footer.copy(sourceLabel = if (state.standalone || zim != null) null
            else if (pdf != null) R.string.pdf_page_text else if (state.sourceVisible) R.string.close_source else R.string.show_source,
            sourceIcon = if (pdf != null) "text" else "code",
            sourceSelected = state.sourceVisible),
        ReaderFooterActions(
            { if (zim != null) zim.turn(-1) else if (pdf != null) pdf.turn(-1) else if (code) app.bookmarks.step(-1) else if (book != null) book.turn(-1) else web?.turn(-1) },
            { if (zim != null) zim.turn(1) else if (pdf != null) pdf.turn(1) else if (code) app.bookmarks.step(1) else if (book != null) book.turn(1) else web?.turn(1) },
            { app.bookmarks.show(marks) },
            { app.toggleSource() },
            { expanded = true },
        ),
        compactPosition = state.sourceVisible,
        sourceControls = { if (state.sourceVisible) ReaderSourceControls(app, state) },
        sourceSearch = if (state.searchVisible && state.searchInCode) ({
            HeaderSearchInput(app.searchInput, app.searchFocusRequest, app::editSearch,
                androidx.compose.ui.Modifier.weight(1f), R.string.search_hint, "source-search-input")
        }) else null,
        entries = app::documentTools, expanded = expanded, dismiss = { expanded = false }, preferBelow = state.sourceVisible)
}
