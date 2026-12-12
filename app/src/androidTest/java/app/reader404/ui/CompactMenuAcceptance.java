package app.reader404.ui;

import app.reader404.AcceptanceRunner;
import app.reader404.R;
import app.reader404.reader.DocumentButtons;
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
    r.ui(() -> r.a.prefs.edit().putInt(DocumentButtons.Group.TEXT.getKey(),
        DocumentButtons.Action.BOOKMARK.getBit()).apply());
    r.bookOpen("reader.fb2");
    r.ui(() -> { if (r.a.sourceOpen) r.a.closeSource(); });
    r.step("Document commands keep six roots and complete View and Tools submenus", () -> {
      r.ui(() -> {
        var entries = r.a.documentTools();
        r.check(entries.size() == 6, "six root commands including source, backlight and fullscreen");
        var view = ReaderToolEntry.find(entries, R.string.document_view);
        r.check(view != null && ReaderToolEntry.find(view.getChildren(), R.string.zoom_text_settings) != null,
            "View includes text zoom settings");
        r.check(entries.stream().noneMatch(entry -> entry.getId() == R.string.zoom_text_settings),
            "zoom settings stay within View");
        for (int index = 0; index < entries.size(); index++)
          r.check(entries.get(index).getDocumentAction() == DocumentButtons.Action.values()[index],
              "stable document command order");
        r.check(ReaderToolEntry.find(entries, R.string.fullscreen) != null, "fullscreen belongs to the document menu");
        r.check(ReaderToolEntry.find(r.a.tools(), R.string.fullscreen) == null, "fullscreen is absent from the application menu");
        r.check(ReaderToolEntry.find(entries, R.string.bookmark_navigation) == null, "navigation remains a toolbar action");
        for (var entry : entries) for (var child : entry.getChildren())
          r.check(child.getChildren().isEmpty(), "one submenu level");
        var reset = ReaderToolEntry.find(entries, R.string.reset_document_progress);
        r.check(reset != null && reset.getDividerBefore(), "document reset separated from tools");
      });
      r.until(r::clickDocumentMenu);
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.document_view)));
      r.until(() -> r.accessibleBounds(r.a.s(R.string.chm_text_size)) != null);
      r.dismissDialog();
    });
    r.step("The document menu opens the current source", () -> {
      r.until(r::clickDocumentMenu);
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.show_source)));
      r.until(() -> r.state(() -> r.a.sourceReady));
      r.ui(() -> r.a.closeSource());
    });
    r.step("The application menu owns Open with and its chooser can be cancelled", () -> {
      r.ui(() -> {
        r.check(ReaderToolEntry.find(r.a.tools(), R.string.open_with) != null
            && ReaderToolEntry.find(r.a.tools(), R.string.share_document) != null,
            "file commands belong to the application menu");
        r.check(ReaderToolEntry.find(r.a.documentTools(), R.string.document_file) == null,
            "document commands do not duplicate the file menu");
      });
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.application_menu)));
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
      var columns = app.reader404.reader.PageLayouts.INSTANCE.columns(r.a.prefs);
      r.until(() -> r.clickAccessibleDescriptionOrScroll(r.a.s(R.string.zoom_pinch_settings)));
      for (int column : columns) if (column != 4)
        r.until(() -> chooseDialogValue(r, r.a.getString(R.string.zoom_thumbnail_columns, column)));
      if (!columns.contains(4))
        r.until(() -> chooseDialogValue(r, r.a.getString(R.string.zoom_thumbnail_columns, 4)));
      r.until(() -> r.clickAccessibleDescription(r.a.s(android.R.string.ok)));
      r.until(() -> r.state(() -> app.reader404.reader.PageLayouts.INSTANCE.columns(r.a.prefs).equals(java.util.Collections.singletonList(4))));
      r.until(() -> r.clickAccessibleDescriptionOrScroll(r.a.s(R.string.format_settings)));
      if (r.state(() -> r.a.prefs.getBoolean(DocumentButtons.Group.TEXT.getCollapsedKey(), false))) {
        r.until(() -> r.clickAccessibleDescriptionOrScroll(r.a.s(R.string.format_text)));
        r.until(() -> r.state(() -> !r.a.prefs.getBoolean(DocumentButtons.Group.TEXT.getCollapsedKey(), false)));
      }
      r.until(() -> r.clickAccessibleDescriptionOrScroll(r.a.s(R.string.book_typography)));
      r.until(() -> r.clickAccessibleDescription(r.a.s(R.string.book_font)));
      r.until(() -> chooseDialogValue(r, r.a.s(R.string.book_mono)));
      r.until(() -> r.accessibleBounds(r.a.s(R.string.cancel)) == null);
      r.until(() -> r.state(() -> r.a.prefs.getInt("book_font", -1) == 3));
      r.ui(() -> r.a.getOnBackPressedDispatcher().onBackPressed());
      r.until(() -> r.state(() -> r.a.screen.equals("settings") && !r.a.getFormatSettings()));
      r.ui(() -> r.a.getOnBackPressedDispatcher().onBackPressed());
      r.until(() -> r.state(() -> r.a.screen.equals("home") && r.a.ready));
    });
  }
}
