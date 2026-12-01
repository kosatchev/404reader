package app.reader404;

import app.reader404.reader.ReadingSwipe;
import app.reader404.ui.WrapTransition;

import android.view.*;
import android.webkit.WebView;

/** Native double tap changes only generated code layout; document scripts remain forbidden. */
public final class CodeLayout {
  public static final String CSS =
      "body.code-wrap{width:auto!important;min-width:0!important;max-width:100%}body.code-wrap"
          + " pre{min-width:0!important;box-sizing:border-box;width:100%;white-space:normal}body.code-wrap"
          + " .line,body.code-wrap"
          + " .md-line{white-space:pre-wrap!important;overflow-wrap:anywhere!important;word-break:normal}"
          + ".line{white-space:pre;overflow-wrap:normal}";
  public static final String TOGGLE =
      "(function(){var lines=document.querySelectorAll('.line,.md-line'),a=null;for(var"
          + " i=0;i<lines.length;i++){"
          + "if(lines[i].getBoundingClientRect().bottom>0){a=lines[i];break}}var"
          + " y=a?a.getBoundingClientRect().top:0;document.body.classList.toggle('code-wrap');"
          + "window.scrollTo(0,window.scrollY+(a?a.getBoundingClientRect().top-y:0));})()";

  public @android.annotation.SuppressLint("ClickableViewAccessibility")
  static void attach(WebView view) {
    // evaluateJavascript is invoked only by native gestures. CSP disallows all authored scripts.
    view.getSettings().setJavaScriptEnabled(true);
    boolean[] sequence = {false};
    ReadingSwipe bookmarks =
        new ReadingSwipe(
            view,
            direction -> {
              if (view.getContext() instanceof MainActivity app) app.bookmarks.step(direction);
            },
            false);
    GestureDetector taps =
        new GestureDetector(
            view.getContext(),
            new GestureDetector.SimpleOnGestureListener() {
              @Override
              public boolean onDown(MotionEvent e) {
                return true;
              }

              @Override
              public boolean onDoubleTap(MotionEvent e) {
                sequence[0] = true;
                WrapTransition.evaluate(view, TOGGLE, null);
                MotionEvent cancel = MotionEvent.obtain(e);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                view.onTouchEvent(cancel);
                cancel.recycle();
                return true;
              }
            });
    view.setOnTouchListener(
        (v, event) -> {
          int action = event.getActionMasked();
          if (action == MotionEvent.ACTION_DOWN) sequence[0] = false;
          if (event.getPointerCount() == 1) taps.onTouchEvent(event);
          else {
            MotionEvent cancel = MotionEvent.obtain(event);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            taps.onTouchEvent(cancel);
            cancel.recycle();
          }
          boolean consumed = sequence[0];
          if (!consumed && view.getContext() instanceof MainActivity app && app.bookmarks.mode())
            consumed = bookmarks.touch(event);
          if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
            sequence[0] = false;
          return consumed;
        });
  }
}
