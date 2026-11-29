package app.reader404;

import java.util.*;

final class ImageKinds {
  static final Set<String> EXTENSIONS =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "jpg", "jpeg", "jpe", "jfif", "png", "apng", "gif", "webp", "bmp", "heic", "heif",
                  "avif", "tif", "tiff", "svg", "svgz")));
  static final Set<String> MIMES =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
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
                  "image/svg+xml")));

  static boolean supported(String name, String mime) {
    return EXTENSIONS.contains(DocumentKind.extension(name)) || MIMES.contains(mime);
  }

  static String mime(String name) {
    return switch (DocumentKind.extension(name)) {
      case "jpg", "jpeg", "jpe", "jfif" -> "image/jpeg";
      case "png", "apng" -> "image/png";
      case "gif" -> "image/gif";
      case "webp" -> "image/webp";
      case "bmp" -> "image/bmp";
      case "heic" -> "image/heic";
      case "heif" -> "image/heif";
      case "avif" -> "image/avif";
      case "tif", "tiff" -> "image/tiff";
      case "svg", "svgz" -> "image/svg+xml";
      default -> "application/octet-stream";
    };
  }

  private ImageKinds() {}
}
