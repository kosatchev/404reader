package app.reader404;

/** A document session shared by web and PDF readers; source inspection is independent. */
interface ReaderSession extends AutoCloseable {
  void savePosition(DocRef ref);

  default java.util.List<BookmarkController.Section> sections() {
    return java.util.List.of();
  }

  default int sectionTitle() {
    return R.string.chm_chapters;
  }

  default void bookmarksChanged() {}

  default boolean openBookmark(ReadingBookmark mark) {
    return false;
  }

  TextSearch find(TextSearch.Result result);

  default void fullscreen(boolean on) {}

  default String positionLabel() {
    return "";
  }

  default boolean dismissTransientUI() {
    return false;
  }

  default boolean sourceAvailable() {
    return true;
  }

  default boolean canNavigate(int direction) {
    return false;
  }

  default void navigate(int direction) {}

  @Override
  void close();
}
