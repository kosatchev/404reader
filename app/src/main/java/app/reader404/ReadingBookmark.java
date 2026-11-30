package app.reader404;

/** An independent saved place. Document metadata is refreshed without moving this position. */
record ReadingBookmark(
    String id,
    DocRef ref,
    String title,
    String detail,
    String kind,
    boolean source,
    int line,
    int sequence,
    long created) {
  boolean matches(DocRef position, String type, boolean inSource, int currentLine) {
    if (!kind.equals(type) || source != inSource || !ref.id().equals(position.id())) return false;
    if (kind.equals("page")) return ref.pdfPage == position.pdfPage;
    if (kind.equals("media")) return Math.abs(ref.videoPosition - position.videoPosition) < 1000;
    if (!ref.chmPath.equals(position.chmPath)) return false;
    if (source && line > 0 && currentLine > 0) return line == currentLine;
    if (!ref.bookAnchor.isEmpty() && !position.bookAnchor.isEmpty())
      return ref.bookAnchor.equals(position.bookAnchor)
          && Math.abs(ref.bookOffset - position.bookOffset) < .01f;
    return Math.abs((source ? ref.codeY : ref.y) - (source ? position.codeY : position.y)) < 12;
  }
}
