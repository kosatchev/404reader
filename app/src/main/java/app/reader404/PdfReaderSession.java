package app.reader404;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.text.InputType;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Owns the PDF document, native tasks, UI, navigation and search for its lifetime. */
final class PdfReaderSession implements ReaderSession, PdfCanvas.Host {
  record Host(
      Activity activity,
      AppPalette palette,
      LibraryStore library,
      DocRef ref,
      Runnable changed,
      Consumer<String> openLink) {}

  final Host host;
  final PdfEngine engine;
  final File cache;
  final LinearLayout root;
  final PdfCanvas canvas;
  final Button pageButton;
  final View previous, next;
  final ExecutorService worker = Executors.newSingleThreadExecutor();
  final Handler main = new Handler(Looper.getMainLooper());
  final Map<Integer, List<PdfEngine.Link>> links = new HashMap<>();
  final Set<PdfCanvas.Tile> failedTiles = new HashSet<>();
  final List<DocRef> navigation = new ArrayList<>();
  final LruCache<Integer, Bitmap> thumbnails =
      new LruCache<>(8 * 1024 * 1024) {
        @Override
        protected int sizeOf(Integer p, Bitmap b) {
          return b.getAllocationByteCount();
        }
      };
  final Set<Integer> thumbnailPending = new HashSet<>();
  final AtomicInteger selectionEpoch = new AtomicInteger();
  final AtomicInteger thumbnailEpoch = new AtomicInteger();
  volatile boolean closed;
  int navIndex;
  boolean renderErrorShown;
  ActionMode selectionMode;
  Dialog toolDialog;
  PdfSearch search;

  PdfReaderSession(Host host, PdfEngine engine, File cache) {
    this.host = host;
    this.engine = engine;
    this.cache = cache;
    root = new LinearLayout(host.activity());
    root.setOrientation(LinearLayout.VERTICAL);
    canvas = new PdfCanvas(host.activity(), engine.sizes(), host.ref(), host.palette(), this);
    canvas.night = preferences().getBoolean("pdf_night", false);
    root.addView(canvas, new LinearLayout.LayoutParams(-1, 0, 1));
    LinearLayout bar = new LinearLayout(host.activity());
    bar.setGravity(Gravity.CENTER_VERTICAL);
    bar.setBackgroundColor(host.palette().surface());
    previous = icon("back", R.string.pdf_previous_page, () -> go(canvas.currentPage() - 1));
    bar.addView(previous);
    pageButton = button("", this::pageDialog);
    pageButton.setSingleLine(true);
    pageButton.setEllipsize(android.text.TextUtils.TruncateAt.END);
    bar.addView(pageButton, new LinearLayout.LayoutParams(0, dp(48), 1));
    next = icon("forward", R.string.pdf_next_page, () -> go(canvas.currentPage() + 1));
    bar.addView(next);
    View tools = icon("more", R.string.pdf_tools, () -> {});
    tools.setOnClickListener(v -> tools(v));
    bar.addView(tools);
    root.addView(bar, new LinearLayout.LayoutParams(-1, dp(52)));
    navigation.add(host.ref().copy());
    pageChanged(host.ref().pdfPage);
  }

  SharedPreferences preferences() {
    return host.activity().getSharedPreferences("preferences", Context.MODE_PRIVATE);
  }

  int dp(float n) {
    return Math.round(n * host.activity().getResources().getDisplayMetrics().density);
  }

  String s(int id) {
    return host.activity().getString(id);
  }

  Button button(String text, Runnable action) {
    Button b = new Button(host.activity());
    b.setText(text);
    b.setTextColor(host.palette().accent());
    b.setAllCaps(false);
    b.setMinHeight(dp(48));
    b.setOnClickListener(v -> action.run());
    return b;
  }

  View icon(String glyph, int label, Runnable action) {
    Glyph g = new Glyph(host.activity(), glyph, host.palette().foreground());
    g.setContentDescription(s(label));
    g.setTooltipText(s(label));
    g.setFocusable(true);
    g.setOnClickListener(v -> action.run());
    g.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
    return g;
  }

  void task(Runnable work) {
    if (!closed)
      try {
        worker.execute(work);
      } catch (RejectedExecutionException ignored) {
      }
  }

  void error(int message) {
    if (!closed) Toast.makeText(host.activity(), message, Toast.LENGTH_LONG).show();
  }

