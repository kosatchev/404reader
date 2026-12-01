package app.reader404.media

import app.reader404.reader.DocumentKind

/** Accepted clip containers; the player reports actual codec support. */
internal object VideoKinds {
    @JvmField
    val EXTENSIONS: Set<String> =
        java.util.Set.of("mp4", "m4v", "mov", "webm", "mkv", "3gp", "3gpp")
    @JvmField
    val MIMES: Set<String> =
        java.util.Set.of(
            "video/mp4",
            "video/x-m4v",
            "video/quicktime",
            "video/webm",
            "video/x-matroska",
            "video/matroska",
            "video/3gpp",
        )

    @JvmStatic
    fun supported(name: String, mime: String?): Boolean =
        DocumentKind.extension(name) in EXTENSIONS || mime in MIMES

    @JvmStatic
    fun mime(name: String): String =
        when (DocumentKind.extension(name)) {
            "mov" -> "video/quicktime"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "3gp",
            "3gpp" -> "video/3gpp"
            else -> "video/mp4"
        }

    @JvmStatic
    fun gallery(name: String, mime: String?): Boolean =
        ImageKinds.supported(name, mime) || supported(name, mime)
}
