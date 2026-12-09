package app.reader404.storage

import app.reader404.formats.ComicArchive
import app.reader404.media.VideoKinds
import app.reader404.reader.ReaderPosition

import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import org.json.JSONObject

/** Persisted document identity and position. JSON field names are an on-disk contract. */
internal class DocRef(@JvmField var uri: String) {
    @JvmField var tree = ""
    @JvmField var path = ""
    @JvmField var name = ""
    @JvmField var title = ""
    @JvmField var mime = ""
    @JvmField var fragment = ""
    @JvmField var chmPath = ""
    @JvmField var bookAnchor = ""
    @JvmField var author = ""
    @JvmField var cover = ""
    @JvmField var bookOffset = 0f
    @JvmField var bookProgress = 0f
    /** Cached document-wide progress from the visible reader; -1 means unknown. */
    @JvmField var overallProgress = -1f
    @JvmField var x = 0f
    @JvmField var y = 0f
    @JvmField var codeY = 0f
    @JvmField var pdfPage = 0
    @JvmField var pageHalf = 0
    @JvmField var pageHalfOrder = 0
    @JvmField var videoPosition = 0L
    @JvmField var pdfZoom = 1f
    @JvmField var pdfOffset = 0f
    @JvmField var pdfX = 0f
    @JvmField var pageZoomMode = ""
    @JvmField var progressUpdatedAt = 0L
    /** History can supply metadata before any reading position has been restored. */
    @JvmField var readingPositionKnown = true

    fun id(): String {
        val parsed = Uri.parse(uri).buildUpon().fragment(null).build()
        if (parsed.scheme == "content") {
            try {
                val document = DocumentsContract.getDocumentId(parsed)
                return Uri.Builder()
                    .scheme("content")
                    .authority(parsed.authority)
                    .appendPath("document")
                    .appendPath(document)
                    .build()
                    .toString()
            } catch (_: IllegalArgumentException) {}
        }
        return parsed.toString()
    }

    fun label(): String = title.ifEmpty { name.ifEmpty { uri } }

    fun copyProgress(saved: DocRef) {
        x = saved.x
        y = saved.y
        codeY = saved.codeY
        pdfPage = saved.pdfPage
        pageHalf = saved.pageHalf
        pageHalfOrder = saved.pageHalfOrder
        pdfZoom = saved.pdfZoom
        pageZoomMode = saved.pageZoomMode
        pdfOffset = saved.pdfOffset
        pdfX = saved.pdfX
        chmPath = saved.chmPath
        bookAnchor = saved.bookAnchor
        bookOffset = saved.bookOffset
        bookProgress = saved.bookProgress
        overallProgress = saved.overallProgress
        videoPosition = saved.videoPosition
        progressUpdatedAt = saved.progressUpdatedAt
        readingPositionKnown = saved.readingPositionKnown
        if (chmPath.isNotEmpty()) fragment = saved.fragment
    }

    fun clearProgress() {
        readingPositionKnown = true
        fragment = ""
        chmPath = ""
        bookAnchor = ""
        bookOffset = 0f
        bookProgress = 0f
        overallProgress = 0f
        x = 0f
        y = 0f
        codeY = 0f
        pdfOffset = 0f
        pdfX = 0f
        pdfPage = 0
        pageHalf = 0
        pageHalfOrder = 0
        videoPosition = 0L
    }

    fun readingDocument(): Boolean {
        val sourceName = name.ifEmpty { uri.toUri().lastPathSegment.orEmpty() }
        return !VideoKinds.gallery(sourceName, mime) || ComicArchive.supported(sourceName, mime)
    }

    fun affectedByProgressReset(id: String?): Boolean =
        if (id == null) readingDocument() else id() == id

    fun copy(): DocRef = fromJson(json())

    fun json(): JSONObject =
        JSONObject().apply {
            try {
                put("uri", uri)
                put("tree", tree)
                put("path", path)
                put("name", name)
                put("title", title)
                put("mime", mime)
                put("fragment", fragment)
                put("x", x.toDouble())
                put("y", y.toDouble())
                put("codeY", codeY.toDouble())
                put("chmPath", chmPath)
                put("bookAnchor", bookAnchor)
                put("bookOffset", bookOffset.toDouble())
                put("bookProgress", bookProgress.toDouble())
                put("overallProgress", overallProgress.toDouble())
                put("author", author)
                put("cover", cover)
                put("videoPosition", videoPosition)
                put("pdfPage", pdfPage)
                put("pageHalf", pageHalf)
                put("pageHalfOrder", pageHalfOrder)
                put("pdfZoom", pdfZoom.toDouble())
                put("pageZoomMode", pageZoomMode)
                put("pdfOffset", pdfOffset.toDouble())
                put("pdfX", pdfX.toDouble())
                put("progressUpdatedAt", progressUpdatedAt)
                put("readingPositionKnown", readingPositionKnown)
            } catch (_: Exception) {}
        }

    companion object {
        @JvmStatic
        fun fromJson(data: JSONObject): DocRef =
            DocRef(data.optString("uri")).apply {
                readingPositionKnown = data.optBoolean("readingPositionKnown", true)
                overallProgress = data.optDouble("overallProgress", -1.0).toFloat()
                    .takeIf { it.isFinite() && it in 0f..1f } ?: -1f
                tree = data.optString("tree")
                path = data.optString("path")
                name = data.optString("name")
                title = data.optString("title")
                mime = data.optString("mime")
                fragment = data.optString("fragment")
                x = data.optDouble("x", 0.0).toFloat()
                y = data.optDouble("y", 0.0).toFloat()
                codeY = data.optDouble("codeY", 0.0).toFloat()
                chmPath = data.optString("chmPath")
                bookAnchor = data.optString("bookAnchor")
                bookOffset = ReaderPosition.clamp(data.optDouble("bookOffset"))
                bookProgress = ReaderPosition.clamp(data.optDouble("bookProgress"))
                author = data.optString("author")
                cover = data.optString("cover")
                videoPosition = maxOf(0L, data.optLong("videoPosition", 0))
                pdfPage = data.optInt("pdfPage", 0)
                pageHalf = data.optInt("pageHalf", 0).coerceIn(0, 2)
                pageHalfOrder = data.optInt("pageHalfOrder", 0).coerceIn(0, 1)
                pdfZoom = data.optDouble("pdfZoom", 1.0).toFloat()
                pageZoomMode = data.optString("pageZoomMode")
                pdfOffset = data.optDouble("pdfOffset", 0.0).toFloat()
                pdfX = data.optDouble("pdfX", 0.0).toFloat()
                progressUpdatedAt = data.optLong("progressUpdatedAt").coerceAtLeast(0)
            }
    }
}
