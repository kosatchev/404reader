package app.reader404;

import android.webkit.WebView;

/** Serializes asynchronous WebView searches so stale queries cannot update the counter. */
final class FindController implements WebView.FindListener {
  interface Result {
    void update(int current, int total, boolean busy);
  }

  final WebView view;
  final Result result;
  String wanted = "", running = "";
  boolean busy, active = true;

  FindController(WebView v, Result r) {
    view = v;
    result = r;
    v.setFindListener(this);
  }

  void query(String q) {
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

  void next(boolean forward) {
    if (active && !busy && !wanted.isEmpty()) view.findNext(forward);
  }

  void close() {
    active = false;
    view.clearMatches();
    view.setFindListener(null);
  }
}
