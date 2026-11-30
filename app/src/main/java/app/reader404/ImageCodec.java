package app.reader404;

import android.graphics.*;
import android.media.ExifInterface;
import android.net.Uri;
import android.util.Size;
import com.caverock.androidsvg.SVG;
import com.github.penfeizhou.animation.FrameAnimationDrawable;
import com.github.penfeizhou.animation.apng.APNGDrawable;
import com.github.penfeizhou.animation.gif.GifDrawable;
import com.github.penfeizhou.animation.webp.WebPDrawable;
import com.radzivon.bartoshyk.avif.coder.*;
import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** Decodes only requested pictures. Raster regions and explicit budgets bound large-image work. */
final class ImageCodec {
  static final int MAX_PIXELS = 2_000_000, MAX_EDGE = 3072;
  static final long CONTAINER_LIMIT = 32L * 1024 * 1024;

  record Metadata(int width, int height, int orientation, boolean animated, String kind) {
    float ratio() {
      return height / (float) Math.max(1, width);
    }
  }

  record Raster(Bitmap bitmap, RectF area) {}

  record Animation(FrameAnimationDrawable<?> drawable, File file) implements AutoCloseable {
    public void close() {
      drawable.setCallback(null);
      drawable.stop();
      file.delete();
    }
  }

  final android.content.Context context;
  final StorageAccess storage;

  ImageCodec(android.content.Context c, StorageAccess s) {
    context = c;
    storage = s;
  }

  static int sample(int width, int height, int target) {
    int n = 1;
    while ((long) ((width + n - 1) / n) * ((height + n - 1) / n) > target && n < (1 << 28)) n *= 2;
    return n;
  }

  static int[] bounded(int width, int height, int pixels) {
    double scale =
        Math.min(
            1,
            Math.min(
                Math.sqrt(pixels / ((double) width * height)),
                MAX_EDGE / (double) Math.max(width, height)));
    return new int[] {Math.max(1, (int) (width * scale)), Math.max(1, (int) (height * scale))};
  }

