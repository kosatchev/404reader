package app.reader404.ui

import app.reader404.AcceptanceRunner
import app.reader404.library.DocumentSnapshot
import app.reader404.library.LibraryBookmark
import app.reader404.library.ReadingBookmark
import app.reader404.storage.DocRef
import kotlinx.coroutines.runBlocking

/** Wait for the same accepted repository write used by document settings before reopening. */
internal object ComicTestState {
    @JvmStatic fun persist(runner: AcceptanceRunner, ref: DocRef) = runBlocking {
        runner.a.libraryState.library.save(DocumentSnapshot.capture(ref))
    }

    @JvmStatic fun savePageBookmark(runner: AcceptanceRunner, ref: DocRef) = runBlocking {
        val library = runner.a.libraryState.library
        library.save(DocumentSnapshot.capture(ref))
        for (old in library.bookmarkWindow(ref.id(), "", 0, 32)) library.removeBookmark(old.id)
        library.addBookmark(LibraryBookmark.capture(ReadingBookmark(
            "", ref.copy(), "Comic page", "Selected archive page", "page", false, 0, ref.pdfPage, 0)))
        library.flushPortable()
    }

    @JvmStatic fun bookmarkPages(runner: AcceptanceRunner, ref: DocRef): List<Int> = runBlocking {
        runner.a.libraryState.library.bookmarkWindow(ref.id(), "", 0, 32)
            .map { it.document.restore().pdfPage }
    }
}
