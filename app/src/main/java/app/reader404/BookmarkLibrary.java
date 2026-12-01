package app.reader404;

import app.reader404.library.ReadingBookmark;
import app.reader404.storage.DocRef;

import android.os.Parcelable;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Virtual folders: one document opens its own independently saved places. */
public final class BookmarkLibrary {
  public final MainActivity app;
  public String document = "", displayed = "";
  public ListView list;
  public BaseAdapter adapter;
  public TextView empty;
  public List<?> allRows = List.of(), rows = List.of();
  public final Map<String, Parcelable> positions = new HashMap<>();

  public BookmarkLibrary(MainActivity app) {
    this.app = app;
  }

  public void save() {
    if (list != null) positions.put(displayed, list.onSaveInstanceState());
  }

  public void up() {
    save();
    document = "";
    app.showScreen("bookmarks");
  }

  public String title() {
    DocRef ref = document.isEmpty() ? null : app.store.get(document);
    return ref == null ? app.s(R.string.bookmarks) : ref.label();
  }

  public void show() {
    DocRef ref = document.isEmpty() ? null : app.store.get(document);
    if (ref == null) document = "";
    displayed = document;
    allRows = ref == null ? app.store.documents(false) : app.bookmarks.list(ref);
    list = new ListView(app);
    list.setTag(ref == null ? "bookmark-books" : "bookmark-places");
    empty = app.text(app.s(R.string.empty_bookmarks), 18, app.muted);
    empty.setPadding(app.dp(24), app.dp(24), app.dp(24), app.dp(24));
    FrameLayout content = new FrameLayout(app);
    content.addView(empty);
    content.addView(list);
    app.body.addView(content);
    list.setEmptyView(empty);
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
            LinearLayout item;
            if (row instanceof DocRef book) {
              int count = app.store.places.count(book);
              item =
                  app.item(
                      book.label(),
                      app.getResources().getQuantityString(R.plurals.bookmark_count, count, count),
                      "folder",
                      () -> {
                        save();
                        document = book.id();
                        app.showScreen("bookmarks");
                      });
            } else {
              ReadingBookmark mark = (ReadingBookmark) row;
              item =
                  app.item(
                      mark.title(),
                      mark.detail(),
                      "bookmark",
                      () -> {
                        app.returnScreen = "bookmarks";
                        app.bookmarks.open(mark);
                      });
              item.addView(
                  app.icon(
                      "close",
                      R.string.remove_bookmark,
                      () -> {
                        app.bookmarks.remove(mark, () -> app.showScreen("bookmarks"));
                      }));
            }
            return item;
          }
        };
    list.setAdapter(adapter);
    app.listFilter.bind(app.listFilter.key(), list, this::filter);
    list.setOnItemClickListener(
        (parent, view, index, id) -> {
          Object row = rows.get(index);
          if (row instanceof DocRef book) {
            save();
            document = book.id();
            app.showScreen("bookmarks");
          } else {
            app.returnScreen = "bookmarks";
            app.bookmarks.open((ReadingBookmark) row);
          }
        });
    Parcelable position = positions.get(displayed);
    if (position != null) list.onRestoreInstanceState(position);
  }

  public void filter(String query) {
    List<Object> visible = new ArrayList<>();
    for (Object row : allRows) {
      boolean matches;
      if (row instanceof DocRef ref)
        matches = ListFilter.matches(query, ref.label(), ref.author, ref.name, ref.path, ref.uri);
      else {
        ReadingBookmark mark = (ReadingBookmark) row;
        matches = ListFilter.matches(query, mark.title(), mark.detail());
      }
      if (matches) visible.add(row);
    }
    rows = visible;
    empty.setText(query.isEmpty() ? R.string.empty_bookmarks : R.string.no_list_results);
    adapter.notifyDataSetChanged();
    app.listFilter.published(app.listFilter.key(), query);
  }
}
