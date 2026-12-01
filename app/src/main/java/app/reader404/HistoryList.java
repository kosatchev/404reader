package app.reader404;

import app.reader404.library.BookCover;
import app.reader404.storage.DocRef;

import android.graphics.Bitmap;
import android.os.Parcelable;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;

/** History filters metadata in place; only visible rows request a cover image. */
public final class HistoryList {
  public final MainActivity app;
  public ListView list;
  public BaseAdapter adapter;
  public List<DocRef> all = List.of(), visible = List.of();
  public TextView empty;
  public Parcelable position;
  public final LruCache<String, Bitmap> covers =
      new LruCache<>(2 * 1024 * 1024) {
        protected int sizeOf(String key, Bitmap value) {
          return value.getAllocationByteCount();
        }
      };

  public HistoryList(MainActivity app) {
    this.app = app;
  }

  public void save() {
    if (list != null) position = list.onSaveInstanceState();
  }

  public void show() {
    all = app.store.documents(true);
    list = new ListView(app);
    list.setTag("history-items");
    list.setDivider(null);
    empty = app.empty(R.string.empty_history);
    FrameLayout root = new FrameLayout(app);
    root.addView(empty);
    root.addView(list);
    app.body.addView(root);
    list.setEmptyView(empty);
    adapter =
        new BaseAdapter() {
          public int getCount() {
            return visible.size();
          }

          public Object getItem(int p) {
            return visible.get(p);
          }

          public long getItemId(int p) {
            return p;
          }

          public View getView(int p, View recycled, ViewGroup parent) {
            DocRef ref = visible.get(p);
            LinearLayout item =
                app.item(
                    ref.label(),
                    ref.author.isEmpty()
                        ? (ref.path.isEmpty() ? android.net.Uri.decode(ref.uri) : ref.path)
                        : ref.author,
                    "history",
                    () -> open(ref));
            File coverFile = BookCover.file(app, ref.cover);
            if (coverFile != null && coverFile.isFile()) {
              Bitmap bitmap = covers.get(ref.cover);
              if (bitmap == null) {
                bitmap = android.graphics.BitmapFactory.decodeFile(coverFile.toString());
                if (bitmap != null) covers.put(ref.cover, bitmap);
              }
              if (bitmap != null) {
                ImageView cover = new ImageView(app);
                cover.setImageBitmap(bitmap);
                cover.setScaleType(ImageView.ScaleType.FIT_CENTER);
                cover.setContentDescription(ref.label());
                item.removeViewAt(0);
                item.addView(cover, 0, new LinearLayout.LayoutParams(app.dp(48), app.dp(64)));
              }
            }
            item.addView(
                app.icon(
                    "close",
                    R.string.delete_history,
                    () ->
                        app.confirm(
                            app.s(R.string.delete_history),
                            app.getString(R.string.item_question, ref.label()),
                            R.string.delete,
                            () -> {
                              app.store.remove("history", ref.id());
                              app.showScreen("history");
                            })));
            return item;
          }
        };
    list.setAdapter(adapter);
    list.setOnItemClickListener((parent, view, index, id) -> open(visible.get(index)));
    app.listFilter.bind(app.listFilter.key(), list, this::filter);
    if (position != null) list.onRestoreInstanceState(position);
  }

  public void filter(String query) {
    List<DocRef> rows = new ArrayList<>();
    for (DocRef ref : all)
      if (ListFilter.matches(query, ref.label(), ref.author, ref.name, ref.path, ref.uri))
        rows.add(ref);
    visible = rows;
    empty.setText(query.isEmpty() ? R.string.empty_history : R.string.no_list_results);
    adapter.notifyDataSetChanged();
    app.listFilter.published(app.listFilter.key(), query);
  }

  public void open(DocRef ref) {
    app.returnScreen = "history";
    app.open(ref, true, true, false);
  }
}
