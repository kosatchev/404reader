package app.reader404;

import android.os.Build;
import android.view.*;
import android.widget.*;

/** Immersive document presentation, independent of automatic toolbar hiding. */
public final class ReaderDisplay {
  public static final String EXIT_FAB = "reader_fullscreen_exit_fab";
  public final MainActivity app;
  public boolean full, applied;
  public View exit;
  public TextView caption;
  public String lastHint = "";
  public final Runnable clearHint =
      () -> {
        if (caption != null) caption.setVisibility(View.GONE);
      };

  public ReaderDisplay(MainActivity app) {
    this.app = app;
  }

  public boolean active() {
    return full && app.screen.equals("home") && app.current != null;
  }

  public void attach(FrameLayout parent) {
    app.main.removeCallbacks(clearHint);
    lastHint = "";
    exit = app.icon("fullscreen-exit", R.string.exit_fullscreen, () -> set(false));
    app.ripple(exit, app.palette.accentContainer(), 28);
    FrameLayout.LayoutParams button =
        new FrameLayout.LayoutParams(app.dp(56), app.dp(56), Gravity.BOTTOM | Gravity.END);
    button.setMargins(app.dp(16), app.dp(16), app.dp(20), app.dp(20));
    parent.addView(exit, button);
    exit.setVisibility(View.GONE);
    caption = app.text("", 14, app.fg);
    caption.setMaxLines(2);
    caption.setEllipsize(android.text.TextUtils.TruncateAt.END);
    caption.setPadding(app.dp(16), app.dp(10), app.dp(16), app.dp(10));
    caption.setBackground(app.shape(app.surface, 18));
    FrameLayout.LayoutParams hint =
        new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
    hint.setMargins(app.dp(24), app.dp(16), app.dp(24), 0);
    parent.addView(caption, hint);
    caption.setVisibility(View.GONE);
  }

  public void set(boolean value) {
    if (value && app.current == null) return;
    full = value;
    app.panelsHidden = false;
    if (value) {
      ((android.view.inputmethod.InputMethodManager)
              app.getSystemService(android.content.Context.INPUT_METHOD_SERVICE))
          .hideSoftInputFromWindow(app.root.getWindowToken(), 0);
      app.searchInput.clearFocus();
    }
    app.updateHeader();
    app.sourceLayout();
    refresh();
    if (value && app.readerSession != null) hint(app.readerSession.positionLabel());
  }

  public void refresh() {
    boolean enabled = active();
    if (exit != null)
      exit.setVisibility(
          enabled && app.prefs.getBoolean(EXIT_FAB, true) ? View.VISIBLE : View.GONE);
    if (!enabled) {
      app.main.removeCallbacks(clearHint);
      if (caption != null) caption.setVisibility(View.GONE);
      lastHint = "";
    }
    if (app.readerSession != null) app.readerSession.fullscreen(enabled);
    if (app.sourceBar != null) app.sourceBar.setVisibility(enabled ? View.GONE : View.VISIBLE);
    if (app.searchBox != null)
      app.searchBox.setVisibility(!enabled && app.finding ? View.VISIBLE : View.GONE);
    if (enabled && app.hint != null) app.hint.setVisibility(View.GONE);
    if (enabled != applied) systemBars();
  }

  public @SuppressWarnings("deprecation")
  void systemBars() {
    boolean enabled = active();
    if (Build.VERSION.SDK_INT >= 30) {
      WindowInsetsController controller = app.getWindow().getInsetsController();
      if (controller == null) return;
      controller.setSystemBarsBehavior(
          WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
      if (enabled) controller.hide(WindowInsets.Type.systemBars());
      else controller.show(WindowInsets.Type.systemBars());
    } else {
      app.root.setFitsSystemWindows(!enabled);
      if (enabled) app.root.setPadding(0, 0, 0, 0);
      app.root.requestApplyInsets();
      app.getWindow()
          .getDecorView()
          .setSystemUiVisibility(
              enabled
                  ? View.SYSTEM_UI_FLAG_FULLSCREEN
                      | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                      | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                      | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                      | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                      | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                  : app.dark
                      ? 0
                      : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                          | (Build.VERSION.SDK_INT >= 27
                              ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                              : 0));
    }
    applied = enabled;
  }

  public void hint(String text) {
    if (!active() || caption == null || text == null || text.isEmpty() || text.equals(lastHint))
      return;
    lastHint = text;
    caption.setText(text);
    caption.setVisibility(View.VISIBLE);
    app.main.removeCallbacks(clearHint);
    app.main.postDelayed(clearHint, 1800);
  }

  public void menu(Menu menu) {
    menu.add(0, R.string.reset_document_progress, 90, R.string.reset_document_progress)
        .setOnMenuItemClickListener(
            item -> {
              app.confirmResetProgress(false);
              return true;
            });
    menu.add(0, R.string.fullscreen, 91, active() ? R.string.exit_fullscreen : R.string.fullscreen)
        .setOnMenuItemClickListener(
            item -> {
              set(!full);
              return true;
            });
    menu.add(0, R.string.fullscreen_exit_button, 92, R.string.fullscreen_exit_button)
        .setCheckable(true)
        .setChecked(app.prefs.getBoolean(EXIT_FAB, true))
        .setOnMenuItemClickListener(
            item -> {
              app.prefs.edit().putBoolean(EXIT_FAB, !app.prefs.getBoolean(EXIT_FAB, true)).apply();
              refresh();
              return true;
            });
  }
}
