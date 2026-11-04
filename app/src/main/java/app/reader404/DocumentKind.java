package app.reader404;

import java.util.Locale;

final class DocumentKind {
  static String extension(String name) {
    int dot = name.lastIndexOf('.');
    return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
  }

  static boolean supported(String name) {
    return "|html|htm|xhtml|xht|xml|svg|css|js|json|txt|mht|mhtml|pdf|chm|"
            .contains("|" + extension(name) + "|")
        && !extension(name).isEmpty();
  }

  static boolean supported(String name, String mime) {
    if (chm(name, mime)) return true;
    return supported(name)
        || java.util.Arrays.asList(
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
                "text/mhtml")
            .contains(mime);
  }

  static boolean chm(String name, String mime) {
    return extension(name).equals("chm")
        || java.util.Arrays.asList(
                "application/vnd.ms-htmlhelp", "application/x-chm", "application/chm")
            .contains(mime);
  }

  static boolean pdf(String name, String mime) {
    return extension(name).equals("pdf") || "application/pdf".equals(mime);
  }

  static boolean text(String name, String mime) {
    String ext = extension(name);
    return "|css|js|json|txt|".contains("|" + ext + "|") && !ext.isEmpty()
        || !supported(name)
            && (mime.equals("text/plain")
                || mime.equals("text/css")
                || mime.contains("javascript")
                || mime.equals("application/json"));
  }

  static boolean archive(String name, String mime) {
    return extension(name).equals("mht")
        || extension(name).equals("mhtml")
        || mime.equals("multipart/related")
        || mime.equals("message/rfc822")
        || mime.equals("application/x-mimearchive")
        || mime.equals("text/mht")
        || mime.equals("text/mhtml");
  }

  static String mime(String name) {
    return switch (extension(name)) {
      case "pdf" -> "application/pdf";
      case "chm" -> "application/vnd.ms-htmlhelp";
      case "html", "htm" -> "text/html";
      case "xhtml", "xht" -> "application/xhtml+xml";
      case "xml" -> "application/xml";
      case "svg" -> "image/svg+xml";
      case "css" -> "text/css";
      case "js" -> "text/javascript";
      case "json" -> "application/json";
      case "txt" -> "text/plain";
      case "bmp" -> "image/bmp";
      case "shtml" -> "text/html";
      case "eot" -> "application/vnd.ms-fontobject";
      case "png" -> "image/png";
      case "jpg", "jpeg" -> "image/jpeg";
      case "gif" -> "image/gif";
      case "webp" -> "image/webp";
      case "ico" -> "image/x-icon";
      case "woff" -> "font/woff";
      case "woff2" -> "font/woff2";
      case "ttf" -> "font/ttf";
      case "mp4" -> "video/mp4";
      case "webm" -> "video/webm";
      case "mp3" -> "audio/mpeg";
      default -> "application/octet-stream";
    };
  }
}
