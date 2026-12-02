package app.reader404;

import app.reader404.formats.ChmBook;
import app.reader404.formats.CodeRenderer;
import app.reader404.formats.EbookBook;
import app.reader404.formats.OcrCache;
import app.reader404.formats.OcrPdfEngine;
import app.reader404.formats.OcrProfile;
import app.reader404.formats.SiteServer;
import app.reader404.formats.TextCodec;
import app.reader404.library.LibraryStore;
import app.reader404.media.ImageSettings;
import app.reader404.reader.AppPalette;
import app.reader404.reader.DocumentLoader;
import app.reader404.reader.DocumentRoute;
import app.reader404.reader.ReadingStyle;
import app.reader404.reader.TextSearch;
import app.reader404.storage.DirectoryIndex;
import app.reader404.storage.DocRef;
import app.reader404.storage.SafePaths;
import app.reader404.storage.StorageAccess;
import app.reader404.ui.CodeLayout;
import app.reader404.ui.SourceViewClient;
import app.reader404.ui.WrapTransition;

import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.*;
import android.net.Uri;
import android.net.http.SslError;
import android.os.*;
import android.text.*;
import android.text.TextUtils;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.webkit.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import org.json.*;

public final class MainActivity extends Activity {
  public static final int FILE_PICK = 10, TREE_PICK = 11;
  public final Handler main = new Handler(Looper.getMainLooper());
  public final ExecutorService io = Executors.newFixedThreadPool(3);
  public SharedPreferences prefs;
  public LibraryStore store;
  public StorageAccess storage;
  public DocumentLoader loader;
  public DocumentLoader.PdfFactory pdfFactory =
      (file, password) -> OcrPdfEngine.open(this, file, password);
  public ReaderSession readerSession;
  public SiteServer server;
  public LinearLayout root, header, bottom, home, reading, sourcePanel, sourceBar, hint, searchBox;
  public FrameLayout body, homeFrame, pageHost, sourceHost;
  public TextView title, searchCount, searchTarget;
  public EditText searchInput;
  public ProgressBar progress;
  public View sourceButton, showControls, copyButton, expandButton;
  public WebView page, code;
  public DocRef current;
  public boolean dark,
      ready,
      standalone,
      archive,
      sourceOpen,
      expanded,
      panelsHidden,
      searchCode,
      sourceReady,
      hintDismissed,
      settingsReload;
  public int bg, fg, muted, surface, accent, line;
  public AppPalette palette;
  public final ReaderDisplay display = new ReaderDisplay(this);
  public final BookmarkController bookmarks = new BookmarkController(this);
  public final BookmarkLibrary bookmarkLibrary = new BookmarkLibrary(this);
  public final ListFilter listFilter = new ListFilter(this);
  public final HistoryList historyList = new HistoryList(this);
  public String screen = "home",
      previousScreen = "home",
      returnScreen = "",
      sourceText = "",
      query = "",
      folderTree = "",
      folderPath = "",
      pendingRemote = "";
  public String sourceHtml = "";
  public final DocumentRoute navigation = new DocumentRoute();
  public int loadEpoch, sourceEpoch, folderEpoch;
  public Future<?> loadTask, sourceTask, folderTask;
  public TextSearch finder;
  public boolean finding, busySearch;
  public int searchCurrent, searchTotal;
  public volatile HttpURLConnection sourceConnection;
  public DirectoryAdapter directoryAdapter;
  public android.os.CancellationSignal directoryCancel;
  public FileActions fileActions;
  public boolean deviceAccess, resumed;
  public ListView folderList;
  public android.os.Parcelable folderListState;
  public View folderView;
  public ScrollView folderRootScroll;
  public java.util.function.Consumer<String> folderFilterApply;
  public String folderViewKey = "";
  public final Map<String, Integer> listPositions = new HashMap<>();
  public boolean attachFolder;
  public float touchY;
  public boolean touchSingle;
  public final Runnable persist =
      () -> {
        savePosition();
        if (bookmarks.mode() && (standalone || sourceOpen)) bookmarks.changed();
      };
  public final Runnable searchRun =
      () -> {
        if (finder != null) finder.query(query);
      };

  @Override
  public void onCreate(Bundle state) {
    prefs = getSharedPreferences("preferences", MODE_PRIVATE);
    dark = isDark();
    setTheme(dark ? R.style.AppThemeDark : R.style.AppTheme);
    super.onCreate(state);
    store = new LibraryStore(this);
    storage = new StorageAccess(this);
    fileActions = new FileActions(this);
    deviceAccess = DeviceStorage.granted(this);
    loader =
        new DocumentLoader(
            this, storage, store, (file, password) -> pdfFactory.open(file, password));
    server = new SiteServer(storage);
    server.network = prefs.getBoolean("network", false);
    server.missingLocal =
        () ->
            main.post(
                () -> {
                  if (!isDestroyed()
                      && current != null
                      && current.tree.isEmpty()
                      && !hintDismissed
                      && !archive
                      && !standalone) hint.setVisibility(View.VISIBLE);
                });
    File[] stale =
        getCacheDir()
            .listFiles(
                (dir, name) ->
                    (name.startsWith("archive-") && name.endsWith(".mht"))
                        || name.startsWith("directory-index-")
                        || name.startsWith("comic-source-")
                        || name.startsWith("image-animation-")
                        || name.startsWith("image-seekable-")
                        || (name.startsWith("pdf-") && name.endsWith(".pdf"))
                        || (name.startsWith("djvu-")
                            && (name.endsWith(".djvu") || name.endsWith(".data")))
                        || (name.startsWith("chm-") && name.endsWith(".chm"))
                        || (name.startsWith("book-") && name.endsWith(".book"))
                        || (name.startsWith("kindle-") && name.endsWith(".epub")));
    if (stale != null) for (File file : stale) file.delete();
    File[] bookDirs =
        getCacheDir()
            .listFiles(
                (dir, name) -> (name.startsWith("book-data-") || name.startsWith("comic-pages-")));
    if (bookDirs != null) for (File dir : bookDirs) EbookBook.delete(dir);
    ServiceWorkerController.getInstance()
        .getServiceWorkerWebSettings()
        .setBlockNetworkLoads(!server.network);
    ServiceWorkerController.getInstance().getServiceWorkerWebSettings().setAllowFileAccess(false);
    ServiceWorkerController.getInstance()
        .getServiceWorkerWebSettings()
        .setAllowContentAccess(false);
    ServiceWorkerController.getInstance()
        .setServiceWorkerClient(
            new ServiceWorkerClient() {
              @Override
              public WebResourceResponse shouldInterceptRequest(WebResourceRequest r) {
                return server.intercept(r.getUrl());
              }
            });
    build();
    if (Build.VERSION.SDK_INT >= 33)
      getOnBackInvokedDispatcher()
          .registerOnBackInvokedCallback(
              android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::onBackPressed);
    if (state != null) {
      sourceOpen = state.getBoolean("source");
      expanded = state.getBoolean("expanded");
      panelsHidden = state.getBoolean("hidden");
      display.full = state.getBoolean("fullscreen");
      query = state.getString("query", "");
      finding = state.getBoolean("finding");
      searchCode = state.getBoolean("searchCode");
      bookmarkLibrary.document = state.getString("bookmarkBook", "");
      folderTree = state.getString("tree", "");
      folderPath = state.getString("path", "");
      listFilter.restore(state);
      returnScreen = state.getString("return", "");
      navigation.restore(state);
    }
    Uri incoming = getIntent().getData();
    if (incoming != null) handleIntent(getIntent());
    else {
      String last =
          state == null
              ? prefs.getString("last", "")
              : state.getString("current", prefs.getString("last", ""));
      if (!last.isEmpty()) {
        DocRef r = store.get(last);
        if (r != null) open(r, state == null, false, true);
      }
    }
  }