  @Override
  public void tile(PdfCanvas.Tile tile) {
    if (failedTiles.contains(tile)) {
      canvas.pending.remove(tile);
      return;
    }
    task(
        () -> {
          if (closed || !canvas.wanted(tile)) {
            main.post(() -> canvas.tileReady(tile, null));
            return;
          }
          try {
            Bitmap bitmap =
                engine.render(
                    tile.page(),
                    tile.width(),
                    tile.height(),
                    tile.x(),
                    tile.y(),
                    tile.w(),
                    tile.h());
            main.post(
                () -> {
                  canvas.tileReady(tile, bitmap);
                  if (!closed && !links.containsKey(tile.page())) loadLinks(tile.page());
                });
          } catch (RuntimeException | OutOfMemoryError e) {
            main.post(
                () -> {
                  canvas.pending.remove(tile);
                  failedTiles.add(tile);
                  if (!renderErrorShown) {
                    renderErrorShown = true;
                    error(R.string.pdf_render_error);
                  }
                });
          }
        });
  }

  void loadLinks(int page) {
    links.put(page, Collections.emptyList());
    task(
        () -> {
          try {
            List<PdfEngine.Link> result = engine.links(page);
            main.post(
                () -> {
                  if (!closed) links.put(page, result);
                });
          } catch (RuntimeException ignored) {
          }
        });
  }

  @Override
  public void pageChanged(int page) {
    if (closed) return;
    page = Math.max(0, Math.min(engine.sizes().size() - 1, page));
    pageButton.setText(
        host.activity().getString(R.string.pdf_page_of, page + 1, engine.sizes().size()));
    previous.setEnabled(page > 0);
    next.setEnabled(page < engine.sizes().size() - 1);
    previous.setAlpha(previous.isEnabled() ? 1 : .3f);
    next.setAlpha(next.isEnabled() ? 1 : .3f);
    host.changed().run();
  }

  @Override
  public void tap(int page, float x, float y) {
    if (closed) return;
    for (PdfEngine.Link link : links.getOrDefault(page, Collections.emptyList()))
      if (link.bounds().contains(x, y)) {
        if (link.page() != null) go(link.page());
        else if (link.uri() != null) host.openLink().accept(link.uri());
        return;
      }
  }

  void go(int page) {
    if (closed || page < 0 || page >= engine.sizes().size()) return;
    savePosition(navigation.get(navIndex));
    while (navigation.size() > navIndex + 1) navigation.remove(navigation.size() - 1);
    canvas.clearSelection();
    if (selectionMode != null) selectionMode.finish();
    canvas.go(page, 0);
    DocRef ref = host.ref().copy();
    savePosition(ref);
    navigation.add(ref);
    navIndex = navigation.size() - 1;
    host.changed().run();
  }

  @Override
  public boolean canNavigate(int direction) {
    return navIndex + direction >= 0 && navIndex + direction < navigation.size();
  }

  @Override
  public void navigate(int direction) {
    if (!canNavigate(direction)) return;
    savePosition(navigation.get(navIndex));
    navIndex += direction;
    canvas.position(navigation.get(navIndex));
    host.changed().run();
  }

  @Override
  public void savePosition(DocRef ref) {
    canvas.save(ref);
  }

  @Override
  public boolean dismissTransientUI() {
    if (selectionMode != null) {
      selectionMode.finish();
      return true;
    }
    return false;
  }

  @Override
  public boolean sourceAvailable() {
    return false;
  }

  @Override
  public TextSearch find(TextSearch.Result result) {
    if (search != null) search.close();
    search = new PdfSearch(result);
    return search;
  }

