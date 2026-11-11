package app.reader404;

import android.content.Context;
import android.graphics.*;
import java.io.*;
import java.util.*;

/** Small disposable cover thumbnails; full book assets stay in their private source container. */
final class BookCover {
  static File file(Context context, String key) {
    return key.matches("[a-f0-9]{64}")
        ? new File(new File(context.getCacheDir(), "book-covers"), key + ".jpg")
        : null;
  }

  static String save(Context context, BookContent book) {
    if (book.cover.isEmpty()) return "";
    Bitmap bitmap = null, small = null;
    try {
      File target = file(context, book.fingerprint);
      if (target.isFile()) return book.fingerprint;
      byte[] bytes = book.read(book.cover, 4 * 1024 * 1024);
      BitmapFactory.Options opts = new BitmapFactory.Options();
      opts.inJustDecodeBounds = true;
      BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
      if (opts.outWidth <= 0 || opts.outHeight <= 0) return "";
      opts.inJustDecodeBounds = false;
      opts.inSampleSize = 1;
      while (opts.outWidth / opts.inSampleSize > 512 || opts.outHeight / opts.inSampleSize > 512)
        opts.inSampleSize *= 2;
      bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
      if (bitmap == null) return "";
      float scale = Math.min(160f / bitmap.getWidth(), 224f / bitmap.getHeight());
      small =
          Bitmap.createScaledBitmap(
              bitmap,
              Math.max(1, Math.round(bitmap.getWidth() * scale)),
              Math.max(1, Math.round(bitmap.getHeight() * scale)),
              true);
      target.getParentFile().mkdirs();
      try (OutputStream out = new FileOutputStream(target)) {
        small.compress(Bitmap.CompressFormat.JPEG, 85, out);
      }
      File[] old = target.getParentFile().listFiles();
      if (old != null && old.length > 512) {
        Arrays.sort(old, Comparator.comparingLong(File::lastModified));
        for (int i = 0; i < old.length - 512; i++) old[i].delete();
      }
      return book.fingerprint;
    } catch (Exception | OutOfMemoryError ignored) {
      return "";
    } finally {
      if (small != null && small != bitmap) small.recycle();
      if (bitmap != null) bitmap.recycle();
    }
  }
}