  public boolean isDark() {
    int mode = prefs.getInt("theme", 0);
    return mode == 2
        || mode == 0
            && (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
  }

  public String s(int id) {
    return getString(id);
  }

  public String aboutText() {
    return getApplicationInfo().loadLabel(getPackageManager())
        + " "
        + s(R.string.app_version)
        + "\n"
        + s(R.string.about_body);
  }

  public int dp(float n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  public LinearLayout column() {
    LinearLayout v = new LinearLayout(this);
    v.setOrientation(LinearLayout.VERTICAL);
    return v;
  }

  public LinearLayout row() {
    LinearLayout v = new LinearLayout(this);
    v.setOrientation(LinearLayout.HORIZONTAL);
    v.setGravity(Gravity.CENTER_VERTICAL);
    return v;
  }

  public TextView text(String value, float size, int color) {
    TextView t = new TextView(this);
    t.setText(value);
    t.setTextSize(size);
    t.setTextColor(color);
    return t;
  }

  public GradientDrawable shape(int color, int radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(radius));
    return d;
  }

  public void ripple(View v, int color, int radius) {
    v.setBackground(
        new RippleDrawable(
            android.content.res.ColorStateList.valueOf(
                (accent & 0xffffff) | (dark ? 0x33000000 : 0x22000000)),
            shape(color, radius),
            null));
  }

  public View icon(String kind, int label, Runnable action) {
    Glyph g = new Glyph(this, kind, fg);
    g.setContentDescription(s(label));
    g.setFocusable(true);
    g.setClickable(true);
    g.setTooltipText(s(label));
    g.setOnClickListener(v -> action.run());
    ripple(g, Color.TRANSPARENT, 24);
    g.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
    return g;
  }

  public Button button(int label, Runnable action) {
    Button b = new Button(this);
    b.setText(s(label));
    b.setAllCaps(false);
    b.setTextSize(14);
    b.setTextColor(accent);
    b.setMinHeight(dp(48));
    b.setOnClickListener(v -> action.run());
    return b;
  }

  public void build() {
    palette = AppPalette.forMode(dark);
    bg = palette.background();
    fg = palette.foreground();
    muted = palette.muted();
    surface = palette.surface();
    accent = palette.accent();
    line = palette.outline();
    root = column();
    root.setBackgroundColor(bg);
    root.setFitsSystemWindows(Build.VERSION.SDK_INT < 30);
    if (Build.VERSION.SDK_INT >= 30) {
      getWindow().setDecorFitsSystemWindows(false);
      root.setOnApplyWindowInsetsListener(
          (v, insets) -> {
            android.graphics.Insets b =
                display.active()
                    ? android.graphics.Insets.NONE
                    : insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
            v.setPadding(b.left, b.top, b.right, Math.max(b.bottom, ime.bottom));
            return insets;
          });
    }
    getWindow().setStatusBarColor(Color.TRANSPARENT);
    getWindow().setNavigationBarColor(Color.TRANSPARENT);
    getWindow()
        .getDecorView()
        .setSystemUiVisibility(
            dark
                ? 0
                : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | (Build.VERSION.SDK_INT >= 27 ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0));
    header = row();
    header.setPadding(dp(12), dp(4), dp(4), dp(4));
    header.setBackgroundColor(surface);
    root.addView(header, new LinearLayout.LayoutParams(-1, -2));
    progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    progress.setIndeterminate(true);
    progress.setVisibility(View.GONE);
    root.addView(progress, new LinearLayout.LayoutParams(-1, dp(3)));
    body = new FrameLayout(this);
    root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
    bottom = row();
    bottom.setBackgroundColor(surface);
    root.addView(bottom, new LinearLayout.LayoutParams(-1, -2));
    createHome();
    showScreen("home");
    setContentView(root);
  }

  public void createHome() {
    homeFrame = new FrameLayout(this);
    home = column();
    homeFrame.addView(home, new FrameLayout.LayoutParams(-1, -1));
    searchBox = column();
    searchBox.setPadding(dp(12), 0, dp(4), dp(6));
    searchBox.setBackgroundColor(surface);
    searchBox.setVisibility(View.GONE);
    home.addView(searchBox, new LinearLayout.LayoutParams(-1, -2));
    LinearLayout searchHeader = row();
    searchTarget = text("", 13, muted);
    searchHeader.addView(searchTarget, new LinearLayout.LayoutParams(0, -2, 1));
    searchCount = text("", 13, fg);
    searchHeader.addView(searchCount);
    searchHeader.addView(
        icon(
            "up",
            R.string.previous_match,
            () -> {
              if (finder != null) finder.next(false);
            }));
    searchHeader.addView(
        icon(
            "down",
            R.string.next_match,
            () -> {
              if (finder != null) finder.next(true);
            }));
    searchHeader.addView(icon("close", R.string.close_search, this::closeSearch));
    searchBox.addView(searchHeader);
    searchInput = new EditText(this);
    searchInput.setSingleLine(true);
    searchInput.setTextSize(16);
    searchInput.setTextColor(fg);
    searchInput.setHintTextColor(muted);
    searchInput.setHint(s(R.string.search_hint));
    searchInput.setContentDescription(s(R.string.search_hint));
    searchInput.setMinHeight(dp(48));
    searchBox.addView(searchInput, new LinearLayout.LayoutParams(-1, -2));
    searchInput.addTextChangedListener(
        new TextWatcher() {
          public void beforeTextChanged(CharSequence t, int a, int c, int f) {}

          public void onTextChanged(CharSequence t, int a, int b, int c) {
            query = t.toString();
            main.removeCallbacks(searchRun);
            if (finder != null) {
              busySearch = !query.isEmpty();
              updateCounter();
              finder.query(query);
            }
          }

          public void afterTextChanged(Editable e) {}
        });
    hint = column();
    hint.setPadding(dp(16), dp(8), dp(4), 0);
    hint.setBackgroundColor(palette.hintSurface());
    hint.addView(text(s(R.string.dependencies), 14, fg));
    LinearLayout hintActions = row();
    hintActions.addView(
        button(R.string.open_folder, () -> pickTree(true)),
        new LinearLayout.LayoutParams(0, -2, 1));
    hintActions.addView(
        icon(
            "close",
            R.string.close,
            () -> {
              hintDismissed = true;
              hint.setVisibility(View.GONE);
            }));
    hint.addView(hintActions);
    hint.setVisibility(View.GONE);
    home.addView(hint, new LinearLayout.LayoutParams(-1, -2));
    reading = column();
    home.addView(reading, new LinearLayout.LayoutParams(-1, 0, 1));
    pageHost = new FrameLayout(this);
    reading.addView(pageHost, new LinearLayout.LayoutParams(-1, 0, 1));
    sourcePanel = column();
    sourcePanel.setBackgroundColor(surface);
    sourceBar = row();
    sourceBar.setPadding(dp(8), 0, 0, 0);
    sourcePanel.addView(sourceBar, new LinearLayout.LayoutParams(-1, -2));
    sourceHost = new FrameLayout(this);
    sourcePanel.addView(sourceHost, new LinearLayout.LayoutParams(-1, 0, 1));
    reading.addView(sourcePanel, new LinearLayout.LayoutParams(-1, 0, 1));
    sourcePanel.setVisibility(View.GONE);
    sourceButton = icon("code", R.string.show_source, this::toggleSource);
    ripple(sourceButton, palette.accentContainer(), 18);
    FrameLayout.LayoutParams fab =
        new FrameLayout.LayoutParams(dp(56), dp(56), Gravity.BOTTOM | Gravity.END);
    fab.setMargins(dp(16), dp(16), dp(20), dp(20));
    homeFrame.addView(sourceButton, fab);
    sourceButton.setVisibility(View.GONE);
    showControls = button(R.string.show_panels, () -> hidePanels(false));
    ripple(showControls, surface, 20);
    FrameLayout.LayoutParams show = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
    show.setMargins(0, dp(8), dp(8), 0);
    homeFrame.addView(showControls, show);
    showControls.setVisibility(View.GONE);
    display.attach(homeFrame);
    welcome();
  }

  public void welcome() {
    pageHost.removeAllViews();
    ScrollView sc = new ScrollView(this);
    sc.setFillViewport(true);
    LinearLayout box = column();
    box.setGravity(Gravity.CENTER_VERTICAL);
    box.setPadding(dp(28), dp(24), dp(28), dp(24));
    ImageView mark = new ImageView(this);
    mark.setImageResource(R.drawable.ic_launcher_foreground);
    mark.setBackground(shape(AppPalette.LAUNCHER_BACKGROUND, 22));
    mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    box.addView(mark, new LinearLayout.LayoutParams(dp(80), dp(80)));
    TextView brand = text("404reader", 14, accent);
    brand.setLetterSpacing(.12f);
    box.addView(brand);
    TextView headline = text(s(R.string.welcome), 30, fg);
    headline.setTypeface(null, android.graphics.Typeface.BOLD);
    headline.setPadding(0, dp(16), 0, dp(12));
    box.addView(headline);
    box.addView(text(s(R.string.welcome_body), 17, muted));
    Button open = button(R.string.open_file, this::pickFile);
    LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
    bp.topMargin = dp(28);
    box.addView(open, bp);
    box.addView(button(R.string.add_folder, () -> pickTree(false)));
    TextView formats = text(s(R.string.formats), 12, muted);
    formats.setPadding(0, dp(24), 0, 0);
    box.addView(formats);
    sc.addView(box);
    pageHost.addView(sc);
  }

  public void updateHeader() {
    if (listFilter.ownsHeader()) {
      display.refresh();
      return;
    }
    boolean filterFocused = listFilter.input != null && listFilter.input.hasFocus();
    header.removeAllViews();
    boolean aux = screen.equals("settings") || screen.equals("help");
    boolean bookmarkFolder = screen.equals("bookmarks") && !bookmarkLibrary.document.isEmpty();
    if (aux || bookmarkFolder || screen.equals("folders") && !folderTree.isEmpty())
      header.addView(
          icon(
              "back",
              aux ? R.string.back : R.string.up_folder,
              () -> {
                if (aux) leaveAux();
                else if (bookmarkFolder) bookmarkLibrary.up();
                else upFolder();
              }));
    title =
        text(
            screen.equals("home")
                ? current == null ? "404reader" : current.label()
                : s(
                    screen.equals("folders")
                        ? R.string.folders
                        : screen.equals("bookmarks")
                            ? R.string.bookmarks
                            : screen.equals("history")
                                ? R.string.history
                                : screen.equals("settings") ? R.string.settings : R.string.help),
            18,
            fg);
    if (screen.equals("bookmarks")) title.setText(bookmarkLibrary.title());
    title.setMaxLines(2);
    title.setEllipsize(TextUtils.TruncateAt.END);
    title.setTypeface(null, android.graphics.Typeface.BOLD);
    listFilter.title(title, filterFocused);
    if (screen.equals("home")) {
      View full =
          icon(
              display.active() ? "fullscreen-exit" : "fullscreen",
              display.active() ? R.string.exit_fullscreen : R.string.fullscreen,
              () -> display.set(!display.full));
      full.setEnabled(current != null && ready);
      full.setAlpha(full.isEnabled() ? 1 : .28f);
      header.addView(full);
      View back = icon("back", R.string.document_back, () -> moveInDocument(-1));
      back.setTag("document-back");
      back.setEnabled(canMoveInDocument(-1));
      back.setAlpha(back.isEnabled() ? 1 : .28f);
      header.addView(back);
      View forward = icon("forward", R.string.document_forward, () -> moveInDocument(1));
      forward.setTag("document-forward");
      forward.setEnabled(canMoveInDocument(1));
      forward.setAlpha(forward.isEnabled() ? 1 : .28f);
      header.addView(forward);
    }
    listFilter.action();
    View menu = icon("more", R.string.menu, () -> {});
    menu.setOnClickListener(v -> menu(v));
    header.addView(menu);
    bottom.removeAllViews();
    String[] screens = {"home", "folders", "bookmarks", "history"};
    String[] icons = {"file", "folder", "bookmark", "history"};
    int[] names = {R.string.home, R.string.folders, R.string.bookmarks, R.string.history};
    for (int i = 0; i < 4; i++) {
      final String destination = screens[i];
      boolean selected = screen.equals(destination);
      LinearLayout tab = column();
      tab.setGravity(Gravity.CENTER);
      tab.setPadding(dp(2), dp(8), dp(2), dp(8));
      tab.setMinimumHeight(dp(64));
      FrameLayout pill = new FrameLayout(this);
      pill.setBackground(shape(selected ? palette.accentContainer() : Color.TRANSPARENT, 20));
      Glyph g = new Glyph(this, icons[i], selected ? accent : muted);
      g.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      pill.addView(g, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER));
      tab.addView(pill, new LinearLayout.LayoutParams(dp(64), dp(48)));
      tab.setContentDescription(s(names[i]));
      tab.setTooltipText(s(names[i]));
      tab.setSelected(selected);
      tab.setFocusable(true);
      tab.setAccessibilityDelegate(
          new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(
                View host, android.view.accessibility.AccessibilityNodeInfo info) {
              super.onInitializeAccessibilityNodeInfo(host, info);
              info.setClassName(Button.class.getName());
              info.setCheckable(true);
              info.setChecked(host.isSelected());
            }
          });
      ripple(tab, Color.TRANSPARENT, 16);
      tab.setOnClickListener(
          v -> {
            if (!screen.equals(destination)) {
              if (screen.equals("settings")) applySettings();
              showScreen(destination);
            }
          });
      bottom.addView(tab, new LinearLayout.LayoutParams(0, -2, 1));
    }
    header.setVisibility(
        (panelsHidden || display.active()) && screen.equals("home") ? View.GONE : View.VISIBLE);
    bottom.setVisibility(
        (panelsHidden || display.active()) && screen.equals("home") ? View.GONE : View.VISIBLE);
    display.refresh();
  }

  public void showScreen(String target) {
    savePosition();
    if (screen.equals("bookmarks")) bookmarkLibrary.save();
    if (screen.equals("history")) historyList.save();
    if (screen.equals("folders") && folderTree.isEmpty() && folderRootScroll != null)
      listPositions.put("folderRoots", folderRootScroll.getScrollY());
    if (screen.equals("folders") && !folderTree.isEmpty() && folderList != null)
      folderListState = folderList.onSaveInstanceState();
    if (!target.equals("home")) {
      ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
          .hideSoftInputFromWindow(root.getWindowToken(), 0);
      searchInput.clearFocus();
    }
    listFilter.leave();
    screen = target;
    if (readerSession instanceof ImageReaderSession images) images.active(target.equals("home"));
    body.removeAllViews();
    switch (target) {
      case "home" -> body.addView(homeFrame);
      case "folders" -> showFolders();
      case "bookmarks" -> bookmarkLibrary.show();
      case "history" -> historyList.show();
      case "settings" -> showSettings();
      case "help" -> showHelp();
    }
    updateHeader();
  }

  public void menu(View anchor) {
    PopupMenu popup = new PopupMenu(this, anchor);
    android.view.Menu m = popup.getMenu();
    if (screen.equals("home")) {
      if (!(readerSession instanceof ImageReaderSession))
        m.add(0, 1, 0, s(R.string.search)).setEnabled(ready);
      m.add(0, 2, 1, s(R.string.add_reading_bookmark)).setEnabled(ready);
      m.add(0, 15, 12, s(R.string.bookmark_navigation)).setEnabled(ready);
      if (!standalone && (readerSession == null || readerSession.sourceAvailable()))
        m.add(0, 3, 2, s(sourceOpen ? R.string.close_source : R.string.show_source))
            .setEnabled(ready);
      m.add(0, 4, 3, s(display.active() ? R.string.exit_fullscreen : R.string.fullscreen))
          .setEnabled(ready);
      m.add(0, 12, 7, s(R.string.open_file));
      m.add(0, 13, 10, s(R.string.reset_document_progress)).setEnabled(ready);
      m.add(0, 14, 11, s(R.string.fullscreen_exit_button))
          .setCheckable(true)
          .setChecked(prefs.getBoolean(ReaderDisplay.EXIT_FAB, true));
    }
    if (screen.equals("home")
        && ready
        && (readerSession instanceof BookReaderSession
            || readerSession instanceof WebReaderSession && !standalone)) {
      m.add(0, 10, 8, s(R.string.reading_theme));
      String group =
          readerSession instanceof BookReaderSession book ? ReadingTheme.group(book.book) : "html";
      if (!group.isEmpty())
        m.add(0, 11, 9, s(R.string.reading_override))
            .setCheckable(true)
            .setChecked(ReadingTheme.override(prefs, group));
    }
    if (screen.equals("folders") && !folderTree.isEmpty() && !folderTree.equals(DeviceStorage.ROOT))
      m.add(0, 8, 4, s(R.string.file_actions));
    if (screen.equals("home") && ready && current != null && !current.uri.startsWith("http"))
      m.add(0, 9, 4, s(R.string.file_actions));
    if (screen.equals("history") && !store.documents(true).isEmpty())
      m.add(0, 5, 4, s(R.string.clear_history));
    m.add(0, 6, 5, s(R.string.help));
    if (!screen.equals("settings")) m.add(0, 7, 6, s(R.string.settings));
    popup.setOnMenuItemClickListener(
        item -> {
          switch (item.getItemId()) {
            case 1 -> startSearch(standalone);
            case 2 -> bookmarks.add(null);
            case 15 -> bookmarks.show(bookmarks.mode());
            case 3 -> toggleSource();
            case 4 -> display.set(!display.full);
            case 12 -> pickFile();
            case 13 -> confirmResetProgress(false);
            case 14 -> {
              prefs
                  .edit()
                  .putBoolean(
                      ReaderDisplay.EXIT_FAB, !prefs.getBoolean(ReaderDisplay.EXIT_FAB, true))
                  .apply();
              display.refresh();
            }
            case 5 ->
                confirm(
                    s(R.string.clear_history),
                    s(R.string.history_question),
                    R.string.clear,
                    () -> {
                      store.clearHistory();
                      showScreen("history");
                    });
            case 6 -> openAux("help");
            case 7 -> openAux("settings");
            case 8 -> fileActions.folderMenu(anchor);
            case 9 -> fileActions.documentMenu(anchor);
            case 10 -> ReadingTheme.choose(this);
            case 11 -> {
              String group =
                  readerSession instanceof BookReaderSession book
                      ? ReadingTheme.group(book.book)
                      : "html";
              prefs
                  .edit()
                  .putBoolean(ReadingTheme.key(group), !ReadingTheme.override(prefs, group))
                  .apply();
              ReadingTheme.refresh(this);
            }
          }
          return true;
        });
    popup.show();
  }

  public void toast(int id) {
    Toast.makeText(this, s(id), Toast.LENGTH_SHORT).show();
  }

  public void confirm(String title, String message, int positive, Runnable action) {
    new AlertDialog.Builder(this)
        .setTitle(title)
        .setMessage(message)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(positive, (d, w) -> action.run())
        .show();
  }

  public void message(int title, int body) {
    new AlertDialog.Builder(this)
        .setTitle(title)
        .setMessage(body)
        .setPositiveButton(R.string.close, null)
        .show();
  }

  public void pickFile() {
    startActivityForResult(
        new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .setType("*/*")
            .addCategory(Intent.CATEGORY_OPENABLE)
            .addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),
        FILE_PICK);
  }

  public void pickTree(boolean attach) {
    attachFolder = attach;
    Intent i =
        new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
    startActivityForResult(i, TREE_PICK);
  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    if (result != RESULT_OK || data == null || data.getData() == null) return;
    Uri uri = data.getData();
    persistGrant(data);
    if (request == FILE_PICK) {
      if (!screen.equals("home")) returnScreen = screen;
      openUri(uri, data.getType());
    } else if (request == TREE_PICK) {
      final boolean attach = attachFolder;
      final DocRef document = current == null ? null : current.copy();
      final int epoch = loadEpoch;
      io.execute(
          () -> {
            String name = storage.name(storage.root(uri.toString()));
            String path =
                attach && document != null
                    ? storage.relative(uri.toString(), Uri.parse(document.uri))
                    : null;
            main.post(
                () -> {
                  if (isDestroyed()) return;
                  store.folder(uri.toString(), name);
                  storage.invalidate();
                  folderView = null;
                  if (attach && document != null && epoch == loadEpoch) {
                    if (path == null) {
                      new AlertDialog.Builder(this)
                          .setMessage(R.string.wrong_folder)
                          .setNegativeButton(R.string.cancel, null)
                          .setPositiveButton(R.string.open_folder, (d, w) -> pickTree(true))
                          .show();
                    } else {
                      document.tree = uri.toString();
                      document.path = path;
                      hintDismissed = false;
                      open(document, false, false, false);
                    }
                  } else {
                    folderTree = "";
                    folderPath = "";
                    showScreen("folders");
                  }
                });
          });
    }
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    handleIntent(intent);
  }

  public void persistGrant(Intent intent) {
    Uri uri = intent.getData();
    if (uri == null || !"content".equals(uri.getScheme())) return;
    int grants = 0;
    if ((intent.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
      grants |= Intent.FLAG_GRANT_READ_URI_PERMISSION;
    if ((intent.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0)
      grants |= Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    if (grants == 0) return;
    try {
      getContentResolver().takePersistableUriPermission(uri, grants);
    } catch (SecurityException ignored) {
    }
  }

  public void handleIntent(Intent intent) {
    Uri uri = intent.getData();
    if (uri == null) return;
    uri = uri.normalizeScheme();
    String scheme = uri.getScheme();
    if (!Arrays.asList("content", "file", "http", "https").contains(scheme)) {
      message(R.string.open_error, R.string.unsupported);
      return;
    }
    persistGrant(intent);
    openUri(uri, intent.getType());
  }

  public void openUri(Uri uri, String mime) {
    uri = uri.normalizeScheme();
    DocRef r = store.get(uri.buildUpon().fragment(null).build().toString());
    if (r == null) r = new DocRef(uri.buildUpon().fragment(null).build().toString());
    r.uri = uri.buildUpon().fragment(null).build().toString();
    r.tree = "";
    r.path = "";
    if (uri.getFragment() != null || r.chmPath.isEmpty())
      r.fragment = uri.getFragment() == null ? "" : uri.getFragment();
    if (mime != null) r.mime = mime;
    open(r, true, true, false);
  }

  public void open(DocRef ref, boolean append, boolean visit, boolean restoring) {
    open(ref, append, visit, restoring, null);
  }

  public void open(DocRef ref, boolean append, boolean visit, boolean restoring, String password) {
    Uri requested = Uri.parse(ref.uri);
    if (("http".equals(requested.getScheme()) || "https".equals(requested.getScheme()))
        && !prefs.getBoolean("network", false)) {
      pendingRemote = ref.uri;
      new AlertDialog.Builder(this)
          .setMessage(R.string.network_off)
          .setNegativeButton(R.string.back, (d, w) -> pendingRemote = "")
          .setPositiveButton(R.string.settings, (d, w) -> openAux("settings"))
          .show();
      return;
    }
    savePosition();
    if (finding) detachFinder();
    int epoch = ++loadEpoch;
    ++sourceEpoch;
    if (loadTask != null) loadTask.cancel(true);
    if (sourceTask != null) sourceTask.cancel(true);
    showScreen("home");
    progress.setVisibility(View.VISIBLE);
    loadTask =
        io.submit(
            () -> {
              try {
                DocumentLoader.Prepared result = loader.prepare(ref, epoch, password);
                main.post(
                    () -> {
                      if (epoch != loadEpoch || isDestroyed()) {
                        result.discard();
                        return;
                      }
                      closeReader();
                      boolean wasStandalone = standalone;
                      current = result.ref();
                      if (wasStandalone && !result.text() && !(finding && searchCode)) {
                        sourceOpen = false;
                        expanded = false;
                      }
                      standalone = result.text();
                      archive = result.archive();
                      ready = false;
                      sourceReady = false;
                      sourceText = "";
                      sourceHtml = "";
                      navigation.accept(current, append);
                      hintDismissed = false;
                      hint.setVisibility(result.dependencies() ? View.VISIBLE : View.GONE);
                      sourceHost.removeAllViews();
                      if (code != null) {
                        code.destroy();
                        code = null;
                      }
                      if (result.image()) {
                        sourceOpen = false;
                        expanded = false;
                        standalone = false;
                        sourceReady = false;
                        pageHost.removeAllViews();
                        ImageReaderSession images =
                            new ImageReaderSession(this, current, result.comic());
                        readerSession = images;
                        if (finding) closeSearch();
                        pageHost.addView(images.root, new FrameLayout.LayoutParams(-1, -1));
                        ready = true;
                        commit(visit);
                        progress.setVisibility(View.GONE);
                        sourceLayout();
                        ((TextView) hint.getChildAt(0)).setText(R.string.image_folder_hint);
                      } else if (result.pdf() != null) {
                        sourceOpen = false;
                        expanded = false;
                        standalone = false;
                        sourceReady = false;
                        pageHost.removeAllViews();
                        PdfReaderSession pdf =
                            new PdfReaderSession(
                                new PdfReaderSession.Host(
                                    this,
                                    palette,
                                    store,
                                    current,
                                    () -> {
                                      if (!isDestroyed()) {
                                        updateHeader();
                                        main.removeCallbacks(persist);
                                        main.postDelayed(persist, 500);
                                      }
                                    },
                                    this::pdfLink),
                                result.pdf(),
                                result.cache());
                        readerSession = pdf;
                        pageHost.addView(pdf.root, new FrameLayout.LayoutParams(-1, -1));
                        ready = true;
                        commit(visit);
                        progress.setVisibility(View.GONE);
                        sourceLayout();
                        if (finding) {
                          searchCode = false;
                          attachFinder();
                        }
                      } else if (result.chm() != null) {
                        sourceOpen =
                            bookmarks.pendingSource != null
                                && bookmarks.pendingSource.ref().id().equals(current.id());
                        expanded = sourceOpen;
                        standalone = false;
                        sourceReady = false;
                        pageHost.removeAllViews();
                        BookReaderSession chm =
                            result.chm() instanceof ChmBook
                                ? new ChmReaderSession(
                                    this, (ChmBook) result.chm(), result.cache(), visit)
                                : new BookReaderSession(this, result.chm(), result.cache(), visit);
                        readerSession = chm;
                        page = chm.view;
                        pageHost.addView(chm.root, new FrameLayout.LayoutParams(-1, -1));
                        chm.start();
                      } else if (standalone) {
                        pageHost.removeAllViews();
                        if (page != null) {
                          page.destroy();
                          page = null;
                        }
                        sourceOpen = true;
                        expanded = true;
                        sourceLayout();
                        loadSource(true, visit, restoring);
                      } else {
                        createPage(epoch, visit, restoring, result.cache());
                        sourceLayout();
                        if (sourceOpen) loadSource(false, false, false);
                      }
                      updateHeader();
                    });
              } catch (Exception e) {
                main.post(
                    () -> {
                      if (epoch != loadEpoch || isDestroyed()) return;
                      progress.setVisibility(View.GONE);
                      if (restoring) prefs.edit().remove("last").apply();
                      if ("pdf_password".equals(e.getMessage()))
                        passwordDialog(ref, append, visit, restoring, password != null);
                      else openFailure(e, () -> open(ref, append, visit, false));
                    });
              }
            });
  }

  public void closeReader() {
    bookmarks.dismissDialog();
    ready = false;
    if (readerSession != null) {
      readerSession.close();
      readerSession = null;
      page = null;
    } else if (page != null) {
      page.stopLoading();
      page.destroy();
      page = null;
    }
  }

  public void passwordDialog(DocRef ref, boolean append, boolean visit, boolean restoring, boolean wrong) {
    EditText input = new EditText(this);
    input.setSingleLine(true);
    input.setInputType(
        android.text.InputType.TYPE_CLASS_TEXT
            | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
    input.setHint(R.string.pdf_password);
    input.setContentDescription(s(R.string.pdf_password));
    new AlertDialog.Builder(this)
        .setTitle(R.string.pdf_password)
        .setMessage(wrong ? R.string.pdf_password_wrong : R.string.pdf_password_prompt)
        .setView(input)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(
            R.string.open_file,
            (d, w) -> open(ref, append, visit, restoring, input.getText().toString()))
        .show();
  }

  public void pdfLink(String url) {
    Uri uri = Uri.parse(url);
    String scheme = uri.getScheme();
    if (!Arrays.asList("http", "https", "mailto", "tel").contains(scheme)) {
      toast(R.string.unsupported);
      return;
    }
    if (("http".equals(scheme) || "https".equals(scheme)) && !prefs.getBoolean("network", false)) {
      toast(R.string.network_off);
      return;
    }
    new AlertDialog.Builder(this)
        .setMessage(url)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(
            R.string.pdf_open_link,
            (d, w) -> {
              try {
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
              } catch (ActivityNotFoundException e) {
                toast(R.string.no_handler);
              }
            })
        .show();
  }

  public void openFailure(Exception e, Runnable retry) {
    android.util.Log.e("404reader", "Document opening failed", e);
    int error = R.string.open_error;
    if (e instanceof SecurityException) error = R.string.access_error;
    else if (e instanceof FileNotFoundException) error = R.string.not_found;
    else if ("unsupported".equals(e.getMessage())) error = R.string.unsupported;
    else if ("archive".equals(e.getMessage())) error = R.string.archive_error;
    else if ("archive_limit".equals(e.getMessage())) error = R.string.archive_limit;
    else if ("djvu_limit".equals(e.getMessage())) error = R.string.djvu_limit;
    else if ("djvu_indirect".equals(e.getMessage())) error = R.string.djvu_indirect;
    else if ("djvu_engine".equals(e.getMessage())) error = R.string.djvu_engine;
    else if ("djvu_timeout".equals(e.getMessage())) error = R.string.djvu_timeout;
    else if ("djvu_invalid".equals(e.getMessage())) error = R.string.djvu_invalid;
    else if ("comic_limit".equals(e.getMessage())) error = R.string.comic_limit;
    else if ("comic_password".equals(e.getMessage())) error = R.string.comic_password;
    else if ("comic_empty".equals(e.getMessage())) error = R.string.comic_empty;
    else if ("comic_volumes".equals(e.getMessage())) error = R.string.comic_volumes;
    else if ("comic_unsupported".equals(e.getMessage()) || "comic_invalid".equals(e.getMessage()))
      error = R.string.comic_invalid;
    else if ("document_password".equals(e.getMessage())) error = R.string.document_password;
    else if ("document_limit".equals(e.getMessage())) error = R.string.document_limit;
    else if ("document_unsupported".equals(e.getMessage())) error = R.string.document_unsupported;
    else if ("document_invalid".equals(e.getMessage())) error = R.string.document_invalid;
    else if ("word_password".equals(e.getMessage())) error = R.string.word_password;
    else if ("word_limit".equals(e.getMessage())) error = R.string.word_limit;
    else if ("word_engine".equals(e.getMessage())) error = R.string.word_engine;
    else if ("word_unsupported".equals(e.getMessage())) error = R.string.word_unsupported;
    else if ("word_invalid".equals(e.getMessage())) error = R.string.word_invalid;
    else if ("pdf_limit".equals(e.getMessage())) error = R.string.pdf_limit;
    else if ("pdf_pages_limit".equals(e.getMessage())) error = R.string.pdf_pages_limit;
    else if ("pdf_invalid".equals(e.getMessage())) error = R.string.pdf_invalid;
    else if ("pdf_engine".equals(e.getMessage())) error = R.string.pdf_engine_error;
    else if (e.getMessage() != null && e.getMessage().startsWith("book_"))
      error =
          e.getMessage().equals("book_engine")
              ? R.string.book_engine
              : e.getMessage().equals("book_timeout")
                  ? R.string.book_timeout
                  : e.getMessage().equals("book_drm")
                      ? R.string.book_drm
                      : e.getMessage().equals("book_fixed_layout")
                          ? R.string.book_fixed_layout
                          : e.getMessage().equals("book_multiple")
                              ? R.string.book_multiple
                              : e.getMessage().equals("book_limit")
                                  ? R.string.book_limit
                                  : R.string.book_invalid;
    else if ("chm_invalid".equals(e.getMessage())) error = R.string.chm_invalid;
    else if ("chm_limit".equals(e.getMessage())) error = R.string.chm_limit;
    else if ("chm_no_pages".equals(e.getMessage())) error = R.string.chm_no_pages;
    else if ("encoding".equals(e.getMessage())) error = R.string.encoding_error;
    else if ("limit".equals(e.getMessage())) error = R.string.source_limit;
    boolean pdfError =
        e.getMessage() != null
            && (e.getMessage().startsWith("pdf_")
                || e.getMessage().startsWith("chm_")
                || e.getMessage().startsWith("book_")
                || e.getMessage().startsWith("djvu_")
                || e.getMessage().startsWith("word_"));
    new AlertDialog.Builder(this)
        .setTitle(R.string.open_error)
        .setMessage(error)
        .setNegativeButton(R.string.cancel, null)
        .setNeutralButton(R.string.retry, (d, w) -> retry.run())
        .setPositiveButton(
            pdfError ? R.string.error_details : R.string.open_file,
            (d, w) -> {
              if (pdfError) openErrorDetails(e);
              else pickFile();
            })
        .show();
  }

  public void openErrorDetails(Exception e) {
    StringWriter stack = new StringWriter();
    e.printStackTrace(new PrintWriter(stack));
    String details =
        aboutText().split("\n")[0]
            + "\nAndroid "
            + android.os.Build.VERSION.RELEASE
            + " (API "
            + android.os.Build.VERSION.SDK_INT
            + ")"
            + "\n"
            + android.os.Build.MANUFACTURER
            + " "
            + android.os.Build.MODEL
            + "\nABI "
            + java.util.Arrays.toString(android.os.Build.SUPPORTED_ABIS)
            + "\n\n"
            + stack;
    TextView text = new TextView(this);
    text.setText(details);
    text.setTextIsSelectable(true);
    text.setPadding(dp(20), dp(16), dp(20), dp(16));
    ScrollView scroll = new ScrollView(this);
    scroll.addView(text);
    new AlertDialog.Builder(this)
        .setTitle(R.string.error_details)
        .setView(scroll)
        .setNegativeButton(R.string.back, null)
        .setPositiveButton(
            android.R.string.copy,
            (dialog, which) -> {
              ((android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                  .setPrimaryClip(
                      android.content.ClipData.newPlainText(s(R.string.error_details), details));
            })
        .show();
  }

  public @android.annotation.SuppressLint("ClickableViewAccessibility")
  @SuppressWarnings("deprecation")
  void configure(WebView view, boolean inspector) {
    WebSettings w = view.getSettings();
    w.setBlockNetworkLoads(inspector || !prefs.getBoolean("network", false));
    w.setJavaScriptEnabled(!inspector && prefs.getBoolean("javascript", true));
    w.setDomStorageEnabled(!inspector);
    w.setAllowContentAccess(false);
    w.setAllowFileAccess(!inspector && archive);
    w.setAllowFileAccessFromFileURLs(false);
    w.setAllowUniversalAccessFromFileURLs(false);
    w.setJavaScriptCanOpenWindowsAutomatically(false);
    w.setSupportMultipleWindows(false);
    w.setGeolocationEnabled(false);
    w.setMediaPlaybackRequiresUserGesture(true);
    w.setMixedContentMode(
        prefs.getBoolean("network", false)
            ? WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            : WebSettings.MIXED_CONTENT_NEVER_ALLOW);
    w.setCacheMode(WebSettings.LOAD_NO_CACHE);
    w.setSupportZoom(false);
    w.setBuiltInZoomControls(false);
    w.setDisplayZoomControls(false);
    // Reflow normal pages at the available width instead of shrinking a desktop viewport.
    w.setUseWideViewPort(false);
    w.setLoadWithOverviewMode(false);
    w.setLayoutAlgorithm(
        inspector
            ? WebSettings.LayoutAlgorithm.NORMAL
            : WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING);
    w.setSafeBrowsingEnabled(true);
    if (Build.VERSION.SDK_INT >= 33) w.setAlgorithmicDarkeningAllowed(false);
    else if (Build.VERSION.SDK_INT >= 29) w.setForceDark(WebSettings.FORCE_DARK_OFF);
    android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(view, false);
    view.setBackgroundColor(bg);
    view.setDownloadListener(
        (url, userAgent, disposition, mime, length) -> toast(R.string.no_downloads));
    view.setWebChromeClient(
        new WebChromeClient() {
          @Override
          public void onPermissionRequest(PermissionRequest r) {
            r.deny();
          }

          @Override
          public boolean onJsPrompt(
              WebView web, String url, String message, String defaultValue, JsPromptResult result) {
            if (readerSession instanceof BookReaderSession book
                && book.view == web
                && MarkdownAssets.prompt(book, url, message, defaultValue, result)) return true;
            return false;
          }

          @Override
          public void onGeolocationPermissionsShowPrompt(
              String o, GeolocationPermissions.Callback c) {
            c.invoke(o, false, false);
          }
        });
    view.setOnScrollChangeListener(
        (v, x, y, oldX, oldY) -> {
          main.removeCallbacks(persist);
          main.postDelayed(persist, 700);
        });
    if (inspector) CodeLayout.attach(view);
    else
      view.setOnTouchListener(
          (v, event) -> {
            if (readerSession instanceof WebReaderSession web
                && web.owns(v)
                && (web.textZoom.touch(event) || web.swipes.touch(event))) return true;
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
              touchY = event.getY();
              touchSingle = true;
            } else if (event.getPointerCount() > 1) touchSingle = false;
            else if (event.getActionMasked() == MotionEvent.ACTION_UP
                && touchSingle
                && prefs.getBoolean("autohide", false)
                && !sourceOpen
                && !finding) {
              float delta = event.getY() - touchY;
              if (delta < -dp(70)) hidePanels(true);
              else if (delta > dp(70)) hidePanels(false);
            }
            return false;
          });
  }

  public void createPage(int epoch, boolean visit, boolean restoring, File archiveCache) {
    closeReader();
    page = new WebView(this);
    WebView viewing = page;
    readerSession = new WebReaderSession(viewing);
    configure(viewing, false);
    pageHost.removeAllViews();
    pageHost.addView(viewing, new FrameLayout.LayoutParams(-1, -1));
    server.network = prefs.getBoolean("network", false);
    server.readingStyle =
        ReadingTheme.override(prefs, "html")
            ? new ReadingStyle(prefs, ReadingTheme.palette(this), false)
            : null;
    viewing.setBackgroundColor(
        server.readingStyle != null ? server.readingStyle.palette.background() : Color.WHITE);
    server.archiveFile = archiveCache == null ? "" : archiveCache.getAbsolutePath();
    final boolean[] failed = {false}, committed = {false};
    viewing.setWebViewClient(
        new WebViewClient() {
          @Override
          public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
            return server.intercept(r.getUrl());
          }

          @Override
          public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            Uri u = r.getUrl();
            if (!r.isForMainFrame())
              return !server.internal(u) && !prefs.getBoolean("network", false);
            String scheme = u.getScheme();
            if (server.internal(u)) {
              if (sameDocument(u, Uri.parse(v.getUrl() == null ? "" : v.getUrl()))) return false;
              followLocal(u);
              return true;
            }
            if ("http".equals(scheme) || "https".equals(scheme)) {
              if (!prefs.getBoolean("network", false)) {
                main.post(() -> openUri(u, "text/html"));
                return true;
              }
              if (r.hasGesture()) {
                main.post(() -> openUri(u, "text/html"));
                return true;
              }
              return false;
            }
            if ("file".equals(scheme) || "content".equals(scheme)) {
              if (r.hasGesture())
                main.post(() -> message(R.string.open_error, R.string.outside_root));
              return true;
            }
            if (!r.hasGesture()
                || Arrays.asList("javascript", "data", "blob", "intent").contains(scheme))
              return true;
            main.post(
                () -> {
                  try {
                    startActivity(new Intent(Intent.ACTION_VIEW, u));
                  } catch (ActivityNotFoundException e) {
                    toast(R.string.no_handler);
                  }
                });
            return true;
          }

          @Override
          public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
            if (r.isForMainFrame() && epoch == loadEpoch) {
              failed[0] = true;
              loadPageError(
                  archive
                      ? R.string.archive_error
                      : e.getErrorCode() == WebViewClient.ERROR_FAILED_SSL_HANDSHAKE
                          ? R.string.ssl_error
                          : R.string.network_error);
            }
          }

          @Override
          public void onReceivedHttpError(WebView v, WebResourceRequest r, WebResourceResponse e) {
            if (r.isForMainFrame() && epoch == loadEpoch) {
              failed[0] = true;
              loadPageError(archive ? R.string.archive_error : R.string.network_error);
            }
          }

          @Override
          public void onReceivedSslError(WebView v, SslErrorHandler h, SslError e) {
            h.cancel();
            String top = v.getUrl();
            if (epoch == loadEpoch
                && top != null
                && e.getUrl() != null
                && sameDocument(Uri.parse(e.getUrl()), Uri.parse(top))) {
              failed[0] = true;
              loadPageError(R.string.ssl_error);
            }
          }

          @Override
          public void doUpdateVisitedHistory(WebView v, String url, boolean reload) {
            if (epoch == loadEpoch && viewing == page) updateHeader();
          }

          @Override
          public void onPageFinished(WebView v, String url) {
            if (readerSession instanceof WebReaderSession web && web.owns(v)) {
              web.textZoom.ready();
              web.applyReadingStyle();
            }
            if (epoch != loadEpoch || viewing != page || failed[0]) return;
            if (!committed[0]) {
              committed[0] = true;
              ready = true;
              String webTitle = v.getTitle();
              if (webTitle != null
                  && !webTitle.isEmpty()
                  && !webTitle.startsWith("http")
                  && !webTitle.startsWith("file:")) current.title = webTitle;
              if (current.uri.startsWith("http") && !server.internal(Uri.parse(url)))
                current.uri = Uri.parse(url).buildUpon().fragment(null).build().toString();
              commit(visit);
              restoreScroll(v, current.x, current.y);
              updateHeader();
              sourceLayout();
              progress.setVisibility(View.GONE);
            }
            if (finding && !searchCode) attachFinder();
            // Old private archive copies are bounded to the currently displayed archive.
            File[] caches =
                getCacheDir()
                    .listFiles((dir, name) -> name.startsWith("archive-") && name.endsWith(".mht"));
            if (caches != null)
              for (File f : caches) if (archiveCache == null || !f.equals(archiveCache)) f.delete();
          }
        });
    String url = archiveCache == null ? server.url(current) : Uri.fromFile(archiveCache).toString();
    viewing.loadUrl(url);
  }

  public static boolean sameDocument(Uri a, Uri b) {
    return a.buildUpon().fragment(null).build().equals(b.buildUpon().fragment(null).build());
  }

  public void followLocal(Uri uri) {
    int epoch = loadEpoch;
    savePosition();
    io.execute(
        () -> {
          try {
            DocRef r = server.reference(uri);
            DocRef stored = store.get(r.id());
            if (stored != null) {
              r.x = stored.x;
              r.y = stored.y;
              r.codeY = stored.codeY;
              r.pdfPage = stored.pdfPage;
              r.pdfZoom = stored.pdfZoom;
              r.pageZoomMode = stored.pageZoomMode;
              r.pdfOffset = stored.pdfOffset;
              r.pdfX = stored.pdfX;
              r.chmPath = stored.chmPath;
              r.bookAnchor = stored.bookAnchor;
              r.bookOffset = stored.bookOffset;
              r.bookProgress = stored.bookProgress;
              if (!r.chmPath.isEmpty()) r.fragment = stored.fragment;
            }
            main.post(
                () -> {
                  if (epoch == loadEpoch) open(r, true, true, false);
                });
          } catch (Exception e) {
            main.post(
                () -> {
                  if (epoch == loadEpoch) message(R.string.open_error, R.string.outside_root);
                });
          }
        });
  }

  public void commit(boolean visit) {
    if (current == null) return;
    if (visit) store.visited(current);
    else store.save(current);
    prefs.edit().putString("last", current.id()).apply();
    navigation.update(current);
  }

  public void loadPageError(int reason) {
    ready = false;
    progress.setVisibility(View.GONE);
    sourceButton.setVisibility(View.GONE);
    new AlertDialog.Builder(this)
        .setTitle(R.string.open_error)
        .setMessage(reason)
        .setNegativeButton(R.string.back, null)
        .setPositiveButton(
            R.string.retry,
            (d, w) -> {
              if (current != null) open(current.copy(), false, true, false);
            })
        .show();
  }

  public boolean canMoveInDocument(int delta) {
    return ready
        && screen.equals("home")
        && readerSession != null
        && readerSession.canNavigate(delta);
  }

  /** Header arrows stop at the bounds of this session, independently of bookmark navigation. */
  public void moveInDocument(int delta) {
    if (canMoveInDocument(delta)) readerSession.navigate(delta);
  }

  /** App Back can return to an earlier file; header arrows never call this route. */
  public void moveDocumentHistory(int delta) {
    int index = navigation.index + delta;
    if (index < 0 || index >= navigation.entries.size()) return;
    savePosition();
    DocRef r = navigation.entries.get(index).copy();
    DocRef stored = store.get(r.id());
    if (stored != null) {
      r.x = stored.x;
      r.y = stored.y;
      r.codeY = stored.codeY;
      r.pdfPage = stored.pdfPage;
      r.pdfZoom = stored.pdfZoom;
      r.pageZoomMode = stored.pageZoomMode;
      r.pdfOffset = stored.pdfOffset;
      r.pdfX = stored.pdfX;
      r.chmPath = stored.chmPath;
      r.bookAnchor = stored.bookAnchor;
      r.bookOffset = stored.bookOffset;
      r.bookProgress = stored.bookProgress;
      if (!r.chmPath.isEmpty()) r.fragment = stored.fragment;
    }
    int epoch = loadEpoch;
    open(r, false, true, false);
    if (loadEpoch != epoch) {
      navigation.index = index;
      updateHeader();
    }
  }

  public void restoreScroll(WebView view, float x, float y) {
    // Restore after the first layout, once per load. Anchors have priority over saved offsets.
    if (current != null && !current.fragment.isEmpty()) return;
    main.postDelayed(
        () -> {
          if (view == page || view == code) {
            float scale = view.getScale();
            view.scrollTo(Math.round(x * scale), Math.round(y * scale));
          }
        },
        160);
  }

  public void savePosition() {
    if (current == null || !ready) return;
    if (readerSession != null && !standalone) readerSession.savePosition(current);
    if (code != null && sourceReady) {
      float scale = code.getScale();
      if (scale > 0) current.codeY = code.getScrollY() / scale;
    }
    store.save(current);
    navigation.update(current);
  }

  public void toggleSource() {
    if (!ready || standalone || readerSession != null && !readerSession.sourceAvailable()) return;
    if (sourceOpen) closeSource();
    else {
      sourceOpen = true;
      expanded = false;
      sourceLayout();
      loadSource(false, false, false);
    }
  }

  public void closeSource() {
    if (standalone) return;
    savePosition();
    sourceOpen = false;
    expanded = false;
    ++sourceEpoch;
    if (sourceTask != null) sourceTask.cancel(true);
    if (sourceConnection != null) sourceConnection.disconnect();
    if (finding && searchCode) closeSearch();
    if (code != null) {
      sourceHost.removeAllViews();
      code.destroy();
      code = null;
    }
    sourceReady = false;
    sourceText = "";
    sourceHtml = "";
    sourceLayout();
  }

  public void sourceLayout() {
    boolean pdf =
        readerSession instanceof PdfReaderSession || readerSession instanceof ImageReaderSession;
    boolean visible = !pdf && (standalone || sourceOpen);
    pageHost.setVisibility(visible && expanded ? View.GONE : View.VISIBLE);
    sourcePanel.setVisibility(visible ? View.VISIBLE : View.GONE);
    sourceButton.setVisibility(
        ready
                && !pdf
                && !(readerSession instanceof BookReaderSession)
                && !visible
                && !panelsHidden
                && !display.active()
            ? View.VISIBLE
            : View.GONE);
    showControls.setVisibility(panelsHidden && !display.active() ? View.VISIBLE : View.GONE);
    sourceBar.removeAllViews();
    TextView caption =
        text(bookmarks.label(s(archive ? R.string.archive_source : R.string.source)), 14, fg);
    bookmarks.decorate(caption);
    caption.setOnClickListener(v -> bookmarks.show(bookmarks.mode()));
    caption.setMaxLines(1);
    caption.setEllipsize(TextUtils.TruncateAt.END);
    sourceBar.addView(caption, new LinearLayout.LayoutParams(0, -2, 1));
    View search = icon("search", R.string.search_code, () -> startSearch(true));
    search.setEnabled(sourceReady);
    search.setAlpha(sourceReady ? 1 : .3f);
    sourceBar.addView(search);
    copyButton = icon("copy", R.string.copy, this::copySource);
    copyButton.setEnabled(sourceReady);
    copyButton.setAlpha(sourceReady ? 1 : .3f);
    sourceBar.addView(copyButton);
    if (!standalone) {
      expandButton =
          icon(
              expanded ? "down" : "up",
              expanded ? R.string.collapse : R.string.expand,
              () -> {
                savePosition();
                expanded = !expanded;
                sourceLayout();
              });
      sourceBar.addView(expandButton);
      sourceBar.addView(icon("close", R.string.close_source, this::closeSource));
    }
    searchBox.setVisibility(finding ? View.VISIBLE : View.GONE);
    if (finding) {
      searchTarget.setText(
          s(
              searchCode
                  ? R.string.search_code
                  : readerSession instanceof PdfReaderSession
                      ? R.string.pdf_search_document
                      : R.string.search_page));
      if (!searchInput.getText().toString().equals(query)) searchInput.setText(query);
    }
    display.refresh();
  }

  public record SourceContent(byte[] bytes, String charset) {}

  public SourceContent sourceBytes(DocRef r) throws Exception {
    if (!r.chmPath.isEmpty()
        && readerSession instanceof BookReaderSession chm
        && r.id().equals(current.id())) {
      return new SourceContent(
          chm.book.source(r.chmPath).getBytes(StandardCharsets.UTF_8), "UTF-8");
    }
    if (!r.uri.startsWith("http:") && !r.uri.startsWith("https:"))
      return new SourceContent(
          TextCodec.read(storage.open(Uri.parse(r.uri)), TextCodec.SOURCE_LIMIT), null);
    String url = r.uri;
    for (int redirects = 0; redirects < 6; redirects++) {
      if (!prefs.getBoolean("network", false) || Thread.currentThread().isInterrupted())
        throw new IOException("network");
      URL target = new URL(url);
      if (!Arrays.asList("http", "https").contains(target.getProtocol()))
        throw new IOException("unsupported");
      HttpURLConnection c = (HttpURLConnection) target.openConnection();
      sourceConnection = c;
      c.setConnectTimeout(15000);
      c.setReadTimeout(15000);
      c.setInstanceFollowRedirects(false);
      try {
        int status = c.getResponseCode();
        if (status >= 300 && status < 400) {
          String next = c.getHeaderField("Location");
          if (next == null) throw new IOException("network");
          url = new URL(target, next).toString();
          continue;
        }
        if (status < 200 || status >= 300) throw new IOException("network");
        String type = c.getContentType();
        Matcher charset =
            Pattern.compile("(?i)charset\\s*=\\s*[\"']?([^;\\s\"']+)")
                .matcher(type == null ? "" : type);
        String declared = charset.find() ? charset.group(1) : null;
        return new SourceContent(
            TextCodec.read(c.getInputStream(), TextCodec.SOURCE_LIMIT), declared);
      } finally {
        c.disconnect();
        if (sourceConnection == c) sourceConnection = null;
      }
    }
    throw new IOException("network");
  }

  public void loadSource(boolean primary, boolean visit, boolean restoring) {
    if (current == null || !sourceOpen) return;
    int token = ++sourceEpoch, documentEpoch = loadEpoch;
    DocRef ref = current.copy();
    sourceReady = false;
    sourceHost.removeAllViews();
    LinearLayout loading = column();
    loading.setPadding(dp(20), dp(20), dp(20), dp(20));
    ProgressBar spinner = new ProgressBar(this);
    loading.addView(spinner, new LinearLayout.LayoutParams(dp(32), dp(32)));
    loading.addView(text(s(R.string.wait), 14, muted));
    sourceHost.addView(loading);
    sourceTask =
        io.submit(
            () -> {
              try {
                SourceContent content = sourceBytes(ref);
                String raw;
                try {
                  raw = TextCodec.decode(content.bytes, content.charset);
                } catch (IOException e) {
                  if (!archive) throw e;
                  raw = new String(content.bytes, StandardCharsets.ISO_8859_1);
                }
                String html = CodeRenderer.render(raw, dark);
                byte[] rendered = html.getBytes(StandardCharsets.UTF_8);
                final String source = raw;
                main.post(
                    () -> {
                      if (token != sourceEpoch
                          || documentEpoch != loadEpoch
                          || !sourceOpen
                          || isDestroyed()) return;
                      sourceText = source;
                      sourceHtml = html;
                      sourceReady = false;
                      sourceHost.removeAllViews();
                      if (code != null) code.destroy();
                      code = new WebView(this);
                      WebView sourceView = code;
                      configure(sourceView, true);
                      sourceView.setWebViewClient(
                          new SourceViewClient(
                              rendered,
                              () -> {
                                if (token != sourceEpoch
                                    || documentEpoch != loadEpoch
                                    || sourceView != code
                                    || !sourceOpen
                                    || isDestroyed()) return;
                                sourceReady = true;
                                if (primary) {
                                  ready = true;
                                  commit(visit);
                                  progress.setVisibility(View.GONE);
                                }
                                restoreScroll(sourceView, 0, current.codeY);
                                main.postDelayed(
                                    () -> {
                                      if (sourceView == code && token == sourceEpoch)
                                        bookmarks.sourceReady(sourceView);
                                    },
                                    200);
                                sourceLayout();
                                if (finding && searchCode) attachFinder();
                              },
                              () -> {
                                if (token != sourceEpoch
                                    || documentEpoch != loadEpoch
                                    || sourceView != code
                                    || !sourceOpen
                                    || isDestroyed()) return;
                                showSourceError(R.string.source_error, primary, visit, restoring);
                              }));
                      sourceHost.addView(sourceView, new FrameLayout.LayoutParams(-1, -1));
                      sourceView.loadUrl(SourceViewClient.DOCUMENT_URL);
                      if (source.getBytes(StandardCharsets.UTF_8).length > TextCodec.HIGHLIGHT_LIMIT
                          || source
                                  .replace("\r\n", "\n")
                                  .replace("\r", "\n")
                                  .chars()
                                  .filter(c -> c == '\n')
                                  .count()
                              >= 4000) toast(R.string.plain_source);
                    });
              } catch (Exception e) {
                main.post(
                    () -> {
                      if (token != sourceEpoch
                          || documentEpoch != loadEpoch
                          || !sourceOpen
                          || isDestroyed()) return;
                      int message =
                          "limit".equals(e.getMessage())
                              ? R.string.source_limit
                              : "encoding".equals(e.getMessage())
                                  ? R.string.encoding_error
                                  : R.string.source_error;
                      showSourceError(message, primary, visit, restoring);
                    });
              }
            });
  }

  public void showSourceError(int message, boolean primary, boolean visit, boolean restoring) {
    ++sourceEpoch;
    sourceReady = false;
    sourceHost.removeAllViews();
    if (code != null) {
      code.stopLoading();
      code.destroy();
      code = null;
    }
    LinearLayout error = column();
    error.setPadding(dp(20), dp(20), dp(20), dp(20));
    error.addView(text(s(message), 16, fg));
    error.addView(button(R.string.retry, () -> loadSource(primary, visit, restoring)));
    if (primary) error.addView(button(R.string.open_file, this::pickFile));
    sourceHost.addView(error);
    if (primary) {
      progress.setVisibility(View.GONE);
      if (restoring) prefs.edit().remove("last").apply();
    }
    sourceLayout();
  }

  public void copySource() {
    if (!sourceReady) return;
    try {
      if (sourceText.getBytes(StandardCharsets.UTF_8).length > 512 * 1024)
        throw new IllegalStateException();
      ((android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
          .setPrimaryClip(ClipData.newPlainText(current.name, sourceText));
      toast(R.string.copied);
    } catch (Exception e) {
      message(R.string.copy, R.string.copy_failed);
    }
  }

  public void startSearch(boolean inCode) {
    if (inCode && !sourceReady || !inCode && !ready) return;
    detachFinder();
    searchCode = inCode;
    finding = true;
    query = "";
    sourceLayout();
    searchInput.setText("");
    attachFinder();
    searchInput.requestFocus();
    ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
        .showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT);
  }

  public void attachFinder() {
    detachFinder();
    if (!finding) return;
    TextSearch.Result result =
        (current, total, busy) -> {
          searchCurrent = current;
          searchTotal = total;
          busySearch = busy;
          updateCounter();
        };
    if (searchCode) {
      if (code == null || !sourceReady) return;
      finder = new FindController(code, result);
    } else {
      if (readerSession == null) return;
      finder = readerSession.find(result);
    }
    finder.query(query);
  }

  public void detachFinder() {
    main.removeCallbacks(searchRun);
    if (finder != null) {
      finder.close();
      finder = null;
    }
  }

  public void updateCounter() {
    searchCount.setText(
        query.isEmpty()
            ? ""
            : busySearch
                ? s(R.string.wait)
                : getString(R.string.matches, searchCurrent, searchTotal));
    searchCount.setContentDescription(
        query.isEmpty()
            ? ""
            : !busySearch && searchTotal == 0 ? s(R.string.no_matches) : searchCount.getText());
  }

  public void closeSearch() {
    finding = false;
    query = "";
    detachFinder();
    searchInput.setText("");
    searchBox.setVisibility(View.GONE);
    ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
        .hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
    searchInput.clearFocus();
  }

  public void hidePanels(boolean hidden) {
    panelsHidden = hidden;
    updateHeader();
    sourceLayout();
  }

  public void showFolders() {
    if (folderTree.equals(DeviceStorage.ROOT)) {
      if (!DeviceStorage.granted(this)) {
        folderTree = "";
        showFolders();
        return;
      }
      LinearLayout list = column();
      list.setPadding(dp(16), dp(16), dp(16), dp(16));
      List<ListFilter.Row> rows = new ArrayList<>();
      for (File volume : DeviceStorage.volumes(this)) {
        String name =
            volume.equals(Environment.getExternalStorageDirectory())
                ? s(R.string.device_internal)
                : volume.getName();
        View item =
            item(
                name,
                volume.getAbsolutePath(),
                "folder",
                () -> {
                  folderTree = Uri.fromFile(volume).toString();
                  folderPath = "";
                  folderView = null;
                  showScreen("folders");
                });
        list.addView(item);
        rows.add(new ListFilter.Row(item, new String[] {name, volume.getAbsolutePath()}));
      }
      TextView empty = empty(R.string.empty_directory);
      list.addView(empty);
      listFilter.rows(rows, empty, R.string.empty_directory);
      body.addView(list);
      return;
    }
    if (!folderTree.isEmpty()) {
      showDirectory();
      return;
    }
    FrameLayout frame = new FrameLayout(this);
    ScrollView scroll = new ScrollView(this);
    LinearLayout list = column();
    list.setPadding(dp(16), dp(12), dp(16), dp(88));
    scroll.addView(list);
    frame.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
    folderRootScroll = scroll;
    scroll.post(() -> scroll.scrollTo(0, listPositions.getOrDefault("folderRoots", 0)));
    List<LibraryStore.Folder> folders = store.folders();
    List<ListFilter.Row> rows = new ArrayList<>();
    if (DeviceStorage.granted(this)) {
      View device =
          item(
              s(R.string.device_storage),
              s(R.string.device_storage_desc),
              "phone",
              () -> fileActions.volumes(false));
      list.addView(device);
      rows.add(
          new ListFilter.Row(
              device, new String[] {s(R.string.device_storage), s(R.string.device_storage_desc)}));
    }
    for (LibraryStore.Folder folder : folders) {
      LinearLayout item =
          item(
              folder.name(),
              Uri.parse(folder.uri()).getAuthority()
                  + " · "
                  + Uri.decode(folder.uri().substring(folder.uri().lastIndexOf('/') + 1)),
              "folder",
              () -> {
                folderTree = folder.uri();
                folderPath = "";
                folderView = null;
                folderList = null;
                folderListState = null;
                showScreen("folders");
              });
      item.addView(
          icon(
              "close",
              R.string.delete_folder,
              () ->
                  confirm(
                      s(R.string.delete_folder),
                      getString(R.string.folder_question, folder.name()),
                      R.string.delete,
                      () -> {
                        store.remove("folders", folder.uri());
                        boolean used = current != null && current.tree.equals(folder.uri());
                        for (DocRef r : store.documents(true)) used |= r.tree.equals(folder.uri());
                        for (DocRef r : store.documents(false)) used |= r.tree.equals(folder.uri());
                        if (!used)
                          try {
                            getContentResolver()
                                .releasePersistableUriPermission(
                                    Uri.parse(folder.uri()),
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                          } catch (SecurityException ignored) {
                          }
                        storage.invalidate();
                        if (!used) server.trees.remove(SiteServer.treeHost(folder.uri()));
                        showScreen("folders");
                      })));
      list.addView(item);
      rows.add(new ListFilter.Row(item, new String[] {folder.name(), Uri.decode(folder.uri())}));
    }
    TextView empty = empty(R.string.empty_folders);
    list.addView(empty);
    listFilter.rows(rows, empty, R.string.empty_folders);
    View add = icon("plus", R.string.add_folder, () -> pickTree(false));
    ripple(add, palette.accentContainer(), 18);
    FrameLayout.LayoutParams floating =
        new FrameLayout.LayoutParams(dp(56), dp(56), Gravity.BOTTOM | Gravity.END);
    floating.setMargins(0, 0, dp(20), dp(20));
    frame.addView(add, floating);
    body.addView(frame);
  }

  public TextView empty(int id) {
    TextView t = text(s(id), 17, muted);
    t.setPadding(dp(16), dp(48), dp(16), dp(48));
    t.setGravity(Gravity.CENTER);
    return t;
  }

  public LinearLayout item(String name, String subtitle, String glyph, Runnable click) {
    LinearLayout row = row();
    row.setPadding(dp(8), dp(10), dp(2), dp(10));
    ripple(row, surface, 14);
    LinearLayout.LayoutParams margins = new LinearLayout.LayoutParams(-1, -2);
    margins.bottomMargin = dp(10);
    row.setLayoutParams(margins);
    Glyph icon = new Glyph(this, glyph, accent);
    row.addView(icon, new LinearLayout.LayoutParams(dp(44), dp(44)));
    LinearLayout labels = column();
    labels.setPadding(dp(8), 0, dp(6), 0);
    TextView nameView = text(name, 16, fg);
    nameView.setMaxLines(3);
    nameView.setEllipsize(TextUtils.TruncateAt.END);
    labels.addView(nameView);
    if (!subtitle.isEmpty()) {
      TextView sub = text(subtitle, 12, muted);
      sub.setMaxLines(2);
      sub.setEllipsize(TextUtils.TruncateAt.MIDDLE);
      labels.addView(sub);
    }
    row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
    labels.setOnClickListener(v -> click.run());
    icon.setOnClickListener(v -> click.run());
    row.setOnClickListener(v -> click.run());
    row.setFocusable(true);
    return row;
  }

  public void showDirectory() {
    if (folderView != null) {
      body.addView(folderView);
      listFilter.bind(folderViewKey, folderList, folderFilterApply);
      return;
    }
    if (directoryCancel != null) directoryCancel.cancel();
    if (directoryAdapter != null) {
      directoryAdapter.close();
      directoryAdapter = null;
    }
    int token = ++folderEpoch;
    final String tree = folderTree, path = folderPath;
    LinearLayout view = column();
    folderView = view;
    TextView crumbs =
        text(
            folderLabel(tree) + (path.isEmpty() ? "" : " › " + path.replace("/", " › ")),
            13,
            muted);
    crumbs.setPadding(dp(16), dp(12), dp(16), dp(4));
    view.addView(crumbs);
    FrameLayout area = new FrameLayout(this);
    view.addView(area, new LinearLayout.LayoutParams(-1, 0, 1));
    folderList = new ListView(this);
    folderList.setFastScrollEnabled(true);
    folderList.setDivider(null);
    area.addView(folderList, new FrameLayout.LayoutParams(-1, -1));
    TextView status = empty(R.string.wait);
    area.addView(status, new FrameLayout.LayoutParams(-1, -1));
    Runnable updateStatus =
        () -> {
          if (directoryAdapter != null) {
            status.setText(
                s(
                    directoryAdapter.filter.isEmpty()
                        ? R.string.empty_directory
                        : R.string.no_files));
            status.setVisibility(directoryAdapter.getCount() == 0 ? View.VISIBLE : View.GONE);
          }
        };
    final String filterKey = listFilter.key();
    folderViewKey = filterKey;
    folderFilterApply =
        query -> {
          if (directoryAdapter == null || token != folderEpoch) return;
          DirectoryAdapter adapter = directoryAdapter;
          adapter.filter(
              query,
              () -> {
                if (adapter != directoryAdapter || token != folderEpoch) return;
                updateStatus.run();
                listFilter.published(filterKey, query);
                if (folderListState != null) {
                  folderList.onRestoreInstanceState(folderListState);
                  folderListState = null;
                }
              });
        };
    listFilter.bind(filterKey, folderList, folderFilterApply);
    body.addView(view);
    android.os.CancellationSignal cancel = new android.os.CancellationSignal();
    directoryCancel = cancel;
    folderTask =
        io.submit(
            () -> {
              try {
                DirectoryIndex index =
                    DirectoryIndex.build(
                        this,
                        storage,
                        tree,
                        path,
                        cancel,
                        n ->
                            main.post(
                                () -> {
                                  if (token == folderEpoch)
                                    status.setText(getString(R.string.files_scanned, n));
                                }));
                main.post(
                    () -> {
                      if (token != folderEpoch || isDestroyed() || cancel.isCanceled()) {
                        index.close();
                        return;
                      }
                      directoryAdapter =
                          new DirectoryAdapter(
                              this,
                              index,
                              row -> {
                                if (index.selectedCount() > 0 && !row.directory()) {
                                  index.select(row, !index.selected(row));
                                  directoryAdapter.notifyDataSetChanged();
                                } else {
                                  storage.remember(
                                      tree,
                                      path.isEmpty() ? row.name() : path + "/" + row.name(),
                                      Uri.parse(row.uri()));
                                  openEntry(row.entry());
                                }
                              },
                              row -> {
                                if (!row.directory()) {
                                  index.select(row, !index.selected(row));
                                  directoryAdapter.notifyDataSetChanged();
                                  fileActions.folderMenu(header);
                                }
                              });
                      folderList.setAdapter(directoryAdapter);
                      folderFilterApply.accept(listFilter.needle(filterKey));
                    });
              } catch (Exception e) {
                main.post(
                    () -> {
                      if (token == folderEpoch && !cancel.isCanceled()) {
                        status.setText(
                            s(
                                e instanceof SecurityException
                                    ? R.string.folder_access
                                    : R.string.folder_error));
                        status.setOnClickListener(
                            v -> {
                              folderView = null;
                              showScreen("folders");
                            });
                      }
                    });
              }
            });
  }

  public String folderLabel(String tree) {
    for (LibraryStore.Folder f : store.folders()) if (f.uri().equals(tree)) return f.name();
    return storage.name(storage.root(tree));
  }

  public void openEntry(StorageAccess.Entry entry) {
    if (entry.directory()) {
      folderListState = null;
      folderList = null;
      folderPath = folderPath.isEmpty() ? entry.name() : folderPath + "/" + entry.name();
      folderView = null;
      showScreen("folders");
    } else {
      DocRef ref = store.get(entry.uri().toString());
      if (ref == null) ref = new DocRef(entry.uri().toString());
      ref.name = entry.name();
      ref.mime = entry.mime();
      ref.tree = folderTree;
      ref.path = folderPath.isEmpty() ? entry.name() : folderPath + "/" + entry.name();
      returnScreen = "folders";
      open(ref, true, true, false);
    }
  }

  public void upFolder() {
    ++folderEpoch;
    folderView = null;
    folderList = null;
    folderListState = null;
    if (folderPath.isEmpty())
      folderTree =
          folderTree.startsWith("file:") && DeviceStorage.granted(this) ? DeviceStorage.ROOT : "";
    else folderPath = SafePaths.parent(folderPath);
    showScreen("folders");
  }

  public final ArrayDeque<String> auxiliary = new ArrayDeque<>();

  public void openAux(String target) {
    savePosition();
    auxiliary.addLast(screen);
    showScreen(target);
  }

  public void leaveAux() {
    if (screen.equals("settings")) applySettings();
    String target = auxiliary.isEmpty() ? "home" : auxiliary.removeLast();
    showScreen(target);
  }

  public String imagePreloadLabel() {
    int n = ImageSettings.preload(prefs);
    return n == 0 ? s(R.string.image_preload_none) : getString(R.string.image_preload_screens, n);
  }

  public void showSettings() {
    ScrollView scroll = new ScrollView(this);
    LinearLayout content = column();
    content.setPadding(dp(20), dp(12), dp(20), dp(24));
    scroll.addView(content);
    body.addView(scroll);
    section(content, R.string.zoom_menu);
    content.addView(
        item(s(R.string.zoom_page_settings), "", "more", () -> ZoomSettings.pages(this)));
    content.addView(
        item(s(R.string.zoom_text_settings), "", "more", () -> ZoomSettings.text(this)));
    section(content, R.string.appearance);
    String[] themes = {s(R.string.system), s(R.string.light), s(R.string.dark)};
    LinearLayout theme =
        item(
            s(R.string.theme),
            themes[prefs.getInt("theme", 0)],
            "home",
            () ->
                new AlertDialog.Builder(this)
                    .setTitle(R.string.theme)
                    .setSingleChoiceItems(
                        themes,
                        prefs.getInt("theme", 0),
                        (d, which) -> {
                          d.dismiss();
                          if (which == prefs.getInt("theme", 0)) return;
                          savePosition();
                          prefs.edit().putInt("theme", which).apply();
                          applyTheme();
                        })
                    .setNegativeButton(R.string.cancel, null)
                    .show());
    content.addView(theme);
    section(content, R.string.reading_theme);
    content.addView(
        item(
            s(R.string.reading_theme),
            s(ReadingTheme.selected(prefs).label),
            "code",
            () -> ReadingTheme.choose(this)));
    content.addView(text(s(R.string.reading_theme_desc), 14, muted));
    section(content, R.string.reading_override_section);
    for (String group : new String[] {"html", "chm", "ebooks", "office"}) {
      int title =
          switch (group) {
            case "html" -> R.string.reading_override_html;
            case "chm" -> R.string.reading_override_chm;
            case "ebooks" -> R.string.reading_override_ebooks;
            default -> R.string.reading_override_office;
          };
      toggle(
          content,
          title,
          R.string.reading_override_desc,
          ReadingTheme.key(group),
          ReadingTheme.defaultOverride(group),
          true);
    }
    section(content, R.string.viewing);
    toggle(content, R.string.javascript, R.string.javascript_desc, "javascript", true, true);
    toggle(content, R.string.network, R.string.network_desc, "network", false, true);
    toggle(content, R.string.autohide, R.string.autohide_desc, "autohide", false, false);
    section(content, R.string.images_section);
    toggle(
        content,
        R.string.video_autoplay,
        R.string.video_autoplay_desc,
        ImageSettings.AUTO_VIDEO,
        false,
        false);
    toggle(
        content,
        R.string.animation_autoplay,
        R.string.animation_autoplay_desc,
        ImageSettings.AUTO_ANIMATION,
        true,
        false);
    content.addView(
        item(
            s(R.string.image_preload),
            imagePreloadLabel(),
            "image",
            () -> {
              String[] choices = {
                s(R.string.image_preload_none),
                getString(R.string.image_preload_screens, 1),
                getString(R.string.image_preload_screens, 2),
                getString(R.string.image_preload_screens, 3)
              };
              new AlertDialog.Builder(this)
                  .setTitle(R.string.image_preload)
                  .setSingleChoiceItems(
                      choices,
                      ImageSettings.preload(prefs),
                      (dialog, which) -> {
                        prefs.edit().putInt(ImageSettings.PRELOAD, which).apply();
                        dialog.dismiss();
                        showScreen("settings");
                      })
                  .setNegativeButton(R.string.cancel, null)
                  .show();
            }));
    content.addView(text(s(R.string.image_preload_desc), 14, muted));
    section(content, R.string.files_section);
    content.addView(
        item(
            s(R.string.device_access),
            s(DeviceStorage.granted(this) ? R.string.device_access_on : R.string.device_access_off),
            "phone",
            () -> DeviceStorage.request(this)));
    section(content, R.string.ocr_section);
    content.addView(
        item(
            s(R.string.ocr_quality),
            s(OcrProfile.selected(prefs).label),
            "code",
            this::ocrQualityDialog));
    content.addView(text(s(R.string.ocr_quality_desc), 14, muted));
    content.addView(
        button(
            R.string.ocr_clear,
            () ->
                confirm(
                    s(R.string.ocr_clear),
                    s(R.string.ocr_clear_question),
                    R.string.clear,
                    this::clearOcrCache)));
    section(content, R.string.reading_progress);
    content.addView(button(R.string.reset_all_progress, () -> confirmResetProgress(true)));
    section(content, R.string.about);
    TextView about = text(aboutText(), 16, fg);
    about.setPadding(0, dp(8), 0, dp(12));
    content.addView(about);
    content.addView(button(R.string.pdf_licenses, this::showLicenses));
  }

  public void ocrQualityDialog() {
    OcrProfile[] profiles = OcrProfile.values();
    String[] labels = {s(R.string.ocr_fast), s(R.string.ocr_best)};
    new AlertDialog.Builder(this)
        .setTitle(R.string.ocr_quality)
        .setSingleChoiceItems(
            labels,
            OcrProfile.selected(prefs).ordinal(),
            (dialog, index) -> {
              dialog.dismiss();
              OcrProfile selected = profiles[index];
              prefs.edit().putString("ocr_profile", selected.id).apply();
              if (readerSession instanceof PdfReaderSession pdf) pdf.ocrProfileChanged(selected);
              if (screen.equals("settings")) {
                body.removeAllViews();
                showSettings();
              }
            })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  public void clearOcrCache() {
    if (readerSession instanceof PdfReaderSession pdf) pdf.cancelOcr();
    android.content.Context app = getApplicationContext();
    io.execute(
        () -> {
          try {
            OcrCache.clear(app);
            main.post(
                () -> {
                  if (isDestroyed()) return;
                  if (readerSession instanceof PdfReaderSession pdf) pdf.refreshOcr();
                  toast(R.string.ocr_cleared);
                });
          } catch (RuntimeException e) {
            main.post(
                () -> {
                  if (!isDestroyed()) toast(R.string.ocr_error);
                });
          }
        });
  }

  public void showLicenses() {
    try {
      String notice =
          new String(
              TextCodec.read(getAssets().open("NOTICE_PDF.txt"), 2 * 1024 * 1024),
              StandardCharsets.UTF_8);
      notice +=
          "\n\n"
              + new String(
                  TextCodec.read(getAssets().open("NOTICE_OCR.txt"), 2 * 1024 * 1024),
                  StandardCharsets.UTF_8);
      notice +=
          "\n\n"
              + new String(
                  TextCodec.read(getAssets().open("NOTICE_CHM.txt"), 2 * 1024 * 1024),
                  StandardCharsets.UTF_8);
      notice +=
          "\n\n"
              + new String(
                  TextCodec.read(getAssets().open("NOTICE_EBOOKS.txt"), 2 * 1024 * 1024),
                  StandardCharsets.UTF_8);
      notice +=
          "\n\n"
              + new String(
                  TextCodec.read(getAssets().open("NOTICE_MOBI.txt"), 2 * 1024 * 1024),
                  StandardCharsets.UTF_8);
      notice +=
          "\n\n"
              + new String(
                  TextCodec.read(getAssets().open("NOTICE_DJVU.txt"), 2 * 1024 * 1024),
                  StandardCharsets.UTF_8);
      notice +=
          "\n\n"
              + new String(
                  TextCodec.read(getAssets().open("NOTICE_IMAGES.txt"), 2 * 1024 * 1024),
                  StandardCharsets.UTF_8);
      notice +=
          "\n\n"
              + new String(
                  TextCodec.read(getAssets().open("NOTICE_VIDEO.txt"), 2 * 1024 * 1024),
                  StandardCharsets.UTF_8);
      notice +=
          "\n\n"
              + new String(
                  TextCodec.read(getAssets().open("NOTICE_WORD.txt"), 2 * 1024 * 1024),
                  StandardCharsets.UTF_8);
      for (String asset :
          new String[] {"NOTICE_OFFICE.txt", "NOTICE_COMICS.txt", "NOTICE_MARKDOWN.txt"})
        notice +=
            "\n\n"
                + new String(
                    TextCodec.read(getAssets().open(asset), 2 * 1024 * 1024),
                    StandardCharsets.UTF_8);
      TextView text = text(notice, 14, fg);
      text.setTextIsSelectable(true);
      text.setPadding(dp(20), dp(16), dp(20), dp(24));
      ScrollView scroll = new ScrollView(this);
      scroll.addView(text);
      new AlertDialog.Builder(this)
          .setTitle(R.string.pdf_licenses)
          .setView(scroll)
          .setPositiveButton(R.string.close, null)
          .show();
    } catch (IOException e) {
      toast(R.string.open_error);
    }
  }

  public void section(LinearLayout parent, int label) {
    TextView t = text(s(label), 13, accent);
    t.setTypeface(null, android.graphics.Typeface.BOLD);
    t.setPadding(0, dp(20), 0, dp(8));
    parent.addView(t);
  }

  public void toggle(
      LinearLayout parent, int label, int desc, String key, boolean fallback, boolean reload) {
    LinearLayout block = column();
    block.setPadding(0, dp(8), 0, dp(16));
    Switch toggle = new Switch(this);
    toggle.setText(s(label));
    toggle.setTextColor(fg);
    toggle.setTextSize(16);
    toggle.setMinHeight(dp(48));
    toggle.setChecked(prefs.getBoolean(key, fallback));
    block.addView(toggle, new LinearLayout.LayoutParams(-1, -2));
    block.addView(text(s(desc), 13, muted));
    parent.addView(block);
    toggle.setOnCheckedChangeListener(
        (b, on) -> {
          savePosition();
          prefs.edit().putBoolean(key, on).apply();
          if (reload) {
            settingsReload = true;
            server.network = prefs.getBoolean("network", false);
            ServiceWorkerController.getInstance()
                .getServiceWorkerWebSettings()
                .setBlockNetworkLoads(!server.network);
            ++loadEpoch;
            ++sourceEpoch;
            if (loadTask != null) loadTask.cancel(true);
            if (sourceTask != null) sourceTask.cancel(true);
            if (sourceConnection != null) sourceConnection.disconnect();
            detachFinder();
            pageHost.removeAllViews();
            closeReader();
          }
        });
  }

  public void applySettings() {
    if (!pendingRemote.isEmpty() && prefs.getBoolean("network", false)) {
      String remote = pendingRemote;
      pendingRemote = "";
      settingsReload = false;
      openUri(Uri.parse(remote), "text/html");
      return;
    }
    pendingRemote = "";
    if (settingsReload && current != null) {
      settingsReload = false;
      open(current.copy(), false, false, false);
    }
  }

  public void applyTheme() {
    savePosition();
    dark = isDark();
    setTheme(dark ? R.style.AppThemeDark : R.style.AppTheme);
    detachFinder();
    closeReader();
    if (code != null) {
      code.destroy();
      code = null;
    }
    folderView = null;
    ready = false;
    DocRef ref = current == null ? null : current.copy();
    String destination = screen;
    build();
    if (ref != null) open(ref, false, false, false);
    showScreen(destination);
    settingsReload = false;
  }

  @Override
  public void onWindowFocusChanged(boolean focused) {
    super.onWindowFocusChanged(focused);
    if (focused) display.systemBars();
  }

  public void confirmResetProgress(boolean all) {
    confirm(
        s(all ? R.string.reset_all_progress : R.string.reset_document_progress),
        s(all ? R.string.reset_all_progress_question : R.string.reset_document_progress_question),
        R.string.clear,
        () -> resetProgress(all));
  }

  public void resetProgress(boolean all) {
    savePosition();
    boolean resetCurrent = current != null && (!all || current.readingDocument());
    if (resetCurrent) {
      main.removeCallbacks(persist);
      closeReader();
      if (code != null) {
        WrapTransition.cancel(code);
        code.destroy();
        code = null;
      }
      sourceReady = false;
      current.clearProgress();
    }
    for (DocRef entry : navigation.entries)
      if (all ? entry.readingDocument() : current != null && entry.id().equals(current.id()))
        entry.clearProgress();
    store.clearProgress(all ? null : current.id());
    if (resetCurrent) {
      store.save(current);
      navigation.update(current);
      if (screen.equals("settings")) settingsReload = true;
      else open(current.copy(), false, false, true);
    }
    toast(R.string.progress_reset);
  }

  public void showHelp() {
    ScrollView scroll = new ScrollView(this);
    LinearLayout content = column();
    content.setPadding(dp(24), dp(24), dp(24), dp(32));
    TextView heading = text("404reader", 28, fg);
    heading.setTypeface(null, android.graphics.Typeface.BOLD);
    content.addView(heading);
    TextView tagline = text(s(R.string.tagline), 16, accent);
    tagline.setPadding(0, dp(6), 0, dp(24));
    content.addView(tagline);
    TextView help = text(s(R.string.help_body), 16, fg);
    help.setLineSpacing(dp(3), 1);
    help.setTextIsSelectable(true);
    content.addView(help);
    scroll.addView(content);
    body.addView(scroll);
  }

  @Override
  public void onBackPressed() {
    if (screen.equals("settings") || screen.equals("help")) {
      leaveAux();
      return;
    }
    if (listFilter.back()) return;
    if (screen.equals("folders") && !folderTree.isEmpty()) {
      upFolder();
      return;
    }
    if (screen.equals("bookmarks") && !bookmarkLibrary.document.isEmpty()) {
      bookmarkLibrary.up();
      return;
    }
    if (!screen.equals("home")) {
      returnScreen = "";
      showScreen("home");
      return;
    }
    if (readerSession != null && readerSession.dismissTransientUI()) return;
    if (display.active()) {
      display.set(false);
      return;
    }
    if (finding || (!standalone && sourceOpen) || panelsHidden) {
      closeSearch();
      if (!standalone) closeSource();
      hidePanels(false);
      return;
    }
    if (canMoveInDocument(-1)) {
      moveInDocument(-1);
      return;
    }
    if (navigation.canMove(-1)) {
      moveDocumentHistory(-1);
      return;
    }
    if (!returnScreen.isEmpty()) {
      String previous = returnScreen;
      returnScreen = "";
      showScreen(previous);
      return;
    }
    super.onBackPressed();
  }

  @Override
  protected void onSaveInstanceState(Bundle out) {
    savePosition();
    out.putString("current", current == null ? "" : current.id());
    out.putBoolean("source", sourceOpen);
    out.putBoolean("expanded", expanded);
    out.putBoolean("hidden", panelsHidden);
    out.putBoolean("fullscreen", display.full);
    out.putBoolean("finding", finding);
    out.putBoolean("searchCode", searchCode);
    out.putString("query", query);
    out.putString("bookmarkBook", bookmarkLibrary.document);
    out.putString("tree", folderTree);
    out.putString("path", folderPath);
    listFilter.save(out);
    out.putString("return", returnScreen);
    navigation.save(out);
    super.onSaveInstanceState(out);
  }

  @Override
  public void onConfigurationChanged(Configuration configuration) {
    savePosition();
    super.onConfigurationChanged(configuration);
    if (isDark() != dark) applyTheme();
    else updateHeader();
  }

  @Override
  public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
    super.onRequestPermissionsResult(request, permissions, grants);
    if (request == 31) {
      deviceAccess = DeviceStorage.granted(this);
      folderView = null;
      if (screen.equals("folders") || screen.equals("settings")) showScreen(screen);
    }
  }

  @Override
  protected void onResume() {
    super.onResume();
    resumed = true;
    boolean grant = DeviceStorage.granted(this);
    if (grant != deviceAccess) {
      deviceAccess = grant;
      storage.invalidate();
      DirectoryIndex.invalidate();
      folderView = null;
      if (!grant && (folderTree.startsWith("file:") || folderTree.equals(DeviceStorage.ROOT))) {
        folderTree = "";
        folderPath = "";
      }
      if (screen.equals("folders") || screen.equals("settings")) showScreen(screen);
    }
    if (readerSession instanceof ImageReaderSession images) images.active(screen.equals("home"));
  }

  @Override
  protected void onPause() {
    resumed = false;
    if (readerSession instanceof ImageReaderSession images) images.active(false);
    super.onPause();
  }

  @Override
  protected void onStop() {
    savePosition();
    if (readerSession instanceof ImageReaderSession images) images.active(false);
    super.onStop();
  }

  @Override
  protected void onDestroy() {
    ++loadEpoch;
    ++sourceEpoch;
    ++folderEpoch;
    main.removeCallbacksAndMessages(null);
    if (sourceConnection != null) sourceConnection.disconnect();
    if (directoryCancel != null) directoryCancel.cancel();
    if (directoryAdapter != null) directoryAdapter.close();
    if (fileActions != null) fileActions.close();
    io.shutdownNow();
    closeReader();
    if (code != null) code.destroy();
    store.close();
    super.onDestroy();
  }
}
