package app.reader404;

import android.content.SharedPreferences;
import android.view.*;
import android.webkit.WebView;
import java.util.concurrent.atomic.AtomicBoolean;

/** Gestures change typography, never WebView's page scale, so text continues to wrap. */
final class TextZoomController implements AutoCloseable {
  static final String REFLOW =
      "html,body{width:auto!important;max-width:100%!important;min-width:0!important}p,li,td,th{overflow-wrap:anywhere}pre{white-space:pre-wrap!important;overflow-wrap:anywhere!important}img,svg{max-width:100%;height:auto}table{display:table!important;width:100%!important;max-width:100%!important;table-layout:fixed!important}td,th{min-width:0}";
  static final String CAPTURE =
      "(function(){var"
          + " y=12,e=document.elementFromPoint(innerWidth*.5,y);if(e&&e.closest)e=e.closest('[data-reader-anchor]')||e;var"
          + " r=e?e.getBoundingClientRect():null;window.__readerTextZoom={node:e,fraction:r?(y-r.top)/Math.max(1,r.height):0,y:y}})()";
  static final String RESTORE =
      "(function(){var"
          + " a=window.__readerTextZoom;if(!a||!a.node||!a.node.isConnected)return;requestAnimationFrame(function(){var"
          + " r=a.node.getBoundingClientRect();window.scrollTo(window.scrollX,window.scrollY+r.top+a.fraction*r.height-a.y)})})()";
  final WebView view;
  final SharedPreferences prefs;
  final ScaleGestureDetector pinch;
  final GestureDetector taps;
  final ZoomTransition transition = new ZoomTransition();
  final Runnable layoutChanged;
  final boolean reflow;
  boolean closed, scaling, doubleSequence, codeAware;
  float pinchValue;
  int generation;

  TextZoomController(WebView view, boolean reflow, Runnable layoutChanged) {
    this.view = view;
    this.reflow = reflow;
    this.layoutChanged = layoutChanged;
    prefs = PageZoom.preferences(view.getContext());
    view.getSettings().setSupportZoom(false);
    view.getSettings().setBuiltInZoomControls(false);
    view.getSettings().setTextZoom(ZoomSettings.textValue(prefs));
    pinch =
        new ScaleGestureDetector(
            view.getContext(),
            new ScaleGestureDetector.SimpleOnScaleGestureListener() {
              @Override
              public boolean onScaleBegin(ScaleGestureDetector detector) {
                transition.cancel();
                generation++;
                scaling = true;
                pinchValue = view.getSettings().getTextZoom();
                view.evaluateJavascript(CAPTURE, null);
                cancelNative();
                return true;
              }

              @Override
              public boolean onScale(ScaleGestureDetector detector) {
                pinchValue =
                    Math.max(
                        ZoomSettings.min(prefs),
                        Math.min(ZoomSettings.max(prefs), pinchValue * detector.getScaleFactor()));
                apply(Math.round(pinchValue));
                return true;
              }

              @Override
              public void onScaleEnd(ScaleGestureDetector detector) {
                scaling = false;
                persist();
                restore();
              }
            });
    pinch.setQuickScaleEnabled(false);
    taps =
        new GestureDetector(
            view.getContext(),
            new GestureDetector.SimpleOnGestureListener() {
              @Override
              public boolean onDown(MotionEvent e) {
                return true;
              }

              @Override
              public boolean onDoubleTap(MotionEvent e) {
                doubleSequence = true;
                if (!codeAware) {
                  animateTo(ZoomSettings.nextText(view.getSettings().getTextZoom(), prefs));
                  cancelNative();
                  return true;
                }
                float density = view.getResources().getDisplayMetrics().density;
                float scale = Math.max(.01f, view.getScale() / density);
                float x = e.getX() / density / scale, y = e.getY() / density / scale;
                int token = generation;
                WrapTransition.evaluate(
                    view,
                    "(function(){return !!(window.ReaderMd&&ReaderMd.wrapAt("
                        + x
                        + ","
                        + y
                        + "))})()",
                    wrapped -> {
                      if (!closed && token == generation && !"true".equals(wrapped))
                        animateTo(ZoomSettings.nextText(view.getSettings().getTextZoom(), prefs));
                    });
                cancelNative();
                return true;
              }
            });
  }

  void cancelNative() {
    MotionEvent cancel =
        MotionEvent.obtain(
            android.os.SystemClock.uptimeMillis(),
            android.os.SystemClock.uptimeMillis(),
            MotionEvent.ACTION_CANCEL,
            0,
            0,
            0);
    view.onTouchEvent(cancel);
    cancel.recycle();
  }

  boolean touch(MotionEvent event) {
    if (closed) return false;
    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
      doubleSequence = false;
      if (transition.running()) {
        generation++;
        transition.cancel();
        persist();
      }
    }
    boolean was = scaling;
    pinch.onTouchEvent(event);
    if (!pinch.isInProgress() && event.getPointerCount() == 1 && !was) taps.onTouchEvent(event);
    boolean consumed = was || scaling || doubleSequence;
    if (event.getActionMasked() == MotionEvent.ACTION_UP
        || event.getActionMasked() == MotionEvent.ACTION_CANCEL) doubleSequence = false;
    return consumed;
  }

  void ready() {
    if (closed) return;
    if (reflow)
      view.evaluateJavascript(
          "(function(){var"
              + " s=document.getElementById('readerTextReflow');if(!s){s=document.createElement('style');s.id='readerTextReflow';document.head.appendChild(s)}s.textContent="
              + org.json.JSONObject.quote(REFLOW)
              + "})()",
          null);
    layoutChanged.run();
  }

  void apply(int value) {
    if (closed) return;
    int bounded = ZoomSettings.clamp(value, prefs);
    if (view.getSettings().getTextZoom() != bounded) view.getSettings().setTextZoom(bounded);
    layoutChanged.run();
    restore();
  }

  void restore() {
    if (!closed) view.evaluateJavascript(RESTORE, null);
  }

  void animateTo(int value) {
    if (closed) return;
    transition.cancel();
    int token = ++generation;
    int target = ZoomSettings.clamp(value, prefs);
    AtomicBoolean started = new AtomicBoolean();
    Runnable start =
        () -> {
          if (closed || token != generation || !started.compareAndSet(false, true)) return;
          transition.start(
              view.getContext(),
              view.getSettings().getTextZoom(),
              target,
              n -> apply(Math.round(n)),
              () -> {
                if (!closed && token == generation) {
                  persist();
                  restore();
                  view.postDelayed(this::restore, 80);
                }
              });
        };
    view.evaluateJavascript(CAPTURE, result -> start.run());
    view.postDelayed(start, 80);
  }

  void persist() {
    if (!closed) {
      int n = view.getSettings().getTextZoom();
      prefs
          .edit()
          .putInt(ZoomSettings.TEXT_VALUE, n)
          .putInt("book_text_zoom", n)
          .putInt("chm_text_zoom", n)
          .apply();
    }
  }

  void refresh() {
    apply(ZoomSettings.textValue(prefs));
    persist();
  }

  @Override
  public void close() {
    persist();
    closed = true;
    generation++;
    transition.close();
    WrapTransition.cancel(view);
  }
}
