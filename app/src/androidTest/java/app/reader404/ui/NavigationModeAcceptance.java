package app.reader404.ui;

import app.reader404.AcceptanceRunner;
import app.reader404.R;
import app.reader404.reader.NavigationMode;
import android.graphics.Rect;

/** Real menu routing, live layout changes and preference restoration in the isolated QA package. */
public final class NavigationModeAcceptance {
  public static void run(AcceptanceRunner r) throws Exception {
    String saved = r.a.prefs.getString(NavigationMode.KEY, null);
    try {
      r.bookOpen("reader3.epub");
      var owner = r.a.getLibraryState().getReading();
      r.step("Compact navigation puts all four destinations first and hides the bottom bar", () -> {
        choose(r, NavigationMode.COMPACT);
        r.until(() -> r.accessibleBounds(r.a.s(R.string.folders)) == null);
        for (ReaderDestination destination : ReaderDestination.values()) {
          r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.application_menu)));
          r.until(() -> r.accessibleBounds(r.a.s(R.string.home)) != null);
          int bottom = -1;
          for (ReaderDestination item : ReaderDestination.values()) {
            Rect row = r.accessibleBounds(r.a.s(item.getLabel()));
            r.check(row != null && row.top >= bottom, "menu destination order");
            bottom = row.bottom;
          }
          r.until(() -> r.clickAccessibleDescription(r.a.s(destination.getLabel())));
          r.until(() -> r.state(() -> r.a.screen.equals(destination.getScreen()) && !r.a.getMenuExpanded()));
        }
        r.ui(() -> r.check(r.a.getLibraryState().getReading() == owner, "document owner retained"));
      });
      r.step("Button labels keep the same four destinations in the bottom bar", () -> {
        choose(r, NavigationMode.LABELS);
        for (ReaderDestination destination : ReaderDestination.values()) {
          r.until(() -> r.clickAccessibleDescription(r.a.s(destination.getLabel())));
          r.until(() -> r.state(() -> r.a.screen.equals(destination.getScreen())));
        }
      });
      r.step("Navigation mode survives Activity recreation without replacing the document", () -> {
        String chapter = r.textState(() -> r.a.current.chmPath);
        LifecycleAcceptance.reconfigure(r, () -> r.a.recreate());
        r.until(() -> r.state(() -> r.a.screen.equals("history")));
        r.ui(() -> {
          r.check(NavigationMode.Companion.selected(r.a.prefs) == NavigationMode.LABELS, "saved navigation mode");
          r.check(r.a.getLibraryState().getReading() == owner, "retained document after recreation");
        });
        r.until(() -> r.accessibleBounds(r.a.s(R.string.folders)) != null);
        // The book's WebView is attached only when its tab becomes visible.
        r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.home)));
        r.until(() -> r.state(() -> r.a.screen.equals("home") && r.a.ready));
        r.ui(() -> {
          r.check(r.a.getLibraryState().getReading() == owner, "reader reattached to the same book");
          r.check(chapter.equals(r.a.current.chmPath), "same chapter after returning from history");
        });
      });
      r.step("Normal mode restores icon navigation without destination items in the menu", () -> {
        choose(r, NavigationMode.NORMAL);
        r.until(() -> r.accessibleBounds(r.a.s(R.string.folders)) != null);
        r.ui(() -> r.check(r.a.tools().get(0).getId() == 12, "file action is first outside compact mode"));
        r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.folders)));
        r.until(() -> r.state(() -> r.a.screen.equals("folders")));
        r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.home)));
        r.until(() -> r.state(() -> r.a.screen.equals("home")));
      });
    } finally {
      r.ui(() -> {
        var edit = r.a.prefs.edit();
        if (saved == null) edit.remove(NavigationMode.KEY); else edit.putString(NavigationMode.KEY, saved);
        edit.apply();
        r.a.updateHeader();
      });
    }
  }

  private static void choose(AcceptanceRunner r, NavigationMode mode) throws Exception {
    r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.application_menu)));
    r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.settings)));
    r.until(() -> r.state(() -> r.a.screen.equals("settings")));
    r.until(() -> r.clickAccessibleDescriptionOrScroll(r.a.s(R.string.navigation_mode)));
    r.until(() -> r.clickAccessibleDescription(r.a.s(mode.getLabel())));
    r.until(() -> r.state(() -> NavigationMode.Companion.selected(r.a.prefs) == mode));
    r.ui(() -> r.a.getOnBackPressedDispatcher().onBackPressed());
    r.until(() -> r.state(() -> !r.a.screen.equals("settings")));
  }
}
