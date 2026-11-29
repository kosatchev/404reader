package app.reader404;

import java.util.*;

/** Containers accepted for local clips; actual codec support is reported by the player. */
final class VideoKinds {
  static final Set<String> EXTENSIONS = Set.of("mp4", "m4v", "mov", "webm", "mkv", "3gp", "3gpp");
  static final Set<String> MIMES = Set.of("video/mp4", "video/x-m4v", "video/quicktime",
      "video/webm", "video/x-matroska", "video/matroska", "video/3gpp");

  static boolean supported(String name, String mime) {
    return EXTENSIONS.contains(DocumentKind.extension(name)) || MIMES.contains(mime);
  }

  static String mime(String name) {
    return switch (DocumentKind.extension(name)) {
      case "mov" -> "video/quicktime";
      case "webm" -> "video/webm";
      case "mkv" -> "video/x-matroska";
      case "3gp", "3gpp" -> "video/3gpp";
      default -> "video/mp4";
    };
  }

  static boolean gallery(String name, String mime) {
    return ImageKinds.supported(name, mime) || supported(name, mime);
  }

  private VideoKinds() {}
}
