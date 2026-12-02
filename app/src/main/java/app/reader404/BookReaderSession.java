package app.reader404;

import app.reader404.formats.BookContent;
import app.reader404.formats.ChmBook;
import app.reader404.formats.ChmSearchIndex;
import app.reader404.formats.ChmTextCodec;
import app.reader404.formats.EbookBook;
import app.reader404.formats.OfficeDocument;
import app.reader404.formats.SiteServer;
import app.reader404.library.ReadingBookmark;
import app.reader404.reader.BookStyle;
import app.reader404.reader.DocumentKind;
import app.reader404.reader.ReaderPosition;
import app.reader404.reader.ReadingStyle;
import app.reader404.reader.ReadingSwipe;
import app.reader404.reader.TextSearch;
import app.reader404.storage.DocRef;
import app.reader404.ui.TextZoomController;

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
public class BookReaderSession implements ReaderSession {
  public final MainActivity app;
  public final BookContent book;
  public final File cache;
  public final LinearLayout root;
  public final WebView view;
  public final Button chapter;
  public final View previous, next, source;
  public final ChmSearchIndex index;
  public final ExecutorService indexWorker = Executors.newSingleThreadExecutor();
  public final ExecutorService queryWorker = Executors.newSingleThreadExecutor();
  public final List<DocRef> navigation = new ArrayList<>();
  public final boolean visit;
  public volatile boolean closed;
  public int navIndex, loadToken, indexEpoch, queryEpoch;
  public boolean first = true, restorePosition, indexing, pageFailed;
  public String pendingFind = "";
  public Dialog toolDialog;
  public Future<?> indexTask, queryTask;
  public CancellationSignal querySignal;
  public ChmSearchIndex.State indexState;
  public EditText bookQuery;
  public TextView searchStatus;
  public ProgressBar searchProgress;
  public ListView searchResults;
  public List<ChmSearchIndex.Result> results = new ArrayList<>();
  public boolean searchVisible;
  public float gestureX, gestureY;
  public long gestureTime;
  public boolean gestureMultiple, gesturePaging;
  public final Runnable captureRun = this::capturePosition;
  public final Runnable searchRun = this::runQuery;

  public final TextZoomController textZoom;
  public final ReadingSwipe swipes;
  public LinearLayout toolbar;

