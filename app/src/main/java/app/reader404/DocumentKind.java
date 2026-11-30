package app.reader404;

import java.util.Locale;

final class DocumentKind {
  static String extension(String name) {
    int dot = name.lastIndexOf('.');
    return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
  }

  static boolean supported(String name) {
    return ComicArchive.supported(name, "")
        || VideoKinds.gallery(name, "")
        || "|html|htm|xhtml|xht|xml|svg|css|js|json|txt|mht|mhtml|pdf|djvu|djv|chm|mobi|azw|azw3|epub|fb2|fbz|zip|md|markdown|doc|docx|rtf|odt|fodt|"
                .contains("|" + extension(name) + "|")
            && !extension(name).isEmpty();
  }

  static boolean supported(String name, String mime) {
    if (ComicArchive.supported(name, mime)
        || VideoKinds.gallery(name, mime)
        || djvu(name, mime)
        || chm(name, mime)
        || ebook(name, mime)) return true;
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

  static boolean ebook(String name, String mime) {
    return richText(name, mime)
        || word(name, mime)
        || "|mobi|azw|azw3|epub|fb2|fbz|zip|md|markdown|txt|".contains("|" + extension(name) + "|")
            && !extension(name).isEmpty()
        || java.util.Arrays.asList(
                    "application/x-mobipocket-ebook",
                    "application/vnd.amazon.ebook",
                    "application/x-mobi8-ebook",
                    "application/epub+zip",
                    "application/x-fictionbook+xml",
                    "text/markdown",
                    "text/plain")
                .contains(mime)
            && !supportedNonBook(name);
  }

  static boolean supportedNonBook(String name) {
    return java.util.Arrays.asList(
            "html", "htm", "xhtml", "xml", "svg", "css", "js", "json", "mht", "mhtml", "pdf",
            "djvu", "djv", "chm")
        .contains(extension(name));
  }

  static boolean richText(String name, String mime) {
    return java.util.Arrays.asList("rtf", "odt", "fodt").contains(extension(name))
        || java.util.Arrays.asList(
                "application/rtf",
                "text/rtf",
                "application/x-rtf",
                "application/vnd.oasis.opendocument.text",
                "application/vnd.oasis.opendocument.text-flat-xml")
            .contains(mime);
  }

  static boolean word(String name, String mime) {
    return java.util.Arrays.asList("doc", "docx").contains(extension(name))
        || java.util.Arrays.asList(
                "application/msword",
                "application/vnd.ms-word",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
            .contains(mime);
  }

  static boolean kindle(String name, String mime) {
    return java.util.Arrays.asList("mobi", "azw", "azw3").contains(extension(name))
        || java.util.Arrays.asList(
                "application/x-mobipocket-ebook",
                "application/vnd.amazon.ebook",
                "application/x-mobi8-ebook")
            .contains(mime);
  }

  static boolean chm(String name, String mime) {
    return extension(name).equals("chm")
        || java.util.Arrays.asList(
                "application/vnd.ms-htmlhelp", "application/x-chm", "application/chm")
            .contains(mime);
  }

  static boolean djvu(String name, String mime) {
    return java.util.Arrays.asList("djvu", "djv").contains(extension(name))
        || java.util.Arrays.asList(
                "image/vnd.djvu",
                "image/x-djvu",
                "application/x-djvu",
                "image/vnd.djvu+multipage",
                "image/vnd.djvu+singlepage")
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
    if (VideoKinds.supported(name, "")) return VideoKinds.mime(name);
    if (ImageKinds.supported(name, "")) return ImageKinds.mime(name);
    return switch (extension(name)) {
      case "cbz" -> "application/vnd.comicbook+zip";
      case "cbr" -> "application/vnd.comicbook-rar";
      case "rtf" -> "application/rtf";
      case "odt" -> "application/vnd.oasis.opendocument.text";
      case "fodt" -> "application/vnd.oasis.opendocument.text-flat-xml";
      case "doc" -> "application/msword";
      case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
      case "mobi" -> "application/x-mobipocket-ebook";
      case "azw", "azw3" -> "application/vnd.amazon.ebook";
      case "epub" -> "application/epub+zip";
      case "fb2" -> "application/x-fictionbook+xml";
      case "zip", "fbz" -> "application/zip";
      case "md", "markdown" -> "text/markdown";
      case "djvu", "djv" -> "image/vnd.djvu";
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
      case "otf" -> "font/otf";
      case "ttf" -> "font/ttf";
      case "mp4" -> "video/mp4";
      case "webm" -> "video/webm";
      case "mp3" -> "audio/mpeg";
      default -> "application/octet-stream";
    };
  }
}
