package app.reader404.reader

import app.reader404.formats.ComicArchive
import app.reader404.formats.zim.ZimVolumes
import app.reader404.media.ImageKinds
import app.reader404.media.VideoKinds

import java.util.Locale

internal object DocumentKind {
    @JvmStatic
    fun extension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot < 0) "" else name.substring(dot + 1).lowercase(Locale.ROOT)
    }

    @JvmStatic
    fun supported(name: String): Boolean {
        return (zimPart(name) == 0 || ComicArchive.supported(name, "") ||
            VideoKinds.gallery(name, "") ||
            ("|html|htm|xhtml|xht|xml|svg|css|js|json|txt|mht|mhtml|pdf|djvu|djv|chm|zim|mobi|azw|azw3|epub|fb2|fbz|zip|md|markdown|doc|docx|rtf|odt|fodt|"
                .contains("|" + extension(name) + "|") && !extension(name).isEmpty()))
    }

    @JvmStatic
    fun supported(name: String, mime: String): Boolean {
        if (
            (ComicArchive.supported(name, mime) ||
                VideoKinds.gallery(name, mime) ||
                djvu(name, mime) ||
                chm(name, mime) ||
                zim(name, mime) ||
                ebook(name, mime))
        )
            return true
        return (supported(name) ||
            listOf(
                    "application/pdf",
                    "text/html",
                    "application/xhtml+xml",
                    "application/xml",
                    "text/xml",
                    "image/svg+xml",
                    "text/plain",
                    "text/css",
                    "text/javascript",
                    "application/javascript",
                    "application/json",
                    "multipart/related",
                    "message/rfc822",
                    "application/x-mimearchive",
                    "text/mht",
                    "text/mhtml",
                )
                .contains(mime))
    }

    @JvmStatic
    fun ebook(name: String, mime: String): Boolean {
        return (richText(name, mime) ||
            word(name, mime) ||
            ("|mobi|azw|azw3|epub|fb2|fbz|zip|md|markdown|txt|"
                .contains("|" + extension(name) + "|") && !extension(name).isEmpty()) ||
            (listOf(
                    "application/x-mobipocket-ebook",
                    "application/vnd.amazon.ebook",
                    "application/x-mobi8-ebook",
                    "application/epub+zip",
                    "application/x-fictionbook+xml",
                    "text/markdown",
                    "text/plain",
                )
                .contains(mime) && !supportedNonBook(name)))
    }

    @JvmStatic
    fun supportedNonBook(name: String): Boolean {
        return zimPart(name) >= 0 || listOf(
                "html",
                "htm",
                "xhtml",
                "xml",
                "svg",
                "css",
                "js",
                "json",
                "mht",
                "mhtml",
                "pdf",
                "djvu",
                "djv",
                "chm",
                "zim",
            )
            .contains(extension(name))
    }

    @JvmStatic
    fun richText(name: String, mime: String): Boolean {
        return (listOf("rtf", "odt", "fodt").contains(extension(name)) ||
            listOf(
                    "application/rtf",
                    "text/rtf",
                    "application/x-rtf",
                    "application/vnd.oasis.opendocument.text",
                    "application/vnd.oasis.opendocument.text-flat-xml",
                )
                .contains(mime))
    }

    @JvmStatic
    fun word(name: String, mime: String): Boolean {
        return (listOf("doc", "docx").contains(extension(name)) ||
            listOf(
                    "application/msword",
                    "application/vnd.ms-word",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                )
                .contains(mime))
    }

    @JvmStatic
    fun kindle(name: String, mime: String): Boolean {
        return (listOf("mobi", "azw", "azw3").contains(extension(name)) ||
            listOf(
                    "application/x-mobipocket-ebook",
                    "application/vnd.amazon.ebook",
                    "application/x-mobi8-ebook",
                )
                .contains(mime))
    }

    @JvmStatic
    fun zimPart(name: String): Int = ZimVolumes.index(name)

    @JvmStatic
    fun zim(name: String, mime: String): Boolean =
        extension(name) == "zim" || zimPart(name) == 0 ||
            mime.substringBefore(';').trim().lowercase(Locale.ROOT) in
                listOf("application/x-zim", "application/zim", "application/vnd.zim")

    @JvmStatic
    fun chm(name: String, mime: String): Boolean {
        return (extension(name) == "chm" ||
            listOf(
                    "application/vnd.ms-htmlhelp",
                    "application/x-chm",
                    "application/chm",
                )
                .contains(mime))
    }

    @JvmStatic
    fun djvu(name: String, mime: String): Boolean {
        return (listOf("djvu", "djv").contains(extension(name)) ||
            listOf(
                    "image/vnd.djvu",
                    "image/x-djvu",
                    "application/x-djvu",
                    "image/vnd.djvu+multipage",
                    "image/vnd.djvu+singlepage",
                )
                .contains(mime))
    }

    @JvmStatic
    fun pdf(name: String, mime: String): Boolean {
        return extension(name) == "pdf" || "application/pdf" == mime
    }

    @JvmStatic
    fun text(name: String, mime: String): Boolean {
        val ext = extension(name)
        return ("|css|js|json|txt|".contains("|" + ext + "|") && !ext.isEmpty() ||
            (!supported(name) &&
                ((mime == "text/plain" ||
                    mime == "text/css" ||
                    mime.contains("javascript") ||
                    mime == "application/json"))))
    }

    @JvmStatic
    fun archive(name: String, mime: String): Boolean {
        return (extension(name) == "mht" ||
            extension(name) == "mhtml" ||
            mime == "multipart/related" ||
            mime == "message/rfc822" ||
            mime == "application/x-mimearchive" ||
            mime == "text/mht" ||
            mime == "text/mhtml")
    }

    @JvmStatic
    fun mime(name: String): String {
        if (VideoKinds.supported(name, "")) return VideoKinds.mime(name)
        if (ImageKinds.supported(name, "")) return ImageKinds.mime(name)
        return when (extension(name)) {
            "cbz" -> "application/vnd.comicbook+zip"
            "cbr" -> "application/vnd.comicbook-rar"
            "rtf" -> "application/rtf"
            "odt" -> "application/vnd.oasis.opendocument.text"
            "fodt" -> "application/vnd.oasis.opendocument.text-flat-xml"
            "doc" -> "application/msword"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "mobi" -> "application/x-mobipocket-ebook"
            "azw",
            "azw3" -> "application/vnd.amazon.ebook"
            "epub" -> "application/epub+zip"
            "fb2" -> "application/x-fictionbook+xml"
            "zip",
            "fbz" -> "application/zip"
            "md",
            "markdown" -> "text/markdown"
            "djvu",
            "djv" -> "image/vnd.djvu"
            "pdf" -> "application/pdf"
            "chm" -> "application/vnd.ms-htmlhelp"
            "zim", "zimaa" -> "application/x-zim"
            "html",
            "htm" -> "text/html"
            "xhtml",
            "xht" -> "application/xhtml+xml"
            "xml" -> "application/xml"
            "svg" -> "image/svg+xml"
            "css" -> "text/css"
            "js" -> "text/javascript"
            "json" -> "application/json"
            "txt" -> "text/plain"
            "bmp" -> "image/bmp"
            "shtml" -> "text/html"
            "eot" -> "application/vnd.ms-fontobject"
            "png" -> "image/png"
            "jpg",
            "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "ico" -> "image/x-icon"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "otf" -> "font/otf"
            "ttf" -> "font/ttf"
            "mp4" -> "video/mp4"
            "webm" -> "video/webm"
            "mp3" -> "audio/mpeg"
            else -> "application/octet-stream"
        }
    }
}
