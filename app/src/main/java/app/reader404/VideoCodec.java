package app.reader404;

import android.content.Context;
import android.graphics.*;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;

/** One retriever at a time on the album worker. No full-resolution bitmap fallback. */
final class VideoCodec {
  record Result(ImageCodec.Metadata metadata, ImageCodec.Raster poster, long duration) {}

  static Result inspect(Context context, Uri uri, int pixels) {
    ImageCodec.Metadata metadata = new ImageCodec.Metadata(900, 1600, 1, false, "video");
    ImageCodec.Raster poster = null;
    long duration = 0;
    MediaMetadataRetriever reader = null;
    try {
      reader = new MediaMetadataRetriever();
      if ("file".equals(uri.getScheme())) reader.setDataSource(uri.getPath());
      else reader.setDataSource(context, uri);
      int width = integer(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
      int height = integer(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
      int rotation = integer(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
      duration = Math.max(0, number(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)));
      if (rotation == 90 || rotation == 270) { int swap = width; width = height; height = swap; }
      if (width > 0 && height > 0 && width <= 65536 && height <= 65536)
        metadata = new ImageCodec.Metadata(width, height, 1, false, "video");
      // API 26 cannot request a bounded frame. Keep a placeholder there until playback.
      if (Build.VERSION.SDK_INT >= 27) {
        int[] size = ImageCodec.bounded(metadata.width(), metadata.height(),
            Math.min(120000, Math.max(1024, pixels)));
        int w = size[0], h = size[1];
        Bitmap bitmap = reader.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h);
        if (bitmap != null) {
          if ((long) bitmap.getWidth() * bitmap.getHeight() <= 120000)
            poster = new ImageCodec.Raster(bitmap, new RectF(0, 0, 1, 1));
          else bitmap.recycle();
        }
      }
    } catch (Exception | LinkageError | OutOfMemoryError ignored) {
      // A platform thumbnail failure must not prevent ExoPlayer from opening the clip.
    } finally {
      try { if (reader != null) reader.release(); } catch (Exception ignored) {}
    }
    return new Result(metadata, poster, duration);
  }

  private static int integer(String value) { return (int) Math.min(Integer.MAX_VALUE, number(value)); }
  private static long number(String value) {
    try { return Math.max(0, Long.parseLong(value)); } catch (RuntimeException ignored) { return 0; }
  }

  private VideoCodec() {}
}