  public BookReaderSession(MainActivity app, BookContent book, File cache, boolean visit) {
    this.app = app;
    this.book = book;
    this.cache = cache;
    this.visit = visit;
    index = new ChmSearchIndex(app, book.searchIdentity());
    indexState = new ChmSearchIndex.State(0, book.searchChapters().size(), 0, false, false);
    root = new LinearLayout(app);
    root.setOrientation(LinearLayout.VERTICAL);
    view = new WebView(app);
    app.configure(view, false);
    view.setBackgroundColor(app.palette.background());
    // Source scripts remain governed by CSP; trusted positioning/layout scripts need JavaScript.
    view.getSettings().setJavaScriptEnabled(true);
    configureReadingStyle();
    textZoom =
        new TextZoomController(
            view,
            !book.format.equals("chm"),
            () -> {
              if (book.format.equals("chm")) ChmLayout.apply(view, ChmLayout.mode(app, book));
            });
    textZoom.codeAware = book.format.equals("md");
    view.setWebViewClient(new Client());
    root.addView(view, new LinearLayout.LayoutParams(-1, 0, 1));
    LinearLayout bar = new LinearLayout(app);
    toolbar = bar;
    bar.setGravity(Gravity.CENTER_VERTICAL);
    bar.setBackgroundColor(app.palette.surface());
    previous = icon("back", R.string.chm_previous, () -> turn(-1));
    bar.addView(previous);
    chapter = button("", () -> app.bookmarks.show(app.bookmarks.mode()));
    chapter.setSingleLine();
    chapter.setEllipsize(TextUtils.TruncateAt.END);
    bar.addView(chapter, new LinearLayout.LayoutParams(0, dp(48), 1));
    next = icon("forward", R.string.chm_next, () -> turn(1));
    bar.addView(next);
    source =
        icon(
            "code",
            isFormattedDocument() ? R.string.word_markup : R.string.show_source,
            app::toggleSource);
    bar.addView(source);
    View tools =
        icon(
            "more", book.format.equals("chm") ? R.string.chm_tools : R.string.book_tools, () -> {});
    tools.setOnClickListener(v -> tools(v));
    bar.addView(tools);
    root.addView(bar, new LinearLayout.LayoutParams(-1, dp(52)));
    view.setOnScrollChangeListener(
        (v, x, y, oldX, oldY) -> {
          app.main.removeCallbacks(app.persist);
          app.main.postDelayed(app.persist, 700);
          app.main.removeCallbacks(captureRun);
          app.main.postDelayed(captureRun, 160);
          updateBar();
        });
    swipes = new ReadingSwipe(view, this::turn);
    view.setOnTouchListener(
        (v, event) -> {
          if (textZoom.touch(event) || swipes.touch(event)) return true;
          int action = event.getActionMasked();
          if (action == MotionEvent.ACTION_DOWN) {
            gestureX = event.getX();
            gestureY = event.getY();
            gestureTime = event.getEventTime();
            gestureMultiple = false;
            gesturePaging = false;
          }
          if (event.getPointerCount() > 1 || action == MotionEvent.ACTION_POINTER_DOWN)
            gestureMultiple = true;
          float dx = event.getX() - gestureX, dy = event.getY() - gestureY;
          boolean paged =
              app.prefs.getBoolean("book_paged", false)
                  && !gestureMultiple
                  && view.getScale() <= app.getResources().getDisplayMetrics().density * 1.1f;
          if (action == MotionEvent.ACTION_MOVE
              && paged
              && event.getEventTime() - gestureTime < 350
              && Math.abs(dy) > dp(24)
              && Math.abs(dy) > Math.abs(dx) * 1.4f) {
            if (!gesturePaging) {
              MotionEvent cancel = MotionEvent.obtain(event);
              cancel.setAction(MotionEvent.ACTION_CANCEL);
              view.onTouchEvent(cancel);
              cancel.recycle();
            }
            gesturePaging = true;
          }
          if (action == MotionEvent.ACTION_UP) {
            if (gesturePaging) {
              float delta = Math.abs(dx) > Math.abs(dy) ? dx : dy;
              if (Math.abs(delta) > dp(50)) turn(delta < 0 ? 1 : -1);
              gesturePaging = false;
              return true;
            }
            if (!gestureMultiple
                && !app.display.active()
                && app.prefs.getBoolean("autohide", false)
                && !app.sourceOpen
                && !app.finding) {
              if (dy < -dp(70)) app.hidePanels(true);
              else if (dy > dp(70)) app.hidePanels(false);
            }
          }
          return gesturePaging;
        });
    navigation.add(app.current.copy());
    updateBar();
  }

  public boolean active() {
    return !closed && app.readerSession == this;
  }

  public int dp(float value) {
    return Math.round(value * app.getResources().getDisplayMetrics().density);
  }

  public String s(int id) {
    return app.getString(id);
  }

  public Button button(String title, Runnable click) {
    Button button = new Button(app);
    button.setText(title);
    button.setAllCaps(false);
    button.setTextColor(app.palette.accent());
    button.setMinHeight(dp(48));
    button.setOnClickListener(v -> click.run());
    return button;
  }

  public View icon(String name, int label, Runnable click) {
    Glyph view = new Glyph(app, name, app.palette.foreground());
    view.setContentDescription(s(label));
    view.setTooltipText(s(label));
    view.setFocusable(true);
    view.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
    view.setOnClickListener(v -> click.run());
    return view;
  }

  public void start() {
    load(app.current.copy(), false, true, "");
  }

