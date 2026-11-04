package app.reader404;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/**
 * HTML reading inside one CHM, with book-local navigation, bookmarks and persistent text search.
 */
final class ChmReaderSession implements ReaderSession {
  final MainActivity app;
  final ChmBook book;
  final File cache;
  final LinearLayout root;
  final WebView view;
  final Button chapter;
  final View previous, next, source;
  final ChmSearchIndex index;
  final ExecutorService indexWorker = Executors.newSingleThreadExecutor();
  final ExecutorService queryWorker = Executors.newSingleThreadExecutor();
  final List<DocRef> navigation = new ArrayList<>();
  final boolean visit;
  volatile boolean closed;
  int navIndex, loadToken, indexEpoch, queryEpoch;
  boolean first = true, restorePosition, indexing, pageFailed;
  String pendingFind = "";
  Dialog toolDialog;
  Future<?> indexTask, queryTask;
  CancellationSignal querySignal;
  ChmSearchIndex.State indexState;
  EditText bookQuery;
  TextView searchStatus;
  ProgressBar searchProgress;
  ListView searchResults;
  List<ChmSearchIndex.Result> results = new ArrayList<>();
  boolean searchVisible;
  final Runnable searchRun = this::runQuery;

  ChmReaderSession(MainActivity app, ChmBook book, File cache, boolean visit) {
    this.app = app;
    this.book = book;
    this.cache = cache;
    this.visit = visit;
    index = new ChmSearchIndex(app, book.searchIdentity());
    indexState = new ChmSearchIndex.State(0, book.chapters.size(), 0, false, false);
    root = new LinearLayout(app);
    root.setOrientation(LinearLayout.VERTICAL);
    view = new WebView(app);
    app.configure(view, false);
    view.setBackgroundColor(app.palette.background());
    view.getSettings().setTextZoom(app.prefs.getInt("chm_text_zoom", 100));
    view.setWebViewClient(new Client());
    root.addView(view, new LinearLayout.LayoutParams(-1, 0, 1));
    LinearLayout bar = new LinearLayout(app);
    bar.setGravity(Gravity.CENTER_VERTICAL);
    bar.setBackgroundColor(app.palette.surface());
    previous = icon("back", R.string.chm_previous, () -> step(-1));
    bar.addView(previous);
    chapter = button("", () -> topics(R.string.chm_chapters, chapterTopics()));
    chapter.setSingleLine();
    chapter.setEllipsize(TextUtils.TruncateAt.END);
    bar.addView(chapter, new LinearLayout.LayoutParams(0, dp(48), 1));
    next = icon("forward", R.string.chm_next, () -> step(1));
    bar.addView(next);
    source = icon("code", R.string.show_source, app::toggleSource);
    bar.addView(source);
    View tools = icon("more", R.string.chm_tools, () -> {});
    tools.setOnClickListener(v -> tools(v));
    bar.addView(tools);
    root.addView(bar, new LinearLayout.LayoutParams(-1, dp(52)));
    navigation.add(app.current.copy());
    updateBar();
  }

  boolean active() {
    return !closed && app.readerSession == this;
  }

  int dp(float value) {
    return Math.round(value * app.getResources().getDisplayMetrics().density);
  }

  String s(int id) {
    return app.getString(id);
  }

  Button button(String title, Runnable click) {
    Button button = new Button(app);
    button.setText(title);
    button.setAllCaps(false);
    button.setTextColor(app.palette.accent());
    button.setMinHeight(dp(48));
    button.setOnClickListener(v -> click.run());
    return button;
  }

  View icon(String name, int label, Runnable click) {
    Glyph view = new Glyph(app, name, app.palette.foreground());
    view.setContentDescription(s(label));
    view.setTooltipText(s(label));
    view.setFocusable(true);
    view.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
    view.setOnClickListener(v -> click.run());
    return view;
  }

  void start() {
    load(app.current.copy(), false, true, "");
  }

  void updateBar() {
    int at = book.chapters.indexOf(app.current.chmPath);
    chapter.setText(
        (at >= 0 ? (at + 1) + " / " + book.chapters.size() + "  ·  " : "")
            + book.label(app.current.chmPath));
    previous.setEnabled(at > 0);
    next.setEnabled(at >= 0 && at < book.chapters.size() - 1);
    previous.setAlpha(previous.isEnabled() ? 1 : .3f);
    next.setAlpha(next.isEnabled() ? 1 : .3f);
  }

