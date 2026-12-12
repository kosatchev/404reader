package app.reader404.ui;

import app.reader404.AcceptanceRunner;
import app.reader404.R;
import app.reader404.reader.ReadingDocument;
import app.reader404.reader.DocumentButtons;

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
          runner.until(() -> runner.clickAccessibleDescriptionOrScroll(runner.a.s(R.string.help)));
          runner.until(() -> runner.state(() -> runner.a.screen.equals("help")));
          runner.until(() -> runner.accessibleBounds(runner.a.s(R.string.tagline)) != null);
          runner.ui(() -> runner.a.getOnBackPressedDispatcher().onBackPressed());
          runner.until(() -> runner.state(() -> runner.a.screen.equals("settings")));
          runner.ui(() -> runner.a.getOnBackPressedDispatcher().onBackPressed());
          runner.until(() -> runner.state(() -> runner.a.screen.equals("home") && runner.a.ready));
        });
    runner.step(
        "Compose source split preserves markup and supports wrapping and search",
        () -> {
          runner.clickDocumentAction(DocumentButtons.Action.SOURCE);
          runner.until(() -> runner.state(() -> runner.a.sourceReady));
          var page = runner.a.page;
          var code = runner.a.code;
          String original = runner.textState(() -> runner.a.sourceText);
          var token = java.util.regex.Pattern.compile("[A-Za-z]{4,}").matcher(original);
          runner.check(token.find(), "the chapter source contains searchable markup");
          String needle = token.group();
          runner.until(() -> original.equals(new org.json.JSONTokener(
              runner.js(code, "document.querySelector('pre')?document.querySelector('pre').textContent:null")).nextValue()));
          String wrapped = runner.js(code, "document.body.classList.contains('code-wrap')");
          runner.until(() -> runner.clickAccessibleDescription(runner.a.s(R.string.source_wrap)));
          runner.until(() -> !wrapped.equals(runner.js(code, "document.body.classList.contains('code-wrap')")));
          runner.until(() -> runner.clickAccessibleDescription(runner.a.s(R.string.source_wrap)));
          runner.until(() -> wrapped.equals(runner.js(code, "document.body.classList.contains('code-wrap')")));
          runner.until(() -> runner.clickAccessibleDescription(runner.a.s(R.string.search_code)));
          runner.until(() -> runner.setAccessibleText(runner.a.s(R.string.search_hint), needle));
          runner.until(() -> runner.state(() -> runner.a.finding && runner.a.searchCode
              && !runner.a.busySearch && runner.a.searchTotal > 0));
          runner.until(() -> runner.clickAccessibleDescription(runner.a.s(R.string.search_code)));
          runner.until(() -> runner.state(() -> !runner.a.finding));
          runner.ui(
              () -> {
                runner.check(
                    page == runner.a.page && code == runner.a.code, "unchanged document WebViews");
                runner.check(original.equals(runner.a.sourceText), "the source remains unchanged");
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