  public void updateBar() {
    int at = book.chapters.indexOf(app.current.chmPath);
    boolean paged = app.prefs.getBoolean("book_paged", false);
    boolean bookmarkMode = app.bookmarks.mode();
    previous.setContentDescription(
        s(
            bookmarkMode
                ? R.string.bookmark_previous
                : paged ? R.string.pdf_previous_page : R.string.chm_previous));
    next.setContentDescription(
        s(
            bookmarkMode
                ? R.string.bookmark_next
                : paged ? R.string.pdf_next_page : R.string.chm_next));
    previous.setTooltipText(previous.getContentDescription());
    next.setTooltipText(next.getContentDescription());
    chapter.setText(
        app.bookmarks.label(
            (at >= 0 ? (at + 1) + " / " + book.chapters.size() + "  ·  " : "")
                + book.label(app.current.chmPath)
                + (book.format.equals("chm") ? "" : "  ·  " + progress() + "%")));
    app.bookmarks.decorate(chapter);
    previous.setEnabled(
        bookmarkMode
            ? app.bookmarks.canStep(-1)
            : at > 0 || app.prefs.getBoolean("book_paged", false) && view.canScrollVertically(-1));
    next.setEnabled(
        bookmarkMode
            ? app.bookmarks.canStep(1)
            : at >= 0 && at < book.chapters.size() - 1
                || app.prefs.getBoolean("book_paged", false) && view.canScrollVertically(1));
    app.display.hint(positionLabel());
    previous.setAlpha(previous.isEnabled() ? 1 : .3f);
    next.setAlpha(next.isEnabled() ? 1 : .3f);
  }

  @Override
  public void fullscreen(boolean on) {
    toolbar.setVisibility(on ? View.GONE : View.VISIBLE);
  }

  @Override
  public String positionLabel() {
    if (app.bookmarks.mode()) return chapter.getText().toString();
    String label = book.label(app.current.chmPath);
    if (app.prefs.getBoolean("book_paged", false))
      return app.getString(
              R.string.reading_screen,
              1 + Math.max(0, view.getScrollY()) / Math.max(1, view.getHeight() - dp(24)))
          + " · "
          + label;
    int at = book.chapters.indexOf(app.current.chmPath);
    return (at >= 0 ? (at + 1) + " / " + book.chapters.size() + " · " : "") + label;
  }

  public int progress() {
    int at = Math.max(0, book.chapters.indexOf(app.current.chmPath));
    float max = Math.max(0, view.getContentHeight() * view.getScale() - view.getHeight());
    float ratio = max > 0 ? ReaderPosition.clamp(view.getScrollY() / max) : 0;
    return Math.round(100 * (at + ratio) / Math.max(1, book.chapters.size()));
  }

  public void turn(int direction) {
    if (app.bookmarks.step(direction)) return;
    if (app.prefs.getBoolean("book_paged", false) && view.canScrollVertically(direction)) {
      view.scrollBy(0, direction * Math.max(1, view.getHeight() - dp(24)));
    } else if (app.prefs.getBoolean("book_paged", false)
        && direction < 0
        && book.chapters.indexOf(app.current.chmPath) > 0) {
      String path = book.chapters.get(book.chapters.indexOf(app.current.chmPath) - 1);
      DocRef saved = app.store.chapter(app.current, path);
      if (saved != null) {
        withPosition(() -> load(saved, true, true, ""));
        return;
      }
      DocRef previous = app.current.copy();
      previous.chmPath = path;
      previous.fragment = "";
      previous.bookAnchor = "";
      previous.bookProgress = 1;
      previous.bookOffset = previous.x = previous.y = previous.codeY = 0;
      load(previous, true, true, "");
    } else step(direction);
  }

  public void capturePosition() {
    if (!active() || !app.ready) return;
    final int token = loadToken;
    final String path = app.current.chmPath;
    view.evaluateJavascript(
        ReaderPosition.CAPTURE,
        result -> {
          if (active()
              && token == loadToken
              && path.equals(app.current.chmPath)
              && ReaderPosition.apply(result, app.current)) {
            navigation.set(navIndex, app.current.copy());
            app.store.save(app.current);
          }
        });
  }

