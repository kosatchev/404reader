package app.reader404;

import android.animation.*;
import android.content.Context;
import android.view.animation.AnimationUtils;
import java.util.function.Consumer;

/**
 * ValueAnimator applies Android's duration scale itself, including the user's disabled-animation
 * setting.
 */
final class ZoomTransition implements AutoCloseable {
  ValueAnimator animator;

  boolean running() {
    return animator != null;
  }

  void cancel() {
    if (animator != null) {
      ValueAnimator previous = animator;
      animator = null;
      previous.cancel();
    }
  }

  void start(Context context, float from, float to, Consumer<Float> frame, Runnable finished) {
    cancel();
    if (!ValueAnimator.areAnimatorsEnabled() || Math.abs(from - to) < .00001f) {
      frame.accept(to);
      finished.run();
      return;
    }
    ValueAnimator next = ValueAnimator.ofFloat(from, to);
    animator = next;
    next.setDuration(context.getResources().getInteger(android.R.integer.config_shortAnimTime));
    next.setInterpolator(
        AnimationUtils.loadInterpolator(context, android.R.interpolator.fast_out_slow_in));
    next.addUpdateListener(value -> frame.accept((Float) value.getAnimatedValue()));
    next.addListener(
        new AnimatorListenerAdapter() {
          @Override
          public void onAnimationEnd(Animator value) {
            if (animator == next) animator = null;
            finished.run();
          }
        });
    next.start();
  }

  public void close() {
    cancel();
  }
}
