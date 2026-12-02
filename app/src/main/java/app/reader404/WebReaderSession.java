package app.reader404;

import app.reader404.library.ReadingBookmark;
import app.reader404.reader.ReadingStyle;
import app.reader404.reader.ReadingSwipe;
import app.reader404.reader.TextSearch;
import app.reader404.storage.DocRef;
import app.reader404.ui.TextZoomController;

import android.webkit.WebView;

public final class WebReaderSession implements ReaderSession {
  private final WebView view;
  public final TextZoomController textZoom;
  public final ReadingSwipe swipes;

  public boolean owns(android.view.View target) {
    return target == view;
  }

  public WebReaderSession(WebView view) {
    this.view = view;
    swipes =
        new ReadingSwipe(
            view,
            direction -> {
              if (view.getContext() instanceof MainActivity app && app.bookmarks.step(direction))
                return;
              if (view.canScrollVertically(direction)) {
                view.scrollBy(0, direction * Math.max(1, view.getHeight() - 24));
                if (view.getContext() instanceof MainActivity app)
                  app.display.hint(positionLabel());
              }
            });
    textZoom =
        new TextZoomController(
            view, view.getContext() instanceof MainActivity app && app.standalone, () -> {});
  }

  @Override
  public boolean canNavigate(int direction) {
    var history = view.copyBackForwardList();
    int target = history.getCurrentIndex() + direction;
    if (target < 0 || target >= history.getSize() || view.getUrl() == null) return false;
    String url = history.getItemAtIndex(target).getUrl();
    return url != null
        && MainActivity.sameDocument(
            android.net.Uri.parse(view.getUrl()), android.net.Uri.parse(url));
  }

  @Override
  public void navigate(int direction) {
    if (!canNavigate(direction)) return;
    view.goBackOrForward(direction);
    if (view.getContext() instanceof MainActivity app) app.updateHeader();
  }

  @Override
  public String positionLabel() {
    return view.getContext()
        .getString(
            R.string.reading_screen,
            1 + Math.max(0, view.getScrollY()) / Math.max(1, view.getHeight() - 24));
  }

  public void applyReadingStyle() {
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
  public boolean openBookmark(ReadingBookmark mark) {
    if (!(view.getContext() instanceof MainActivity app)) return false;
    app.current.x = mark.ref().x;
    app.current.y = mark.ref().y;
    app.current.codeY = mark.ref().codeY;
    view.scrollTo(
        Math.round(app.current.x * view.getScale()), Math.round(app.current.y * view.getScale()));
    return true;
  }

  @Override
  public java.util.List<BookmarkController.Section> sections() {
    return java.util.List.of(
        new BookmarkController.Section(
            view.getContext().getString(R.string.home), "", 0, () -> view.scrollTo(0, 0)));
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
