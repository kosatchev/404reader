package app.reader404;

interface TextSearch extends AutoCloseable {
  interface Result {
    void update(int current, int total, boolean busy);
  }

  void query(String text);

  void next(boolean forward);

  @Override
  void close();
}
