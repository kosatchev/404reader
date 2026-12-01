package app.reader404;

import app.reader404.formats.BookContent;
import app.reader404.formats.ChmBook;
import app.reader404.formats.DjvuEngine;
import app.reader404.formats.OcrCache;
import app.reader404.formats.OcrModels;
import app.reader404.formats.OcrPdfEngine;
import app.reader404.formats.OcrProfile;
import app.reader404.formats.PdfEngine;
import app.reader404.formats.PdfMargins;
import app.reader404.formats.PdfReadMode;
import app.reader404.formats.PdfiumEngine;
import app.reader404.library.BookmarkStore;
import app.reader404.library.LibraryStore;
import app.reader404.media.ImageCodec;
import app.reader404.media.ImageSettings;
import app.reader404.reader.DocumentKind;
import app.reader404.reader.DocumentLoader;
import app.reader404.storage.DirectoryIndex;
import app.reader404.storage.DocRef;
import app.reader404.storage.StorageAccess;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.view.*;
import android.webkit.WebView;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Runs against the real Android WebView and the debug-only SAF fixture provider. */
public final class AcceptanceRunner extends Instrumentation {
  public MainActivity a;
  public int passed;
  public String suite = "";
  public final StringBuilder report = new StringBuilder();
  public String tree;
  public String fixtureAuthority;

  public interface Check {
    public void run() throws Exception;
  }

  public interface Condition {
    public boolean get() throws Exception;
  }

  @Override
  public void onCreate(Bundle args) {
    super.onCreate(args);
    fixtureAuthority = getTargetContext().getPackageName() + ".fixtures";
    tree = "content://" + fixtureAuthority + "/tree/root%2Fsite";
    if (args != null) suite = args.getString("suite", "");
    start();
  }

  public void ui(Runnable r) {
    AtomicReference<Throwable> error = new AtomicReference<>();
    runOnMainSync(
        () -> {
          try {
            r.run();
          } catch (Throwable e) {
            error.set(e);
          }
        });
    if (error.get() != null) throw new AssertionError(error.get());
  }

  public void check(boolean b, String reason) {
    if (!b) throw new AssertionError(reason);
  }

  public void until(Condition c) throws Exception {
    long end = System.currentTimeMillis() + 60000;
    while (System.currentTimeMillis() < end) {
      if (c.get()) return;
      Thread.sleep(100);
    }
    throw new AssertionError("Timed out waiting for UI");
  }

  public boolean state(java.util.function.BooleanSupplier c) {
    AtomicBoolean b = new AtomicBoolean();
    ui(() -> b.set(c.getAsBoolean()));
    return b.get();
  }

  public void step(String name, Check c) throws Exception {
    c.run();
    passed++;
    String line = "PASS " + passed + " " + name + "\n";
    report.append(line);
    Bundle b = new Bundle();
    b.putString("stream", line);
    sendStatus(0, b);
  }

  public String js(String expression) throws Exception {
    CountDownLatch latch = new CountDownLatch(1);
    AtomicReference<String> value = new AtomicReference<>();
    ui(
        () ->
            a.page.evaluateJavascript(
                expression,
                v -> {
                  value.set(v);
                  latch.countDown();
                }));
    check(latch.await(30, TimeUnit.SECONDS), "JS callback");
    return value.get();
  }

  public void jsTrue(String expr) throws Exception {
    until(() -> "true".equals(js(expr)));
  }

  public DocRef ref(String path) throws Exception {
    Uri uri = a.storage.resolve(tree, path);
    DocRef r = new DocRef(uri.toString());
    r.tree = tree;
    r.path = path;
    r.name = a.storage.name(uri);
    r.mime = a.storage.mime(uri);
    return r;
  }

  public void open(String path) throws Exception {
    DocRef r = ref(path);
    ui(() -> a.open(r, true, true, false));
    until(() -> state(() -> a.ready && a.current.id().equals(r.id())));
  }

  public void source() throws Exception {
    ui(
        () -> {
          if (!a.sourceOpen) a.toggleSource();
        });
    until(() -> state(() -> a.sourceReady));
  }

  public void search(String query, boolean code) throws Exception {
    ui(
        () -> {
          a.startSearch(code);
          a.searchInput.setText(query);
        });
    until(() -> state(() -> !a.busySearch && a.searchCount.getText().length() > 0));
  }