  void pageDialog() {
    EditText input = new EditText(host.activity());
    input.setInputType(InputType.TYPE_CLASS_NUMBER);
    input.setSingleLine(true);
    input.setText(String.format(Locale.getDefault(), "%d", canvas.currentPage() + 1));
    input.selectAll();
    input.setContentDescription(s(R.string.pdf_go_page));
    AlertDialog dialog =
        new AlertDialog.Builder(host.activity())
            .setTitle(R.string.pdf_go_page)
            .setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.pdf_go, null)
            .create();
    dialog.setOnShowListener(
        d ->
            dialog
                .getButton(DialogInterface.BUTTON_POSITIVE)
                .setOnClickListener(
                    v -> {
                      try {
                        int page = Integer.parseInt(input.getText().toString());
                        if (page < 1 || page > engine.sizes().size())
                          throw new NumberFormatException();
                        go(page - 1);
                        dialog.dismiss();
                      } catch (NumberFormatException e) {
                        input.setError(
                            host.activity()
                                .getString(R.string.pdf_page_range, engine.sizes().size()));
                      }
                    }));
    toolDialog = dialog;
    dialog.show();
  }

  void tools(View anchor) {
    PopupMenu popup = new PopupMenu(host.activity(), anchor);
    android.view.Menu menu = popup.getMenu();
    menu.add(0, 1, 0, s(R.string.pdf_outline));
    menu.add(0, 2, 1, s(R.string.pdf_thumbnails));
    menu.add(0, 3, 2, s(R.string.pdf_fit));
    boolean marked = host.library().pdfBookmarks(host.ref()).contains(canvas.currentPage());
    menu.add(
        0, 4, 3, s(marked ? R.string.pdf_remove_page_bookmark : R.string.pdf_add_page_bookmark));
    menu.add(0, 5, 4, s(R.string.pdf_page_bookmarks));
    menu.add(0, 6, 5, s(R.string.pdf_page_text));
    menu.add(0, 7, 6, s(R.string.pdf_night)).setCheckable(true).setChecked(canvas.night);
    popup.setOnMenuItemClickListener(
        item -> {
          switch (item.getItemId()) {
            case 1 -> outlineDialog();
            case 2 -> thumbnailDialog();
            case 3 -> canvas.fit();
            case 4 -> {
              host.library().pdfBookmark(host.ref(), canvas.currentPage(), !marked);
              host.changed().run();
            }
            case 5 -> bookmarkDialog();
            case 6 -> textDialog(canvas.currentPage());
            case 7 -> {
              nightPages(!canvas.night);
            }
          }
          return true;
        });
    popup.show();
  }

  void nightPages(boolean enabled) {
    canvas.night = enabled;
    preferences().edit().putBoolean("pdf_night", enabled).apply();
    canvas.invalidate();
  }

  void outlineDialog() {
    List<PdfEngine.Outline> outline = engine.outline();
    if (outline.isEmpty()) {
      error(R.string.pdf_no_outline);
      return;
    }
    String[] labels = new String[outline.size()];
    for (int i = 0; i < labels.length; i++) {
      var entry = outline.get(i);
      labels[i] =
          "  ".repeat(Math.min(12, entry.depth())) + entry.title() + "  ·  " + (entry.page() + 1);
    }
    toolDialog =
        new AlertDialog.Builder(host.activity())
            .setTitle(R.string.pdf_outline)
            .setItems(labels, (d, index) -> go(outline.get(index).page()))
            .setNegativeButton(R.string.close, null)
            .show();
  }

  void bookmarkDialog() {
    List<Integer> pages = host.library().pdfBookmarks(host.ref());
    if (pages.isEmpty()) {
      error(R.string.pdf_no_bookmarks);
      return;
    }
    String[] labels = new String[pages.size()];
    for (int i = 0; i < labels.length; i++)
      labels[i] =
          host.activity().getString(R.string.pdf_page_of, pages.get(i) + 1, engine.sizes().size());
    toolDialog =
        new AlertDialog.Builder(host.activity())
            .setTitle(R.string.pdf_page_bookmarks)
            .setItems(labels, (d, index) -> go(pages.get(index)))
            .setNegativeButton(R.string.close, null)
            .show();
  }

  void thumbnailDialog() {
    final int token = thumbnailEpoch.incrementAndGet();
    GridView grid = new GridView(host.activity());
    grid.setNumColumns(2);
    grid.setVerticalSpacing(dp(8));
    grid.setPadding(dp(8), dp(8), dp(8), dp(8));
    grid.setAdapter(
        new BaseAdapter() {
          public int getCount() {
            return engine.sizes().size();
          }

          public Object getItem(int p) {
            return p;
          }

          public long getItemId(int p) {
            return p;
          }

          public View getView(int p, View recycled, android.view.ViewGroup parent) {
            LinearLayout row = new LinearLayout(host.activity());
            row.setOrientation(LinearLayout.VERTICAL);
            row.setGravity(Gravity.CENTER);
            row.setPadding(dp(4), dp(4), dp(4), dp(4));
            ImageView image = new ImageView(host.activity());
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setTag(p);
            row.addView(image, new LinearLayout.LayoutParams(-1, dp(160)));
            TextView label = new TextView(host.activity());
            label.setText(host.activity().getString(R.string.pdf_page_number, p + 1));
            label.setTextColor(host.palette().foreground());
            row.addView(label);
            row.setContentDescription(label.getText());
            Bitmap cached = thumbnails.get(p);
            if (cached != null) image.setImageBitmap(cached);
            else if (thumbnailPending.add(p))
              task(
                  () -> {
                    if (closed || token != thumbnailEpoch.get()) return;
                    try {
                      var size = engine.sizes().get(p);
                      float ratio = Math.min(180f / size.width(), 240f / size.height());
                      Bitmap bitmap =
                          engine.render(
                              p,
                              Math.max(1, Math.round(size.width() * ratio)),
                              Math.max(1, Math.round(size.height() * ratio)),
                              0,
                              0,
                              Math.max(1, Math.round(size.width() * ratio)),
                              Math.max(1, Math.round(size.height() * ratio)));
                      main.post(
                          () -> {
                            if (closed || token != thumbnailEpoch.get()) {
                              bitmap.recycle();
                              return;
                            }
                            thumbnailPending.remove(p);
                            thumbnails.put(p, bitmap);
                            if (toolDialog != null && toolDialog.isShowing())
                              notifyDataSetChanged();
                          });
                    } catch (RuntimeException | OutOfMemoryError e) {
                      main.post(
                          () -> {
                            if (token == thumbnailEpoch.get()) thumbnailPending.remove(p);
                          });
                    }
                  });
            return row;
          }
        });
    AlertDialog dialog =
        new AlertDialog.Builder(host.activity())
            .setTitle(R.string.pdf_thumbnails)
            .setView(grid)
            .setNegativeButton(R.string.close, null)
            .create();
    dialog.setOnDismissListener(
        d -> {
          thumbnailEpoch.incrementAndGet();
          thumbnailPending.clear();
        });
    grid.setOnItemClickListener(
        (parent, view, p, id) -> {
          go(p);
          dialog.dismiss();
        });
    toolDialog = dialog;
    dialog.show();
    grid.getLayoutParams().height =
        Math.min(dp(440), host.activity().getResources().getDisplayMetrics().heightPixels / 2);
    grid.requestLayout();
  }

  @Override
  public void select(int page, float x, float y, Integer anchor) {
    int token = selectionEpoch.incrementAndGet();
    if (anchor != null && canvas.selection != null && canvas.selection.page() != page) return;
    task(
        () -> {
          try {
            PdfEngine.Selection selected = engine.select(page, x, y, anchor);
            main.post(
                () -> {
                  if (closed
                      || token != selectionEpoch.get()
                      || selected == null
                      || selected.text().isEmpty()) return;
                  canvas.selection = selected;
                  canvas.invalidate();
                  if (selectionMode == null) startSelectionMode();
                });
          } catch (RuntimeException e) {
            main.post(() -> error(R.string.pdf_text_limit));
          }
        });
  }

  void startSelectionMode() {
    selectionMode =
        host.activity()
            .startActionMode(
                new ActionMode.Callback() {
                  public boolean onCreateActionMode(ActionMode mode, android.view.Menu menu) {
                    menu.add(0, 1, 0, s(R.string.pdf_copy_text))
                        .setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_IF_ROOM);
                    menu.add(0, 2, 1, s(R.string.pdf_page_text));
                    return true;
                  }

                  public boolean onPrepareActionMode(ActionMode mode, android.view.Menu menu) {
                    return false;
                  }

                  public boolean onActionItemClicked(ActionMode mode, android.view.MenuItem item) {
                    if (canvas.selection == null) return false;
                    if (item.getItemId() == 1) copy(canvas.selection.text());
                    else textDialog(canvas.selection.page());
                    mode.finish();
                    return true;
                  }

                  public void onDestroyActionMode(ActionMode mode) {
                    selectionMode = null;
                    selectionEpoch.incrementAndGet();
                    canvas.clearSelection();
                  }
                });
  }

  void copy(String text) {
    if (text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 512 * 1024) {
      error(R.string.pdf_copy_limit);
      return;
    }
    try {
      ((ClipboardManager) host.activity().getSystemService(Context.CLIPBOARD_SERVICE))
          .setPrimaryClip(ClipData.newPlainText(host.ref().label(), text));
      error(R.string.pdf_text_copied);
    } catch (RuntimeException e) {
      error(R.string.pdf_copy_limit);
    }
  }

  void textDialog(int page) {
    task(
        () -> {
          try {
            String text = engine.text(page);
            main.post(
                () -> {
                  if (closed) return;
                  if (text.isEmpty()) {
                    error(R.string.pdf_no_text);
                    return;
                  }
                  TextView view = new TextView(host.activity());
                  view.setText(text);
                  view.setTextColor(host.palette().foreground());
                  view.setTextSize(17);
                  view.setTextIsSelectable(true);
                  view.setPadding(dp(20), dp(16), dp(20), dp(24));
                  ScrollView scroll = new ScrollView(host.activity());
                  scroll.addView(view);
                  toolDialog =
                      new AlertDialog.Builder(host.activity())
                          .setTitle(host.activity().getString(R.string.pdf_page_number, page + 1))
                          .setView(scroll)
                          .setPositiveButton(R.string.close, null)
                          .setNeutralButton(R.string.pdf_copy_text, (d, w) -> copy(text))
                          .show();
                });
          } catch (RuntimeException e) {
            main.post(() -> error(R.string.pdf_text_limit));
          }
        });
  }

  final class PdfSearch implements TextSearch {
    final Result result;
    final AtomicInteger epoch = new AtomicInteger();
    volatile boolean active = true;
    List<PdfEngine.Match> matches = Collections.emptyList();
    int index = -1;
    boolean busy;

    PdfSearch(Result result) {
      this.result = result;
    }

    @Override
    public void query(String query) {
      int token = epoch.incrementAndGet();
      matches = Collections.emptyList();
      index = -1;
      canvas.highlight(-1, Collections.emptyList());
      busy = !query.isEmpty();
      result.update(0, 0, busy);
      if (busy) scan(query, 0, token, new ArrayList<>());
    }

    boolean stale(int token) {
      return closed || !active || token != epoch.get();
    }

    void scan(String query, int page, int token, ArrayList<PdfEngine.Match> found) {
      task(
          () -> {
            if (stale(token)) return;
            try {
              for (var match : engine.search(page, query, () -> stale(token))) {
                if (found.size() >= 100000) break;
                found.add(match);
              }
              if (stale(token)) return;
              boolean done = page + 1 >= engine.sizes().size() || found.size() >= 100000;
              if (done) {
                main.post(
                    () -> {
                      if (stale(token)) return;
                      busy = false;
                      matches = found;
                      index = found.isEmpty() ? -1 : 0;
                      result.update(index + 1, found.size(), false);
                      if (found.size() >= 100000) error(R.string.pdf_search_limit);
                      show(token);
                    });
              } else {
                if (page % 8 == 0)
                  main.post(
                      () -> {
                        if (!stale(token)) result.update(0, found.size(), true);
                      });
                scan(query, page + 1, token, found);
              }
            } catch (RuntimeException e) {
              main.post(
                  () -> {
                    if (!stale(token)) {
                      busy = false;
                      result.update(0, 0, false);
                      error(R.string.pdf_search_error);
                    }
                  });
            }
          });
    }

    void show(int token) {
      if (index < 0 || index >= matches.size()) return;
      var match = matches.get(index);
      task(
          () -> {
            try {
              List<RectF> bounds = engine.bounds(match);
              main.post(
                  () -> {
                    if (!stale(token)) canvas.highlight(match.page(), bounds);
                  });
            } catch (RuntimeException e) {
              main.post(() -> error(R.string.pdf_search_error));
            }
          });
    }

    @Override
    public void next(boolean forward) {
      if (!active || busy || matches.isEmpty()) return;
      index = (index + (forward ? 1 : matches.size() - 1)) % matches.size();
      int token = epoch.incrementAndGet();
      result.update(index + 1, matches.size(), false);
      show(token);
    }

    @Override
    public void close() {
      active = false;
      epoch.incrementAndGet();
      matches = Collections.emptyList();
      canvas.highlight(-1, Collections.emptyList());
    }
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    thumbnailEpoch.incrementAndGet();
    thumbnailPending.clear();
    if (search != null) search.close();
    selectionEpoch.incrementAndGet();
    if (selectionMode != null) selectionMode.finish();
    if (toolDialog != null) toolDialog.dismiss();
    canvas.close();
    thumbnails.evictAll();
    worker.execute(
        () -> {
          try {
            engine.close();
          } finally {
            if (cache != null) cache.delete();
          }
        });
    worker.shutdown();
  }
}