  void step(int direction) {
    int at = book.chapters.indexOf(app.current.chmPath) + direction;
    if (at >= 0 && at < book.chapters.size())
      open(new ChmBook.Target(book.chapters.get(at), ""), "");
  }

  void open(ChmBook.Target target, String find) {
    if (!active() || book.entry(target.path()) == null) {
      if (active()) app.toast(R.string.chm_missing);
      return;
    }
    DocRef ref = app.current.copy();
    ref.chmPath = target.path();
    ref.fragment = target.fragment();
    ref.x = ref.y = ref.codeY = 0;
    load(ref, true, false, find);
  }

  void load(DocRef destination, boolean append, boolean restore, String find) {
    if (!active()) return;
    if (!first) app.savePosition();
    if (append) {
      navigation.set(navIndex, app.current.copy());
      while (navigation.size() > navIndex + 1) navigation.remove(navigation.size() - 1);
      navigation.add(destination.copy());
      navIndex = navigation.size() - 1;
    }
    app.current.chmPath = destination.chmPath;
    app.current.fragment = destination.fragment;
    app.current.x = destination.x;
    app.current.y = destination.y;
    app.current.codeY = destination.codeY;
    restorePosition = restore;
    pageFailed = false;
    pendingFind = find;
    loadToken++;
    app.ready = false;
    app.sourceReady = false;
    app.sourceEpoch++;
    if (app.sourceTask != null) app.sourceTask.cancel(true);
    app.progress.setVisibility(View.VISIBLE);
    if (app.finding) app.detachFinder();
    view.stopLoading();
    view.loadUrl(book.url(new ChmBook.Target(destination.chmPath, destination.fragment)));
    if (app.sourceOpen) app.loadSource(false, false, false);
    updateBar();
    app.updateHeader();
    app.sourceLayout();
  }

  @Override
  public void savePosition(DocRef ref) {
    float scale = view.getScale();
    if (scale > 0) {
      ref.x = view.getScrollX() / scale;
      ref.y = view.getScrollY() / scale;
    }
    if (ref == app.current && navIndex < navigation.size()) navigation.set(navIndex, ref.copy());
  }

  @Override
  public TextSearch find(TextSearch.Result result) {
    return new FindController(view, result);
  }

  @Override
  public boolean canNavigate(int direction) {
    return navIndex + direction >= 0 && navIndex + direction < navigation.size();
  }

  @Override
  public void navigate(int direction) {
    if (!active() || !canNavigate(direction)) return;
    int target = navIndex + direction;
    DocRef destination = navigation.get(target).copy();
    load(destination, false, true, "");
    navIndex = target;
    app.updateHeader();
  }

  final class Client extends WebViewClient {
    @Override
    public WebResourceResponse shouldInterceptRequest(WebView web, WebResourceRequest request) {
      return intercept(request.getUrl());
    }

    @Override
    public boolean shouldOverrideUrlLoading(WebView web, WebResourceRequest request) {
      if (closed) return true;
      Uri uri = request.getUrl();
      try {
        ChmBook.Target target = book.target(uri.toString(), app.current.chmPath);
        if (target != null) {
          if (!request.isForMainFrame()) return false;
          open(target, "");
          return true;
        }
      } catch (IOException ignored) {
        app.toast(R.string.chm_missing);
        return true;
      }
      if (!request.isForMainFrame()) return !app.prefs.getBoolean("network", false);
      if (request.hasGesture()) app.pdfLink(uri.toString());
      return true;
    }

    @Override
    public void onPageFinished(WebView web, String url) {
      if (!active() || pageFailed) return;
      try {
        ChmBook.Target loaded = book.target(url, app.current.chmPath);
        if (loaded == null || !loaded.path().equals(app.current.chmPath)) return;
      } catch (IOException ignored) {
        return;
      }
      app.ready = true;
      app.current.title = book.title;
      String title = web.getTitle();
      if (title != null && !title.isEmpty() && !title.startsWith("https:"))
        book.labels.put(ChmBook.key(app.current.chmPath), title);
      if (first) {
        app.commit(visit);
        first = false;
      } else app.commit(false);
      if (restorePosition && (app.current.x != 0 || app.current.y != 0)) {
        final float x = app.current.x, y = app.current.y;
        final int token = loadToken;
        app.main.postDelayed(
            () -> {
              if (active() && token == loadToken)
                view.scrollTo(Math.round(x * view.getScale()), Math.round(y * view.getScale()));
            },
            160);
      }
      restorePosition = false;
      app.progress.setVisibility(View.GONE);
      updateBar();
      app.updateHeader();
      app.sourceLayout();
      if (!pendingFind.isEmpty()) {
        String query = pendingFind;
        pendingFind = "";
        app.startSearch(false);
        app.searchInput.setText(query);
        ((android.view.inputmethod.InputMethodManager)
                app.getSystemService(Context.INPUT_METHOD_SERVICE))
            .hideSoftInputFromWindow(app.searchInput.getWindowToken(), 0);
        view.requestFocus();
      } else if (app.finding && !app.searchCode) app.attachFinder();
    }

