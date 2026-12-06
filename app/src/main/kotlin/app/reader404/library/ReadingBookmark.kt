package app.reader404.library

import app.reader404.storage.DocRef

import kotlin.math.abs

/** An independent saved place; updating document metadata never moves it. */
@JvmRecord
internal data class ReadingBookmark(
    val id: String,
    val ref: DocRef,
    val title: String,
    val detail: String,
    val kind: String,
    val source: Boolean,
    val line: Int,
    val sequence: Int,
    val created: Long,
) {
    fun matches(position: DocRef, type: String, inSource: Boolean, currentLine: Int): Boolean {
        if (kind != type || source != inSource || ref.id() != position.id()) return false
        if (ref.pageHalf != position.pageHalf) return false
        if (source && BookmarkStore.kind(ref) == "page" && ref.pdfPage != position.pdfPage) return false
        if (kind == "page") return ref.pdfPage == position.pdfPage
        if (kind == "media") return abs(ref.videoPosition - position.videoPosition) < 1000
        if (ref.chmPath != position.chmPath) return false
        if (source && line > 0 && currentLine > 0) return line == currentLine
        if (ref.bookAnchor.isNotEmpty() && position.bookAnchor.isNotEmpty()) {
            return ref.bookAnchor == position.bookAnchor &&
                abs(ref.bookOffset - position.bookOffset) < .01f
        }
        return abs(
            (if (source) ref.codeY else ref.y) - (if (source) position.codeY else position.y)
        ) < 12
    }
}
