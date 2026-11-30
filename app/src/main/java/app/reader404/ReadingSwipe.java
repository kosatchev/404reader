package app.reader404;

import android.view.*;
import android.webkit.WebView;
import java.util.function.IntConsumer;

/** Horizontal navigation yields to pinch, selection, and nested horizontal code/table scrolling. */
final class ReadingSwipe {
  final WebView view;
  final IntConsumer turn;
  final boolean protectBlocks;
  float x, y;
  long time;
  int generation;
  boolean multiple, claimed, blocked;

  ReadingSwipe(WebView view, IntConsumer turn) {
    this(view, turn, true);
  }

  ReadingSwipe(WebView view, IntConsumer turn, boolean protectBlocks) {
    this.view = view;
    this.turn = turn;
    this.protectBlocks = protectBlocks;
  }

  boolean touch(MotionEvent event) {
    int action = event.getActionMasked();
    float density = view.getResources().getDisplayMetrics().density;
    if (action == MotionEvent.ACTION_DOWN) {
      x = event.getX();
      y = event.getY();
      time = event.getEventTime();
      multiple = claimed = blocked = false;
      int token = ++generation;
      float scale = Math.max(.01f, view.getScale());
      if (protectBlocks && view.getSettings().getJavaScriptEnabled())
        view.evaluateJavascript(
            "(function(){var e=document.elementFromPoint("
                + (x / scale)
                + ","
                + (y / scale)
                + ");while(e&&e!==document.body){if(e.matches('pre,.md-code,.md-table,video,audio,input,textarea')||e.scrollWidth>e.clientWidth+2&&/auto|scroll/.test(getComputedStyle(e).overflowX))return"
                + " true;e=e.parentElement}return false})()",
            value -> {
              if (token == generation) blocked = "true".equals(value);
            });
    }
    if (event.getPointerCount() > 1 || action == MotionEvent.ACTION_POINTER_DOWN) multiple = true;
    float dx = event.getX() - x, dy = event.getY() - y;
    boolean horizontal =
        !multiple
            && !blocked
            && event.getEventTime() - time < 700
            && Math.abs(dx) > 24 * density
            && Math.abs(dx) > Math.abs(dy) * 1.4f
            && !view.canScrollHorizontally(dx < 0 ? 1 : -1);
    if (action == MotionEvent.ACTION_MOVE && horizontal && !claimed) {
      claimed = true;
      MotionEvent cancel = MotionEvent.obtain(event);
      cancel.setAction(MotionEvent.ACTION_CANCEL);
      view.onTouchEvent(cancel);
      cancel.recycle();
    }
    if (action == MotionEvent.ACTION_UP) {
      boolean consumed = claimed;
      if ((claimed || horizontal) && !multiple && !blocked && Math.abs(dx) > 50 * density) {
        turn.accept(dx < 0 ? 1 : -1);
        consumed = true;
      }
      claimed = false;
      return consumed;
    }
    if (action == MotionEvent.ACTION_CANCEL) {
      claimed = false;
      generation++;
    }
    return claimed;
  }
}