  public void withPosition(Runnable change) {
    app.savePosition();
    java.util.concurrent.atomic.AtomicBoolean done =
        new java.util.concurrent.atomic.AtomicBoolean();
    final int token = loadToken;
    view.evaluateJavascript(
        ReaderPosition.CAPTURE,
        result -> {
          if (active() && token == loadToken && done.compareAndSet(false, true)) {
            ReaderPosition.apply(result, app.current);
            change.run();
          }
        });
    app.main.postDelayed(
        () -> {
          if (active() && token == loadToken && done.compareAndSet(false, true)) change.run();
        },
        250);
  }

  public void configureReadingStyle() {
    var pagePalette = ReadingTheme.palette(app);
    String group = ReadingTheme.group(book);
    boolean override = ReadingTheme.override(app.prefs, group);
    book.readerCss =
        book.format.equals("chm")
            ? ChmLayout.readerCss(app, book)
            : override ? BookStyle.css(app.prefs, app.palette, true) : "";
    book.readerStyle =
        override && !group.isEmpty()
            ? new ReadingStyle(
                app.prefs,
                pagePalette,
                !book.format.equals("chm"),
                !book.format.equals("chm") || ChmLayout.mode(app, book).equals("adapt"))
            : null;
    if (book.format.equals("md")) {
      book.readerCss += MarkdownAssets.css(pagePalette);
      book.readerLanguage = app.getResources().getConfiguration().getLocales().get(0).getLanguage();
    }
    view.setBackgroundColor(override ? pagePalette.background() : android.graphics.Color.WHITE);
  }

  public void reloadReading() {
    configureReadingStyle();
    load(app.current.copy(), false, true, "");
  }

  public void step(int direction) {
    int at = book.chapters.indexOf(app.current.chmPath) + direction;
    if (at >= 0 && at < book.chapters.size())
      withPosition(() -> open(new ChmBook.Target(book.chapters.get(at), ""), ""));
  }

  public void open(ChmBook.Target target, String find) {
    if (book instanceof EbookBook ebook)
      try {
        DocRef linked = ebook.linkedDocument(target);
        if (linked != null) {
          linked.fragment = target.fragment();
          app.open(linked, true, true, false);
          return;
        }
      } catch (IOException failure) {
        app.toast(R.string.chm_missing);
        return;
      }
    if (book.isNote(target)) {
      indexWorker.execute(
          () -> {
            try {
              String text = book.note(target);
              app.main.post(
                  () -> {
                    if (active() && text != null) {
                      TextView note = app.text(text, 17, app.palette.foreground());
                      note.setTextIsSelectable(true);
                      note.setPadding(dp(20), dp(16), dp(20), dp(24));
                      ScrollView scroll = new ScrollView(app);
                      scroll.addView(note);
                      toolDialog =
                          new AlertDialog.Builder(app)
                              .setTitle(R.string.book_note)
                              .setView(scroll)
                              .setPositiveButton(R.string.close, null)
                              .show();
                    }
                  });
            } catch (IOException ignored) {
            }
          });
      return;
    }

    if (!active() || book.entry(target.path()) == null) {
      if (active()) app.toast(R.string.chm_missing);
      return;
    }
    DocRef ref = app.current.copy();
    ref.chmPath = target.path();
    ref.fragment = target.fragment();
    ref.x = ref.y = ref.codeY = 0;
    ref.bookAnchor = "";
    ref.bookOffset = ref.bookProgress = 0;
    boolean resume = false;
    if (target.fragment().isEmpty() && find.isEmpty()) {
      DocRef saved = app.store.chapter(app.current, target.path());
      if (saved != null) {
        ref.fragment = saved.fragment;
        ref.x = saved.x;
        ref.y = saved.y;
        ref.codeY = saved.codeY;
        ref.bookAnchor = saved.bookAnchor;
        ref.bookOffset = saved.bookOffset;
        ref.bookProgress = saved.bookProgress;
        resume = true;
      }
    }
    load(ref, true, resume, find);
  }

