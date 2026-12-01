package app.reader404;

import app.reader404.storage.DirectoryIndex;

import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;

/** Recycled rows and four small asynchronous windows, independent of directory size. */
public final class DirectoryAdapter extends BaseAdapter implements AutoCloseable {
  public interface Click {
    public void click(DirectoryIndex.Row row);
  }

  public final MainActivity activity;
  public final DirectoryIndex index;
  public final Click click, hold;
  public final ExecutorService worker = Executors.newSingleThreadExecutor();
  public final Handler ui = new Handler(Looper.getMainLooper());
  public final Map<Integer, List<DirectoryIndex.Row>> windows =
      new LinkedHashMap<>(8, .75f, true) {
        protected boolean removeEldestEntry(Map.Entry<Integer, List<DirectoryIndex.Row>> e) {
          return size() > 4;
        }
      };
  public final Set<Integer> pending = new HashSet<>();
  public String filter = "";
  public int count;
  public volatile int generation;
  public volatile boolean closed;

  public DirectoryAdapter(MainActivity a, DirectoryIndex i, Click c, Click h) {
    activity = a;
    index = i;
    click = c;
    hold = h;
    count = i.count;
  }

  public void filter(String q, Runnable changed) {
    filter = q;
    int token = ++generation;
    windows.clear();
    pending.clear();
    worker.execute(
        () -> {
          if (closed || token != generation) return;
          int n = index.filteredCount(q);
          ui.post(
              () -> {
                if (!closed && token == generation) {
                  count = n;
                  notifyDataSetChanged();
                  changed.run();
                }
              });
        });
  }

  public int getCount() {
    return count;
  }

  public Object getItem(int position) {
    return cached(position);
  }

  public long getItemId(int p) {
    return p;
  }

  public DirectoryIndex.Row cached(int p) {
    int start = p / 64 * 64;
    List<DirectoryIndex.Row> rows = windows.get(start);
    if (rows != null) return p - start < rows.size() ? rows.get(p - start) : null;
    if (!closed && pending.size() < 4 && pending.add(start)) {
      int token = generation;
      String q = filter;
      worker.execute(
          () -> {
            List<DirectoryIndex.Row> result = index.window(start, 64, false, q, null);
            ui.post(
                () -> {
                  if (!closed && token == generation) {
                    pending.remove(start);
                    windows.put(start, result);
                    notifyDataSetChanged();
                  }
                });
          });
    }
    return null;
  }

  public View getView(int p, View recycled, ViewGroup parent) {
    TextView v =
        recycled instanceof TextView ? (TextView) recycled : activity.text("", 16, activity.fg);
    v.setPadding(activity.dp(16), activity.dp(18), activity.dp(16), activity.dp(18));
    v.setLayoutParams(new AbsListView.LayoutParams(-1, -2));
    v.setMinHeight(activity.dp(60));
    v.setMaxLines(2);
    DirectoryIndex.Row row = cached(p);
    v.setText(
        row == null
            ? "…"
            : (row.directory() ? "▸ " : index.selected(row) ? "✓ " : "") + row.name());
    v.setEnabled(row != null);
    v.setOnClickListener(
        w -> {
          if (row != null) click.click(row);
        });
    v.setOnLongClickListener(
        w -> {
          if (row != null && hold != null) hold.click(row);
          return hold != null;
        });
    return v;
  }

  public void close() {
    if (closed) return;
    closed = true;
    ++generation;
    ui.removeCallbacksAndMessages(null);
    worker.execute(index::close);
    worker.shutdown();
  }
}
