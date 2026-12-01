package app.reader404;

import app.reader404.library.ReadingBookmark;
import app.reader404.reader.TextSearch;
import app.reader404.storage.DocRef;

/** A document session shared by web and PDF readers; source inspection is independent. */
public interface ReaderSession extends AutoCloseable {
  public void savePosition(DocRef ref);

  public default java.util.List<BookmarkController.Section> sections() {
    return java.util.List.of();
  }

  public default int sectionTitle() {
    return R.string.chm_chapters;
  }

  public default void bookmarksChanged() {}

  public default boolean openBookmark(ReadingBookmark mark) {
    return false;
  }

  public TextSearch find(TextSearch.Result result);

  public default void fullscreen(boolean on) {}

  public default String positionLabel() {
    return "";
  }

  public default boolean dismissTransientUI() {
    return false;
  }

  public default boolean sourceAvailable() {
    return true;
  }

  public default boolean canNavigate(int direction) {
    return false;
  }

  public default void navigate(int direction) {}

  public @Override
  void close();
}