  public void load(DocRef destination, boolean append, boolean restore, String find) {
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
    app.current.bookAnchor = destination.bookAnchor;
    app.current.bookOffset = destination.bookOffset;
    app.current.bookProgress = destination.bookProgress;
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
    float max = Math.max(0, view.getContentHeight() * scale - view.getHeight());
    if (max > 0) ref.bookProgress = ReaderPosition.clamp(view.getScrollY() / max);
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

  public final class Client extends WebViewClient {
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
      textZoom.ready();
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
      if (restorePosition && (!app.current.bookAnchor.isEmpty() || app.current.bookProgress > 0)) {
        final int token = loadToken;
        final DocRef position = app.current.copy();
        app.main.postDelayed(
            () -> {
              if (active() && token == loadToken) {
                if (position.bookAnchor.isEmpty()) {
                  float max =
                      Math.max(0, view.getContentHeight() * view.getScale() - view.getHeight());
                  view.scrollTo(0, Math.round(max * position.bookProgress));
                }
                view.evaluateJavascript(ReaderPosition.restore(position), null);
              }
            },
            200);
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

  public WebResourceResponse intercept(Uri uri) {
    try {
      if (closed) return SiteServer.denied();
      if (book.format.equals("md") && MarkdownAssets.owns(uri))
        return MarkdownAssets.intercept(app, uri);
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
      String mime = book.mime(target.path()), encoding = null;
      InputStream data;
      if (book.isPage(target.path()) && !DocumentKind.extension(target.path()).equals("txt")) {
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
              + (book.format.equals("md")
                  ? ";script-src 'nonce-"
                      + book.readerNonce
                      + "';style-src 'self' 'unsafe-inline' "
                      + MarkdownAssets.ORIGIN
                      + remote
                      + ";font-src 'self' "
                      + MarkdownAssets.ORIGIN
                      + ";connect-src 'none'"
                  : !book.format.equals("chm") || !app.prefs.getBoolean("javascript", true)
                      ? "; script-src 'none'"
                      : "")
              + "; object-src 'none'; base-uri 'self'; form-action 'none'; worker-src 'none'");
      return new WebResourceResponse(mime, encoding, 200, "OK", headers, data);
    } catch (Exception | OutOfMemoryError failure) {
      return SiteServer.denied();
    }
  }

  public List<ChmBook.Topic> chapterTopics() {
    List<ChmBook.Topic> topics = new ArrayList<>();
    for (String path : book.chapters)
      topics.add(new ChmBook.Topic(book.label(path), new ChmBook.Target(path, ""), 0));
    return topics;
  }

  public boolean isFormattedDocument() {
    return isWord() || OfficeDocument.format(book.format);
  }

  public boolean isWord() {
    return book.format.equals("doc") || book.format.equals("docx");
  }

  public PopupMenu tools(View anchor) {
    PopupMenu popup = new PopupMenu(app, anchor);
    android.view.Menu menu = popup.getMenu();
    menu.add(0, 1, 0, s(R.string.chm_contents));
    if (book.format.equals("chm")) menu.add(0, 2, 1, s(R.string.chm_index));
    menu.add(0, 3, 2, s(R.string.chm_chapters));
    menu.add(0, 4, 3, s(R.string.chm_search_book));
    menu.add(0, 5, 4, s(R.string.search_page));
    menu.add(0, 6, 5, s(R.string.add_reading_bookmark));
    menu.add(0, 7, 6, s(R.string.chm_bookmarks));
    menu.add(0, 8, 7, s(R.string.chm_text_size));
    menu.add(0, 9, 8, s(R.string.chm_copy_text));
    menu.add(0, 10, 9, s(isFormattedDocument() ? R.string.word_markup : R.string.show_source));
    if (!book.format.equals("epub") && !isFormattedDocument())
      menu.add(0, 11, 10, s(R.string.chm_encoding));
    menu.add(0, 12, 11, s(R.string.book_reading_settings));
    menu.add(R.string.zoom_text_settings)
        .setOnMenuItemClickListener(
            item -> {
              ZoomSettings.text(app);
              return true;
            });
    if (book.format.equals("chm"))
      menu.add(R.string.chm_layout)
          .setOnMenuItemClickListener(
              item -> {
                ChmLayout.choose(this);
                return true;
              });
    menu.add(0, 13, 20, s(R.string.reading_theme));
    String styleGroup = ReadingTheme.group(book);
    if (!styleGroup.isEmpty())
      menu.add(0, 14, 21, s(R.string.reading_override))
          .setCheckable(true)
          .setChecked(ReadingTheme.override(app.prefs, styleGroup));
    popup.setOnMenuItemClickListener(
        item -> {
          switch (item.getItemId()) {
            case 1 -> app.bookmarks.show(false);
            case 2 -> {
              if (book.index.isEmpty()) app.toast(R.string.chm_no_index);
              else topics(R.string.chm_index, book.index);
            }
            case 3 -> app.bookmarks.show(false);
            case 4 -> searchDialog();
            case 5 -> app.startSearch(false);
            case 6 -> app.bookmarks.add(null);
            case 7 -> bookmarks();
            case 8 -> textSize();
            case 9 -> copyText();
            case 10 -> app.toggleSource();
            case 11 -> encoding();
            case 12 -> readingSettings();
            case 13 -> ReadingTheme.choose(app);
            case 14 -> {
              app.prefs
                  .edit()
                  .putBoolean(
                      ReadingTheme.key(styleGroup), !ReadingTheme.override(app.prefs, styleGroup))
                  .apply();
              withPosition(this::reloadReading);
            }
          }
          return true;
        });
    app.display.menu(menu);
    popup.show();
    return popup;
  }

  public void topics(int title, List<ChmBook.Topic> topics) {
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

  public void bookmarks() {
    app.bookmarks.show(true);
  }

  @Override
  public java.util.List<BookmarkController.Section> sections() {
    java.util.List<BookmarkController.Section> result = new ArrayList<>();
    for (var topic : book.contents)
      if (topic.target() != null)
        result.add(
            new BookmarkController.Section(
                topic.title(),
                "",
                topic.depth(),
                () -> withPosition(() -> open(topic.target(), ""))));
    return result;
  }

  @Override
  public void bookmarksChanged() {
    updateBar();
  }

  @Override
  public boolean openBookmark(ReadingBookmark mark) {
    if (!active() || book.entry(mark.ref().chmPath) == null) return false;
    load(mark.ref(), true, true, "");
    return true;
  }

  public void encoding() {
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
                      .putString(
                          (book.format.equals("chm") ? "chm_encoding_" : "book_encoding_")
                              + book.fingerprint,
                          values[which])
                      .apply();
                  dialog.dismiss();
                  app.open(app.current.copy(), false, false, true);
                })
            .setNegativeButton(R.string.close, null)
            .show();
  }

  public void textSize() {
    int[] values =
        java.util.stream.IntStream.of(75, 90, 100, 110, 125, 150, 175, 200, 250, 300, 400)
            .filter(n -> n >= ZoomSettings.min(app.prefs) && n <= ZoomSettings.max(app.prefs))
            .toArray();
    String[] labels = new String[values.length];
    int selected = -1;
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
                  dialog.dismiss();
                  textZoom.animateTo(values[which]);
                })
            .setNegativeButton(R.string.close, null)
            .show();
  }