    @Override
    public void onReceivedError(WebView web, WebResourceRequest request, WebResourceError error) {
      if (active() && request.isForMainFrame()) {
        pageFailed = true;
        app.loadPageError(R.string.chm_missing);
      }
    }

    @Override
    public void onReceivedHttpError(
        WebView web, WebResourceRequest request, WebResourceResponse response) {
      if (active() && request.isForMainFrame()) {
        pageFailed = true;
        app.loadPageError(R.string.chm_missing);
      }
    }
  }

  WebResourceResponse intercept(Uri uri) {
    try {
      if (closed) return SiteServer.denied();
      if (!book.host.equals(uri.getHost()) || !"https".equals(uri.getScheme())) {
        if (Arrays.asList("data", "blob").contains(uri.getScheme())) return null;
        if (Arrays.asList("http", "https").contains(uri.getScheme())
            && app.prefs.getBoolean("network", false)) return null;
        return SiteServer.denied();
      }
      ChmBook.Target target = book.target(uri.toString(), "/");
      if (target == null || book.entry(target.path()) == null)
        return new WebResourceResponse(
            "text/plain",
            "UTF-8",
            404,
            "Not found",
            Collections.singletonMap("Cache-Control", "no-store"),
            new ByteArrayInputStream(new byte[0]));
      String mime = DocumentKind.mime(target.path()), encoding = null;
      InputStream data;
      if (ChmBook.readable(target.path()) && !DocumentKind.extension(target.path()).equals("txt")) {
        mime = "text/html";
        encoding = "UTF-8";
        data =
            new ByteArrayInputStream(
                book.renderedHtml(target.path()).getBytes(StandardCharsets.UTF_8));
      } else if (mime.startsWith("text/")
          || mime.contains("xml")
          || mime.contains("javascript")
          || mime.contains("json")) {
        encoding = "UTF-8";
        data =
            new ByteArrayInputStream(
                book.decode(book.read(target.path(), ChmBook.HTML_LIMIT))
                    .getBytes(StandardCharsets.UTF_8));
      } else data = book.stream(target.path());
      Map<String, String> headers = new HashMap<>();
      headers.put("Cache-Control", "no-store");
      headers.put("X-Content-Type-Options", "nosniff");
      String remote = app.prefs.getBoolean("network", false) ? " http: https:" : "";
      headers.put(
          "Content-Security-Policy",
          "default-src 'self' data: blob: 'unsafe-inline' 'unsafe-eval'"
              + remote
              + "; object-src 'none'; base-uri 'self'; form-action 'none'; worker-src 'none'");
      return new WebResourceResponse(mime, encoding, 200, "OK", headers, data);
    } catch (Exception | OutOfMemoryError failure) {
      return SiteServer.denied();
    }
  }

  List<ChmBook.Topic> chapterTopics() {
    List<ChmBook.Topic> topics = new ArrayList<>();
    for (String path : book.chapters)
      topics.add(new ChmBook.Topic(book.label(path), new ChmBook.Target(path, ""), 0));
    return topics;
  }

