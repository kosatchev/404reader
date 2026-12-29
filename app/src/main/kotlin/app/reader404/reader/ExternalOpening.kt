package app.reader404.reader

import android.content.SharedPreferences
import app.reader404.formats.ComicArchive
import app.reader404.media.ImageKinds
import app.reader404.media.VideoKinds

/** Presentation defaults apply only to ACTION_VIEW requests, after format detection succeeds. */
internal object ExternalOpening {
    const val TEXT = "external_fullscreen_text"
    const val DOCUMENTS = "external_fullscreen_documents"
    const val IMAGES = "external_fullscreen_images"
    const val MEDIA = "external_fullscreen_media"
    const val WEB = "external_fullscreen_web"
    val keys = listOf(TEXT, DOCUMENTS, IMAGES, MEDIA, WEB)

    fun key(name: String, mime: String, animated: Boolean = false): String = when {
        DocumentKind.zim(name, mime) -> WEB
        DocumentKind.pdf(name, mime) || DocumentKind.djvu(name, mime) -> DOCUMENTS
        ComicArchive.supported(name, mime) -> IMAGES
        VideoKinds.supported(name, mime) || animated -> MEDIA
        ImageKinds.supported(name, mime) -> IMAGES
        DocumentKind.chm(name, mime) -> WEB
        DocumentKind.ebook(name, mime) || DocumentKind.text(name, mime) -> TEXT
        else -> WEB
    }

    fun fullscreen(preferences: SharedPreferences, name: String, mime: String, animated: Boolean) =
        preferences.getBoolean(key(name, mime, animated), false)
}
