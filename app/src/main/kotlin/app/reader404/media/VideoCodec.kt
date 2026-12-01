package app.reader404.media

import android.content.Context
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import kotlin.math.min

/** One retriever at a time on the album worker; output pixels are bounded. */
internal object VideoCodec {
    @JvmRecord
    data class Result(
        val metadata: ImageCodec.Metadata,
        val poster: ImageCodec.Raster?,
        val duration: Long,
    )

    @JvmStatic
    fun inspect(context: Context, uri: Uri, pixels: Int): Result {
        var metadata = ImageCodec.Metadata(900, 1600, 1, false, "video")
        var poster: ImageCodec.Raster? = null
        var duration = 0L
        var reader: MediaMetadataRetriever? = null
        try {
            reader = MediaMetadataRetriever()
            if (uri.scheme == "file") reader.setDataSource(uri.path)
            else reader.setDataSource(context, uri)
            var width =
                integer(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
            var height =
                integer(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
            val rotation =
                integer(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION))
            duration = number(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION))
            if (rotation == 90 || rotation == 270) {
                val swap = width
                width = height
                height = swap
            }
            if (width > 0 && height > 0 && width <= 65536 && height <= 65536)
                metadata = ImageCodec.Metadata(width, height, 1, false, "video")
            // API 26 cannot request a bounded frame; its placeholder remains until playback.
            if (Build.VERSION.SDK_INT >= 27) {
                val size =
                    ImageCodec.bounded(
                        metadata.width,
                        metadata.height,
                        pixels.coerceIn(1024, 120000),
                    )
                val bitmap =
                    reader.getScaledFrameAtTime(
                        0,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        size[0],
                        size[1],
                    )
                if (bitmap != null) {
                    if (bitmap.width.toLong() * bitmap.height <= 120000)
                        poster = ImageCodec.Raster(bitmap, RectF(0f, 0f, 1f, 1f))
                    else bitmap.recycle()
                }
            }
        } catch (_: Exception) {} catch (_: LinkageError) {} catch (
            _: OutOfMemoryError) {} finally {
            try {
                reader?.release()
            } catch (_: Exception) {}
        }
        return Result(metadata, poster, duration)
    }

    private fun integer(value: String?): Int = min(Int.MAX_VALUE.toLong(), number(value)).toInt()

    private fun number(value: String?): Long {
        if (value == null) return 0L
        return try {
            java.lang.Long.parseLong(value).coerceAtLeast(0L)
        } catch (_: RuntimeException) {
            0L
        }
    }
}
