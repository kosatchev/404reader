package app.reader404;

import android.webkit.WebView;

final class WebReaderSession implements ReaderSession {
  private final WebView view;

  WebReaderSession(WebView view) {
    this.view = view;
  }

  @Override
  public void savePosition(DocRef ref) {
    float scale = view.getScale();
    if (scale > 0) {
      ref.x = view.getScrollX() / scale;
      ref.y = view.getScrollY() / scale;
    }
  }

  @Override
  public TextSearch find(TextSearch.Result result) {
    return new FindController(view, result);
  }

  @Override
  public void close() {
    view.stopLoading();
    view.destroy();
  }
}
