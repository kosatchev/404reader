package app.reader404.ui;

import app.reader404.AcceptanceRunner;
import app.reader404.R;
import java.io.InputStream;
import android.os.ParcelFileDescriptor;

/** Compact document controls and chapter-tab gestures on the real phone. */
public final class CompactMenuAcceptance {
  private static String foregroundPackage(AcceptanceRunner r) {
    var root = r.getUiAutomation().getRootInActiveWindow();
    if (root == null) return "";
    try { return String.valueOf(root.getPackageName()); }
    finally { root.recycle(); }
  }

  private static void swipe(AcceptanceRunner r, boolean left) throws Exception {
    int width = Integer.parseInt(r.textState(() -> Integer.toString(r.a.root.getWidth())));
    int height = Integer.parseInt(r.textState(() -> Integer.toString(r.a.root.getHeight())));
    int start = left ? width * 4 / 5 : width / 5;
    int end = left ? width / 5 : width * 4 / 5;
    try (InputStream output = new ParcelFileDescriptor.AutoCloseInputStream(
        r.getUiAutomation().executeShellCommand("input swipe " + start + " " + height * 3 / 5
            + " " + end + " " + height * 3 / 5 + " 300"))) {
      byte[] buffer = new byte[256];
      while (output.read(buffer) != -1) {}
    }
  }

  private static boolean chooseDialogValue(AcceptanceRunner r, String value) throws Exception {
    var root = r.getUiAutomation().getRootInActiveWindow();
    if (root == null) return false;
    r.check(r.getTargetContext().getPackageName().contentEquals(root.getPackageName()),
        "QA owns the choice dialog");
    var queue = new java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>();
    queue.add(root);
    android.graphics.Rect bounds = null;
    try {
      // A preference summary behind the dialog can have the same numeric text.
      // The dialog is the final accessibility subtree; tap its visible label.
      while (!queue.isEmpty()) {
        var node = queue.removeFirst();
        try {
          if (node.isVisibleToUser() && node.getText() != null
              && value.contentEquals(node.getText())) {
            bounds = new android.graphics.Rect();
            node.getBoundsInScreen(bounds);
          }
          for (int i = 0; i < node.getChildCount(); i++) {
            var child = node.getChild(i);
            if (child != null) queue.addLast(child);
          }
        } finally { node.recycle(); }
      }
    } finally { while (!queue.isEmpty()) queue.removeFirst().recycle(); }
    if (bounds == null || bounds.isEmpty()) return false;
    try (InputStream output = new ParcelFileDescriptor.AutoCloseInputStream(
        r.getUiAutomation().executeShellCommand(
            "input tap " + bounds.centerX() + " " + bounds.centerY()))) {
      byte[] buffer = new byte[256];
      while (output.read(buffer) != -1) {}
    }
    return true;
  }

  public static void run(AcceptanceRunner r) throws Exception {
    r.bookOpen("reader.fb2");
    r.ui(() -> { if (r.a.sourceOpen) r.a.closeSource(); });
    r.step("Document menu has five roots and no nested submenus", () -> {
      r.ui(() -> {
        var entries = r.a.documentTools();
        r.check(entries.size() == 5, "five root entries");
        r.check(ReaderToolEntry.find(entries, R.string.zoom_text_settings) == null, "zoom preferences only in settings");
        r.check(ReaderToolEntry.find(entries, R.string.fullscreen) == null, "fullscreen remains a toolbar action");
        r.check(ReaderToolEntry.find(entries, R.string.bookmark_navigation) == null, "navigation remains a toolbar action");
        for (var entry : entries) for (var child : entry.getChildren())
          r.check(child.getChildren().isEmpty(), "one submenu level");
        var reset = ReaderToolEntry.find(entries, R.string.reset_document_progress);
        r.check(reset != null && reset.getDividerBefore(), "document reset separated from tools");
      });
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.book_tools)));
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.document_view)));
      r.until(() -> r.accessibleBounds(r.a.s(R.string.chm_text_size)) != null);
      r.dismissDialog();
    });
    r.step("The Tools submenu opens the current source", () -> {
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.book_tools)));
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.document_instruments)));
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.show_source)));
      r.until(() -> r.state(() -> r.a.sourceReady));
      r.ui(() -> r.a.closeSource());
    });
    r.step("File actions include Open with and the chooser can be cancelled", () -> {
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.book_tools)));
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.document_file)));
      r.until(() -> r.accessibleBounds(r.a.s(R.string.file_copy)) != null);
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.open_with)));
      r.until(() -> {
        String owner = foregroundPackage(r);
        return owner.equals("android") || owner.equals("com.huawei.android.internal.app");
      });
      try (InputStream output = new ParcelFileDescriptor.AutoCloseInputStream(
          r.getUiAutomation().executeShellCommand("input keyevent KEYCODE_BACK"))) {
        byte[] buffer = new byte[256];
      while (output.read(buffer) != -1) {}
      }
      r.until(() -> foregroundPackage(r).equals(r.getTargetContext().getPackageName()));
    });
    r.step("Horizontal swipes change the chapter and bookmark tabs", () -> {
      r.ui(() -> r.a.bookmarks.show(false));
      r.until(() -> r.accessibleBounds(r.a.s(R.string.chm_filter)) != null);
      swipe(r, true);
      r.until(() -> r.state(() -> r.a.bookmarks.dialog != null && r.a.bookmarks.dialog.getBookmarks()));
      swipe(r, false);
      r.until(() -> r.state(() -> r.a.bookmarks.dialog != null && !r.a.bookmarks.dialog.getBookmarks()));
      r.dismissDialog();
    });
    r.step("Global thumbnail and typography preferences persist", () -> {
      r.ui(() -> r.a.openAux("settings"));
      r.until(() -> r.clickAccessibleDescriptionOrScroll(r.a.s(R.string.pdf_thumbnail_settings)));
      r.until(() -> r.accessibleBounds(r.a.s(R.string.cancel)) != null);
      r.until(() -> chooseDialogValue(r, "4"));
      r.until(() -> r.accessibleBounds(r.a.s(R.string.cancel)) == null);
      r.until(() -> r.state(() -> r.a.prefs.getInt("pdf_thumbnail_columns", 0) == 4));
      r.until(() -> r.clickAccessibleDescriptionOrScroll(r.a.s(R.string.image_thumbnail_settings)));
      r.until(() -> r.accessibleBounds(r.a.s(R.string.cancel)) != null);
      r.until(() -> chooseDialogValue(r, "6"));
      r.until(() -> r.accessibleBounds(r.a.s(R.string.cancel)) == null);
      r.until(() -> r.state(() -> r.a.prefs.getInt("image_thumbnail_columns", 0) == 6));
      r.until(() -> r.clickAccessibleDescriptionOrScroll(r.a.s(R.string.book_typography)));
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.book_font)));
      r.until(() -> chooseDialogValue(r, r.a.s(R.string.book_mono)));
      r.until(() -> r.accessibleBounds(r.a.s(R.string.cancel)) == null);
      r.until(() -> r.state(() -> r.a.prefs.getInt("book_font", -1) == 3));
      r.ui(() -> r.a.getOnBackPressedDispatcher().onBackPressed());
      r.until(() -> r.state(() -> r.a.screen.equals("home") && r.a.ready));
    });
  }
}
