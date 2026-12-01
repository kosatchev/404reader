package app.reader404;

import app.reader404.reader.TextSearch;

import android.webkit.WebView;

/** Serializes asynchronous WebView searches so stale queries cannot update the counter. */
public final class FindController implements WebView.FindListener, TextSearch {

  public final WebView view;
  public final TextSearch.Result result;
  public String wanted = "", running = "";
  public boolean busy, active = true;

  public FindController(WebView v, TextSearch.Result r) {
    view = v;
    result = r;
    v.setFindListener(this);
  }

  public void query(String q) {
    wanted = q;
    if (q.isEmpty()) {
      view.clearMatches();
      result.update(0, 0, false);
    } else result.update(0, 0, true);
    if (!busy) run();
  }

  private void run() {
    if (!active) return;
    if (wanted.isEmpty()) {
      view.clearMatches();
      return;
    }
    running = wanted;
    busy = true;
    view.findAllAsync(running);
  }

  public void onFindResultReceived(int index, int total, boolean done) {
    if (!active) return;
    if (done) {
      busy = false;
      if (!running.equals(wanted)) {
        run();
        return;
      }
      result.update(total == 0 ? 0 : index + 1, total, false);
    }
  }

  public void next(boolean forward) {
    if (active && !busy && !wanted.isEmpty()) view.findNext(forward);
  }

  public void close() {
    active = false;
    view.clearMatches();
    view.setFindListener(null);
  }
}
