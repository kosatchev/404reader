package app.reader404;

import app.reader404.library.ReadingBookmark;

import android.app.*;
import android.view.*;
import android.widget.*;
import java.util.*;

/** A virtual list with two tabs; selecting a tab also selects the reader's arrow/swipe mode. */
public final class BookmarkNavigationDialog {
  public final BookmarkController controller;
  public final MainActivity app;
  public final List<BookmarkController.Section> sections;
  public final int sectionTitle;
  public final boolean initial;
  public List<?> rows = List.of();
  public boolean bookmarks;
  public AlertDialog dialog;
  public Button chaptersTab, bookmarksTab, add;
  public EditText filter;
  public ListView list;
  public BaseAdapter adapter;

  public BookmarkNavigationDialog(
      BookmarkController controller,
      List<BookmarkController.Section> sections,
      int sectionTitle,
      boolean selected) {
    this.controller = controller;
    app = controller.app;
    this.sections = sections;
    this.sectionTitle = sectionTitle;
    initial = selected;
  }

  public void show() {
    LinearLayout root = app.column(), tabs = app.row();
    chaptersTab = app.button(sectionTitle, () -> select(false));
    chaptersTab.setTag("navigation-chapters-tab");
    bookmarksTab = app.button(R.string.bookmarks, () -> select(true));
    bookmarksTab.setTag("navigation-bookmarks-tab");
    tabs.addView(chaptersTab, new LinearLayout.LayoutParams(0, app.dp(48), 1));
    tabs.addView(bookmarksTab, new LinearLayout.LayoutParams(0, app.dp(48), 1));
    root.addView(tabs);
    filter = new EditText(app);
    filter.setSingleLine();
    filter.setHint(R.string.chm_filter);
    filter.setTextColor(app.fg);
    filter.setHintTextColor(app.muted);
    root.addView(filter);
    list = new ListView(app);
    adapter =
        new BaseAdapter() {
          public int getCount() {
            return rows.size();
          }

          public Object getItem(int p) {
            return rows.get(p);
          }

          public long getItemId(int p) {
            return p;
          }

          public View getView(int p, View recycled, ViewGroup parent) {
            Object row = rows.get(p);
            String title, detail;
            int depth = 0;
            if (row instanceof ReadingBookmark mark) {
              title = mark.title();
              detail = mark.detail();
            } else {
              var section = (BookmarkController.Section) row;
              title = section.title();
              detail = section.detail();
              depth = section.depth();
            }
            LinearLayout item = app.row();
            item.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout text = app.column();
            TextView heading = app.text(title, 16, app.fg);
            text.addView(heading);
            if (!detail.isEmpty()) text.addView(app.text(detail, 12, app.muted));
            text.setPadding(
                app.dp(16 + Math.min(depth, 12) * 10), app.dp(12), app.dp(8), app.dp(12));
            item.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
            if (row instanceof ReadingBookmark mark)
              item.addView(app.icon("more", R.string.menu, () -> actions(mark)));
            return item;
          }
        };
    list.setAdapter(adapter);
    list.setTag("navigation-items");
    TextView empty = app.text(app.s(R.string.empty_bookmarks), 16, app.muted);
    root.addView(empty);
    list.setEmptyView(empty);
    root.addView(
        list,
        new LinearLayout.LayoutParams(
            -1, Math.min(app.dp(380), app.getResources().getDisplayMetrics().heightPixels / 2)));
    add = app.button(R.string.add_reading_bookmark, () -> controller.add(this::refresh));
    root.addView(add);
    filter.addTextChangedListener(BookReaderSession.watcher(this::refresh));
    dialog =
        new AlertDialog.Builder(app)
            .setTitle(app.current.label())
            .setView(root)
            .setNegativeButton(R.string.close, null)
            .create();
    list.setOnItemClickListener(
        (parent, view, position, id) -> {
          Object row = rows.get(position);
          dialog.dismiss();
          if (row instanceof ReadingBookmark mark) controller.open(mark);
          else ((BookmarkController.Section) row).open().run();
        });
    select(initial);
    controller.dismissDialog();
    controller.dialog = dialog;
    if (app.readerSession instanceof BookReaderSession book) book.toolDialog = dialog;
    if (app.readerSession instanceof PdfReaderSession pdf) pdf.toolDialog = dialog;
    dialog.show();
  }

  public void select(boolean selected) {
    bookmarks = selected;
    controller.mode(selected);
    chaptersTab.setActivated(!selected);
    bookmarksTab.setActivated(selected);
    chaptersTab.setTextColor(!selected ? app.accent : app.muted);
    bookmarksTab.setTextColor(selected ? app.accent : app.muted);
    chaptersTab.setTypeface(
        null, !selected ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
    bookmarksTab.setTypeface(
        null, selected ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
    add.setVisibility(selected ? View.VISIBLE : View.GONE);
    refresh();
  }

  public void refresh() {
    String query = filter.getText().toString().toLowerCase(Locale.ROOT);
    if (!bookmarks && query.isEmpty()) rows = sections;
    else {
      List<Object> visible = new ArrayList<>();
      if (bookmarks) {
        for (ReadingBookmark mark : controller.list())
          if ((mark.title() + " " + mark.detail()).toLowerCase(Locale.ROOT).contains(query))
            visible.add(mark);
      } else {
        for (var section : sections)
          if ((section.title() + " " + section.detail()).toLowerCase(Locale.ROOT).contains(query))
            visible.add(section);
      }
      rows = visible;
    }
    filter.setVisibility(
        !bookmarks
                && (sectionTitle == R.string.bookmark_pages
                    || sectionTitle == R.string.bookmark_lines)
                && sections.size() > 5000
            ? View.GONE
            : View.VISIBLE);
    adapter.notifyDataSetChanged();
  }

  public void actions(ReadingBookmark mark) {
    new AlertDialog.Builder(app)
        .setItems(
            new String[] {app.s(R.string.file_rename), app.s(R.string.remove_bookmark)},
            (d, which) -> {
              if (which == 1) {
                app.store.places.remove(mark.id());
                controller.changed();
                refresh();
              } else {
                EditText text = new EditText(app);
                text.setText(mark.title());
                text.setSingleLine();
                new AlertDialog.Builder(app)
                    .setTitle(R.string.file_rename)
                    .setView(text)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(
                        android.R.string.ok,
                        (a, b) -> {
                          String title = text.getText().toString().trim();
                          if (!title.isEmpty()) app.store.places.rename(mark.id(), title);
                          controller.changed();
                          refresh();
                        })
                    .show();
              }
            })
        .show();
  }
}