  PopupMenu tools(View anchor) {
    PopupMenu popup = new PopupMenu(app, anchor);
    android.view.Menu menu = popup.getMenu();
    menu.add(0, 1, 0, s(R.string.chm_contents));
    menu.add(0, 2, 1, s(R.string.chm_index));
    menu.add(0, 3, 2, s(R.string.chm_chapters));
    menu.add(0, 4, 3, s(R.string.chm_search_book));
    menu.add(0, 5, 4, s(R.string.search_page));
    boolean marked = false;
    for (var mark : app.store.chmBookmarks(app.current))
      if (mark.path().equals(app.current.chmPath) && mark.fragment().equals(app.current.fragment))
        marked = true;
    menu.add(0, 6, 5, s(R.string.chm_chapter_bookmark)).setCheckable(true).setChecked(marked);
    menu.add(0, 7, 6, s(R.string.chm_bookmarks));
    menu.add(0, 8, 7, s(R.string.chm_text_size));
    menu.add(0, 9, 8, s(R.string.chm_copy_text));
    menu.add(0, 10, 9, s(R.string.show_source));
    menu.add(0, 11, 10, s(R.string.chm_encoding));
    final boolean bookmarked = marked;
    popup.setOnMenuItemClickListener(
        item -> {
          switch (item.getItemId()) {
            case 1 -> topics(R.string.chm_contents, book.contents);
            case 2 -> {
              if (book.index.isEmpty()) app.toast(R.string.chm_no_index);
              else topics(R.string.chm_index, book.index);
            }
            case 3 -> topics(R.string.chm_chapters, chapterTopics());
            case 4 -> searchDialog();
            case 5 -> app.startSearch(false);
            case 6 -> {
              app.savePosition();
              app.store.chmBookmark(app.current, book.label(app.current.chmPath), !bookmarked);
            }
            case 7 -> bookmarks();
            case 8 -> textSize();
            case 9 -> copyText();
            case 10 -> app.toggleSource();
            case 11 -> encoding();
          }
          return true;
        });
    popup.show();
    return popup;
  }

