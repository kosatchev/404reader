package app.reader404.ui;

import app.reader404.AcceptanceRunner;
import app.reader404.R;
import app.reader404.reader.ReadingDocument;

import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;

/** Real root composition, authored-page/source coexistence and system configuration lifecycle. */
public final class WorkspaceAcceptance {
  public static void run(AcceptanceRunner runner) throws Exception {
    runner.bookOpen("reader.fb2");
    int originalTheme =
        Integer.parseInt(
            runner.textState(() -> Integer.toString(runner.a.prefs.getInt("theme", 0))));
    runner.step(
        "Compose settings select the night interface and restore the previous theme",
        () -> {
          runner.until(() -> runner.clickAccessibleDescription(runner.a.s(R.string.application_menu)));
          runner.until(() -> runner.clickAccessibleDescription(runner.a.s(R.string.settings)));
          runner.until(() -> runner.state(() -> runner.a.screen.equals("settings")));
          runner.until(() -> runner.clickAccessibleDescription(runner.a.s(R.string.theme)));
          if (originalTheme == 2) {
            runner.until(() -> runner.clickAccessibleDescription(runner.a.s(R.string.light)));
            runner.until(() -> runner.state(() -> runner.a.prefs.getInt("theme", 0) == 1));
            runner.until(() -> runner.clickAccessibleDescription(runner.a.s(R.string.theme)));
          }
          runner.until(() -> runner.clickAccessibleDescription(runner.a.s(R.string.dark)));
          runner.until(
              () -> runner.state(() -> runner.a.dark && runner.a.screen.equals("settings")));
          if (originalTheme != 2) {
            runner.until(() -> runner.clickAccessibleDescription(runner.a.s(R.string.theme)));
            int label = originalTheme == 1 ? R.string.light : R.string.system;
            runner.until(() -> runner.clickAccessibleDescription(runner.a.s(label)));
          }
          runner.until(
              () -> runner.state(() -> runner.a.prefs.getInt("theme", 0) == originalTheme));
        });
    runner.step(
        "Compose help and Back preserve the settings return route",
        () -> {
          runner.until(() -> runner.clickAccessibleDescription(runner.a.s(R.string.application_menu)));
          runner.until(() -> runner.clickAccessibleDescription(runner.a.s(R.string.help)));
          runner.until(() -> runner.state(() -> runner.a.screen.equals("help")));
          runner.until(() -> runner.accessibleBounds(runner.a.s(R.string.tagline)) != null);
          runner.ui(() -> runner.a.getOnBackPressedDispatcher().onBackPressed());
          runner.until(() -> runner.state(() -> runner.a.screen.equals("settings")));
          runner.ui(() -> runner.a.getOnBackPressedDispatcher().onBackPressed());
          runner.until(() -> runner.state(() -> runner.a.screen.equals("home") && runner.a.ready));
        });
    runner.step(
        "Compose source split expands, collapses and copies the original markup",
        () -> {
          runner.until(() -> runner.clickAccessibleDescription(runner.a.s(R.string.show_source)));
          runner.until(() -> runner.state(() -> runner.a.sourceReady));
          var page = runner.a.page;
          var code = runner.a.code;
          runner.until(() -> runner.clickAccessibleDescription(runner.a.s(R.string.expand)));
          runner.until(() -> runner.state(() -> runner.a.expanded));
          runner.until(() -> runner.clickAccessibleDescription(runner.a.s(R.string.collapse)));
          runner.until(() -> runner.state(() -> !runner.a.expanded));
          runner.until(() -> runner.clickAccessibleDescription(runner.a.s(R.string.copy)));
          runner.ui(
              () -> {
                var clipboard =
                    (ClipboardManager) runner.a.getSystemService(Context.CLIPBOARD_SERVICE);
                runner.check(
                    page == runner.a.page && code == runner.a.code, "unchanged document WebViews");
                runner.check(
                    clipboard.hasPrimaryClip()
                        && clipboard
                            .getPrimaryClip()
                            .getItemAt(0)
                            .getText()
                            .toString()
                            .equals(runner.a.sourceText),
                    "clipboard contains the exact source");
              });
        });
    runner.step(
        "Actual orientation changes recreate the Activity and keep the document/source owner",
        () -> {
          ReadingDocument owner = runner.a.getLibraryState().getReading();
          int original =
              Integer.parseInt(
                  runner.textState(() -> Integer.toString(runner.a.getRequestedOrientation())));
          int next =
              runner.a.getResources().getConfiguration().orientation
                      == Configuration.ORIENTATION_PORTRAIT
                  ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                  : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
          LifecycleAcceptance.reconfigure(runner, () -> runner.a.setRequestedOrientation(next));
          runner.until(() -> runner.state(() -> runner.a.ready && runner.a.sourceReady));
          runner.ui(
              () ->
                  runner.check(
                      runner.a.getLibraryState().getReading() == owner && runner.a.sourceOpen,
                      "retained source/document after rotation"));
          LifecycleAcceptance.reconfigure(runner, () -> runner.a.setRequestedOrientation(original));
          runner.until(() -> runner.state(() -> runner.a.ready && runner.a.sourceReady));
          runner.ui(
              () ->
                  runner.check(
                      runner.a.getLibraryState().getReading() == owner && runner.a.sourceOpen,
                      "retained source/document after orientation restoration"));
        });
  }
}
