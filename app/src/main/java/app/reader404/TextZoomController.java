package app.reader404;

import app.reader404.ui.WrapTransition;
import app.reader404.ui.ZoomTransition;

import android.content.SharedPreferences;
import android.view.*;
import android.webkit.WebView;
import java.util.concurrent.atomic.AtomicBoolean;

/** Gestures change typography, never WebView's page scale, so text continues to wrap. */
public final class TextZoomController implements AutoCloseable {
  public static final String REFLOW =
      "html,body{width:auto!important;max-width:100%!important;min-width:0!important}p,li,td,th{overflow-wrap:anywhere}pre{white-space:pre-wrap!important;overflow-wrap:anywhere!important}img,svg{max-width:100%;height:auto}table{display:table!important;width:100%!important;max-width:100%!important;table-layout:fixed!important}td,th{min-width:0}";
  public static final String CAPTURE =
      "(function(){var"
          + " y=12,e=document.elementFromPoint(innerWidth*.5,y);if(e&&e.closest)e=e.closest('[data-reader-anchor]')||e;var"
          + " r=e?e.getBoundingClientRect():null;window.__readerTextZoom={node:e,fraction:r?(y-r.top)/Math.max(1,r.height):0,y:y}})()";
  public static final String RESTORE =
      "(function(){var"
          + " a=window.__readerTextZoom;if(!a||!a.node||!a.node.isConnected)return;requestAnimationFrame(function(){var"
          + " r=a.node.getBoundingClientRect();window.scrollTo(window.scrollX,window.scrollY+r.top+a.fraction*r.height-a.y)})})()";
  public final WebView view;
  public final SharedPreferences prefs;
  public final ScaleGestureDetector pinch;
  public final GestureDetector taps;
  public final ZoomTransition transition = new ZoomTransition();
  public final Runnable layoutChanged;
  public final boolean reflow;
  public boolean closed, scaling, doubleSequence, codeAware;
  public float pinchValue;
  public int generation;

  public TextZoomController(WebView view, boolean reflow, Runnable layoutChanged) {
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

  public void cancelNative() {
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

  public boolean touch(MotionEvent event) {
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

  public void ready() {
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

  public void apply(int value) {
    if (closed) return;
    int bounded = ZoomSettings.clamp(value, prefs);
    if (view.getSettings().getTextZoom() != bounded) view.getSettings().setTextZoom(bounded);
    layoutChanged.run();
    restore();
  }

  public void restore() {
    if (!closed) view.evaluateJavascript(RESTORE, null);
  }

  public void animateTo(int value) {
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

  public void persist() {
    if (!closed) {
      int n = view.getSettings().getTextZoom();
      prefs.edit().putInt(ZoomSettings.TEXT_VALUE, n).apply();
    }
  }

  public void refresh() {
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