  public void readingSettings() {
    String[] labels = {
      s(R.string.chm_text_size),
      s(R.string.book_font),
      s(R.string.book_line_height),
      s(R.string.book_margins),
      s(R.string.book_alignment),
      s(R.string.book_indent),
      s(R.string.book_read_mode),
      s(R.string.reading_theme)
    };
    toolDialog =
        new AlertDialog.Builder(app)
            .setTitle(R.string.book_reading_settings)
            .setItems(
                labels,
                (d, which) -> {
                  switch (which) {
                    case 0 -> textSize();
                    case 1 ->
                        choose(
                            R.string.book_font,
                            new String[] {
                              s(R.string.book_author_font),
                              s(R.string.book_sans),
                              s(R.string.book_serif),
                              s(R.string.book_mono)
                            },
                            app.prefs.getInt("book_font", book.format.equals("chm") ? 0 : 2),
                            value -> app.prefs.edit().putInt("book_font", value).apply());
                    case 2 -> {
                      int[] sizes = {120, 140, 150, 165, 180, 200, 220};
                      String[] names = new String[sizes.length];
                      int selected = 0;
                      for (int i = 0; i < sizes.length; i++) {
                        names[i] = String.valueOf(sizes[i] / 100f);
                        if (sizes[i]
                            == app.prefs.getInt(
                                "book_line_height", book.format.equals("chm") ? 150 : 165))
                          selected = i;
                      }
                      choose(
                          R.string.book_line_height,
                          names,
                          selected,
                          value ->
                              app.prefs.edit().putInt("book_line_height", sizes[value]).apply());
                    }
                    case 3 -> {
                      int[] sizes = {0, 8, 16, 24, 32, 48};
                      String[] names = {"0", "8", "16", "24", "32", "48"};
                      int selected = 0;
                      for (int i = 0; i < sizes.length; i++)
                        if (sizes[i]
                            == app.prefs.getInt("book_margin", book.format.equals("chm") ? 8 : 16))
                          selected = i;
                      choose(
                          R.string.book_margins,
                          names,
                          selected,
                          value -> app.prefs.edit().putInt("book_margin", sizes[value]).apply());
                    }
                    case 4 ->
                        choose(
                            R.string.book_alignment,
                            new String[] {
                              s(R.string.book_align_start), s(R.string.book_align_justify)
                            },
                            app.prefs.getBoolean("book_justify", false) ? 1 : 0,
                            value ->
                                app.prefs.edit().putBoolean("book_justify", value == 1).apply());
                    case 5 ->
                        choose(
                            R.string.book_indent,
                            new String[] {s(R.string.book_indent_off), s(R.string.book_indent_on)},
                            app.prefs.getBoolean("book_indent", false) ? 1 : 0,
                            value ->
                                app.prefs.edit().putBoolean("book_indent", value == 1).apply());
                    case 7 -> ReadingTheme.choose(app);
                    case 6 ->
                        choose(
                            R.string.book_read_mode,
                            new String[] {s(R.string.book_continuous), s(R.string.book_paged)},
                            app.prefs.getBoolean("book_paged", false) ? 1 : 0,
                            value -> app.prefs.edit().putBoolean("book_paged", value == 1).apply());
                  }
                })
            .setNegativeButton(R.string.close, null)
            .show();
  }

