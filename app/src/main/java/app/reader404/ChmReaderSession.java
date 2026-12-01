package app.reader404;

import app.reader404.formats.ChmBook;

import java.io.File;

/** CHM entry point, sharing all reading tools with the other book formats. */
public final class ChmReaderSession extends BookReaderSession {
  public ChmReaderSession(MainActivity app, ChmBook book, File cache, boolean visit) {
    super(app, book, cache, visit);
  }
}
