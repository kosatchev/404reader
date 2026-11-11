package app.reader404;

import java.io.File;

/** CHM entry point, sharing all reading tools with the other book formats. */
final class ChmReaderSession extends BookReaderSession {
  ChmReaderSession(MainActivity app, ChmBook book, File cache, boolean visit) {
    super(app, book, cache, visit);
  }
}
