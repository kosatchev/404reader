package app.reader404.media

import app.reader404.reader.DocumentKind

internal object ImageKinds {
    @JvmField
    val EXTENSIONS: Set<String> =
        java.util.Collections.unmodifiableSet(
            hashSetOf(
                "jpg",
                "jpeg",
                "jpe",
                "jfif",
                "png",
                "apng",
                "gif",
                "webp",
                "bmp",
                "heic",
                "heif",
                "avif",
                "tif",
                "tiff",
                "svg",
                "svgz",
            )
        )
    @JvmField
    val MIMES: Set<String> =
        java.util.Collections.unmodifiableSet(
            hashSetOf(
                "image/jpeg",
                "image/pjpeg",
                "image/png",
                "image/apng",
                "image/gif",
                "image/webp",
                "image/bmp",
                "image/x-ms-bmp",
                "image/heic",
                "image/heif",
                "image/avif",
                "image/tiff",
                "image/svg+xml",
            )
        )

    @JvmStatic
    fun supported(name: String, mime: String?): Boolean =
        DocumentKind.extension(name) in EXTENSIONS || mime in MIMES

    @JvmStatic
    fun mime(name: String): String =
        when (DocumentKind.extension(name)) {
            "jpg",
            "jpeg",
            "jpe",
            "jfif" -> "image/jpeg"
            "png",
            "apng" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "avif" -> "image/avif"
            "tif",
            "tiff" -> "image/tiff"
            "svg",
            "svgz" -> "image/svg+xml"
            else -> "application/octet-stream"
        }
}