  void topics(int title, List<ChmBook.Topic> topics) {
    LinearLayout content = app.column();
    content.setBackgroundColor(app.palette.surface());
    EditText filter = new EditText(app);
    filter.setTextColor(app.palette.foreground());
    filter.setHintTextColor(app.palette.muted());
    filter.setSingleLine();
    filter.setHint(R.string.chm_filter);
    content.addView(filter);
    ListView list = new ListView(app);
    content.addView(
        list,
        new LinearLayout.LayoutParams(
            -1, Math.min(dp(360), app.getResources().getDisplayMetrics().heightPixels / 2)));
    List<ChmBook.Topic> visible = new ArrayList<>(topics);
    BaseAdapter adapter =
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

          @Override
          public boolean isEnabled(int p) {
            return visible.get(p).target() != null;
          }

          public View getView(int p, View recycled, ViewGroup parent) {
            ChmBook.Topic topic = visible.get(p);
            StringBuilder label = new StringBuilder();
            for (int i = 0; i < Math.min(16, topic.depth()); i++) label.append("  ");
            label.append(topic.title());
            TextView text = app.text(label.toString(), 16, app.palette.foreground());
            text.setPadding(dp(16), dp(12), dp(12), dp(12));
            text.setMinHeight(dp(48));
            return text;
          }
        };
    list.setAdapter(adapter);
    AlertDialog dialog =
        new AlertDialog.Builder(app)
            .setTitle(title)
            .setView(content)
            .setNegativeButton(R.string.close, null)
            .create();
    list.setOnItemClickListener(
        (parent, row, position, id) -> {
          var target = visible.get(position).target();
          if (target != null) {
            dialog.dismiss();
            open(target, "");
          }
        });
    filter.addTextChangedListener(
        watcher(
            () -> {
              String query = filter.getText().toString().toLowerCase(Locale.ROOT);
              visible.clear();
              for (var topic : topics)
                if (topic.title().toLowerCase(Locale.ROOT).contains(query)) visible.add(topic);
              adapter.notifyDataSetChanged();
            }));
    toolDialog = dialog;
    dialog.show();
  }

  void bookmarks() {
    List<LibraryStore.ChmBookmark> marks = app.store.chmBookmarks(app.current);
    if (marks.isEmpty()) {
      app.toast(R.string.chm_no_bookmarks);
      return;
    }
    String[] names = new String[marks.size()];
    for (int i = 0; i < names.length; i++) names[i] = marks.get(i).title();
    toolDialog =
        new AlertDialog.Builder(app)
            .setTitle(R.string.chm_bookmarks)
            .setItems(
                names,
                (dialog, which) -> {
                  var mark = marks.get(which);
                  DocRef ref = app.current.copy();
                  ref.chmPath = mark.path();
                  ref.fragment = mark.fragment();
                  ref.x = mark.x();
                  ref.y = mark.y();
                  load(ref, true, true, "");
                })
            .setNegativeButton(R.string.close, null)
            .show();
  }

  void encoding() {
    String[] values = ChmTextCodec.OPTIONS;
    String[] labels = {
      s(R.string.chm_encoding_auto), "Windows-1251", "UTF-8", "Windows-1252", "KOI8-R", "IBM866"
    };
    int selected = Arrays.asList(values).indexOf(book.forcedEncoding);
    toolDialog =
        new AlertDialog.Builder(app)
            .setTitle(R.string.chm_encoding)
            .setSingleChoiceItems(
                labels,
                Math.max(0, selected),
                (dialog, which) -> {
                  app.savePosition();
                  app.prefs
                      .edit()
                      .putString("chm_encoding_" + book.fingerprint, values[which])
                      .apply();
                  dialog.dismiss();
                  app.open(app.current.copy(), false, false, true);
                })
            .setNegativeButton(R.string.close, null)
            .show();
  }

  void textSize() {
    int[] values = {75, 90, 100, 110, 125, 150, 175, 200};
    String[] labels = new String[values.length];
    int selected = 2;
    for (int i = 0; i < values.length; i++) {
      labels[i] = values[i] + "%";
      if (values[i] == view.getSettings().getTextZoom()) selected = i;
    }
    toolDialog =
        new AlertDialog.Builder(app)
            .setTitle(R.string.chm_text_size)
            .setSingleChoiceItems(
                labels,
                selected,
                (dialog, which) -> {
                  app.savePosition();
                  view.getSettings().setTextZoom(values[which]);
                  app.prefs.edit().putInt("chm_text_zoom", values[which]).apply();
                  dialog.dismiss();
                })
            .setNegativeButton(R.string.close, null)
            .show();
  }

  void copyText() {
    final String path = app.current.chmPath;
    indexWorker.execute(
        () -> {
          try {
            String text = book.plainText(path);
            app.main.post(
                () -> {
                  if (active()) {
                    ((android.content.ClipboardManager)
                            app.getSystemService(Context.CLIPBOARD_SERVICE))
                        .setPrimaryClip(ClipData.newPlainText(book.label(path), text));
                    app.toast(R.string.copied);
                  }
                });
          } catch (Exception failure) {
            app.main.post(
                () -> {
                  if (active()) app.toast(R.string.copy_failed);
                });
          }
        });
  }

  static TextWatcher watcher(Runnable action) {
    return new TextWatcher() {
      public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

      public void onTextChanged(CharSequence s, int start, int before, int count) {
        action.run();
      }

      public void afterTextChanged(Editable e) {}
    };
  }

  void searchDialog() {
    LinearLayout content = app.column();
    content.setBackgroundColor(app.palette.surface());
    bookQuery = new EditText(app);
    bookQuery.setTextColor(app.palette.foreground());
    bookQuery.setHintTextColor(app.palette.muted());
    bookQuery.setSingleLine();
    bookQuery.setHint(R.string.chm_search_book);
    content.addView(bookQuery);
    searchStatus = app.text("", 14, app.palette.muted());
    content.addView(searchStatus);
    searchProgress = new ProgressBar(app, null, android.R.attr.progressBarStyleHorizontal);
    content.addView(searchProgress);
    searchResults = new ListView(app);
    content.addView(
        searchResults,
        new LinearLayout.LayoutParams(
            -1, Math.min(dp(330), app.getResources().getDisplayMetrics().heightPixels / 2)));
    results = new ArrayList<>();
    searchResults.setAdapter(
        new BaseAdapter() {
          public int getCount() {
            return results.size();
          }

          public Object getItem(int p) {
            return results.get(p);
          }

          public long getItemId(int p) {
            return p;
          }

          public View getView(int p, View recycled, ViewGroup parent) {
            var item = results.get(p);
            LinearLayout row = app.column();
            row.setPadding(dp(16), dp(10), dp(12), dp(10));
            row.addView(app.text(item.title(), 16, app.palette.foreground()));
            row.addView(app.text(item.snippet(), 13, app.palette.muted()));
            return row;
          }
        });
    AlertDialog dialog =
        new AlertDialog.Builder(app)
            .setTitle(R.string.chm_search_book)
            .setView(content)
            .setNegativeButton(R.string.close, null)
            .setNeutralButton(R.string.chm_stop_index, null)
            .setPositiveButton(R.string.chm_rebuild_index, null)
            .create();
    dialog.setOnDismissListener(
        d -> {
          searchVisible = false;
          cancelIndex();
          cancelQuery();
        });
    toolDialog = dialog;
    searchVisible = true;
    dialog.show();
    dialog
        .getButton(DialogInterface.BUTTON_NEUTRAL)
        .setOnClickListener(
            v -> {
              cancelIndex();
              updateStatus();
              runQuery();
            });
    dialog
        .getButton(DialogInterface.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              cancelIndex();
              cancelQuery();
              indexWorker.execute(
                  () -> {
                    index.clearBook();
                    app.main.post(
                        () -> {
                          if (active() && searchVisible) startIndex();
                        });
                  });
            });
    searchResults.setOnItemClickListener(
        (parent, row, position, id) -> {
          var result = results.get(position);
          String query = bookQuery.getText().toString().trim().replaceAll("\\s+", " ");
          dialog.dismiss();
          open(new ChmBook.Target(result.path(), ""), query);
        });
    bookQuery.addTextChangedListener(
        watcher(
            () -> {
              app.main.removeCallbacks(searchRun);
              app.main.postDelayed(searchRun, 250);
            }));
    startIndex();
  }

  void updateStatus() {
    if (!active() || !searchVisible) return;
    String status =
        app.getString(R.string.chm_index_progress, indexState.indexed(), indexState.total());
    if (indexState.limited()) status += " · " + s(R.string.chm_index_limit);
    else if (indexState.failed() > 0)
      status += " · " + app.getString(R.string.chm_index_failed, indexState.failed());
    else if (!indexing && !indexState.complete()) status += " · " + s(R.string.chm_index_stopped);
    if (!indexing && bookQuery.length() > 0)
      status += "\n" + app.getString(R.string.chm_results, results.size());
    searchStatus.setText(status);
    searchProgress.setVisibility(indexing ? View.VISIBLE : View.GONE);
    searchProgress.setMax(Math.max(1, indexState.total()));
    searchProgress.setProgress(indexState.indexed());
    if (toolDialog instanceof AlertDialog dialog)
      dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setEnabled(indexing);
  }

  void startIndex() {
    if (!active() || !searchVisible) return;
    int token = ++indexEpoch;
    indexing = true;
    updateStatus();
    indexTask =
        indexWorker.submit(
            () -> {
              try {
                ChmSearchIndex.State state = index.state();
                if (!state.complete())
                  state =
                      index.build(
                          book,
                          () -> closed || Thread.currentThread().isInterrupted(),
                          value ->
                              app.main.post(
                                  () -> {
                                    if (active() && token == indexEpoch) {
                                      indexState = value;
                                      updateStatus();
                                    }
                                  }));
                final ChmSearchIndex.State complete = state;
                app.main.post(
                    () -> {
                      if (active() && token == indexEpoch) {
                        indexState = complete;
                        indexing = false;
                        updateStatus();
                        runQuery();
                      }
                    });
              } catch (RuntimeException | OutOfMemoryError failure) {
                app.main.post(
                    () -> {
                      if (active() && token == indexEpoch) {
                        indexing = false;
                        updateStatus();
                        app.toast(R.string.chm_search_error);
                      }
                    });
              }
            });
  }

  void cancelIndex() {
    indexEpoch++;
    if (indexTask != null) indexTask.cancel(true);
    indexing = false;
  }

  void cancelQuery() {
    queryEpoch++;
    app.main.removeCallbacks(searchRun);
    if (querySignal != null) querySignal.cancel();
    if (queryTask != null) queryTask.cancel(true);
  }

  void runQuery() {
    if (!active() || !searchVisible) return;
    cancelQuery();
    int token = queryEpoch;
    String query = bookQuery.getText().toString();
    querySignal = new CancellationSignal();
    CancellationSignal cancellation = querySignal;
    queryTask =
        queryWorker.submit(
            () -> {
              try {
                List<ChmSearchIndex.Result> found = index.search(query, cancellation);
                app.main.post(
                    () -> {
                      if (active() && searchVisible && token == queryEpoch) {
                        results = found;
                        ((BaseAdapter) searchResults.getAdapter()).notifyDataSetChanged();
                        updateStatus();
                      }
                    });
              } catch (RuntimeException failure) {
                if (!cancellation.isCanceled())
                  app.main.post(
                      () -> {
                        if (active() && searchVisible && token == queryEpoch)
                          app.toast(R.string.chm_search_error);
                      });
              }
            });
  }

  @Override
  public boolean dismissTransientUI() {
    if (toolDialog != null && toolDialog.isShowing()) {
      toolDialog.dismiss();
      return true;
    }
    return false;
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    cancelIndex();
    cancelQuery();
    if (toolDialog != null) toolDialog.dismiss();
    view.stopLoading();
    view.destroy();
    queryWorker.shutdownNow();
    indexWorker.execute(
        () -> {
          try {
            index.close();
            book.close();
          } finally {
            if (cache != null) cache.delete();
          }
        });
    indexWorker.shutdown();
  }
}