  byte[] bytes(Uri uri, long limit) throws IOException {
    try (InputStream in = storage.open(uri);
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] buffer = new byte[32768];
      int n;
      long total = 0;
      while ((n = in.read(buffer)) != -1) {
        check();
        if ((total += n) > limit) throw new IOException("image_limit");
        out.write(buffer, 0, n);
      }
      return out.toByteArray();
    }
  }

  static void check() throws InterruptedIOException {
    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
  }

  Metadata inspect(Uri uri, String name) throws Exception {
    String kind = DocumentKind.extension(name);
    byte[] signature;
    try (InputStream in = storage.open(uri)) {
      signature = DocumentLoader.readHead(in, 128);
    }
    String asciiSignature = new String(signature, java.nio.charset.StandardCharsets.ISO_8859_1);
    if (signature.length >= 3 && (signature[0] & 255) == 255 && (signature[1] & 255) == 216)
      kind = "jpg";
    else if (asciiSignature.startsWith("GIF8")) kind = "gif";
    else if (signature.length >= 8
        && (signature[0] & 255) == 137
        && asciiSignature.substring(1).startsWith("PNG")) kind = "png";
    else if (asciiSignature.startsWith("RIFF") && asciiSignature.contains("WEBP")) kind = "webp";
    else if (asciiSignature.startsWith("II*\0")
        || asciiSignature.startsWith("MM\0*")
        || asciiSignature.startsWith("II+\0")
        || asciiSignature.startsWith("MM\0+")) kind = "tiff";
    else if (asciiSignature.contains("ftypavif") || asciiSignature.contains("ftypavis"))
      kind = "avif";
    else if (asciiSignature.contains("ftypheic")
        || asciiSignature.contains("ftypheix")
        || asciiSignature.contains("ftypmif1")
        || asciiSignature.contains("ftypmsf1")) kind = "heif";
    else if (!ImageKinds.EXTENSIONS.contains(kind) && "image/svg+xml".equals(storage.mime(uri)))
      kind = "svg";
    if (kind.equals("svg") || kind.equals("svgz")) {
      SVG svg = svg(uri, kind);
      float w = svg.getDocumentWidth(), h = svg.getDocumentHeight();
      RectF vb = svg.getDocumentViewBox();
      if (w <= 0 || h <= 0) {
        w = vb == null ? 800 : vb.width();
        h = vb == null ? 1000 : vb.height();
      }
      return valid((int) Math.ceil(w), (int) Math.ceil(h), 1, false, "svg");
    }
    if (kind.equals("tif") || kind.equals("tiff")) {
      try (TiffInput input = tiffInput(uri)) {
        int[] info = TiffNative.info(input.fd().getFd());
        if (info == null || info.length != 3) throw new IOException("image_invalid");
        int o = info[2];
        return valid(o >= 5 ? info[1] : info[0], o >= 5 ? info[0] : info[1], o, false, "tiff");
      }
    }
    if (Arrays.asList("avif", "heic", "heif").contains(kind)) {
      try {
        byte[] data = bytes(uri, CONTAINER_LIMIT);
        Size size = new Coder().getSize(data);
        if (size == null || (long) size.getWidth() * size.getHeight() > 32_000_000)
          throw new IOException("image_limit");
        return valid(size.getWidth(), size.getHeight(), 1, false, kind);
      } catch (Exception | LinkageError failure) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = storage.open(uri)) {
          BitmapFactory.decodeStream(in, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw failure;
        if ((long) bounds.outWidth * bounds.outHeight > 32_000_000)
          throw new IOException("image_limit");
        return valid(bounds.outWidth, bounds.outHeight, 1, false, kind);
      }
    }
    BitmapFactory.Options options = new BitmapFactory.Options();
    options.inJustDecodeBounds = true;
    try (InputStream in = storage.open(uri)) {
      BitmapFactory.decodeStream(in, null, options);
    }
    int orientation = 1;
    if (Arrays.asList("jpg", "jpeg", "jpe", "jfif").contains(kind))
      try (InputStream in = storage.open(uri)) {
        orientation = new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
      }
    boolean animated = false;
    if (Arrays.asList("gif", "webp", "png", "apng").contains(kind)) {
      byte[] head;
      try (InputStream in = storage.open(uri)) {
        head = DocumentLoader.readHead(in, 65536);
      }
      String ascii = new String(head, java.nio.charset.StandardCharsets.ISO_8859_1);
      animated = kind.equals("gif") || ascii.contains("ANIM") || ascii.contains("acTL");
      if (ascii.contains("acTL")) kind = "apng";
    }
    return valid(
        orientation >= 5 ? options.outHeight : options.outWidth,
        orientation >= 5 ? options.outWidth : options.outHeight,
        orientation,
        animated,
        kind);
  }

  float dpi(Uri uri) {
    try (InputStream in = storage.open(uri)) {
      ExifInterface exif = new ExifInterface(in);
      double resolution = exif.getAttributeDouble("XResolution", 0);
      if (exif.getAttributeInt("ResolutionUnit", 2) == 3) resolution *= 2.54;
      return resolution >= 36 && resolution <= 4800 ? (float) resolution : 160;
    } catch (Exception ignored) {
      return 160;
    }
  }

  static Metadata valid(int w, int h, int o, boolean animated, String kind) throws IOException {
    if (w <= 0 || h <= 0 || w > 2_000_000 || h > 2_000_000) throw new IOException("image_invalid");
    return new Metadata(w, h, Math.max(1, Math.min(8, o)), animated, kind);
  }

  record TiffInput(android.os.ParcelFileDescriptor fd, File cache) implements AutoCloseable {
    public void close() throws IOException {
      try {
        fd.close();
      } finally {
        if (cache != null) cache.delete();
      }
    }
  }

  TiffInput tiffInput(Uri uri) throws IOException {
    android.os.ParcelFileDescriptor fd = openDescriptor(uri);
    try {
      android.system.Os.lseek(fd.getFileDescriptor(), 0, android.system.OsConstants.SEEK_SET);
      return new TiffInput(fd, null);
    } catch (android.system.ErrnoException nonseekable) {
      fd.close();
    }
    File file = File.createTempFile("image-seekable-", ".data", context.getCacheDir());
    try {
      try (InputStream in = storage.open(uri);
          OutputStream out = new FileOutputStream(file)) {
        byte[] buffer = new byte[65536];
        int n;
        long total = 0;
        while ((n = in.read(buffer)) != -1) {
          check();
          if ((total += n) > 256L * 1024 * 1024) throw new IOException("image_limit");
          out.write(buffer, 0, n);
        }
      }
      return new TiffInput(
          android.os.ParcelFileDescriptor.open(
              file, android.os.ParcelFileDescriptor.MODE_READ_ONLY),
          file);
    } catch (IOException | RuntimeException e) {
      file.delete();
      throw e;
    }
  }

  android.os.ParcelFileDescriptor openDescriptor(Uri uri) throws IOException {
    android.os.ParcelFileDescriptor fd =
        "file".equals(uri.getScheme())
            ? android.os.ParcelFileDescriptor.open(
                new File(uri.getPath()), android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            : storage.resolver.openFileDescriptor(uri, "r");
    if (fd == null) throw new IOException("access");
    return fd;
  }

  SVG svg(Uri uri, String kind) throws Exception {
    byte[] data;
    if (kind.equals("svgz")) {
      try (InputStream raw = storage.open(uri);
          InputStream in = new GZIPInputStream(raw);
          ByteArrayOutputStream out = new ByteArrayOutputStream()) {
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) != -1) {
          check();
          if (out.size() + n > 4 * 1024 * 1024) throw new IOException("image_limit");
          out.write(b, 0, n);
        }
        data = out.toByteArray();
      }
    } else data = bytes(uri, 4 * 1024 * 1024);
    String text = TextCodec.decode(data);
    String lower = text.toLowerCase(Locale.ROOT);
    if (lower.contains("<!doctype") || lower.contains("<!entity"))
      throw new IOException("image_invalid");
    java.util.regex.Matcher embedded =
        java.util.regex.Pattern.compile(
                "(?is)<image\\b[^>]*?(?:href|xlink:href)\\s*=\\s*[\"']data:image/[^;\"']+;base64,([^\"']*)")
            .matcher(text);
    long pixels = 0;
    while (embedded.find()) {
      byte[] encoded = android.util.Base64.decode(embedded.group(1), android.util.Base64.DEFAULT);
      BitmapFactory.Options options = new BitmapFactory.Options();
      options.inJustDecodeBounds = true;
      BitmapFactory.decodeByteArray(encoded, 0, encoded.length, options);
      if (options.outWidth > 0 && options.outHeight > 0)
        pixels += (long) options.outWidth * options.outHeight;
      if (pixels > 4000000) throw new IOException("image_limit");
    }
    return SVG.getFromInputStream(new ByteArrayInputStream(data));
  }

  static Matrix orientation(int o) {
    float[][] values = {
      {1, 0, 0, 0, 1, 0, 0, 0, 1},
      {-1, 0, 1, 0, 1, 0, 0, 0, 1},
      {-1, 0, 1, 0, -1, 1, 0, 0, 1},
      {1, 0, 0, 0, -1, 1, 0, 0, 1},
      {0, 1, 0, 1, 0, 0, 0, 0, 1},
      {0, -1, 1, 1, 0, 0, 0, 0, 1},
      {0, -1, 1, -1, 0, 1, 0, 0, 1},
      {0, 1, 0, -1, 0, 1, 0, 0, 1}
    };
    Matrix matrix = new Matrix();
    matrix.setValues(values[Math.max(0, Math.min(7, o - 1))]);
    return matrix;
  }

  static Bitmap orient(Bitmap raw, int o) {
    if (o <= 1) return raw;
    Matrix m = orientation(o);
    float[] v = new float[9];
    m.getValues(v);
    v[2] = v[5] = 0;
    m.setValues(v);
    Bitmap result = Bitmap.createBitmap(raw, 0, 0, raw.getWidth(), raw.getHeight(), m, true);
    if (result != raw) raw.recycle();
    return result;
  }

  Raster decode(Uri uri, Metadata meta, RectF wanted, int pixels) throws Exception {
    check();
    pixels = Math.min(MAX_PIXELS, Math.max(1024, pixels));
    RectF full = new RectF(0, 0, 1, 1), area = new RectF(wanted);
    if (!area.intersect(full) || area.width() <= 0 || area.height() <= 0)
      throw new IOException("image_invalid");
    if (meta.kind().equals("svg")) {
      int[] size =
          bounded(
              Math.max(1, (int) (meta.width() * area.width())),
              Math.max(1, (int) (meta.height() * area.height())),
              pixels);
      Bitmap b = Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888);
      Canvas canvas = new Canvas(b);
      canvas.scale(
          size[0] / (meta.width() * area.width()), size[1] / (meta.height() * area.height()));
      canvas.translate(-area.left * meta.width(), -area.top * meta.height());
      SVG svg =
          svg(uri, storage.name(uri).toLowerCase(Locale.ROOT).endsWith("svgz") ? "svgz" : "svg");
      svg.setDocumentWidth(meta.width());
      svg.setDocumentHeight(meta.height());
      svg.renderToCanvas(canvas);
      return new Raster(b, area);
    }
    if (meta.kind().equals("tiff")) {
      int rawW = meta.orientation() >= 5 ? meta.height() : meta.width(),
          rawH = meta.orientation() >= 5 ? meta.width() : meta.height();
      int[] size = bounded(rawW, rawH, pixels);
      try (TiffInput input = tiffInput(uri)) {
        Bitmap raw = TiffNative.decode(input.fd().getFd(), size[0], size[1]);
        if (raw == null) throw new IOException("image_invalid");
        return new Raster(orient(raw, meta.orientation()), full);
      }
    }
    if (Arrays.asList("avif", "heic", "heif").contains(meta.kind())) {
      int[] size = bounded(meta.width(), meta.height(), pixels);
      try {
        Bitmap b =
            new Coder()
                .decodeSampled(
                    bytes(uri, CONTAINER_LIMIT),
                    size[0],
                    size[1],
                    PreferredColorConfig.RGBA_8888,
                    ScaleMode.FIT,
                    ScalingQuality.DEFAULT);
        if (b == null) throw new IOException("image_invalid");
        return new Raster(b, full);
      } catch (Exception | LinkageError failure) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        options.inSampleSize = sample(meta.width(), meta.height(), pixels);
        try (InputStream in = storage.open(uri)) {
          Bitmap b = BitmapFactory.decodeStream(in, null, options);
          if (b == null) throw failure;
          return new Raster(b, full);
        }
      }
    }
    boolean regional =
        Arrays.asList("jpg", "jpeg", "jpe", "jfif", "png", "webp").contains(meta.kind());
    if (regional) {
      Matrix matrix = orientation(meta.orientation()), inverse = new Matrix();
      matrix.invert(inverse);
      RectF rawArea = new RectF(area);
      inverse.mapRect(rawArea);
      int rw = meta.orientation() >= 5 ? meta.height() : meta.width(),
          rh = meta.orientation() >= 5 ? meta.width() : meta.height();
      Rect region =
          new Rect(
              Math.max(0, (int) Math.floor(rawArea.left * rw)),
              Math.max(0, (int) Math.floor(rawArea.top * rh)),
              Math.min(rw, (int) Math.ceil(rawArea.right * rw)),
              Math.min(rh, (int) Math.ceil(rawArea.bottom * rh)));
      try (InputStream in = storage.open(uri)) {
        @SuppressWarnings("deprecation")
        BitmapRegionDecoder decoder = BitmapRegionDecoder.newInstance(in, false);
        if (decoder != null)
          try {
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = sample(region.width(), region.height(), pixels);
            opt.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap b = decoder.decodeRegion(region, opt);
            if (b != null) {
              RectF actual =
                  new RectF(
                      region.left / (float) rw,
                      region.top / (float) rh,
                      region.right / (float) rw,
                      region.bottom / (float) rh);
              matrix.mapRect(actual);
              return new Raster(orient(b, meta.orientation()), actual);
            }
          } finally {
            decoder.recycle();
          }
      } catch (IOException | IllegalArgumentException ignored) {
        /* A provider/codec may require the sampled whole-file path. */
      }
    }
    BitmapFactory.Options opt = new BitmapFactory.Options();
    opt.inSampleSize = sample(meta.width(), meta.height(), pixels);
    opt.inPreferredConfig = Bitmap.Config.ARGB_8888;
    try (InputStream in = storage.open(uri)) {
      Bitmap b = BitmapFactory.decodeStream(in, null, opt);
      if (b == null) throw new IOException("image_invalid");
      return new Raster(orient(b, meta.orientation()), full);
    }
  }

  static void animationBudget(File file, Metadata meta) throws IOException {
    if ((long) meta.width() * meta.height() > 32_000_000)
      throw new IOException("image_animation_limit");
    if (meta.kind().equals("apng")) {
      try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
        in.seek(8);
        int frames = 0;
        while (in.getFilePointer() + 12 <= in.length()) {
          long length = Integer.toUnsignedLong(in.readInt());
          int type = in.readInt();
          long end = in.getFilePointer() + length + 4;
          if (end > in.length()) throw new IOException("image_invalid");
          if (type == 0x6163544c && (length < 8 || Integer.toUnsignedLong(in.readInt()) > 5000))
            throw new IOException("image_animation_limit");
          if (type == 0x6663544c && ++frames > 5000) throw new IOException("image_animation_limit");
          in.seek(end);
        }
      }
      return;
    }
    if (meta.kind().equals("webp")) {
      try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
        in.seek(12);
        int frames = 0;
        while (in.getFilePointer() + 8 <= in.length()) {
          int type = in.readInt();
          long length = Integer.toUnsignedLong(Integer.reverseBytes(in.readInt()));
          long end = in.getFilePointer() + length + (length & 1);
          if (end > in.length()) throw new IOException("image_invalid");
          if (type == 0x414e4d46 && ++frames > 5000) throw new IOException("image_animation_limit");
          in.seek(end);
        }
      }
      return;
    }
    if (!meta.kind().equals("gif")) return;
    try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
      if (in.length() < 13) throw new IOException("image_invalid");
      in.seek(10);
      int flags = in.readUnsignedByte();
      in.skipBytes(2);
      if ((flags & 128) != 0) in.seek(in.getFilePointer() + 3L * (1 << ((flags & 7) + 1)));
      int frames = 0;
      long pixels = 0;
      while (in.getFilePointer() < in.length()) {
        int block = in.readUnsignedByte();
        if (block == 0x3b) break;
        if (block == 0x21) {
          in.readUnsignedByte();
          skipBlocks(in);
        } else if (block == 0x2c) {
          in.skipBytes(4);
          int w = in.readUnsignedByte() | (in.readUnsignedByte() << 8),
              h = in.readUnsignedByte() | (in.readUnsignedByte() << 8),
              packed = in.readUnsignedByte();
          if (++frames > 5000 || (pixels += (long) w * h) > 32_000_000)
            throw new IOException("image_animation_limit");
          if ((packed & 128) != 0) in.seek(in.getFilePointer() + 3L * (1 << ((packed & 7) + 1)));
          in.readUnsignedByte();
          skipBlocks(in);
        } else throw new IOException("image_invalid");
      }
    }
  }

  static void skipBlocks(RandomAccessFile in) throws IOException {
    int n;
    while ((n = in.readUnsignedByte()) != 0) {
      long end = in.getFilePointer() + n;
      if (end > in.length()) throw new EOFException();
      in.seek(end);
    }
  }

  Animation animation(Uri uri, Metadata meta) throws Exception {
    if (!meta.animated()) return null;
    File file = File.createTempFile("image-animation-", ".data", context.getCacheDir());
    try {
      try (InputStream in = storage.open(uri);
          OutputStream out = new FileOutputStream(file)) {
        byte[] b = new byte[32768];
        int n;
        long total = 0;
        while ((n = in.read(b)) != -1) {
          check();
          if ((total += n) > 16 * 1024 * 1024) throw new IOException("image_animation_limit");
          out.write(b, 0, n);
        }
      }
      animationBudget(file, meta);
      FrameAnimationDrawable<?> d =
          switch (meta.kind()) {
            case "gif" -> GifDrawable.fromFile(file.getPath());
            case "webp" -> WebPDrawable.fromFile(file.getPath());
            case "apng" -> APNGDrawable.fromFile(file.getPath());
            default -> null;
          };
      if (d == null) {
        file.delete();
        return null;
      }
      d.setAutoPlay(false);
      int[] size = bounded(meta.width(), meta.height(), 250_000);
      d.setBounds(0, 0, size[0], size[1]);
      if (d.getFrameSeqDecoder().getFrameCount() > 5000) {
        d.stop();
        throw new IOException("image_animation_limit");
      }
      return new Animation(d, file);
    } catch (Exception | LinkageError | OutOfMemoryError e) {
      file.delete();
      throw e;
    }
  }
}