  public void choose(int title, String[] labels, int selected, java.util.function.IntConsumer action) {
    toolDialog =
        new AlertDialog.Builder(app)
            .setTitle(title)
            .setSingleChoiceItems(
                labels,
                Math.max(0, Math.min(labels.length - 1, selected)),
                (dialog, which) -> {
                  dialog.dismiss();
                  withPosition(
                      () -> {
                        action.accept(which);
                        reloadReading();
                      });
                })
            .setNegativeButton(R.string.close, null)
            .show();
  }

  public void copyText() {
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

  public static TextWatcher watcher(Runnable action) {
    return new TextWatcher() {
      public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

      public void onTextChanged(CharSequence s, int start, int before, int count) {
        action.run();
      }

      public void afterTextChanged(Editable e) {}
    };
  }

  public void searchDialog() {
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

  public void updateStatus() {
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

  public void startIndex() {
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

  public void cancelIndex() {
    indexEpoch++;
    if (indexTask != null) indexTask.cancel(true);
    indexing = false;
  }

  public void cancelQuery() {
    queryEpoch++;
    app.main.removeCallbacks(searchRun);
    if (querySignal != null) querySignal.cancel();
    if (queryTask != null) queryTask.cancel(true);
  }

  public void runQuery() {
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
    textZoom.close();
    cancelIndex();
    cancelQuery();
    app.main.removeCallbacks(captureRun);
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