  public void dismissDialog() throws Exception {
    sendKeySync(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
    sendKeySync(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
    Thread.sleep(200);
  }

  public boolean hasText(View v, String text) {
    if (v instanceof TextView t && t.getText().toString().contains(text)) return true;
    if (v instanceof android.view.ViewGroup g)
      for (int i = 0; i < g.getChildCount(); i++) if (hasText(g.getChildAt(i), text)) return true;
    return false;
  }

  public Switch findSwitch(View v, String text) {
    if (v instanceof Switch s && s.getText().toString().equals(text)) return s;
    if (v instanceof android.view.ViewGroup g)
      for (int i = 0; i < g.getChildCount(); i++) {
        Switch result = findSwitch(g.getChildAt(i), text);
        if (result != null) return result;
      }
    return null;
  }

  public void imageTests() throws Exception {
    File directory = new File(a.getFilesDir(), "fixtures/images");
    String[] fixtures = {
      "1.png",
      "2.jpg",
      "11.bmp",
      "12.webp",
      "13.avif",
      "14-rotated.jpg",
      "15.gif",
      "16-animated.webp",
      "17.apng",
      "18-rainbow.heic",
      "20-raw.tiff",
      "20-lzw.tiff",
      "20-deflate.tiff",
      "20-packbits.tiff",
      "20-jpeg.tiff",
      "21-fax.tif",
      "22-palette.tiff",
      "23-alpha.tiff",
      "24-orientation-6.tiff",
      "30.svg",
      "31.svgz"
    };
    for (String filename : fixtures)
      step(
          "Image codec " + filename,
          () -> {
            File file = new File(directory, filename);
            ImageCodec codec = new ImageCodec(a, a.storage);
            ImageCodec.Metadata metadata = codec.inspect(Uri.fromFile(file), filename);
            ImageCodec.Raster raster =
                codec.decode(Uri.fromFile(file), metadata, new RectF(0, 0, 1, 1), 200000);
            check(
                raster.bitmap().getWidth() > 0 && raster.bitmap().getHeight() > 0,
                "decoded pixels");
            check(
                (long) raster.bitmap().getWidth() * raster.bitmap().getHeight() <= 200000,
                "bounded output");
            raster.bitmap().recycle();
          });
    step(
        "Opening an image automatically creates a naturally sorted album",
        () -> {
          ui(() -> a.openUri(Uri.fromFile(new File(directory, "2.jpg")), "image/jpeg"));
          until(
              () ->
                  state(
                      () ->
                          a.ready
                              && a.readerSession instanceof ImageReaderSession
                              && ((ImageReaderSession) a.readerSession).index != null));
          ImageReaderSession images = (ImageReaderSession) a.readerSession;
          check(images.index.image(0).name().equals("1.png"), "1 first");
          check(images.index.image(1).name().equals("2.jpg"), "2 before 11");
          check(images.index.image(2).name().equals("11.bmp"), "11 after 2");
          ui(
              () -> {
                check(a.sourceButton.getVisibility() == View.GONE, "source hidden");
                images.canvas.setMode(PdfReadMode.PAGED);
                images.go(1);
              });
          until(() -> state(() -> images.poster(1) != null));
          ui(
              () -> {
                images.canvas.setZoom(
                    2, images.canvas.getWidth() / 2f, images.canvas.getHeight() / 2f);
                check(images.poster(1) != null, "poster survives zoom");
                images.canvas.setZoom(.2f, 100, 100);
                check(images.canvas.grid(), "inline thumbnails");
              });
        });
    step(
        "Only the central GIF animates and background pauses it",
        () -> {
          ImageReaderSession images = (ImageReaderSession) a.readerSession;
          int gif =
              images.index.imagePosition(Uri.fromFile(new File(directory, "15.gif")).toString());
          ui(
              () -> {
                images.canvas.setZoom(1, 0, 0);
                images.canvas.setMode(PdfReadMode.PAGED);
                images.go(gif);
              });
          until(() -> state(() -> images.animation != null));
          ui(
              () -> {
                check(images.animationPage == gif, "central image owns decoder");
                images.active(false);
                check(images.animation == null, "stopped in background");
                images.active(true);
                images.go(0);
              });
          until(() -> state(() -> images.canvas.currentPage() == 0));
          ui(() -> check(images.animation == null, "static center stops other GIFs"));
        });
    step(
        "Preload preference applies without reopening the image",
        () -> {
          ui(
              () -> {
                a.prefs.edit().putInt(ImageSettings.PRELOAD, 3).apply();
                ImageReaderSession images = (ImageReaderSession) a.readerSession;
                images.canvas.invalidate();
                check(ImageSettings.preload(a.prefs) == 3, "three screen margins");
                a.prefs.edit().putInt(ImageSettings.PRELOAD, 0).apply();
              });
        });
  }

  @Override
  public void onStart() {
    Bundle result = new Bundle();
    try {
      if ("pdf-open".equals(suite)) {
        pdfOpenTests();
        report.append("Completed " + passed + " PDF opening scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      a =
          (MainActivity)
              startActivitySync(
                  new Intent(getTargetContext(), MainActivity.class)
                      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      android.content.pm.PackageInfo web = WebView.getCurrentWebViewPackage();
      report.append(
          "Android "
              + Build.VERSION.RELEASE
              + " API "
              + Build.VERSION.SDK_INT
              + "; WebView "
              + (web == null ? "unknown" : web.versionName)
              + "\n");
      if ("images".equals(suite)) {
        imageTests();
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("djvu".equals(suite)) {
        djvuTests();
        report.append("Completed " + passed + " DjVu scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("kindle".equals(suite)) {
        kindleTests();
        report.append("Completed " + passed + " Kindle scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("books".equals(suite)) {
        bookTests();
        kindleTests();
        report.append("Completed " + passed + " book scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("chm".equals(suite)) {
        chmTests();
        report.append("Completed " + passed + " CHM device scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      step(
          "First launch, four sections and offline defaults",
          () ->
              ui(
                  () -> {
                    check(a.bottom.getChildCount() == 4, "four tabs");
                    check(!a.prefs.getBoolean("network", false), "network disabled");
                    check(!a.prefs.getBoolean("autohide", false), "autohide disabled");
                    check(a.current == null, "empty welcome");
                  }));
      step(
          "SAF tree stored once and children resolved",
          () -> {
            ui(
                () -> {
                  a.store.folder(tree, "Test site");
                  a.store.folder(tree, "Test site");
                  check(a.store.folders().size() == 1, "deduplicated root");
                });
            check(
                a.storage.children(tree, "").stream().anyMatch(e -> e.name().equals("index.html")),
                "provider list");
          });
      step(
          "HTML with local CSS, image and script",
          () -> {
            open("index.html");
            jsTrue(
                "getComputedStyle(document.getElementById('banner')).color==='rgb(19, 105, 84)' &&"
                    + " document.getElementById('local-image').naturalWidth===1 &&"
                    + " document.getElementById('script-status').textContent==='script ran'");
          });
      step(
          "UTF-8 name with spaces and parent-relative resources",
          () -> {
            js("document.getElementById('next').click()");
            until(() -> state(() -> a.ready && a.current.name.equals("кириллица с пробелом.html")));
            jsTrue("document.getElementById('local-image').naturalWidth===1");
            js("document.getElementById('parent').click()");
            until(() -> state(() -> a.ready && a.current.name.equals("index.html")));
          });
      step(
          "System document route remains separate from header history",
          () -> {
            ui(() -> a.moveDocumentHistory(-1));
            until(() -> state(() -> a.ready && a.current.name.equals("кириллица с пробелом.html")));
            ui(() -> a.moveDocumentHistory(1));
            until(() -> state(() -> a.ready && a.current.name.equals("index.html")));
          });
      step(
          "Page search counts case-insensitive matches",
          () -> {
            search("needle", false);
            ui(() -> check(a.searchTotal == 3, "three visible matches, got " + a.searchTotal));
            ui(() -> a.finder.next(true));
            until(() -> state(() -> a.searchCurrent == 2));
          });
      step(
          "Rapid search discards stale counts",
          () -> {
            ui(
                () -> {
                  a.searchInput.setText("Needle");
                  a.searchInput.setText("no-such-phrase");
                });
            until(
                () ->
                    state(
                        () ->
                            !a.busySearch
                                && a.searchCount.getText().length() > 0
                                && a.searchTotal == 0));
            ui(() -> a.closeSearch());
          });
      step(
          "Lazy inspector and source-only search",
          () -> {
            check(!state(() -> a.sourceReady), "source not prepared in advance");
            source();
            search("source-only-marker", true);
            ui(() -> check(a.searchTotal == 1, "one source match"));
            ui(() -> a.closeSearch());
          });
      step(
          "Complete source clipboard",
          () ->
              ui(
                  () -> {
                    a.copySource();
                    android.content.ClipboardManager cm =
                        (android.content.ClipboardManager)
                            a.getSystemService(Context.CLIPBOARD_SERVICE);
                    check(
                        cm.getPrimaryClip().getItemAt(0).getText().toString().equals(a.sourceText),
                        "full original source");
                  }));
      step(
          "Expanded inspector, rotation and single Back",
          () -> {
            ui(
                () -> {
                  a.expanded = true;
                  a.sourceLayout();
                  a.hidePanels(true);
                  a.setRequestedOrientation(
                      android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
                });
            Thread.sleep(1000);
            ui(
                () -> {
                  check(a.expanded && a.sourceOpen, "retained inspector");
                  a.onBackPressed();
                  check(!a.sourceOpen && !a.finding && !a.panelsHidden, "ordinary view");
                  a.setRequestedOrientation(
                      android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                });
          });
      step(
          "Bookmark/history deduplication and independent deletion",
          () ->
              ui(
                  () -> {
                    a.store.places.add(
                        a.current, "Place", "", BookmarkStore.kind(a.current), false, 0, -1);
                    a.store.places.add(
                        a.current, "Place", "", BookmarkStore.kind(a.current), false, 0, -1);
                    a.store.visited(a.current);
                    a.store.visited(a.current);
                    check(a.store.documents(false).size() == 1, "one bookmark");
                    check(
                        a.store.documents(true).stream()
                                .filter(r -> r.id().equals(a.current.id()))
                                .count()
                            == 1,
                        "one history entry");
                    a.store.remove("history", a.current.id());
                    check(a.store.places.contains(a.current), "bookmark retained");
                    check(a.store.get(a.current.id()) != null, "position retained");
                  }));
      step(
          "Folder filtering and file management formats",
          () -> {
            ui(
                () -> {
                  a.folderTree = tree;
                  a.folderPath = "";
                  a.folderView = null;
                  a.showScreen("folders");
                });
            until(() -> state(() -> a.directoryAdapter != null));
            DirectoryIndex listing = a.directoryAdapter.index;
            check(listing.window(0, 1, false, "", null).get(0).directory(), "directories first");
            check(listing.filteredCount("unknown.bin") == 1, "all regular files can be managed");
            ui(
                () -> {
                  a.listFilter.open();
                  a.listFilter.input.setText("INDEX");
                });
            until(() -> state(() -> a.folderList.getAdapter().getCount() == 1));
            ui(
                () -> {
                  a.onBackPressed();
                  check(a.listFilter.query().isEmpty(), "Back clears filter");
                  a.showScreen("home");
                });
          });
      step(
          "Cancelled picker preserves state",
          () -> {
            String id = a.current.id();
            ui(
                () -> {
                  a.showScreen("bookmarks");
                  a.onActivityResult(MainActivity.FILE_PICK, Activity.RESULT_CANCELED, null);
                  check(a.screen.equals("bookmarks") && a.current.id().equals(id), "cancel");
                  a.showScreen("home");
                });
          });
      step(
          "JavaScript off preserves search and source tools",
          () -> {
            ui(
                () -> {
                  a.openAux("settings");
                  findSwitch(a.body, a.s(R.string.javascript)).setChecked(false);
                  a.leaveAux();
                });
            until(
                () ->
                    state(
                        () ->
                            a.ready
                                && a.page != null
                                && !a.page.getSettings().getJavaScriptEnabled()));
            search("script off", false);
            ui(() -> check(a.searchTotal == 1, "document script disabled"));
            ui(() -> a.closeSearch());
            source();
            search("source-only-marker", true);
            ui(
                () -> {
                  check(a.searchTotal == 1, "source search remains");
                  a.closeSearch();
                  a.closeSource();
                });
          });
      step(
          "Standalone CSS, JS, JSON, TXT and empty file",
          () -> {
            for (String p :
                new String[] {
                  "assets/style.css", "assets/main.js", "sample.json", "sample.txt", "empty.txt"
                }) {
              open(p);
              if (p.endsWith(".txt")) {
                ui(
                    () ->
                        check(
                            a.readerSession instanceof BookReaderSession && !a.standalone,
                            "TXT reader"));
                source();
              } else {
                until(() -> state(() -> a.sourceReady));
                ui(() -> check(a.standalone && a.expanded && a.page == null, "text-only view"));
              }
              if (p.equals("empty.txt")) ui(() -> check(a.sourceText.isEmpty(), "empty valid"));
            }
          });
      step(
          "XML, XHTML and SVG render and expose source",
          () -> {
            ui(() -> a.prefs.edit().putBoolean("javascript", true).apply());
            for (String p : new String[] {"sample.xml", "sample.xhtml"}) {
              open(p);
              source();
              ui(
                  () ->
                      check(!a.standalone && !a.sourceText.isEmpty(), "rendered plus source " + p));
              ui(() -> a.closeSource());
            }
          });
      step(
          "UTF-8 BOM, UTF-16 BOM, Windows-1251",
          () -> {
            for (String p : new String[] {"utf8-bom.html", "utf16.html", "windows1251.html"}) {
              open(p);
              source();
              ui(() -> check(a.sourceText.contains("Привет"), "Cyrillic " + p));
              ui(() -> a.closeSource());
            }
          });
      step(
          "Position survives help and reopening",
          () -> {
            open("index.html");
            ui(() -> a.page.scrollTo(0, 1500));
            Thread.sleep(300);
            ui(
                () -> {
                  a.savePosition();
                  check(a.current.y > 0, "saved position");
                  a.openAux("help");
                  a.leaveAux();
                  check(a.page.getScrollY() > 0, "help retains position");
                });
            DocRef saved = a.store.get(a.current.id());
            ui(() -> a.open(saved, false, false, false));
            until(() -> state(() -> a.ready));
            Thread.sleep(500);
            ui(() -> check(a.page.getScrollY() > 500, "restored position"));
          });
      step(
          "Cancelled source stays closed",
          () -> {
            ui(
                () -> {
                  a.toggleSource();
                  a.closeSource();
                });
            Thread.sleep(700);
            ui(() -> check(!a.sourceOpen && !a.sourceReady, "source cancellation"));
          });
      step(
          "Two fast opens respect latest action",
          () -> {
            DocRef first = ref("index.html"), second = ref("sample.txt");
            ui(
                () -> {
                  a.open(first, true, true, false);
                  a.open(second, true, true, false);
                });
            until(() -> state(() -> a.ready && a.current.name.equals("sample.txt")));
            Thread.sleep(500);
            source();
            ui(() -> check(a.sourceText.startsWith("Plain text"), "latest source"));
          });
      step(
          "Large TXT uses bounded reading parts",
          () -> {
            open("long.txt");
            ui(
                () ->
                    check(
                        ((BookReaderSession) a.readerSession).book.chapters.size() > 1,
                        "TXT split into parts"));
            source();
            ui(() -> check(a.sourceText.length() <= 60000, "bounded chapter source"));
          });
      step(
          "TXT above the old source limit remains readable",
          () -> {
            open("too-large.txt");
            ui(
                () ->
                    check(
                        a.ready && a.readerSession instanceof BookReaderSession,
                        "large TXT opens"));
            source();
            ui(
                () ->
                    check(
                        a.sourceReady && a.sourceText.length() <= 60000,
                        "large source is read by part"));
            open("index.html");
            ui(() -> a.closeSource());
          });
      step(
          "Single-file dependency hint and matching folder grant",
          () -> {
            DocRef r = ref("index.html");
            r.tree = "";
            r.path = "";
            ui(
                () -> {
                  a.store.remove("folders", tree);
                  a.open(r, true, true, false);
                });
            until(() -> state(() -> a.ready && a.hint.getVisibility() == View.VISIBLE));
            ui(
                () -> {
                  a.attachFolder = true;
                  a.onActivityResult(
                      MainActivity.TREE_PICK,
                      Activity.RESULT_OK,
                      new Intent()
                          .setData(Uri.parse(tree))
                          .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                });
            until(() -> state(() -> a.ready && a.current.tree.equals(tree)));
            jsTrue("document.getElementById('local-image').naturalWidth===1");
          });
      step(
          "Invalid MHTML and ordinary email do not enter history",
          () -> {
            int before = a.store.documents(true).size();
            for (String path : new String[] {"broken.mhtml", "mail.mht"}) {
              Uri uri = archiveUri(path);
              ui(() -> a.openUri(uri, "multipart/related"));
              Thread.sleep(700);
              dismissDialog();
            }
            check(a.store.documents(true).size() == before, "no invalid history");
          });
      step(
          "Python MIME MHTML: text, embedded style and image offline",
          () -> {
            ui(() -> a.openUri(archiveUri("python-mime.mhtml"), "multipart/related"));
            until(() -> state(() -> a.ready && a.archive));
            jsTrue(
                "document.body.innerText.includes('Archive text') &&"
                    + " document.getElementById('local-image').naturalWidth===1 &&"
                    + " getComputedStyle(document.getElementById('banner')).color==='rgb(19, 105,"
                    + " 84)'");
            source();
            ui(
                () -> {
                  check(
                      a.sourceText.contains("multipart/related")
                          && a.sourceText.contains("Content-Location"),
                      "raw MIME source");
                  a.closeSource();
                });
          });
      step(
          "WebView saveWebArchive MHTML: text, style, image offline",
          () -> {
            open("index.html");
            ui(() -> a.closeSource());
            File file = new File(a.getFilesDir(), "webview-produced.mht");
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<String> value = new AtomicReference<>();
            ui(
                () ->
                    a.page.saveWebArchive(
                        file.getAbsolutePath(),
                        false,
                        p -> {
                          value.set(p);
                          done.countDown();
                        }));
            check(done.await(60, TimeUnit.SECONDS) && value.get() != null, "created archive");
            ui(() -> a.openUri(Uri.fromFile(file), "multipart/related"));
            until(() -> state(() -> a.ready && a.archive && a.current.name.equals(file.getName())));
            jsTrue(
                "document.body.innerText.includes('Offline documentation') &&"
                    + " document.getElementById('local-image').naturalWidth===1 &&"
                    + " getComputedStyle(document.getElementById('banner')).color==='rgb(19, 105,"
                    + " 84)'");
          });
      step("Network policy blocks external resources, fetch and WebSocket", this::networkTest);
      step(
          "Blocked external web link preserves history",
          () -> {
            int before = a.store.documents(true).size();
            ui(() -> a.openUri(Uri.parse("https://example.invalid/offline"), "text/html"));
            Thread.sleep(300);
            dismissDialog();
            check(a.store.documents(true).size() == before, "blocked link not recorded");
          });
      step(
          "History clearing keeps bookmark, document and position",
          () ->
              ui(
                  () -> {
                    a.store.places.add(
                        a.current, "Place", "", BookmarkStore.kind(a.current), false, 0, -1);
                    a.store.clearHistory();
                    a.openAux("help");
                    a.leaveAux();
                    check(a.store.documents(true).isEmpty(), "history stays empty");
                    check(a.store.places.contains(a.current), "bookmark retained");
                    check(a.store.get(a.current.id()) != null, "position retained");
                  }));
      step(
          "Cold activity restart restores document and preferences",
          () -> {
            String id = a.current.id();
            ui(() -> a.finish());
            until(() -> a.isDestroyed());
            a =
                (MainActivity)
                    startActivitySync(
                        new Intent(getTargetContext(), MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            until(() -> state(() -> a.ready && a.current.id().equals(id)));
            ui(
                () ->
                    check(
                        !a.prefs.getBoolean("network", false) && !a.store.folders().isEmpty(),
                        "persistent preferences"));
          });
      step(
          "Rendered page survives oversized inspector source",
          () -> {
            open("too-large.html");
            ui(
                () -> {
                  if (!a.sourceOpen) a.toggleSource();
                });
            until(() -> state(() -> hasText(a.sourceHost, a.s(R.string.source_limit))));
            ui(
                () -> {
                  check(a.ready && a.page != null && !a.sourceReady, "page remains readable");
                  a.closeSource();
                });
          });
      step(
          "Three themes preserve reading",
          () -> {
            for (int theme : new int[] {1, 2, 0}) {
              ui(
                  () -> {
                    a.prefs.edit().putInt("theme", theme).apply();
                    a.applyTheme();
                  });
              until(() -> state(() -> a.ready && a.page != null));
              ui(() -> check(a.dark == a.isDark(), "theme applied"));
            }
          });
      pdfTests();
      ocrTests();
      chmTests();
      bookTests();
      kindleTests();
      djvuTests();
      report.append("Completed " + passed + " device scenarios.\n");
      result.putString("stream", report.toString());
      writeReport();
      finish(Activity.RESULT_OK, result);
    } catch (Throwable e) {
      report.append("FAIL " + e + "\n");
      StringWriter stack = new StringWriter();
      e.printStackTrace(new PrintWriter(stack));
      report.append(stack);
      result.putString("stream", report.toString());
      result.putString("shortMsg", e.toString());
      writeReport();
      finish(Activity.RESULT_CANCELED, result);
    }
  }

  public void chmOpen(String name) throws Exception {
    Uri uri = DocumentsContract.buildDocumentUri(fixtureAuthority, "root/chm/" + name);
    ui(() -> a.openUri(uri, "application/vnd.ms-htmlhelp"));
    until(() -> state(() -> a.ready && a.readerSession instanceof ChmReaderSession));
  }

  public void chmTests() throws Exception {
    step(
        "CHM SAF, Windows-1251, CSS and image in real WebView",
        () -> {
          ui(
              () ->
                  a.prefs
                      .edit()
                      .putBoolean("javascript", true)
                      .putBoolean("network", false)
                      .apply());
          chmOpen("manual-cp1251.chm");
          jsTrue(
              "document.body.innerText.includes('Москва') && document.images[0].naturalWidth > 0 &&"
                  + " getComputedStyle(document.body).color === 'rgb(35, 48, 71)'");
          ui(() -> check(a.current.title.equals("Контрольная книга 404"), "Russian metadata"));
        });
    step(
        "CHM contents, index and relative Cyrillic anchor",
        () -> {
          ui(
              () -> {
                ChmReaderSession r = (ChmReaderSession) a.readerSession;
                check(
                    r.book.contents.size() == 2 && r.book.index.size() == 1,
                    "contents and keyword index");
              });
          js("document.querySelector('a').click()");
          until(() -> state(() -> a.ready && a.current.chmPath.endsWith("Глава два.htm")));
          jsTrue("location.hash === '#term' && document.body.innerText.includes('Вторая глава')");
        });
    step(
        "CHM chapter source and local back/forward",
        () -> {
          source();
          ui(() -> check(a.sourceText.contains("ms-its:manual.chm"), "original chapter HTML"));
          ui(
              () -> {
                a.closeSource();
                a.moveInDocument(-1);
              });
          until(() -> state(() -> a.ready && a.current.chmPath.equals("/index.htm")));
          ui(() -> a.moveInDocument(1));
          until(() -> state(() -> a.ready && a.current.chmPath.endsWith("Глава два.htm")));
        });
    step(
        "CHM bookmarks and opening container resumes chapter",
        () -> {
          ui(
              () -> {
                a.savePosition();
                a.store.places.add(a.current, "Chapter", "", "text", false, 0, -1);
              });
          chmOpen("manual-cp1251.chm");
          ui(
              () -> {
                check(a.current.chmPath.endsWith("Глава два.htm"), "chapter restored");
                check(a.store.places.list(a.current).size() == 1, "chapter bookmark");
              });
        });
    step(
        "CHM whole book search and WebView highlighting",
        () -> {
          ui(
              () -> {
                ChmReaderSession r = (ChmReaderSession) a.readerSession;
                r.searchDialog();
                r.bookQuery.setText("МОСКВА");
              });
          until(
              () ->
                  state(
                      () -> {
                        ChmReaderSession r = (ChmReaderSession) a.readerSession;
                        return !r.indexing && r.results.size() == 2;
                      }));
          ui(() -> ((ChmReaderSession) a.readerSession).searchResults.performItemClick(null, 0, 0));
          until(() -> state(() -> a.ready && a.finding && a.searchTotal > 0));
          ui(() -> a.closeSearch());
        });
    step(
        "CHM no contents and real Huffman-compressed PuTTY",
        () -> {
          chmOpen("no-toc.chm");
          ui(
              () ->
                  check(
                      ((ChmReaderSession) a.readerSession).book.contents.size() == 2,
                      "fallback chapters"));
          chmOpen("putty-0.83.chm");
          jsTrue("document.body.innerText.includes('PuTTY')");
        });
    step(
        "CHM mobile reflow, native zoom and separate code button",
        () -> {
          chmOpen("manual-cp1251.chm");
          jsTrue(
              "document.documentElement.scrollWidth <= document.documentElement.clientWidth + 1");
          AtomicReference<Float> initial = new AtomicReference<>();
          ui(
              () -> {
                ChmReaderSession r = (ChmReaderSession) a.readerSession;
                check(!r.view.getSettings().getUseWideViewPort(), "mobile viewport");
                check(
                    r.view.getSettings().supportZoom()
                        && r.view.getSettings().getBuiltInZoomControls(),
                    "gesture zoom enabled");
                check(
                    a.sourceButton.getVisibility() == View.GONE,
                    "floating code button hidden for CHM");
                android.graphics.Rect code = new android.graphics.Rect(),
                    chapter = new android.graphics.Rect();
                r.source.getGlobalVisibleRect(code);
                r.chapter.getGlobalVisibleRect(chapter);
                check(
                    !android.graphics.Rect.intersects(code, chapter),
                    "chapter selector and code button do not overlap");
                initial.set(a.page.getScale());
                a.page.zoomBy(1.25f);
              });
          until(() -> state(() -> a.page.getScale() > initial.get()));
          ui(() -> ((ChmReaderSession) a.readerSession).source.performClick());
          source();
          ui(
              () -> {
                check(a.sourceText.contains("Москва"), "code button opens chapter source");
                a.closeSource();
              });
        });
    step(
        "CHM Russian Windows-1251 with English compiler locale",
        () -> {
          chmOpen("manual-cp1251-english.chm");
          jsTrue("document.body.innerText.includes('Москва, ёжик')");
          ui(
              () -> {
                ChmReaderSession r = (ChmReaderSession) a.readerSession;
                check(r.book.title.equals("Контрольная книга 404"), "title encoding");
                check(r.book.contents.get(0).title().equals("Начало"), "contents encoding");
                check(r.book.index.get(0).title().equals("Москва"), "index encoding");
              });
        });
    step(
        "CHM manual encoding survives reload and has its own search cache",
        () -> {
          ui(() -> ((ChmReaderSession) a.readerSession).encoding());
          ui(
              () ->
                  ((AlertDialog) ((ChmReaderSession) a.readerSession).toolDialog)
                      .getListView()
                      .performItemClick(null, 1, 1));
          until(
              () ->
                  state(
                      () ->
                          a.ready
                              && a.readerSession instanceof ChmReaderSession
                              && ((ChmReaderSession) a.readerSession)
                                  .book.forcedEncoding.equals("windows-1251")));
          jsTrue("document.body.innerText.includes('Москва, ёжик')");
          ui(
              () -> {
                ChmReaderSession r = (ChmReaderSession) a.readerSession;
                check(
                    r.book.searchIdentity().endsWith(":windows-1251"), "search encoding identity");
              });
          chmOpen("manual-cp1251-english.chm");
          ui(
              () ->
                  check(
                      ((ChmReaderSession) a.readerSession)
                          .book.forcedEncoding.equals("windows-1251"),
                      "encoding preference retained"));
        });
  }

  public void bookOpen(String name) throws Exception {
    DocRef ref =
        new DocRef(
            DocumentsContract.buildDocumentUri(fixtureAuthority, "root/books/" + name).toString());
    ref.tree = "content://" + fixtureAuthority + "/tree/root%2Fbooks";
    ref.path = name;
    ref.name = name;
    ref.mime = DocumentKind.mime(name);
    ui(() -> a.open(ref, true, true, false));
    until(
        () ->
            state(
                () ->
                    a.ready
                        && a.readerSession instanceof BookReaderSession
                        && a.current.name.equals(name)));
  }

  public void bookTests() throws Exception {
    step(
        "EPUB 2 and 3 metadata, spine, contents and image",
        () -> {
          for (String name : new String[] {"reader2.epub", "reader3.epub"}) {
            bookOpen(name);
            jsTrue(
                "document.body.innerText.includes('Москва') && document.images[0].naturalWidth>0");
            ui(
                () -> {
                  BookReaderSession r = (BookReaderSession) a.readerSession;
                  check(
                      a.current.title.equals("EPUB Контроль")
                          && a.current.author.equals("Иван Читатель"),
                      "book metadata");
                  check(
                      r.book.chapters.get(0).endsWith("two.xhtml") && r.book.contents.size() == 2,
                      "spine and contents");
                });
          }
        });
    step(
        "FB2 ZIP, Russian source and popup footnote",
        () -> {
          bookOpen("reader.fb2.zip");
          jsTrue("document.body.innerText.includes('Москва, ёжик')");
          source();
          ui(
              () -> {
                check(a.sourceText.contains("l:href"), "chapter XML source");
                a.closeSource();
                BookReaderSession r = (BookReaderSession) a.readerSession;
                r.open(new ChmBook.Target("/note-1.html", "note1"), "");
              });
          until(() -> state(() -> ((BookReaderSession) a.readerSession).toolDialog != null));
          ui(() -> ((BookReaderSession) a.readerSession).toolDialog.dismiss());
        });
    step(
        "Markdown tables, tasks, safe HTML and granted-folder images",
        () -> {
          bookOpen("reader.md");
          jsTrue(
              "document.querySelector('table')!==null &&"
                  + " document.querySelector('input[type=checkbox]')!==null &&"
                  + " document.images[0].naturalWidth>0");
          source();
          ui(
              () -> {
                check(a.sourceText.contains("**Жирный**"), "original Markdown");
                a.closeSource();
                ((BookReaderSession) a.readerSession).step(1);
              });
          until(() -> state(() -> a.ready && a.current.chmPath.endsWith("00002.html")));
          jsTrue("typeof window.evil==='undefined'");
        });
    step(
        "Large TXT wraps as text and has stable paragraph anchors",
        () -> {
          bookOpen("reader.txt");
          jsTrue(
              "document.body.innerText.includes('Москва, ёжик') &&"
                  + " document.documentElement.scrollWidth<=document.documentElement.clientWidth+1");
          ui(
              () ->
                  check(
                      ((BookReaderSession) a.readerSession).book.chapters.size() > 2,
                      "bounded text parts"));
          js("window.scrollTo(0,500)");
          ui(() -> ((BookReaderSession) a.readerSession).capturePosition());
          until(() -> state(() -> !a.current.bookAnchor.isEmpty()));
        });
    step(
        "Typography change retains reading position",
        () -> {
          ui(
              () ->
                  ((BookReaderSession) a.readerSession)
                      .choose(
                          R.string.book_font,
                          new String[] {"Author", "Sans", "Serif", "Mono"},
                          2,
                          value -> a.prefs.edit().putInt("book_font", value).apply()));
          ui(
              () ->
                  ((AlertDialog) ((BookReaderSession) a.readerSession).toolDialog)
                      .getListView()
                      .performItemClick(null, 3, 3));
          until(() -> state(() -> a.ready && a.prefs.getInt("book_font", 0) == 3));
          jsTrue("getComputedStyle(document.querySelector('p')).fontFamily.includes('monospace')");
          ui(() -> check(!a.current.bookAnchor.isEmpty(), "paragraph position kept"));
        });
    step(
        "Whole ebook search highlights selected chapter",
        () -> {
          bookOpen("reader3.epub");
          ui(
              () -> {
                BookReaderSession r = (BookReaderSession) a.readerSession;
                r.searchDialog();
                r.bookQuery.setText("ORCHID505");
              });
          until(
              () ->
                  state(
                      () -> {
                        BookReaderSession r = (BookReaderSession) a.readerSession;
                        return !r.indexing && r.results.size() == 2;
                      }));
          ui(
              () ->
                  ((BookReaderSession) a.readerSession).searchResults.performItemClick(null, 0, 0));
          until(() -> state(() -> a.ready && a.finding && a.searchTotal > 0));
          ui(() -> a.closeSearch());
        });
    step(
        "Book bookmark, reopened chapter, day and night themes",
        () -> {
          bookOpen("reader.fb2");
          ui(() -> ((BookReaderSession) a.readerSession).step(1));
          until(() -> state(() -> a.ready && a.current.chmPath.endsWith("00002.html")));
          ui(
              () -> {
                a.savePosition();
                a.store.places.add(a.current, "Chapter 2", "", "text", false, 0, -1);
              });
          bookOpen("reader.fb2");
          ui(
              () -> {
                check(a.current.chmPath.endsWith("00002.html"), "last chapter");
                check(a.store.places.list(a.current).size() == 1, "chapter bookmark");
              });
          for (int theme : new int[] {2, 1}) {
            ui(
                () -> {
                  a.prefs.edit().putInt("theme", theme).apply();
                  a.applyTheme();
                });
            until(() -> state(() -> a.ready && a.readerSession instanceof BookReaderSession));
            jsTrue("document.querySelector('[data-reader-style]')!==null");
          }
        });
  }

  public File kindleFixture(String name) throws Exception {
    File file = new File(getTargetContext().getFilesDir(), name);
    try (InputStream in = getTargetContext().getAssets().open("kindle/" + name);
        OutputStream out = new FileOutputStream(file)) {
      byte[] buffer = new byte[8192];
      int count;
      while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
    }
    return file;
  }

  public void kindleOpen(String name) throws Exception {
    File file = kindleFixture(name);
    AtomicReference<ReaderSession> previous = new AtomicReference<>();
    ui(
        () -> {
          previous.set(a.readerSession);
          a.openUri(Uri.fromFile(file), DocumentKind.mime(name));
        });
    until(
        () ->
            state(
                () ->
                    a.ready
                        && a.readerSession instanceof BookReaderSession
                        && a.readerSession != previous.get()
                        && a.current.name.equals(name)));
  }

  public void kindleFirst() throws Exception {
    ui(
        () -> {
          BookReaderSession reader = (BookReaderSession) a.readerSession;
          reader.open(new BookContent.Target(reader.book.home, ""), "");
        });
    until(
        () ->
            state(
                () ->
                    a.ready
                        && a.current.chmPath.equals(
                            ((BookReaderSession) a.readerSession).book.home)));
  }

  public void kindleTests() throws Exception {
    step(
        "Real isolated JNI: MOBI and PalmDOC, Russian Unicode and image",
        () -> {
          for (String name : new String[] {"reader.mobi", "palmdoc.mobi"}) {
            kindleOpen(name);
            kindleFirst();
            jsTrue(
                "document.body.innerText.includes('Москва, ёжик') &&"
                    + " document.images[0].naturalWidth>0");
            ui(
                () ->
                    check(
                        a.current.title.equals("Kindle Контроль")
                            && a.current.author.equals("Иван Читатель"),
                        "Kindle metadata"));
          }
        });
    step(
        "Real isolated JNI: KF8/AZW3 CSS and decoded embedded font",
        () -> {
          kindleOpen("font.azw3");
          jsTrue("document.body.innerText.includes('Font obfuscation test')");
          ui(
              () -> {
                try {
                  BookContent book = ((BookReaderSession) a.readerSession).book;
                  check(!book.firstExtension("css").isEmpty(), "KF8 styles");
                  try (InputStream in = book.stream(book.firstExtension("otf"))) {
                    check(
                        new String(
                                new byte[] {
                                  (byte) in.read(),
                                  (byte) in.read(),
                                  (byte) in.read(),
                                  (byte) in.read()
                                },
                                StandardCharsets.US_ASCII)
                            .equals("OTTO"),
                        "decoded font");
                  }
                } catch (IOException e) {
                  throw new AssertionError(e);
                }
              });
        });
    step(
        "Legacy filepos link crosses generated Kindle sections",
        () -> {
          kindleOpen("reader.mobi");
          kindleFirst();
          ui(() -> a.page.evaluateJavascript("document.querySelector('a[href]').click()", null));
          until(() -> state(() -> a.current.chmPath.endsWith("part-2.xhtml") && a.ready));
          jsTrue("document.body.innerText.includes('Second KINDLE606')");
          source();
          ui(
              () -> {
                check(a.sourceText.contains("Second KINDLE606"), "reconstructed source");
                a.closeSource();
              });
        });
    step(
        "Kindle book search, bookmark and reopening",
        () -> {
          kindleOpen("reader.mobi");
          ui(
              () -> {
                BookReaderSession r = (BookReaderSession) a.readerSession;
                r.searchDialog();
                r.bookQuery.setText("KINDLE606");
              });
          until(
              () ->
                  state(
                      () -> {
                        BookReaderSession r = (BookReaderSession) a.readerSession;
                        return !r.indexing && r.results.size() == 2;
                      }));
          ui(
              () -> {
                BookReaderSession r = (BookReaderSession) a.readerSession;
                r.searchResults.performItemClick(null, 1, 1);
              });
          until(() -> state(() -> a.ready));
          ui(
              () -> {
                a.store.places.add(a.current, "Kindle place", "", "text", false, 0, -1);
                a.store.save(a.current);
              });
          kindleOpen("palmdoc.mobi");
          kindleOpen("reader.mobi");
          ui(() -> check(a.store.places.list(a.current).size() == 1, "Kindle bookmark retained"));
        });
    step(
        "Real JNI rejects DRM and damaged Kindle and can reopen a book",
        () -> {
          for (String name : new String[] {"drm.mobi", "broken.azw3"}) {
            File file = kindleFixture(name);
            DocRef ref = new DocRef(Uri.fromFile(file).toString());
            ref.name = name;
            ref.mime = DocumentKind.mime(name);
            try {
              a.loader.prepare(ref, 999, "");
              throw new AssertionError("Invalid Kindle accepted");
            } catch (IOException expected) {
              check(
                  expected
                      .getMessage()
                      .equals(name.startsWith("drm") ? "book_drm" : "book_invalid"),
                  "specific decoder error");
            }
          }
          kindleOpen("reader.mobi");
          jsTrue("document.body.innerText.includes('KINDLE606')");
        });
  }

  public File djvuFixture(String name) throws Exception {
    File file = new File(getTargetContext().getFilesDir(), name.replace('/', '-'));
    try (InputStream in = getTargetContext().getAssets().open("djvu/" + name);
        OutputStream out = new FileOutputStream(file)) {
      byte[] buffer = new byte[32768];
      int count;
      while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
    }
    return file;
  }

  public void djvuOpen(String name) throws Exception {
    File file = djvuFixture(name);
    AtomicReference<ReaderSession> previous = new AtomicReference<>();
    ui(
        () -> {
          previous.set(a.readerSession);
          a.openUri(Uri.fromFile(file), "image/vnd.djvu");
        });
    until(
        () ->
            state(
                () ->
                    a.ready
                        && a.readerSession instanceof PdfReaderSession
                        && a.readerSession != previous.get()));
  }

  public PdfEngine djvuEngine() {
    AtomicReference<PdfEngine> engine = new AtomicReference<>();
    ui(() -> engine.set(((PdfReaderSession) a.readerSession).engine));
    return engine.get();
  }

  public void djvuTests() throws Exception {
    // PDF and DjVu deliberately share these preferences; make this suite rerunnable
    // after PDF scenarios without assuming their final control state.
    ui(
        () ->
            a.prefs
                .edit()
                .putBoolean("pdf_crop_margins", false)
                .putBoolean("pdf_night", false)
                .putInt("pdf_thumbnail_columns", 3)
                .putString("pdf_read_mode", "continuous")
                .apply());
    step(
        "Real isolated DjVu JNI: bundled pages, INFO rotation, NCX and color pixels",
        () -> {
          djvuOpen("reader.djvu");
          PdfEngine engine = djvuEngine();
          check(engine instanceof DjvuEngine && engine.sizes().size() == 3, "DjVu engine/pages");
          check(
              engine.sizes().get(2).width() == 768 && engine.outline().size() == 3,
              "rotation/outline");
          Bitmap pixel = engine.render(1, 512, 768, 50, 80, 1, 1);
          try {
            int color = pixel.getPixel(0, 0);
            check(Color.red(color) > 150 && Color.blue(color) < 100, "RGBA channel order");
          } finally {
            pixel.recycle();
          }
          ui(() -> check(a.sourceButton.getVisibility() == View.GONE, "source hidden"));
        });
    step(
        "DjVu text-layer search integrates with page highlighting",
        () -> {
          ui(
              () -> {
                a.startSearch(false);
                a.searchInput.setText("DJVU707");
              });
          until(
              () ->
                  state(
                      () ->
                          !a.busySearch
                              && ((PdfReaderSession) a.readerSession).canvas.highlightPage >= 0));
          ui(
              () -> {
                PdfReaderSession reader = (PdfReaderSession) a.readerSession;
                check(!reader.canvas.highlights.isEmpty(), "highlight rectangles");
                check(a.searchCount.getText().toString().contains("2"), "two page matches");
                a.closeSearch();
              });
        });
    step(
        "DjVu Unicode selection and normalized rotated zones",
        () -> {
          PdfEngine engine = djvuEngine();
          PdfEngine.Match match = engine.search(2, "😀", () -> false).get(0);
          check(match.count() == 2, "UTF-16 supplementary text");
          RectF box = engine.bounds(match).get(0);
          check(
              engine.select(2, box.centerX(), box.centerY(), null).text().equals("😀"),
              "emoji selection");
          RectF original = engine.bounds(engine.search(0, "Москва", () -> false).get(0)).get(0);
          RectF rotated = engine.bounds(engine.search(2, "Москва", () -> false).get(0)).get(0);
          check(
              Math.abs(rotated.left - original.top) < .0001f
                  && Math.abs(rotated.top - (1 - original.right)) < .0001f,
              "rotated zones");
        });
    step(
        "DjVu margin detection, reading modes, thumbnails and night mode",
        () -> {
          Bitmap page = djvuEngine().render(0, 512, 768, 0, 0, 512, 768);
          try {
            PdfMargins.Bounds bounds = PdfMargins.detect(page);
            check(
                bounds.left() > 0 && bounds.top() > 0 && bounds.right() < 1 && bounds.bottom() < 1,
                "four margins");
          } finally {
            page.recycle();
          }
          ui(
              () -> {
                PdfReaderSession reader = (PdfReaderSession) a.readerSession;
                android.widget.PopupMenu menu = reader.tools(reader.next);
                check(menu.getMenu().findItem(8) == null, "no unsupported OCR command");
                menu.getMenu().performIdentifierAction(13, 0);
                menu = reader.tools(reader.next);
                menu.getMenu().performIdentifierAction(104, 0);
                menu = reader.tools(reader.next);
                menu.getMenu().performIdentifierAction(21, 0);
                menu = reader.tools(reader.next);
                menu.getMenu().performIdentifierAction(7, 0);
                check(
                    reader.canvas.cropEnabled
                        && reader.canvas.thumbnailColumns == 4
                        && reader.canvas.readMode == PdfReadMode.PAGED
                        && reader.canvas.night,
                    "page controls");
              });
        });
    step(
        "DjVu page bookmark and zoom survive a full decoder reopening",
        () -> {
          ui(
              () -> {
                PdfReaderSession reader = (PdfReaderSession) a.readerSession;
                DocRef ref = a.current.copy();
                ref.pdfPage = 2;
                ref.pdfZoom = 1.8f;
                reader.canvas.position(ref);
                a.savePosition();
                a.store.places.addPage(a.current, 2);
              });
          djvuOpen("color.djvu");
          djvuOpen("reader.djvu");
          ui(
              () ->
                  check(
                      a.current.pdfPage == 2
                          && Math.abs(a.current.pdfZoom - 1.8f) < .01f
                          && a.store.places.pages(a.current).contains(2),
                      "saved position/bookmark"));
        });
    step(
        "DjVu rejects invalid/indirect files and opens a real shared-dictionary book",
        () -> {
          for (String name : new String[] {"broken.djvu", "indirect/index.djvu"}) {
            File file = djvuFixture(name);
            DocRef ref = new DocRef(Uri.fromFile(file).toString());
            ref.name = file.getName();
            ref.mime = "image/vnd.djvu";
            try {
              a.loader.prepare(ref, 707, "");
              throw new AssertionError("Invalid DjVu accepted");
            } catch (IOException expected) {
              check(
                  expected
                      .getMessage()
                      .equals(name.startsWith("broken") ? "djvu_invalid" : "djvu_indirect"),
                  "specific DjVu error");
            }
          }
          djvuOpen("cyrillic_simonovich_co2.djvu");
          PdfEngine engine = djvuEngine();
          check(engine.sizes().size() == 12, "shared dictionary pages");
          check(engine.text(3).matches("(?s).*[А-Яа-яѣ].*"), "real Cyrillic text layer");
        });
  }

  public File pdfFixture(String name) throws Exception {
    File file = new File(getTargetContext().getFilesDir(), name);
    try (InputStream in = getTargetContext().getAssets().open("pdf/" + name);
        OutputStream out = new FileOutputStream(file)) {
      byte[] buffer = new byte[32768];
      int n;
      while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
    }
    return file;
  }

  public void pdfOpenTests() throws Exception {
    report.append(
        "Android "
            + Build.VERSION.RELEASE
            + " API "
            + Build.VERSION.SDK_INT
            + "; ABI "
            + java.util.Arrays.toString(Build.SUPPORTED_ABIS)
            + "\n");
    File normal = pdfFixture("reader.pdf");
    step(
        "Real PDFium open, text, search and render",
        () -> {
          try (PdfEngine engine = new PdfiumEngine(normal, null)) {
            check(engine.sizes().size() == 4, "PDF page count");
            check(engine.text(0).contains("ёжик"), "PDF text");
            check(engine.search(0, "needle", () -> false).size() == 1, "PDF search");
            var bitmap = engine.render(0, 420, 600, 0, 0, 420, 600);
            bitmap.recycle();
          }
        });
    step(
        "Real OCR decorator opens PDF without recognizing",
        () -> {
          try (PdfEngine engine = OcrPdfEngine.open(getTargetContext(), normal, null)) {
            check(engine.sizes().size() == 4, "OCR PDF page count");
            check(engine.text(0).contains("ёжик"), "Native text through OCR cache");
            var bitmap = engine.render(0, 420, 600, 0, 0, 420, 600);
            bitmap.recycle();
          }
        });
    step(
        "Real DocumentLoader opens a file URI",
        () -> {
          try (LibraryStore store = new LibraryStore(getTargetContext())) {
            DocumentLoader loader =
                new DocumentLoader(
                    getTargetContext(),
                    new StorageAccess(getTargetContext()),
                    store,
                    (file, password) -> OcrPdfEngine.open(getTargetContext(), file, password));
            DocRef ref = new DocRef(Uri.fromFile(normal).toString());
            ref.name = normal.getName();
            ref.mime = "application/pdf";
            DocumentLoader.Prepared result = loader.prepare(ref, 0, null);
            try {
              check(result.pdf() != null && result.pdf().sizes().size() == 4, "Prepared PDF");
            } finally {
              result.discard();
            }
          }
        });
  }

  public void pdfTests() throws Exception {
    File normal = pdfFixture("reader.pdf"),
        locked = pdfFixture("password.pdf"),
        large = pdfFixture("large.pdf"),
        broken = pdfFixture("broken.pdf");
    step(
        "PDF native open, outline, mixed page sizes",
        () -> {
          try (PdfEngine engine = new PdfiumEngine(normal, null)) {
            check(engine.sizes().size() == 4, "four PDF pages");
            check(engine.outline().size() >= 4, "outline");
            check(engine.sizes().get(0).height() > engine.sizes().get(0).width(), "portrait");
            check(engine.sizes().get(1).width() > engine.sizes().get(1).height(), "landscape");
          }
        });
    step(
        "PDF native whole-document and Cyrillic search",
        () -> {
          try (PdfEngine engine = new PdfiumEngine(normal, null)) {
            int count = 0;
            for (int page = 0; page < 4; page++)
              count += engine.search(page, "needle", () -> false).size();
            check(count == 4, "all matches");
            check(engine.search(0, "Кириллица", () -> false).size() == 1, "Unicode search");
          }
        });
    step(
        "PDF native text and normalized highlight coordinates",
        () -> {
          try (PdfEngine engine = new PdfiumEngine(normal, null)) {
            check(engine.text(0).contains("ёжик"), "Unicode extraction");
            for (int page = 0; page < 3; page++)
              for (var match : engine.search(page, "needle", () -> false)) {
                var bounds = engine.bounds(match);
                check(!bounds.isEmpty(), "bounds exist");
                for (var b : bounds)
                  check(
                      b.left >= 0
                          && b.top >= 0
                          && b.right <= 1
                          && b.bottom <= 1
                          && b.width() > 0
                          && b.height() > 0,
                      "normalized bounds");
              }
          }
        });
    step(
        "PDF native bitmap tiles, links and image-only page",
        () -> {
          try (PdfEngine engine = new PdfiumEngine(normal, null)) {
            var bitmap = engine.render(0, 420, 600, 0, 0, 420, 600);
            check(bitmap.getWidth() == 420, "rendered bitmap");
            bitmap.recycle();
            check(
                engine.links(0).stream().anyMatch(link -> link.page() != null && link.page() == 1),
                "internal link");
            check(engine.text(3).isEmpty(), "scan has no text without OCR");
            bitmap = engine.render(3, 420, 600, 0, 0, 420, 600);
            bitmap.recycle();
          }
        });
    step(
        "PDF native password handling",
        () -> {
          try (PdfEngine ignored = new PdfiumEngine(locked, "wrong")) {
            throw new AssertionError("wrong password accepted");
          } catch (IOException e) {
            check("pdf_password".equals(e.getMessage()), "password prompt error");
          }
          try (PdfEngine engine = new PdfiumEngine(locked, "reader404")) {
            check(engine.sizes().size() == 4, "password accepted");
          }
        });
    step(
        "PDF native invalid input and 300-page search",
        () -> {
          try (PdfEngine ignored = new PdfiumEngine(broken, null)) {
            throw new AssertionError("broken PDF accepted");
          } catch (IOException expected) {
          }
          try (PdfEngine engine = new PdfiumEngine(large, null)) {
            int count = 0;
            for (int page = 0; page < engine.sizes().size(); page++)
              count += engine.search(page, "needle", () -> false).size();
            check(count == 300, "large document search");
          }
        });
    step(
        "PDF app opens and renders visible tiles",
        () -> {
          ui(() -> a.openUri(Uri.fromFile(normal), "application/pdf"));
          until(() -> state(() -> a.ready && a.readerSession instanceof PdfReaderSession));
          until(() -> state(() -> ((PdfReaderSession) a.readerSession).canvas.tiles.size() > 0));
          ui(() -> check(a.sourceButton.getVisibility() == View.GONE, "binary source is hidden"));
        });
    step(
        "PDF app search, navigation and page bookmarks",
        () -> {
          search("needle", false);
          ui(() -> check(a.searchTotal == 4, "document search results"));
          ui(
              () -> {
                a.closeSearch();
                PdfReaderSession pdf = (PdfReaderSession) a.readerSession;
                pdf.go(2);
                a.store.places.addPage(a.current, 2);
                a.savePosition();
                check(a.store.places.pages(a.current).contains(2), "page bookmark");
                check(a.store.get(a.current.id()).pdfPage == 2, "saved page");
                pdf.nightPages(true);
                check(pdf.canvas.night, "independent PDF night mode");
              });
        });
    step(
        "PDF app restores page after theme change",
        () -> {
          ui(
              () -> {
                a.prefs.edit().putInt("theme", 2).apply();
                a.applyTheme();
              });
          until(() -> state(() -> a.ready && a.readerSession instanceof PdfReaderSession));
          ui(
              () -> {
                PdfReaderSession pdf = (PdfReaderSession) a.readerSession;
                check(pdf.canvas.currentPage() == 2, "PDF page restored");
                check(pdf.canvas.night, "PDF page theme retained");
              });
        });
    step(
        "HTML remains usable after closing PDF",
        () -> {
          open("index.html");
          ui(() -> check(a.readerSession instanceof WebReaderSession, "web reader restored"));
          source();
          ui(() -> check(a.sourceReady, "HTML inspector retained"));
        });
  }

  public OcrPdfEngine.Outcome recognize(OcrPdfEngine engine, int first, int last, boolean skip)
      throws Exception {
    AtomicReference<OcrPdfEngine.Outcome> outcome = new AtomicReference<>();
    engine.recognize(
        first,
        last,
        skip,
        new OcrPdfEngine.Listener() {
          public void progress(int completed, int total, int page, int percent) {}

          public void finished(OcrPdfEngine.Outcome value) {
            outcome.set(value);
          }
        });
    until(() -> outcome.get() != null);
    return outcome.get();
  }

  public void ocrTests() throws Exception {
    File fixture = pdfFixture("ocr-mixed.pdf");
    step(
        "OCR fast and best model bundles install offline",
        () -> {
          OcrModels models = new OcrModels(getTargetContext());
          for (OcrProfile profile : OcrProfile.values()) {
            File directory = models.install(profile, () -> false);
            check(
                new File(directory, "tessdata/rus.traineddata").length() > 1000000,
                "Russian model");
            check(
                new File(directory, "tessdata/eng.traineddata").length() > 1000000,
                "English model");
          }
          check(
              !models.revision(OcrProfile.FAST).equals(models.revision(OcrProfile.BEST)),
              "distinct model revisions");
        });
    step(
        "Native OCR recognizes Russian and English in both modes",
        () -> {
          OcrCache.clear(getTargetContext());
          OcrPdfEngine engine = (OcrPdfEngine) OcrPdfEngine.open(getTargetContext(), fixture, null);
          try {
            for (OcrProfile profile : OcrProfile.values()) {
              engine.profile(profile);
              OcrPdfEngine.Outcome outcome = recognize(engine, 0, 0, false);
              check(outcome.recognized() == 1 && outcome.failed() == 0, "native OCR completed");
              check(engine.text(0).contains("Москва"), "Russian recognition");
              check(engine.text(0).contains("ORCHID404"), "English recognition");
              var matches = engine.search(0, "Москва", () -> false);
              check(matches.size() == 1 && matches.get(0).ocr(), "OCR search result");
              check(!engine.bounds(matches.get(0)).isEmpty(), "OCR word rectangles");
            }
            engine.profile(OcrProfile.FAST);
            check(engine.text(0).contains("Москва"), "Fast cache retained");
          } finally {
            engine.close();
          }
        });
    step(
        "Whole-document OCR combines scanned and native text",
        () -> {
          OcrPdfEngine engine = (OcrPdfEngine) OcrPdfEngine.open(getTargetContext(), fixture, null);
          try {
            engine.profile(OcrProfile.FAST);
            OcrPdfEngine.Outcome outcome = recognize(engine, 0, 2, true);
            check(
                outcome.recognized() == 1 && outcome.skipped() == 2,
                "cached and native pages skipped");
            check(engine.text(1).contains("NATIVE404"), "native text retained");
            check(
                engine.search(0, "Москва", () -> false).size() == 1
                    && engine.search(2, "Москва", () -> false).size() == 1,
                "both scans searchable");
          } finally {
            engine.close();
          }
        });
    step(
        "OCR tools refresh PDF search and quality without reopening",
        () -> {
          ui(
              () -> {
                a.prefs.edit().putString("ocr_profile", "fast").apply();
                a.openUri(Uri.fromFile(fixture), "application/pdf");
              });
          until(() -> state(() -> a.ready && a.readerSession instanceof PdfReaderSession));
          search("Москва", false);
          ui(() -> check(a.searchTotal == 2, "Fast results across both scans"));
          ui(
              () -> {
                a.prefs.edit().putString("ocr_profile", "best").apply();
                ((PdfReaderSession) a.readerSession).ocrProfileChanged(OcrProfile.BEST);
              });
          until(() -> state(() -> !a.busySearch && a.searchTotal == 1));
          ui(() -> ((PdfReaderSession) a.readerSession).beginOcr(2, 2, false));
          until(
              () ->
                  state(
                      () ->
                          !((OcrPdfEngine) ((PdfReaderSession) a.readerSession).engine).busy()
                              && ((PdfReaderSession) a.readerSession).ocrProgress.getVisibility()
                                  == View.GONE));
          until(() -> state(() -> !a.busySearch && a.searchTotal == 2));
        });
    step(
        "Clearing OCR keeps PDF content and page bookmarks",
        () -> {
          OcrCache.clear(getTargetContext());
          ui(
              () -> {
                PdfReaderSession pdf = (PdfReaderSession) a.readerSession;
                pdf.refreshOcr();
                check(a.store.places.pages(a.current) != null, "library remains available");
              });
          until(() -> state(() -> !a.busySearch && a.searchTotal == 0));
          ui(
              () ->
                  check(
                      ((PdfReaderSession) a.readerSession).engine.text(1).contains("NATIVE404"),
                      "source text remains"));
        });
  }

  public Uri archiveUri(String name) {
    return DocumentsContract.buildDocumentUriUsingTree(
        Uri.parse("content://" + fixtureAuthority + "/tree/root%2Farchives"),
        "root/archives/" + name);
  }

  public void networkTest() throws Exception {
    AtomicInteger hits = new AtomicInteger();
    ServerSocket socket = new ServerSocket(19091);
    socket.setSoTimeout(500);
    AtomicBoolean running = new AtomicBoolean(true);
    Thread server =
        new Thread(
            () -> {
              while (running.get())
                try (Socket c = socket.accept()) {
                  hits.incrementAndGet();
                  c.setSoTimeout(2000);
                  BufferedReader in = new BufferedReader(new InputStreamReader(c.getInputStream()));
                  in.readLine();
                  String l;
                  while ((l = in.readLine()) != null && !l.isEmpty()) {}
                  byte[] body = "<html>network allowed</html>".getBytes(StandardCharsets.UTF_8);
                  OutputStream out = c.getOutputStream();
                  out.write(
                      ("HTTP/1.1 200 OK\r\n"
                              + "Access-Control-Allow-Origin: *\r\n"
                              + "Content-Type: text/html\r\n"
                              + "Content-Length: "
                              + body.length
                              + "\r\nConnection: close\r\n\r\n")
                          .getBytes(StandardCharsets.US_ASCII));
                  out.write(body);
                } catch (IOException ignored) {
                }
            });
    server.start();
    try {
      open("network.html");
      Thread.sleep(1500);
      check(hits.get() == 0, "no external requests, got " + hits.get());
      jsTrue("getComputedStyle(document.getElementById('banner')).color==='rgb(19, 105, 84)'");
      ui(
          () -> {
            a.openAux("settings");
            findSwitch(a.body, a.s(R.string.network)).setChecked(true);
            a.leaveAux();
          });
      until(() -> state(() -> a.ready && a.page != null));
      until(() -> hits.get() > 0);
      ui(
          () -> {
            a.openAux("settings");
            findSwitch(a.body, a.s(R.string.network)).setChecked(false);
            a.leaveAux();
          });
      until(() -> state(() -> a.ready && a.page != null));
      Thread.sleep(500);
      int stopped = hits.get();
      Thread.sleep(1000);
      check(hits.get() == stopped, "requests stop when disabled");
    } finally {
      running.set(false);
      socket.close();
      server.join(3000);
    }
  }

  public void writeReport() {
    try (FileOutputStream out =
        new FileOutputStream(new File(getTargetContext().getFilesDir(), "acceptance.txt"))) {
      out.write(report.toString().getBytes(StandardCharsets.UTF_8));
    } catch (Exception ignored) {
    }
  }
}
