package app.reader404.library

import app.reader404.storage.DocRef
import app.reader404.formats.ComicArchive
import app.reader404.media.VideoKinds
import app.reader404.reader.PageZoom
import org.json.JSONObject

/** Portable locations use source pages, logical chapters and document-relative offsets. */
internal object PortablePosition {
    fun write(ref: DocRef) = JSONObject().apply {
        put("kind", BookmarkStore.kind(ref))
        put("page", ref.pdfPage + 1)
        put("half", when (ref.pageHalf) { 1 -> "left"; 2 -> "right"; else -> "whole" })
        put("halfOrder", ref.pageHalfOrder)
        put("offset", ref.pdfOffset.toDouble()); put("horizontalOffset", ref.pdfX.toDouble())
        put("zoomMode", ref.pageZoomMode); put("zoom", ref.pdfZoom.toDouble())
        put("chapter", ref.chmPath); put("fragment", ref.fragment)
        put("anchor", ref.bookAnchor); put("anchorOffset", ref.bookOffset.toDouble())
        put("fraction", ref.bookProgress.toDouble())
        if (ref.overallProgress.isFinite() && ref.overallProgress in 0f..1f)
            put("overallFraction", ref.overallProgress.toDouble())
        put("scrollX", ref.x.toDouble()); put("scrollY", ref.y.toDouble())
        put("sourceScrollY", ref.codeY.toDouble()); put("videoPositionMs", ref.videoPosition)
        put("updatedAt",ref.progressUpdatedAt)
    }

    fun read(value: JSONObject, ref: DocRef): DocRef = ref.copy().apply {
        readingPositionKnown = true
        pdfPage = (value.optInt("page", 1) - 1).coerceAtLeast(0)
        pageHalf = when (value.optString("half")) { "left" -> 1; "right" -> 2; else -> 0 }
        pageHalfOrder = value.optInt("halfOrder").coerceIn(0, 1)
        pdfOffset = fraction(value, "offset")
        pdfZoom = PageZoom.clamp(finite(value, "zoom", 1f))
        // PDF/DjVu use source-page fractions; the gallery uses viewport widths.
        val horizontalLimit = if(VideoKinds.gallery(name,mime) || ComicArchive.supported(name,mime))
            (pdfZoom-1f).coerceAtLeast(0f) else 1f
        pdfX = finite(value, "horizontalOffset").coerceIn(0f,horizontalLimit)
        pageZoomMode = value.optString("zoomMode")
        chmPath = value.optString("chapter"); fragment = value.optString("fragment")
        bookAnchor = value.optString("anchor"); bookOffset = fraction(value, "anchorOffset")
        bookProgress = fraction(value, "fraction")
        overallProgress = finite(value, "overallFraction", -1f).takeIf { it in 0f..1f } ?: -1f
        x = finite(value, "scrollX").coerceAtLeast(0f)
        y = finite(value, "scrollY").coerceAtLeast(0f)
        codeY = finite(value, "sourceScrollY").coerceAtLeast(0f)
        videoPosition = value.optLong("videoPositionMs").coerceAtLeast(0)
        progressUpdatedAt = value.optLong("updatedAt").coerceAtLeast(0)
    }

    fun bookmark(mark: ReadingBookmark) = JSONObject().apply {
        put("id", mark.id); put("title", mark.title); put("detail", mark.detail)
        put("kind", mark.kind); put("source", mark.source); put("line", mark.line)
        put("sequence", mark.sequence); put("createdAt", mark.created)
        put("position", write(mark.ref))
    }

    fun bookmark(value: JSONObject, ref: DocRef) = ReadingBookmark(
        value.getString("id"), read(value.getJSONObject("position"), ref), value.optString("title"),
        value.optString("detail"), value.optString("kind", BookmarkStore.kind(ref)), value.optBoolean("source"),
        value.optInt("line").coerceAtLeast(0), value.optInt("sequence", -1).coerceAtLeast(-1), value.optLong("createdAt"),
    )

    private fun finite(value: JSONObject, key: String, fallback: Float = 0f) =
        value.optDouble(key, fallback.toDouble()).toFloat().takeIf { it.isFinite() } ?: fallback
    private fun fraction(value: JSONObject, key: String) = finite(value, key).coerceIn(0f, 1f)
}
