package app.reader404;

import android.animation.ValueAnimator;
import android.graphics.*;
import android.graphics.drawable.BitmapDrawable;
import android.webkit.*;
import java.util.WeakHashMap;

/** Cross-fade the old visible viewport into reflowed code; never capture the whole document. */
final class WrapTransition {
  static final int MAX_PIXELS = 1500000;
  static final WeakHashMap<WebView, WrapTransition> active = new WeakHashMap<>();
  final WebView view;
  final ZoomTransition fade = new ZoomTransition();
  Bitmap bitmap;
  BitmapDrawable cover;
  boolean closed;
  final android.view.View.OnAttachStateChangeListener detach =
      new android.view.View.OnAttachStateChangeListener() {
        public void onViewAttachedToWindow(android.view.View v) {}

        public void onViewDetachedFromWindow(android.view.View v) {
          cancel(view);
        }
      };

  WrapTransition(WebView view) {
    this.view = view;
  }

  static void evaluate(WebView view, String script, ValueCallback<String> callback) {
    cancel(view);
    WrapTransition transition = new WrapTransition(view);
    if (ValueAnimator.areAnimatorsEnabled() && view.getWidth() > 0 && view.getHeight() > 0)
      try {
        double scale =
            Math.min(
                1, Math.sqrt((double) MAX_PIXELS / ((double) view.getWidth() * view.getHeight())));
        transition.bitmap =
            Bitmap.createBitmap(
                Math.max(1, (int) (view.getWidth() * scale)),
                Math.max(1, (int) (view.getHeight() * scale)),
                Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(transition.bitmap);
        canvas.scale((float) scale, (float) scale);
        view.draw(canvas);
        transition.cover = new BitmapDrawable(view.getResources(), transition.bitmap);
        transition.cover.setBounds(0, 0, view.getWidth(), view.getHeight());
        view.getOverlay().add(transition.cover);
        active.put(view, transition);
        view.addOnAttachStateChangeListener(transition.detach);
        view.postDelayed(
            () -> {
              if (!transition.fade.running()) transition.finish();
            },
            1500);
      } catch (RuntimeException | OutOfMemoryError ignored) {
        transition.finish();
      }
    view.evaluateJavascript(
        script,
        result -> {
          if (callback != null) callback.onReceiveValue(result);
          if (transition.cover == null || transition.closed || "false".equals(result)) {
            transition.finish();
            return;
          }
          view.postOnAnimation(
              () -> {
                if (!transition.closed)
                  transition.fade.start(
                      view.getContext(),
                      255,
                      0,
                      alpha -> {
                        if (transition.cover != null) transition.cover.setAlpha(Math.round(alpha));
                      },
                      transition::finish);
              });
        });
  }

  static void cancel(WebView view) {
    WrapTransition old = active.remove(view);
    if (old != null) {
      old.fade.cancel();
      old.finish();
    }
  }

  void finish() {
    if (closed) return;
    closed = true;
    view.removeOnAttachStateChangeListener(detach);
    if (cover != null) view.getOverlay().remove(cover);
    bitmap = null;
    cover = null;
    if (active.get(view) == this) active.remove(view);
  }
}
