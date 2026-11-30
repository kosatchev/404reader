package app.reader404;

/** A document session shared by web and PDF readers; source inspection is independent. */
interface ReaderSession extends AutoCloseable {
  void savePosition(DocRef ref);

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
