package app.reader404;

import android.webkit.WebView;

final class WebReaderSession implements ReaderSession {
  private final WebView view;
  final TextZoomController textZoom;

  boolean owns(android.view.View target) {
    return target == view;
  }

  WebReaderSession(WebView view) {
    this.view = view;
    textZoom =
        new TextZoomController(
            view, view.getContext() instanceof MainActivity app && app.standalone, () -> {});
  }

  void applyReadingStyle() {
    if (view.getContext() instanceof MainActivity app
        && !app.standalone
        && ReadingTheme.override(app.prefs, "html")
        && view.getSettings().getJavaScriptEnabled()) {
      view.evaluateJavascript(
          new ReadingStyle(app.prefs, ReadingTheme.palette(app), false).script(), null);
    }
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
    textZoom.close();
    view.stopLoading();
    view.destroy();
  }
}
