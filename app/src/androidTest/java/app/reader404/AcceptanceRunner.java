package app.reader404;

import app.reader404.reader.PageThemeScope;

import app.reader404.formats.BookContent;
import app.reader404.formats.ChmBook;
import app.reader404.formats.DjvuEngine;
import app.reader404.formats.EbookBook;
import app.reader404.formats.MarkdownAssets;
import app.reader404.formats.MobiConverter;
import app.reader404.formats.OcrCache;
import app.reader404.formats.OcrModels;
import app.reader404.formats.OcrPdfEngine;
import app.reader404.formats.OcrProfile;
import app.reader404.formats.PdfEngine;
import app.reader404.formats.PdfMargins;
import app.reader404.formats.PdfReadMode;
import app.reader404.formats.PdfiumEngine;
import app.reader404.formats.TextCodec;
import app.reader404.library.BookmarkStore;
import app.reader404.library.LibraryStore;
import app.reader404.media.ImageCodec;
import app.reader404.media.ImageSettings;
import app.reader404.reader.DocumentKind;
import app.reader404.reader.DocumentButtons;
import app.reader404.reader.DocumentLoader;
import app.reader404.reader.PageLayouts;
import app.reader404.reader.PageZoom;
import app.reader404.reader.ReadingTheme;
import app.reader404.reader.ReadingHintOptions;
import app.reader404.storage.DocRef;
import app.reader404.storage.FolderRowKind;
import app.reader404.storage.ListMatching;
import app.reader404.storage.StorageAccess;
import app.reader404.ui.BookDialog;
import app.reader404.ui.BookReaderSession;
import app.reader404.ui.ChmLayoutUi;
import app.reader404.ui.ComicAcceptance;
import app.reader404.ui.GalleryCanvas;
import app.reader404.ui.GalleryVideo;
import app.reader404.ui.ImageReaderSession;
import app.reader404.ui.LifecycleAcceptance;
import app.reader404.ui.MarkdownInspectorDialog;
import app.reader404.ui.PdfReaderSession;
import app.reader404.ui.ReaderDisplay;
import app.reader404.ui.ReaderSession;
import app.reader404.ui.ReaderCanvasController;
import app.reader404.ui.ReaderToolEntry;
import app.reader404.ui.ThumbnailTransition;
import app.reader404.ui.WebReaderSession;
import app.reader404.ui.WorkspaceAcceptance;
import app.reader404.ui.CompactMenuAcceptance;
import app.reader404.ui.ReadingFlowAcceptance;
import app.reader404.ui.PageColorsAcceptance;
import app.reader404.ui.ScreenControlsAcceptance;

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
  private String archive = "";
  private String article = "";
  private String fullText = "";
  private String cycles = "24";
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
    if (args != null) archive = args.getString("archive", "");
    if (args != null) article = args.getString("article", "");
    if (args != null) fullText = args.getString("fullText", "");
    if ("zim-stress".equals(suite)) cycles = args.getString("cycles", "24");
    start();
  }

  @Override
  public void finish(int resultCode, Bundle results) {
    if (a != null) {
      Runnable clear =
          () -> a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
      if (Looper.myLooper() == Looper.getMainLooper()) clear.run();
      else runOnMainSync(clear);
    }
    super.finish(resultCode, results);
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

  public String textState(java.util.function.Supplier<String> value) {
    AtomicReference<String> result = new AtomicReference<>();
    ui(() -> result.set(value.get()));
    return result.get();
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
    return js(() -> a.page, expression);
  }

  public String js(WebView web, String expression) throws Exception {
    return js(() -> web, expression);
  }

  public String js(java.util.function.Supplier<WebView> web, String expression) throws Exception {
    CountDownLatch latch = new CountDownLatch(1);
    AtomicReference<String> value = new AtomicReference<>();
    ui(
        () ->
            web.get()
                .evaluateJavascript(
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
          a.changeSearch(query);
        });
    until(() -> state(() -> !a.busySearch && a.searchCounter().length() > 0));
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

  public void imageCodecTests(Context context, StorageAccess storage) throws Exception {
    File directory = new File(context.getFilesDir(), "fixtures/images");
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
            ImageCodec codec = new ImageCodec(context, storage);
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
        "SVG UTF-16 with explicit size and no viewBox decodes and paints",
        () -> {
          File file = File.createTempFile("qa-size-only-", ".svg", context.getCacheDir());
          Bitmap bitmap = null;
          try {
            String xml =
                "<?xml version='1.0' encoding='UTF-16'?><svg xmlns='http://www.w3.org/2000/svg'"
                    + " width='28' height='32'><rect width='28' height='32' fill='white'/><circle"
                    + " cx='14' cy='16' r='8' fill='#4079af'/><text>Привет</text></svg>";
            try (var output = new FileOutputStream(file)) {
              output.write(xml.getBytes(StandardCharsets.UTF_16));
            }
            ImageCodec codec = new ImageCodec(context, storage);
            var meta = codec.inspect(Uri.fromFile(file), file.getName());
            check(meta.width() == 28 && meta.height() == 32, "explicit dimensions");
            bitmap = codec.decode(Uri.fromFile(file), meta, new RectF(0, 0, 1, 1), 4096).bitmap();
            check(bitmap.getPixel(14, 16) == Color.rgb(64, 121, 175), "visible SVG pixels");
          } finally {
            if (bitmap != null) bitmap.recycle();
            file.delete();
          }
        });
  }

  public void imageTests() throws Exception {
    imageCodecTests(a, a.storage);
    File directory = new File(a.getFilesDir(), "fixtures/images");
    step(
        "Opening an image automatically creates a naturally sorted album",
        () -> {
          AtomicReference<ReaderSession> previous = new AtomicReference<>();
          ui(() -> {
            previous.set(a.readerSession);
            a.openUri(Uri.fromFile(new File(directory, "2.jpg")), "image/jpeg");
          });
          until(
              () ->
                  state(
                      () ->
                          a.ready
                              && a.readerSession != previous.get()
                              && a.readerSession instanceof ImageReaderSession
                              && ((ImageReaderSession) a.readerSession).index != null));
          ImageReaderSession images = (ImageReaderSession) a.readerSession;
          check(images.index.image(0).name().equals("1.png"), "1 first");
          check(images.index.image(1).name().equals("2.jpg"), "2 before 11");
          check(images.index.image(2).name().equals("11.bmp"), "11 after 2");
          ui(
              () -> {
                check(!a.getWorkspace().getValue().getSourceVisible(), "source hidden");
                images.canvas.setMode(PdfReadMode.PAGED);
                images.go(images.sequence.index(1, 0));
              });
          until(() -> state(() -> images.poster(images.sequence.index(1, 0)) != null));
          ui(
              () -> {
                images.canvas.setZoom(
                    2, images.canvas.getWidth() / 2f, images.canvas.getHeight() / 2f);
                check(images.poster(images.sequence.index(1, 0)) != null, "poster survives zoom");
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
          check(gif >= 0, "GIF is present in the album");
          ui(
              () -> {
                images.canvas.setZoom(1, 0, 0);
                images.canvas.setMode(PdfReadMode.PAGED);
                images.go(images.sequence.index(gif, 0));
              });
          // The projection can change when a GIF is recognized as a single, animated page.
          until(() -> state(() -> images.animation != null
              && images.sequence.part(images.canvas.currentPage()).getSource() == gif));
          ui(
              () -> {
                check(images.animationPage == images.canvas.currentPage(), "central image owns decoder");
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

  public void nativeEngineTests() throws Exception {
    Context context = getTargetContext();
    imageCodecTests(context, new StorageAccess(context));
    step(
        "Real isolated DjVu service: pages, outline, text and pixels",
        () -> {
          File file = new File(context.getFilesDir(), "fixtures/djvu/reader.djvu");
          try (PdfEngine engine = new DjvuEngine(context, file)) {
            check(engine.sizes().size() == 3 && engine.outline().size() == 3, "DjVu metadata");
            check(!engine.search(0, "DJVU707", () -> false).isEmpty(), "DjVu text search");
            Bitmap pixel = engine.render(1, 512, 768, 50, 80, 1, 1);
            try {
              int color = pixel.getPixel(0, 0);
              check(Color.red(color) > 150 && Color.blue(color) < 100, "DjVu pixel channels");
            } finally {
              pixel.recycle();
            }
          }
        });
    for (String name : new String[] {"reader.mobi", "palmdoc.mobi", "huff.mobi", "font.azw3"}) {
      step(
          "Real isolated Kindle conversion " + name,
          () -> {
            File input = File.createTempFile("native-test-kindle-", ".book", context.getCacheDir());
            try {
              try (InputStream source = context.getAssets().open("kindle/" + name);
                  OutputStream target = new FileOutputStream(input)) {
                byte[] buffer = new byte[16384];
                int count;
                while ((count = source.read(buffer)) != -1) target.write(buffer, 0, count);
              }
              String fingerprint = OcrModels.hash(input, () -> false);
              check(
                  fingerprint.equals(MobiConverter.convert(context, input)), "source fingerprint");
              try (java.util.zip.ZipFile epub = new java.util.zip.ZipFile(input)) {
                check(epub.getEntry("META-INF/container.xml") != null, "EPUB container");
                check(epub.size() > 2, "converted resources");
              }
            } finally {
              input.delete();
            }
          });
    }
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
      if ("zim-stress".equals(suite)) {
        app.reader404.ui.ZimArchiveAcceptance.prepareStress(this, archive);
      }
      a =
          (MainActivity)
              startActivitySync(
                  new Intent(getTargetContext(), MainActivity.class)
                      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      ui(() -> a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
      if ("rar-benchmark".equals(suite)) {
        ui(() -> a.showScreen("home"));
        Thread.sleep(1000);
        RarBenchmark.run(this, archive);
        result.putString("stream", "RAR benchmark passed; files/rar-benchmark.json\n");
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("native".equals(suite)) {
        pdfOpenTests();
        nativeEngineTests();
        report.append("Completed " + passed + " native engine scenarios on the device.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      android.content.pm.PackageInfo web = WebView.getCurrentWebViewPackage();
      report.append(
          "Android "
              + Build.VERSION.RELEASE
              + " API "
              + Build.VERSION.SDK_INT
              + "; WebView "
              + (web == null ? "unknown" : web.versionName)
              + "\n");
      boolean fromBook = "webview-handoff".equals(suite);
      if ("zim".equals(suite) || "zim-split".equals(suite) || "zim-recovery".equals(suite) || fromBook
          || "zim-real".equals(suite) || "zim-real-restore".equals(suite) || "zim-stress".equals(suite)
          || "zim-scroll".equals(suite)) {
        if ("zim".equals(suite)) {
          app.reader404.ui.ZimAcceptance.run(this);
        } else if ("zim-split".equals(suite)) {
          app.reader404.ui.ZimAcceptance.split(this);
        } else if ("zim-recovery".equals(suite) || fromBook) {
          app.reader404.ui.ZimAcceptance.recovery(this, fromBook);
        } else {
          app.reader404.ui.ZimArchiveAcceptance.run(
              this, archive, article, fullText, Integer.parseInt(cycles));
        }
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("upgrade-seed".equals(suite) || "upgrade-verify".equals(suite)) {
        app.reader404.ui.UpgradeAcceptance.run(this, "upgrade-seed".equals(suite));
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("page-colors".equals(suite)) {
        PageColorsAcceptance.run(this);
        report.append("Completed " + passed + " page theme scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("media-playback".equals(suite)) {
        app.reader404.ui.MediaPlaybackAcceptance.run(this);
        report.append("Completed " + passed + " gallery playback scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("format-settings".equals(suite)) {
        app.reader404.ui.FormatSettingsAcceptance.run(this);
        report.append("Completed " + passed + " format settings scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("portable-data".equals(suite)) {
        app.reader404.ui.PortableAcceptance.run(this);
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("file-dialogs".equals(suite)) {
        app.reader404.ui.FileDialogsAcceptance.run(this);
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("spread-samples".equals(suite)) {
        app.reader404.ui.SpreadSamples.create(this);
        result.putString("stream", "Created searchable spread samples\n");
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("spreads".equals(suite)) {
        app.reader404.ui.SpreadAcceptance.run(this);
        report.append("Completed " + passed + " split-spread scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("document-menu".equals(suite)) {
        CompactMenuAcceptance.run(this);
        report.append("Completed " + passed + " compact document menu scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("navigation-mode".equals(suite)) {
        app.reader404.ui.NavigationModeAcceptance.run(this);
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("rendered-search-ui".equals(suite) || "rendered-search-resume".equals(suite)) {
        if ("rendered-search-resume".equals(suite)) {
          app.reader404.ui.RenderedSearchAcceptance.runResume(this);
        } else {
          app.reader404.ui.RenderedSearchAcceptance.runUi(this);
        }
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("markdown-search".equals(suite)) {
        app.reader404.ui.RenderedSearchAcceptance.runMarkdown(this);
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("rendered-search".equals(suite)) {
        app.reader404.ui.RenderedSearchAcceptance.run(this);
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("text-pinch".equals(suite)) {
        app.reader404.ui.TextPinchAcceptance.run(this);
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("text-pages".equals(suite)) {
        app.reader404.ui.TextPagesAcceptance.run(this);
        report.append("Completed " + passed + " text page scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("reader-navigation".equals(suite)) {
        app.reader404.ui.NavigationAcceptance.run(this);
        report.append("Completed " + passed + " navigation scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("reading-flow".equals(suite)) {
        ReadingFlowAcceptance.run(this);
        report.append("Completed " + passed + " whole-book flow scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("workspace".equals(suite)) {
        WorkspaceAcceptance.run(this);
        report.append("Completed " + passed + " Compose workspace scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("lifecycle".equals(suite) || "format-switch".equals(suite)) {
        if ("format-switch".equals(suite)) {
          app.reader404.ui.FormatSwitchAcceptance.run(this);
        } else {
          LifecycleAcceptance.run(this);
        }
        report.append("Completed " + passed + " lifecycle scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("comics".equals(suite)) {
        ComicAcceptance.run(this);
        report.append("Completed " + passed + " comic scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("images".equals(suite)) {
        imageTests();
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("chm-layout".equals(suite)) {
        chmOpen("manual-cp1251-english.chm");
        chmLayoutTests();
        report.append("Completed " + passed + " CHM layout scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("markdown".equals(suite)) {
        markdownTests();
        report.append("Completed " + passed + " Markdown scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("office".equals(suite)) {
        officeTests();
        report.append("Completed " + passed + " Office scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("reader-compose".equals(suite)) {
        readerComposeTests();
        report.append("Completed " + passed + " Compose reader scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("folders".equals(suite)) {
        folderComposeTests();
        report.append("Completed " + passed + " Compose folder/file scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("chrome".equals(suite)) {
        chromeTests();
        report.append("Completed " + passed + " Compose chrome scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("fullscreen".equals(suite)) {
        fullscreenTests();
        fullscreenEdgesTests();
        thumbnailPlacementTests();
        ScreenControlsAcceptance.run(this);
        report.append("Completed " + passed + " fullscreen scenarios.\n");
        result.putString("stream", report.toString());
        writeReport();
        finish(Activity.RESULT_OK, result);
        return;
      }
      if ("pdf".equals(suite)) {
        pdfTests();
        report.append("Completed " + passed + " PDF scenarios.\n");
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
                    check(a.getWorkspace().getValue().getShowChrome(), "navigation visible");
                    check(!a.prefs.getBoolean("network", false), "internet disabled");
                    check(!a.prefs.getBoolean("local_network", false), "local network disabled");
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
          "System Back returns to the library without opening older documents",
          () -> {
            String id = textState(() -> a.current.id());
            ui(() -> { a.returnScreen = "folders"; a.getOnBackPressedDispatcher().onBackPressed(); });
            check(state(() -> a.screen.equals("folders") && a.current.id().equals(id)), "library without a document jump");
            ui(() -> a.showScreen("home"));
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
                  a.changeSearch("Needle");
                  a.changeSearch("no-such-phrase");
                });
            until(
                () ->
                    state(
                        () ->
                            !a.busySearch && a.searchCounter().length() > 0 && a.searchTotal == 0));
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
                  a.getOnBackPressedDispatcher().onBackPressed();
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
                  a.invalidateFolders();
                });
            until(
                () ->
                    state(
                        () ->
                            !a.folderLibrary.getData().getLoading()
                                && a.folderLibrary.getData().row(0) != null));
            browseFolder(tree);
            until(() -> state(() -> !loadedFolderChildren().isEmpty()));
            check(
                state(() -> loadedFolderChildren().get(0).getKind() == FolderRowKind.DIRECTORY),
                "directories first");
            ui(
                () -> {
                  a.listFilter.open();
                  a.listFilter.change("unknown.bin");
                });
            until(
                () ->
                    state(
                        () ->
                            !a.folderLibrary.getData().getLoading()
                                && a.folderLibrary.getData().getQuery().equals("unknown.bin")
                                && a.folderLibrary.getData().getCount() == 2));
            ui(
                () -> {
                  a.listFilter.open();
                  a.listFilter.change("INDEX");
                });
            until(
                () ->
                    state(
                        () ->
                            !a.folderLibrary.getData().getLoading()
                                && a.folderLibrary.getData().getQuery().equals("INDEX")
                                && a.folderLibrary.getData().getCount() == 2));
            ui(
                () -> {
                  a.getOnBackPressedDispatcher().onBackPressed();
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
                  a.pickedFile(
                      new androidx.activity.result.ActivityResult(Activity.RESULT_CANCELED, null));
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
                  a.setBooleanPreference("javascript", false, true);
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
            until(() -> state(() -> a.ready && a.getHintVisible()));
            ui(
                () -> {
                  a.attachFolder = true;
                  a.pickedTree(
                      new androidx.activity.result.ActivityResult(
                          Activity.RESULT_OK,
                          new Intent()
                              .setData(Uri.parse(tree))
                              .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)));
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
            until(
                () ->
                    state(
                        () ->
                            a.getSourceFailure() != null
                                && a.getSourceFailure().getMessage() == R.string.source_limit));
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
    chmOpen(name, false);
  }

  private boolean openedBook;

  private void awaitBook(String name, ReaderSession previous) throws Exception {
    // Software-emulated WebView may take minutes to load Chromium on its first page.
    boolean virtual = "ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE);
    long timeout = virtual && !openedBook ? 240000L : 60000L;
    long start = SystemClock.elapsedRealtime();
    while (SystemClock.elapsedRealtime() - start < timeout) {
      if (state(() -> a.ready && a.readerSession != previous
          && a.readerSession instanceof BookReaderSession && a.current != null
          && name.equals(a.current.name))) {
        openedBook = true;
        return;
      }
      Thread.sleep(100);
    }
    throw new AssertionError("Timed out opening " + name + " after " + timeout + " ms. "
        + textState(() -> "screen=" + a.screen + " ready=" + a.ready
            + " progress=" + (a.page == null ? "no WebView" : a.page.getProgress())
            + " dialog=" + (a.getPrompt() == null ? "none" : a.getPrompt().getClass().getSimpleName())));
  }

  public void chmOpen(String name, boolean resume) throws Exception {
    Uri uri = DocumentsContract.buildDocumentUri(fixtureAuthority, "root/chm/" + name);
    AtomicReference<ReaderSession> previous = new AtomicReference<>();
    ui(
        () -> {
          previous.set(a.readerSession);
          if (resume) a.openUri(uri, "application/vnd.ms-htmlhelp");
          else {
            DocRef ref = new DocRef(uri.toString());
            ref.name = name;
            ref.mime = "application/vnd.ms-htmlhelp";
            a.open(ref, true, true, false);
          }
        });
    awaitBook(name, previous.get());
  }

  private void openBookSearchResult(int count, int index) throws Exception {
    until(
        () ->
            state(
                () -> {
                  BookReaderSession reader = (BookReaderSession) a.readerSession;
                  var search = reader.getSearchModel().getChanges().getValue();
                  if (!search.getVisible() || search.getIndexing() || search.getSearching()
                      || search.getResults().size() != count) return false;
                  reader.openSearchResult(search.getResults().get(index));
                  return true;
                }));
  }

  public void withBookPreferences(Check test) throws Exception {
    SharedPreferences prefs = a.prefs;
    SharedPreferences.Editor restore = prefs.edit();
    for (String key : new String[] {"book_scroll", "book_paged", ReadingTheme.WEB, "javascript", "network", "local_network"}) {
      if (prefs.contains(key)) restore.putBoolean(key, prefs.getBoolean(key, false));
      else restore.remove(key);
    }
    restore.putString(ReadingTheme.KEY, prefs.getString(ReadingTheme.KEY, null));
    try {
      test.run();
    } finally {
      // Instrumentation can exit immediately after this block. Wait for the preferences
      // on its worker thread so the next process sees the original reading mode.
      check(restore.commit(), "restore book preferences before instrumentation exits");
    }
  }

  public void chmTests() throws Exception {
    withBookPreferences(this::checkChm);
  }

  private void checkChm() throws Exception {
    step(
        "CHM SAF, Windows-1251, CSS and image in real WebView",
        () -> {
          ui(
              () ->
                  a.prefs
                      .edit()
                      .putBoolean("javascript", true)
                      .putBoolean("network", false)
                      .putBoolean("local_network", false)
                      .putBoolean("book_scroll", false)
                      .putBoolean("book_paged", false)
                      .putBoolean(ReadingTheme.WEB, false)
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
                BookReaderSession r = (BookReaderSession) a.readerSession;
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
                a.store.places.clear(a.current);
                a.store.places.add(a.current, "Chapter", "", "text", false, 0, -1);
              });
          chmOpen("manual-cp1251.chm", true);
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
                BookReaderSession r = (BookReaderSession) a.readerSession;
                r.searchDialog();
                r.searchQuery("МОСКВА");
              });
          openBookSearchResult(2, 0);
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
                      ((BookReaderSession) a.readerSession).book.contents.size() == 2,
                      "generated chapters"));
          chmOpen("putty-0.83.chm");
          jsTrue("document.body.innerText.includes('PuTTY')");
        });
    step(
        "CHM mobile reflow, text zoom and separate code button",
        () -> {
          chmOpen("manual-cp1251.chm");
          jsTrue(
              "document.documentElement.scrollWidth <= document.documentElement.clientWidth + 1");
          AtomicInteger initial = new AtomicInteger();
          AtomicReference<Float> nativeScale = new AtomicReference<>();
          ui(
              () -> {
                BookReaderSession r = (BookReaderSession) a.readerSession;
                check(!r.view.getSettings().getUseWideViewPort(), "mobile viewport");
                check(
                    !r.view.getSettings().supportZoom()
                        && !r.view.getSettings().getBuiltInZoomControls(),
                    "text zoom owns gestures");
                check(
                    r.getFooter().getSourceLabel() == R.string.show_source,
                    "code button belongs to the chapter toolbar");
                initial.set(a.page.getSettings().getTextZoom());
                nativeScale.set(a.page.getScale());
                r.textZoom.animateTo(initial.get() + 25);
              });
          until(() -> accessibleBounds(a.s(R.string.show_source)) != null);
          android.graphics.Rect codeBounds = accessibleBounds(a.s(R.string.show_source));
          android.graphics.Rect chapterBounds =
              accessibleBounds(
                  textState(() -> ((BookReaderSession) a.readerSession).getFooter().getTitle()));
          check(
              chapterBounds != null && !android.graphics.Rect.intersects(codeBounds, chapterBounds),
              "Compose chapter and source do not overlap");
          until(() -> state(() -> a.page.getSettings().getTextZoom() > initial.get()));
          ui(
              () ->
                  check(
                      Math.abs(a.page.getScale() - nativeScale.get()) < .001f,
                      "native page scale stays unchanged"));
          ui(() -> a.toggleSource());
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
                BookReaderSession r = (BookReaderSession) a.readerSession;
                check(r.book.title.equals("Контрольная книга 404"), "title encoding");
                check(r.book.contents.get(0).title().equals("Начало"), "contents encoding");
                check(r.book.index.get(0).title().equals("Москва"), "index encoding");
              });
        });
    step(
        "CHM manual encoding survives reload and has its own search cache",
        () -> {
          // A selected radio option intentionally has no Android accessibility click action.
          // Establish a different current value through the UI, so repeated runs test a change.
          if (state(
              () ->
                  ((BookReaderSession) a.readerSession)
                      .book.forcedEncoding.equals("windows-1251"))) {
            BookReaderSession beforeReset = (BookReaderSession) a.readerSession;
            ui(beforeReset::encoding);
            until(() -> clickAccessibleDescription(a.s(R.string.chm_encoding_auto)));
            until(
                () ->
                    state(
                        () ->
                            a.ready
                                && a.readerSession != beforeReset
                                && ((BookReaderSession) a.readerSession)
                                    .book.forcedEncoding.isEmpty()));
          }
          AtomicReference<BookReaderSession> previous = new AtomicReference<>();
          ui(
              () -> {
                previous.set((BookReaderSession) a.readerSession);
                previous.get().encoding();
              });
          report.append(
              "Encoding model: "
                  + textState(
                      () -> {
                        BookReaderSession reader = (BookReaderSession) a.readerSession;
                        return "screen="
                            + a.screen
                            + ", source="
                            + a.sourceOpen
                            + ", expanded="
                            + a.expanded
                            + ", ready="
                            + a.ready
                            + ", active="
                            + reader.active()
                            + ", workspaceSame="
                            + (a.getWorkspace().getValue().getSession() == reader)
                            + ", dialog="
                            + reader.getDialog();
                      })
                  + "\n");
          try {
            until(() -> clickAccessibleDescription("Windows-1251"));
          } catch (AssertionError failure) {
            report.append("Encoding nodes: " + qaVisibleLabels() + "\n");
            throw failure;
          }
          until(
              () ->
                  state(
                      () ->
                          a.ready
                              && a.readerSession != previous.get()
                              && a.readerSession instanceof BookReaderSession
                              && ((BookReaderSession) a.readerSession)
                                  .book.forcedEncoding.equals("windows-1251")));
          jsTrue("document.body.innerText.includes('Москва, ёжик')");
          ui(
              () -> {
                BookReaderSession r = (BookReaderSession) a.readerSession;
                check(
                    r.book.searchIdentity().endsWith(":windows-1251"), "search encoding identity");
              });
          chmOpen("manual-cp1251-english.chm");
          ui(
              () ->
                  check(
                      ((BookReaderSession) a.readerSession)
                          .book.forcedEncoding.equals("windows-1251"),
                      "encoding preference retained"));
        });
    chmLayoutTests();
    step(
        "CHM whole-book mode keeps a transparent chapter readable with and without theme colors",
        () -> {
          ui(() -> a.prefs.edit()
              .putBoolean("book_scroll", true)
              .putString(ReadingTheme.KEY, "night_blue")
              .apply());
          chmOpen("manual-cp1251.chm");
          checkChmScrollColors("rgb(255, 255, 255)", "rgb(0, 0, 0)");
          ui(() -> {
            a.prefs.edit().putBoolean(ReadingTheme.WEB, true).apply();
            ((BookReaderSession) a.readerSession).reloadReading();
          });
          until(() -> state(() -> a.ready));
          checkChmScrollColors("rgb(20, 33, 50)", "rgb(222, 232, 242)");
        });
  }

  private void checkChmScrollColors(String background, String text) throws Exception {
    jsTrue("window.ReaderScroll && getComputedStyle(document.body).backgroundColor === '" + background
        + "' && Array.from(document.querySelectorAll('iframe')).some(f => {"
        + "const d = f.contentDocument, p = d && d.getElementById('term');"
        + "return p && p.innerText.includes('Москва и поиск CHM')"
        + " && f.contentWindow.getComputedStyle(p).color === '" + text + "';})");
  }

  private void selectChmLayout(BookReaderSession reader, int label, String mode) throws Exception {
    ui(() -> ChmLayoutUi.choose(reader));
    until(() -> clickAccessibleDescription(a.s(label)));
    until(() -> state(() -> a.ready && ChmLayoutUi.mode(a, reader.book).equals(mode)));
  }

  public void chmLayoutTests() throws Exception {
    step(
        "CHM layout picker uses Compose and restores the chosen reading mode",
        () -> {
          BookReaderSession reader = (BookReaderSession) a.readerSession;
          // A checked Compose radio button does not expose ACTION_CLICK to UiAutomation.
          if (state(() -> ChmLayoutUi.mode(a, reader.book).equals("fit")))
            selectChmLayout(reader, R.string.chm_layout_original, "original");
          selectChmLayout(reader, R.string.chm_layout_fit, "fit");
          String path = org.json.JSONObject.quote(textState(() -> a.current.chmPath));
          // In continuous mode the fitted document lives inside the current chapter frame.
          jsTrue("(function(){var doc=window.ReaderScroll ? ReaderScroll.findDocument(" + path
              + ") : document;return !!(doc && doc.getElementById('readerFixedLayout'))})()");
          selectChmLayout(reader, R.string.chm_layout_original, "original");
          selectChmLayout(reader, R.string.chm_layout_adapt, "adapt");
        });
  }

  public void bookOpen(String name) throws Exception {
    bookOpen("books", name);
  }

  public void bookOpen(String group, String name) throws Exception {
    DocRef ref =
        new DocRef(
            DocumentsContract.buildDocumentUri(fixtureAuthority, "root/" + group + "/" + name)
                .toString());
    ref.tree = "content://" + fixtureAuthority + "/tree/" + Uri.encode("root/" + group);
    ref.path = name;
    ref.name = name;
    ref.mime = DocumentKind.mime(name);
    AtomicReference<ReaderSession> previous = new AtomicReference<>();
    ui(
        () -> {
          previous.set(a.readerSession);
          a.open(ref, true, true, false);
        });
    awaitBook(name, previous.get());
  }

  private String folderBranchKey = "";
  private int folderRootRows;

  private java.util.List<app.reader404.storage.FolderRow> loadedFolderChildren() {
    return new java.util.TreeMap<>(a.folderLibrary.getData().getWindows()).values().stream()
        .flatMap(java.util.Collection::stream)
        .filter(node -> node.getOwner().equals(folderBranchKey))
        .map(node -> node.getValue()).collect(java.util.stream.Collectors.toList());
  }

  /** Open the actual tree branch; assigning a location does not expand it. */
  public void browseFolder(String tree) throws Exception {
    ui(() -> {
      a.store.folder(tree, "QA " + Uri.decode(tree.substring(tree.lastIndexOf('/') + 1)));
      a.listFilter.back();
      a.showScreen("folders");
      var model = a.getLibraryState().getFolders().tree(a.storage, "");
      while (model.collapseLast()) {}
      a.showScreen("folders");
    });
    until(() -> state(() -> !a.folderLibrary.getData().getLoading()
        && a.folderLibrary.getData().getWindows().values().stream().flatMap(java.util.Collection::stream)
            .anyMatch(node -> node.getValue().getId().equals(tree))));
    ui(() -> {
      var node = a.folderLibrary.getData().getWindows().values().stream()
          .flatMap(java.util.Collection::stream).filter(row -> row.getValue().getId().equals(tree))
          .findFirst().orElseThrow();
      folderRootRows = a.folderLibrary.getData().getCount();
      folderBranchKey = node.getKey();
      a.folderLibrary.open(node);
    });
    until(() -> state(() -> a.folderLibrary.getDirectory() != null && !a.folderLibrary.getData().getLoading()));
  }

  public void resumeBook(String name) throws Exception {
    AtomicReference<ReaderSession> previous = new AtomicReference<>();
    ui(() -> previous.set(a.readerSession));
    browseFolder("content://" + fixtureAuthority + "/tree/root%2Fbooks");
    ui(() -> { a.listFilter.open(); a.listFilter.change(name.toUpperCase(java.util.Locale.ROOT)); });
    until(() -> state(() -> !loadedFolderChildren().isEmpty()));
    until(() -> clickAccessibleDescription(name));
    until(
        () ->
            state(
                () ->
                    a.ready
                        && a.readerSession != previous.get()
                        && a.readerSession instanceof BookReaderSession
                        && a.current.name.equals(name)));
  }

  public void officeTests() throws Exception {
    withBookPreferences(this::checkOffice);
  }

  private void checkOffice() throws Exception {
    // These checks inspect the chapter DOM directly. Continuous reading embeds it in a frame.
    ui(() -> a.prefs.edit().putBoolean("book_scroll", false).putBoolean("book_paged", false).apply());
    for (String[] sample :
        new String[][] {
          {"word", "reader.docx", "ORCHIDWORD101"},
          {"office", "reader.rtf", "RTF101"},
          {"office", "reader.odt", "ODT101"},
          {"office", "reader.fodt", "ODT101"}
        }) {
      step(
          "Office reflow, table and embedded picture: " + sample[1],
          () -> {
            bookOpen(sample[0], sample[1]);
            jsTrue(
                "document.body.innerText.includes('"
                    + sample[2]
                    + "') && !!document.querySelector('table') &&"
                    + " Array.from(document.images).some(i=>i.naturalWidth>0)");
            ui(
                () -> {
                  BookReaderSession reader = (BookReaderSession) a.readerSession;
                  check(
                      reader.isFormattedDocument() && reader.book.contents.size() >= 2,
                      "formatted document and headings");
                  check(!((EbookBook) reader.book).noteTargets.isEmpty(), "notes retained");
                });
          });
    }
    step(
        "Binary Word document and its table render on Android",
        () -> {
          bookOpen("word", "simple-table.doc");
          jsTrue("document.body.innerText.trim().length>0 && !!document.querySelector('table')");
        });
    step(
        "RTF cross-chapter link navigates in the real WebView and Back returns",
        () -> {
          bookOpen("office", "reader.rtf");
          String origin = textState(() -> a.current.chmPath);
          jsTrue(
              "(()=>{var"
                  + " link=Array.from(document.querySelectorAll('a[href]')).find(a=>a.textContent.includes('Ко"
                  + " второй главе'));if(!link)return false;link.click();return true})()");
          until(() -> state(() -> a.ready && !origin.equals(a.current.chmPath)));
          jsTrue("document.body.innerText.includes('RTF202')");
          ui(() -> a.moveInDocument(-1));
          until(() -> state(() -> a.ready && origin.equals(a.current.chmPath)));
          jsTrue("document.body.innerText.includes('RTF101')");
        });
    step(
        "Formatted source opens while the same reader session is kept",
        () -> {
          BookReaderSession reader = (BookReaderSession) a.readerSession;
          ui(() -> a.toggleSource());
          until(() -> state(() -> a.sourceReady && a.code != null));
          ui(
              () -> {
                check(a.sourceText.contains("<html"), "adapted markup source");
                a.closeSource();
                check(a.readerSession == reader && a.ready, "session survives source inspection");
              });
        });
  }

  public String qaVisibleLabels() {
    var root = getUiAutomation().getRootInActiveWindow();
    if (root == null) return "no active QA window";
    check(
        getTargetContext().getPackageName().contentEquals(root.getPackageName()),
        "QA owns diagnostic labels");
    var queue = new java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>();
    var result = new StringBuilder();
    queue.add(root);
    try {
      int visited = 0;
      while (!queue.isEmpty() && visited++ < 256) {
        var node = queue.removeFirst();
        try {
          if (node.getText() != null || node.getContentDescription() != null) {
            result
                .append("[text=")
                .append(node.getText())
                .append(", label=")
                .append(node.getContentDescription())
                .append(", enabled=")
                .append(node.isEnabled())
                .append(", visible=")
                .append(node.isVisibleToUser())
                .append(", actions=")
                .append(node.getActionList())
                .append("]");
          }
          for (int i = 0; i < node.getChildCount(); i++) {
            var child = node.getChild(i);
            if (child != null) queue.addLast(child);
          }
        } finally {
          node.recycle();
        }
      }
      return result.toString();
    } finally {
      while (!queue.isEmpty()) queue.removeFirst().recycle();
    }
  }

  public boolean clickAccessibleDescription(String description) {
    return accessibleAction(
        description, android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null);
  }

  /** The document toolbar keeps a localized, format-specific label; source mode uses the generic one. */
  public boolean clickDocumentMenu() {
    for (int label : new int[] {R.string.document_menu, R.string.pdf_tools,
        R.string.image_tools, R.string.book_tools, R.string.chm_tools}) {
      if (clickAccessibleDescription(a.s(label))) return true;
    }
    return false;
  }

  /** A configurable command can be on the toolbar or inside its document menu. */
  public void clickDocumentAction(DocumentButtons.Action action) throws Exception {
    String title = textState(() -> a.documentTools().stream()
        .filter(entry -> entry.getDocumentAction() == action).findFirst().orElseThrow().getTitle());
    if (clickAccessibleDescription(title)) return;
    until(this::clickDocumentMenu);
    until(() -> clickAccessibleDescription(title));
  }

  /** The header toggle and its editable input intentionally share a localized label. */
  public boolean clickAccessibleButton(String description) {
    return accessibleAction(description, android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK,
        null, node -> !node.isEditable());
  }

  private String scrollTarget = "";
  private boolean scrollBackward;

  public boolean clickAccessibleDescriptionOrScroll(String description) {
    if (clickAccessibleDescription(description)) {
      scrollTarget = "";
      scrollBackward = false;
      return true;
    }
    if (!description.equals(scrollTarget)) { scrollTarget = description; scrollBackward = false; }
    int action = scrollBackward ? android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        : android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
    if (!accessibleAction(null, action, null)) {
      scrollBackward = !scrollBackward;
      accessibleAction(null, scrollBackward ? android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
          : android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null);
    }
    return false;
  }

  public boolean setAccessibleText(String description, String text) {
    Bundle args = new Bundle();
    args.putCharSequence(
        android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
        text);
    return accessibleAction(
        description, android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args);
  }

  public boolean accessibleAction(String description, int requestedAction, Bundle args) {
    return accessibleAction(description, requestedAction, args, node -> true);
  }

  private boolean accessibleAction(String description, int requestedAction, Bundle args,
      java.util.function.Predicate<android.view.accessibility.AccessibilityNodeInfo> targetFilter) {
    android.view.accessibility.AccessibilityNodeInfo root =
        getUiAutomation().getRootInActiveWindow();
    if (root == null) return false;
    java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo> queue =
        new java.util.ArrayDeque<>();
    queue.add(root);
    try {
      check(
          root.getPackageName() != null
              && getTargetContext().getPackageName().contentEquals(root.getPackageName()),
          "QA window owns the accessibility action");
      int visited = 0;
      while (!queue.isEmpty() && visited++ < 512) {
        android.view.accessibility.AccessibilityNodeInfo node = queue.removeFirst();
        try {
          boolean matches =
              description == null
                  ? node.isScrollable()
                  : (node.getContentDescription() != null
                          && description.contentEquals(node.getContentDescription())
                      || node.getText() != null && description.contentEquals(node.getText()));
          if (matches) {
            // Compose exposes some labels as text children of the actionable radio row.
            android.view.accessibility.AccessibilityNodeInfo target =
                android.view.accessibility.AccessibilityNodeInfo.obtain(node);
            try {
              for (int depth = 0; target != null && depth < 8; depth++) {
                if (!getTargetContext().getPackageName().contentEquals(target.getPackageName()))
                  break;
                boolean click =
                    target.getActionList().stream()
                        .anyMatch(action -> action.getId() == requestedAction);
                if (target.isEnabled() && click && targetFilter.test(target)
                    && target.performAction(requestedAction, args))
                  return true;
                android.view.accessibility.AccessibilityNodeInfo parent = target.getParent();
                target.recycle();
                target = parent;
              }
            } finally {
              if (target != null) target.recycle();
            }
          }
          for (int i = 0; i < node.getChildCount(); i++) {
            android.view.accessibility.AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) queue.addLast(child);
          }
        } finally {
          node.recycle();
        }
      }
      return false;
    } finally {
      while (!queue.isEmpty()) queue.removeFirst().recycle();
    }
  }

  public android.graphics.Rect accessibleBounds(String description) {
    var root = getUiAutomation().getRootInActiveWindow();
    if (root == null) return null;
    var queue = new java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>();
    queue.add(root);
    try {
      check(
          root.getPackageName() != null
              && getTargetContext().getPackageName().contentEquals(root.getPackageName()),
          "QA window owns the bounds check");
      int visited = 0;
      while (!queue.isEmpty() && visited++ < 512) {
        var node = queue.removeFirst();
        try {
          if (node.isVisibleToUser()
              && (node.getContentDescription() != null
                      && description.contentEquals(node.getContentDescription())
                  || node.getText() != null && description.contentEquals(node.getText()))) {
            var bounds = new android.graphics.Rect();
            node.getBoundsInScreen(bounds);
            return bounds;
          }
          for (int i = 0; i < node.getChildCount(); i++) {
            var child = node.getChild(i);
            if (child != null) queue.addLast(child);
          }
        } finally {
          node.recycle();
        }
      }
      return null;
    } finally {
      while (!queue.isEmpty()) queue.removeFirst().recycle();
    }
  }

  public String rangeDiagnostics() {
    var root = getUiAutomation().getRootInActiveWindow();
    if (root == null) return "no active window";
    check(
        getTargetContext().getPackageName().contentEquals(root.getPackageName()),
        "QA owns range diagnostics");
    var queue = new java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>();
    queue.add(root);
    StringBuilder result = new StringBuilder();
    try {
      for (int seen = 0; !queue.isEmpty() && seen < 512; seen++) {
        var node = queue.removeFirst();
        try {
          boolean named =
              a.s(R.string.video_progress)
                  .contentEquals(
                      node.getContentDescription() == null ? "" : node.getContentDescription());
          if (named || node.getRangeInfo() != null) {
            var bounds = new android.graphics.Rect();
            node.getBoundsInScreen(bounds);
            result
                .append("[description=")
                .append(node.getContentDescription())
                .append(", enabled=")
                .append(node.isEnabled())
                .append(", visible=")
                .append(node.isVisibleToUser())
                .append(", bounds=")
                .append(bounds)
                .append(", range=")
                .append(node.getRangeInfo() == null ? "none" : node.getRangeInfo().getCurrent())
                .append(", actions=")
                .append(node.getActionList())
                .append("]");
          }
          for (int i = 0; i < node.getChildCount(); i++) {
            var child = node.getChild(i);
            if (child != null) queue.addLast(child);
          }
        } finally {
          node.recycle();
        }
      }
      return result.toString();
    } finally {
      while (!queue.isEmpty()) queue.removeFirst().recycle();
    }
  }

  public void readerComposeTests() throws Exception {
    bookOpen("reader.fb2");
    AtomicReference<String> capturedTitle = new AtomicReference<>();
    step(
        "Compose current-book tabs capture a real paragraph on Android WebView",
        () -> {
          ui(() -> a.bookmarks.show(false));
          until(() -> clickAccessibleDescription(a.s(R.string.bookmarks)));
          until(
              () ->
                  state(
                      () ->
                          a.bookmarks.dialog != null
                              && !a.bookmarks.dialog.getData().getLoading()));
          int generation =
              Integer.parseInt(
                  textState(() -> Integer.toString(a.bookmarks.dialog.getData().getGeneration())));
          until(() -> clickAccessibleDescription(a.s(R.string.add_reading_bookmark)));
          until(
              () ->
                  state(
                      () -> {
                        if (a.bookmarks.dialog == null) return false;
                        var rows = a.bookmarks.dialog.getData();
                        if (rows.getLoading()
                            || rows.getGeneration() <= generation
                            || !a.bookmarks.mode()) return false;
                        for (int i = 0; i < Math.min(64, rows.getCount()); i++) {
                          var mark = rows.row(i);
                          if (mark == null || mark.getSource()) continue;
                          var position = mark.getDocument().restore();
                          if (!position.bookAnchor.isEmpty()
                              && position.bookAnchor.equals(a.current.bookAnchor)
                              && position.chmPath.equals(a.current.chmPath)) {
                            capturedTitle.set(mark.getTitle());
                            return true;
                          }
                        }
                        return false;
                      }));
          until(() -> clickAccessibleDescription(a.s(R.string.close)));
          until(() -> state(() -> a.bookmarks.dialog == null));
        });
    step(
        "Compose bookmark row restores the saved paragraph",
        () -> {
          ui(() -> a.bookmarks.show(true));
          until(
              () ->
                  state(
                      () ->
                          a.bookmarks.dialog != null
                              && !a.bookmarks.dialog.getData().getLoading()
                              && a.bookmarks.dialog.getData().row(0) != null));
          until(() -> clickAccessibleDescription(capturedTitle.get()));
          until(() -> state(() -> a.ready && a.bookmarks.dialog == null));
          check(
              state(() -> a.bookmarks.mode() && !a.current.bookAnchor.isEmpty()),
              "saved paragraph and bookmark mode remain selected");
        });
    File clip = new File(a.getFilesDir(), "fixtures/video/2.mp4");
    check(clip.isFile(), "private local video fixture exists");
    step(
        "Compose video controls drive one real Media3 decoder and show a frame",
        () -> {
          ui(
              () -> {
                a.prefs
                    .edit()
                    .putBoolean(ImageSettings.AUTO_VIDEO, false)
                    .putBoolean("media_muted", true)
                    .apply();
                a.openUri(Uri.fromFile(clip), "video/mp4");
              });
          until(
              () ->
                  state(
                      () ->
                          a.ready
                              && a.readerSession instanceof ImageReaderSession
                              && ((ImageReaderSession) a.readerSession)
                                  .video
                                  .getViewState()
                                  .getVisible()));
          until(() -> clickAccessibleDescription(a.s(R.string.video_play)));
          until(() -> clickAccessibleDescription(a.s(R.string.video_pause)));
          until(
              () ->
                  state(
                      () -> ((ImageReaderSession) a.readerSession).video.texture.getAlpha() > .9f));
          check(
              state(
                  () ->
                      !((ImageReaderSession) a.readerSession).video.commandedPlay
                          && ((ImageReaderSession) a.readerSession)
                              .video
                              .getViewState()
                              .getFailure()
                              .isEmpty()),
              "paused first frame");
        });
    step(
        "Video texture forwards a double tap outside its controls to gallery zoom",
        () -> {
          ImageReaderSession reader = (ImageReaderSession) a.readerSession;
          ui(() -> reader.canvas.zoomTo(PageZoom.Mode.FIT));
          until(() -> state(() -> !reader.canvas.zoomTransition.running()));
          AtomicReference<PageZoom.Mode> expected = new AtomicReference<>();
          ui(
              () -> {
                expected.set(
                    PageZoom.next(
                        reader.canvas.zoom,
                        a.prefs,
                        reader.canvas.metrics(reader.canvas.currentPage())));
                View window = a.getWindow().getDecorView();
                float x = window.getWidth() * .25f, y = window.getHeight() * .35f;
                long start = android.os.SystemClock.uptimeMillis();
                int[] actions = {
                  MotionEvent.ACTION_DOWN,
                  MotionEvent.ACTION_UP,
                  MotionEvent.ACTION_DOWN,
                  MotionEvent.ACTION_UP
                };
                int[] delays = {0, 30, 90, 120};
                for (int i = 0; i < actions.length; i++) {
                  MotionEvent event =
                      MotionEvent.obtain(start, start + delays[i], actions[i], x, y, 0);
                  try {
                    check(window.dispatchTouchEvent(event), "Video window accepts touch");
                  } finally {
                    event.recycle();
                  }
                }
              });
          until(
              () ->
                  state(
                      () ->
                          !reader.canvas.zoomTransition.running()
                              && expected.get().id.equals(reader.canvas.zoomMode)));
          ui(() -> reader.canvas.zoomTo(PageZoom.Mode.FIT));
          until(() -> state(() -> !reader.canvas.zoomTransition.running()));
        });
    step(
        "Compose video slider seeks and zoom keeps its GPU texture bounded",
        () -> {
          float initialProgress =
              Float.parseFloat(
                  textState(
                      () ->
                          Float.toString(
                              ((ImageReaderSession) a.readerSession)
                                  .video
                                  .getViewState()
                                  .getProgress())));
          float targetProgress = initialProgress >= .5f ? .25f : .75f;
          report.append("Video seek: " + initialProgress + " -> " + targetProgress + "\n");
          report.append(
              "Video seek state: "
                  + textState(
                      () -> {
                        var state = ((ImageReaderSession) a.readerSession).video.getViewState();
                        return "visible="
                            + state.getVisible()
                            + ", controls="
                            + state.getControls()
                            + ", seekable="
                            + state.getSeekable()
                            + ", frame="
                            + state.getVisibleBounds();
                      })
                  + ", slider="
                  + accessibleBounds(a.s(R.string.video_progress))
                  + "\n");
          report.append("Video range nodes: " + rangeDiagnostics() + "\n");
          Bundle diagnostic = new Bundle();
          diagnostic.putString("stream", report.toString());
          sendStatus(0, diagnostic);

          Bundle args = new Bundle();
          args.putFloat(
              android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,
              targetProgress);
          until(
              () ->
                  accessibleAction(
                      a.s(R.string.video_progress),
                      android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
                          .ACTION_SET_PROGRESS
                          .getId(),
                      args));
          until(
              () ->
                  state(
                      () -> {
                        float progress =
                            ((ImageReaderSession) a.readerSession)
                                .video
                                .getViewState()
                                .getProgress();
                        return Math.abs(progress - targetProgress) < .15f;
                      }));
          ui(() -> ((ImageReaderSession) a.readerSession).canvas.zoomTo(PageZoom.Mode.WIDTH_4));
          until(() -> state(() -> ((ImageReaderSession) a.readerSession).canvas.zoom > 3));
          check(
              state(
                  () -> {
                    GalleryVideo video = ((ImageReaderSession) a.readerSession).video;
                    return video.texture.getMeasuredWidth() <= 4096
                        && video.texture.getMeasuredHeight() <= 4096
                        && (long) video.texture.getMeasuredWidth()
                                * video.texture.getMeasuredHeight()
                            <= 4L * 1024 * 1024 + 4096;
                  }),
              "bounded native texture");
          ui(() -> ((ImageReaderSession) a.readerSession).canvas.go(1));
          until(
              () ->
                  state(
                      () ->
                          !((ImageReaderSession) a.readerSession)
                                  .video.uri.equals(Uri.fromFile(clip).toString())
                              && !((ImageReaderSession) a.readerSession).video.commandedPlay));
        });
    step(
        "Compose gallery footer changes reading mode without replacing the video session",
        () -> {
          ImageReaderSession reader = (ImageReaderSession) a.readerSession;
          until(() -> clickAccessibleDescription(a.s(R.string.image_tools)));
          until(() -> clickAccessibleDescription(a.s(R.string.document_view)));
          until(() -> clickAccessibleDescription(a.s(R.string.pdf_mode_paged)));
          until(() -> state(() -> reader.canvas.mode == PdfReadMode.PAGED));
          check(state(() -> a.readerSession == reader), "same gallery session");
        });
    step(
        "Compose PDF menu validates and opens a page on the real renderer",
        () -> {
          File fixture = pdfFixture("reader.pdf");
          ui(() -> a.openUri(Uri.fromFile(fixture), "application/pdf"));
          until(() -> state(() -> a.ready && a.readerSession instanceof PdfReaderSession));
          PdfReaderSession reader = (PdfReaderSession) a.readerSession;
          boolean crop = state(() -> reader.canvas.cropEnabled);
          until(() -> clickAccessibleDescription(a.s(R.string.pdf_tools)));
          until(() -> clickAccessibleDescription(a.s(R.string.document_view)));
          until(() -> clickAccessibleDescription(a.s(R.string.pdf_crop_margins)));
          until(() -> state(() -> reader.canvas.cropEnabled != crop));
          until(() -> clickAccessibleDescription(a.s(R.string.pdf_tools)));
          until(() -> clickAccessibleDescription(a.s(R.string.document_instruments)));
          until(() -> clickAccessibleDescription(a.s(R.string.pdf_go_page)));
          until(() -> setAccessibleText(a.s(R.string.pdf_go_page), "2"));
          until(() -> clickAccessibleDescription(a.s(R.string.pdf_go)));
          until(() -> state(() -> reader.canvas.currentPage() == 1));
          check(state(() -> a.readerSession == reader), "same PDF renderer");
        });
  }

  public void folderComposeTests() throws Exception {
    StorageAccess original = a.storage;
    AtomicInteger scans = new AtomicInteger(), opens = new AtomicInteger();
    String huge = "file:///qa-large-" + SystemClock.uptimeMillis();
    step(
        "Fifty thousand images use one scan and a bounded Compose window",
        () -> {
          ui(
              () -> {
                a.storage =
                    new StorageAccess(getTargetContext()) {
                      @Override
                      public void stream(
                          String tree, String path, CancellationSignal cancel, Visitor visitor)
                          throws IOException {
                        scans.incrementAndGet();
                        for (int i = 49999; i >= 0; i--) {
                          cancel.throwIfCanceled();
                          visitor.entry(
                              new StorageAccess.Entry(
                                  "Page " + i + ".jpg",
                                  "image/jpeg",
                                  Uri.parse(tree + "/page" + i + ".jpg"),
                                  false));
                        }
                      }

                      @Override
                      public InputStream open(Uri uri) throws IOException {
                        opens.incrementAndGet();
                        throw new IOException("Directory listing must not decode media");
                      }
                    };
                a.invalidateFolders();
              });
          browseFolder(huge);
          until(
              () ->
                  state(
                      () ->
                          !a.folderLibrary.getData().getLoading()
                              && a.folderLibrary.getData().getCount() == folderRootRows + 50000
                              && a.folderLibrary.getData().row(0) != null));
          check(
              state(() -> loadedFolderChildren().get(0).getTitle().equals("Page 0.jpg")),
              "natural order");
          check(
              state(
                  () ->
                      a.folderLibrary.getData().getWindows().values().stream()
                              .mapToInt(java.util.List::size)
                              .sum()
                          <= 256),
              "bounded resident rows");
          check(scans.get() == 1 && opens.get() == 0, "one metadata scan and no image decoding");
        });
    step(
        "Compose folder filter edits and clears without enumerating the directory again",
        () -> {
          until(() -> clickAccessibleDescription(a.s(R.string.filter_current_list)));
          until(() -> setAccessibleText(a.s(R.string.filter_current_list), "Page 49999.jpg"));
          until(
              () ->
                  state(
                      () ->
                          !a.folderLibrary.getData().getLoading()
                              && a.folderLibrary.getData().getQuery().equals("Page 49999.jpg")
                              && a.folderLibrary.getData().getCount() == 2
                              && a.folderLibrary.getData().row(0) != null));
          check(
              state(() -> loadedFolderChildren().get(0).getTitle().equals("Page 49999.jpg")),
              "correct row");
          ui(() -> a.listFilter.change(""));
          until(
              () ->
                  state(
                      () ->
                          !a.folderLibrary.getData().getLoading()
                              && a.folderLibrary.getData().getQuery().isEmpty()
                              && a.folderLibrary.getData().getCount() == folderRootRows + 50000));
          until(() -> clickAccessibleDescription(a.s(R.string.filter_current_list)));
          check(scans.get() == 1 && opens.get() == 0, "filter reuses disk snapshot");
        });
    ui(() -> a.storage = original);
    File scratch =
        new File(getTargetContext().getFilesDir(), "qa-files-" + SystemClock.uptimeMillis());
    File source = new File(scratch, "source"), target = new File(scratch, "target");
    String destinationLabel = "QA destination " + scratch.getName();
    check(source.mkdirs() && target.mkdir(), "private QA directories");
    String science = "Light takes about eight minutes to travel from the Sun to Earth.\n";
    File example = new File(source, "Light travel.txt");
    try (FileOutputStream output = new FileOutputStream(example)) {
      output.write(science.getBytes(StandardCharsets.UTF_8));
    }
    step(
        "Compose selection, collision policy and folder picker copy verified bytes",
        () -> {
          ui(
              () -> {
                a.store.folder(Uri.fromFile(target).toString(), destinationLabel);
                a.invalidateFolders();
              });
          browseFolder(Uri.fromFile(source).toString());
          until(
              () ->
                  state(
                      () ->
                          !a.folderLibrary.getData().getLoading()
                              && a.folderLibrary.getData().row(0) != null));
          until(
              () -> {
                if (accessibleAction(
                      "Light travel.txt",
                      android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK,
                      null)) return true;
                accessibleAction(null, android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null);
                return false;
              });
          until(() -> state(() -> a.folderLibrary.getSelectedCount() == 1));
          check(accessibleBounds(a.s(R.string.share_document)) != null, "selection share icon");
          check(accessibleBounds(a.s(R.string.file_move)) != null, "selection move icon");
          until(() -> clickAccessibleDescription(a.s(R.string.application_menu)));
          until(() -> clickAccessibleDescription(a.s(R.string.file_copy)));
          until(() -> clickAccessibleDescription(a.s(R.string.file_keep_both)));
          until(() -> clickAccessibleDescriptionOrScroll(destinationLabel));
          until(() -> clickAccessibleDescription(a.s(R.string.file_copy_here)));
          until(
              () ->
                  state(
                      () ->
                          a.getLibraryState().getFiles().getChanges().getValue().getId() != 0
                              && !a.getLibraryState().getFiles().getBusy()));
          check(
              state(
                  () ->
                      a.getLibraryState().getFiles().getChanges().getValue().getFailure() == null
                          && a.getLibraryState().getFiles().getChanges().getValue().getCompleted()
                              == 1),
              "copy success");
          ByteArrayOutputStream copied = new ByteArrayOutputStream();
          try (InputStream input = new FileInputStream(new File(target, example.getName()))) {
            byte[] buffer = new byte[1024];
            for (int n; (n = input.read(buffer)) >= 0; ) copied.write(buffer, 0, n);
          }
          check(
              science.equals(copied.toString("UTF-8")) && example.isFile(),
              "copied bytes and intact source");
          until(() -> clickAccessibleDescription(a.s(android.R.string.ok)));
        });
  }

  public void chromeTests() throws Exception {
    bookOpen("reader.fb2");
    step(
        "Compose icon destinations navigate through real accessibility actions",
        () -> {
          int[] labels = {R.string.folders, R.string.bookmarks, R.string.history, R.string.home};
          String[] screens = {"folders", "bookmarks", "history", "home"};
          for (int i = 0; i < labels.length; i++) {
            String screen = screens[i];
            String label = a.s(labels[i]);
            until(() -> clickAccessibleDescription(label));
            until(() -> state(() -> a.screen.equals(screen)));
          }
        });
    step(
        "Compose title filter edits and clears the actual history",
        () -> {
          AtomicReference<java.util.List<String>> expected = new AtomicReference<>();
          ui(
              () -> {
                expected.set(
                    a.store.documents(true).stream()
                        .filter(
                            ref ->
                                ListMatching.matches(
                                    "reader.fb2",
                                    ref.label(),
                                    ref.author,
                                    ref.name,
                                    ref.path,
                                    ref.uri))
                        .map(DocRef::id)
                        .collect(java.util.stream.Collectors.toList()));
                a.showScreen("history");
              });
          check(!expected.get().isEmpty(), "history fixture has a matching book");
          until(() -> clickAccessibleDescription(a.s(R.string.filter_current_list)));
          until(() -> setAccessibleText(a.s(R.string.filter_current_list), "reader.fb2"));
          until(
              () ->
                  state(
                      () ->
                          a.listFilter.query().equals("reader.fb2")
                              && !a.historyList.getData().getLoading()
                              && a.historyList.getData().getCount() == expected.get().size()
                              && java.util.stream.IntStream.range(0, expected.get().size())
                                  .mapToObj(i -> a.historyList.getData().row(i).getId())
                                  .collect(java.util.stream.Collectors.toList())
                                  .equals(expected.get())));
          until(() -> setAccessibleText(a.s(R.string.filter_current_list), ""));
          try {
            until(() -> state(() -> a.listFilter.query().isEmpty() && a.listFilter.active()));
          } catch (AssertionError failure) {
            throw new AssertionError(
                "Filter after clear: query="
                    + textState(() -> a.listFilter.query())
                    + "; open="
                    + state(() -> a.listFilter.active()),
                failure);
          }
          until(() -> clickAccessibleButton(a.s(R.string.filter_current_list)));
          until(() -> state(() -> !a.listFilter.active()));
        });
    step(
        "Compose document arrows stay within the current book",
        () -> {
          bookOpen("reader.fb2");
          String original = textState(() -> a.current.chmPath);
          ui(
              () -> {
                a.bookmarks.mode(false);
                BookReaderSession reader = (BookReaderSession) a.readerSession;
                String target = reader.book.chapters.stream().filter(path -> !path.equals(original))
                    .findFirst().orElseThrow();
                reader.withPosition(() -> reader.open(new BookContent.Target(target, ""), ""));
              });
          until(() -> state(() -> a.ready && a.canMoveInDocument(-1)));
          until(() -> clickAccessibleDescription(a.s(R.string.document_back)));
          until(() -> state(() -> a.ready && a.current.chmPath.equals(original)));
          check(!state(() -> a.canMoveInDocument(-1)), "back stops at the book route start");
          until(() -> clickAccessibleDescription(a.s(R.string.document_forward)));
          until(() -> state(() -> a.ready && !a.canMoveInDocument(1)));
        });
    step(
        "Document menu enters fullscreen and its exit control returns to the document",
        () -> {
          String identity = textState(() -> a.current.id());
          until(this::clickDocumentMenu);
          until(() -> clickAccessibleDescription(a.s(R.string.fullscreen)));
          until(() -> state(() -> a.display.active()));
          ui(
              () -> {
                a.prefs.edit().putBoolean(ReaderDisplay.EXIT_FAB, true).apply();
                a.display.refresh();
              });
          until(() -> clickAccessibleDescription(a.s(R.string.exit_fullscreen)));
          until(
              () -> state(() -> !a.display.active() && a.ready && a.current.id().equals(identity)));
        });
  }

  public void fullscreenTests() throws Exception {
    bookOpen("reader.fb2");
    String id = textState(() -> a.current.id());
    step(
        "Compose fullscreen exit button is accessible and keeps the document",
        () -> {
          ui(
              () -> {
                a.prefs.edit().putBoolean(ReaderDisplay.EXIT_FAB, true).apply();
                a.display.set(true);
              });
          until(() -> clickAccessibleDescription(a.s(R.string.exit_fullscreen)));
          until(() -> state(() -> !a.display.active()));
          ui(() -> check(id.equals(a.current.id()), "same open document"));
        });
    step(
        "Fullscreen chapter hint and exit-button preference keep their state",
        () -> {
          ReadingHintOptions hints = ReadingHintOptions.Companion.read(a.prefs);
          try {
            ui(
              () -> {
                a.prefs.edit().putBoolean(ReadingHintOptions.ENABLED, true)
                    .putString(ReadingHintOptions.FIELDS, "chapter")
                    .putInt(ReadingHintOptions.DURATION, 1800).apply();
                a.display.set(true);
                a.display.hint();
                check(a.display.overlayState().getCaptionVisible(), "position hint shown");
                a.prefs.edit().putBoolean(ReaderDisplay.EXIT_FAB, false).apply();
                a.display.refresh();
                check(!a.display.overlayState().getShowExit(), "exit button disabled");
              });
            until(() -> state(() -> !a.display.overlayState().getCaptionVisible()));
            ui(
              () -> {
                a.getOnBackPressedDispatcher().onBackPressed();
                check(
                    !a.display.active() && id.equals(a.current.id()),
                    "Back exits without changing the document");
                a.prefs.edit().putBoolean(ReaderDisplay.EXIT_FAB, true).apply();
              });
          } finally {
            ui(() -> { hints.save(a.prefs); a.display.refresh(); });
          }
        });
  }

  public void fullscreenEdgesTests() throws Exception {
    for (String asset : new String[] {"pdf/reader.pdf", "comics/reader.cbz"}) {
      step("Fullscreen edges, page drag and reversible pinch to thumbnails: " + asset, () -> {
        File file = new File(a.getFilesDir(), "fullscreen-" + new File(asset).getName());
        try (InputStream in = getTargetContext().getAssets().open(asset);
            OutputStream out = new FileOutputStream(file)) {
          byte[] buffer = new byte[32768];
          int length;
          while ((length = in.read(buffer)) != -1) out.write(buffer, 0, length);
        }
        ReaderSession previous = a.readerSession;
        ui(() -> a.openUri(Uri.fromFile(file), DocumentKind.mime(file.getName())));
        until(() -> state(() -> a.ready && a.readerSession != previous
            && (a.readerSession instanceof PdfReaderSession || a.readerSession instanceof ImageReaderSession)));
        ReaderSession session = a.readerSession;
        ReaderCanvasController viewport = session instanceof PdfReaderSession pdf ? pdf.canvas
            : ((ImageReaderSession) session).canvas;
        ui(() -> a.display.set(true));
        until(() -> state(() -> viewport.getHeight() == a.root.getHeight()
            && viewport.getWidth() == a.root.getWidth()));
        ui(() -> {
          check(a.display.overlayState().getProgress() != null, "progress overlays full viewport");
          if (session instanceof PdfReaderSession pdf)
            pdf.canvas.setZoom(2f, viewport.getWidth() / 2f, viewport.getHeight() / 2f);
          else ((ImageReaderSession) session).canvas.setZoom(2f,
              viewport.getWidth() / 2f, viewport.getHeight() / 2f);
          check(viewport.getHeight() == a.root.getHeight() && viewport.getWidth() == a.root.getWidth(),
              "zoom retains the full window");
          if (session instanceof PdfReaderSession pdf) {
            pdf.canvas.mode(PdfReadMode.PAGED);
            pdf.canvas.setZoom(1f, 0f, 0f);
            pdf.go(0);
          } else {
            ImageReaderSession images = (ImageReaderSession) session;
            images.canvas.setMode(PdfReadMode.PAGED);
            images.canvas.setZoom(1f, 0f, 0f);
            images.go(0);
          }
          a.bookmarks.mode(false);
        });
        dragPage(viewport, .8f, .8f - 64f * a.getResources().getDisplayMetrics().density / viewport.getWidth(), false);
        check(state(() -> session instanceof PdfReaderSession pdf ? pdf.canvas.currentPage() == 0
            : ((ImageReaderSession) session).canvas.currentPage() == 0), "short swipe with a pause keeps page");
        flingPage(viewport, 1);
        flingPage(viewport, -1);
        dragPage(viewport, .85f, .15f, true);
        until(() -> state(() -> session instanceof PdfReaderSession pdf
            ? pdf.canvas.currentPage() == 1 && (pdf.canvas.previews.get(1) != null
                || pdf.canvas.tiles.snapshot().keySet().stream().anyMatch(tile -> tile.page() == 1))
            : ((ImageReaderSession) session).canvas.currentPage() == 1
                && ((ImageReaderSession) session).poster(1) != null));
        ui(() -> {
          check(viewport.getHeight() == a.root.getHeight() && viewport.getWidth() == a.root.getWidth(),
              "paged turns retain the full window");
        });
        final long vertical = android.os.SystemClock.uptimeMillis();
        ui(() -> {
          dispatchPageTouch(vertical, vertical, MotionEvent.ACTION_DOWN, viewport.getWidth() * .5f, viewport.getHeight() * .2f);
          dispatchPageTouch(vertical, vertical + 20, MotionEvent.ACTION_MOVE, viewport.getWidth() * .51f, viewport.getHeight() * .5f);
          dispatchPageTouch(vertical, vertical + 40, MotionEvent.ACTION_UP, viewport.getWidth() * .52f, viewport.getHeight() * .8f);
          check((session instanceof PdfReaderSession pdf ? pdf.canvas.currentPage()
              : ((ImageReaderSession) session).canvas.currentPage()) == 1, "vertical fling never turns page");
        });
        dragPage(viewport, .15f, .85f, true);
        ui(() -> {
          check((session instanceof PdfReaderSession pdf ? pdf.canvas.currentPage()
              : ((ImageReaderSession) session).canvas.currentPage()) == 0, "drag back restores page");
          if (session instanceof PdfReaderSession pdf) { pdf.go(1); pdf.canvas.fit(); }
          else {
            ImageReaderSession images = (ImageReaderSession) session;
            images.go(1); images.canvas.zoomTo(PageZoom.Mode.FIT);
          }
        });
        until(() -> state(() -> session instanceof PdfReaderSession pdf
            ? !pdf.canvas.zoomTransition.running() : !((ImageReaderSession) session).canvas.zoomTransition.running()));
        pinchThumbnails(viewport);
        pinchGridSteps(viewport);
        pinchMomentum(viewport);
        ui(() -> {
          a.display.set(false);
        });
        until(() -> state(() -> viewport.getHeight() < a.root.getHeight()));
      });
    }
  }

  private void dispatchPageTouch(long down, long time, int action, float x, float y) {
    MotionEvent event = MotionEvent.obtain(down, time, action, x, y, 0);
    try { a.dispatchTouchEvent(event); } finally { event.recycle(); }
  }

  private void dragPage(ReaderCanvasController viewport, float from, float to, boolean longDrag) throws Exception {
    long down = android.os.SystemClock.uptimeMillis();
    int previous = Integer.parseInt(textState(() -> Integer.toString(a.readerSession instanceof PdfReaderSession pdf
        ? pdf.canvas.currentPage() : ((ImageReaderSession) a.readerSession).canvas.currentPage())));
    float y = viewport.getHeight() * .6f;
    ui(() -> {
      dispatchPageTouch(down, down, MotionEvent.ACTION_DOWN, viewport.getWidth() * from, y);
      dispatchPageTouch(down, down + 20, MotionEvent.ACTION_MOVE, viewport.getWidth() * to, y + 2);
      check((a.readerSession instanceof PdfReaderSession pdf ? pdf.canvas.currentPage()
          : ((ImageReaderSession) a.readerSession).canvas.currentPage()) == previous, "finger does not commit position");
      check(viewport.getPageMotionActive(), "page follows a horizontal gesture");
    });
    if (longDrag) {
      int target = previous + (to < from ? 1 : -1);
      until(() -> state(() -> a.readerSession instanceof PdfReaderSession pdf
          ? pdf.canvas.previews.get(target) != null
          : ((ImageReaderSession) a.readerSession).poster(target) != null));
    }
    ui(() -> {
      dispatchPageTouch(down, down + (longDrag ? 40 : 220), MotionEvent.ACTION_UP, viewport.getWidth() * to, y + 2);
      if (longDrag && android.animation.ValueAnimator.areAnimatorsEnabled()) {
        try {
          var cover = ReaderCanvasController.class.getDeclaredField("pageCover");
          cover.setAccessible(true);
          check(cover.get(viewport) == null, "release does not capture a viewport bitmap");
          var field = ReaderCanvasController.class.getDeclaredField("pageTransition");
          field.setAccessible(true);
          Object motion = field.get(viewport);
          var animator = (android.animation.ValueAnimator) motion.getClass().getField("animator").get(motion);
          check(animator != null, "release starts settling immediately");
          long duration = a.getResources().getInteger(android.R.integer.config_shortAnimTime);
          check(animator.getDuration() <= duration * (1f - Math.abs(to - from)) + 2,
              "settling duration follows the remaining distance: " + animator.getDuration() + " ms, max="
                  + (duration * (1f - Math.abs(to - from)) + 2));
        } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
      }
    });
    until(() -> state(() -> !viewport.getPageMotionActive()));
    check(state(() -> (a.readerSession instanceof PdfReaderSession pdf ? pdf.canvas.currentPage()
        : ((ImageReaderSession) a.readerSession).canvas.currentPage()) == previous +
            (longDrag ? (to < from ? 1 : -1) : 0)), "slow distance threshold");
  }

  private void flingPage(ReaderCanvasController viewport, int direction) throws Exception {
    int previous = Integer.parseInt(textState(() -> Integer.toString(a.readerSession instanceof PdfReaderSession pdf
        ? pdf.canvas.currentPage() : ((ImageReaderSession) a.readerSession).canvas.currentPage())));
    long down = android.os.SystemClock.uptimeMillis();
    ui(() -> {
      float start = viewport.getWidth() * (direction > 0 ? .8f : .2f);
      float y = viewport.getHeight() * .6f;
      dispatchPageTouch(down, down, MotionEvent.ACTION_DOWN, start, y);
      for (int i = 1; i <= 3; i++)
        dispatchPageTouch(down, down + i * 20, MotionEvent.ACTION_MOVE, start - direction * a.getResources().getDisplayMetrics().density * 20f * i, y);
      check((a.readerSession instanceof PdfReaderSession pdf ? pdf.canvas.currentPage()
          : ((ImageReaderSession) a.readerSession).canvas.currentPage()) == previous, "brisk drag stays under finger before release");
      dispatchPageTouch(down, down + 70, MotionEvent.ACTION_UP, start - direction * a.getResources().getDisplayMetrics().density * 60f, y);
    });
    until(() -> state(() -> !viewport.getPageMotionActive()));
    check(state(() -> (a.readerSession instanceof PdfReaderSession pdf ? pdf.canvas.currentPage()
        : ((ImageReaderSession) a.readerSession).canvas.currentPage()) == previous + direction),
        "sixty-dp fling turns exactly one page");
  }

  private void dispatchPinchTouch(long down, long time, int action, float span, int count,
      ReaderCanvasController viewport) {
    dispatchPinchTouch(down, time, action, span, count, viewport, 0f, 0f);
  }

  private void dispatchPinchTouch(long down, long time, int action, float span, int count,
      ReaderCanvasController viewport, float offsetX, float offsetY) {
    MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count];
    MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
    for (int p = 0; p < count; p++) {
      properties[p] = new MotionEvent.PointerProperties();
      properties[p].id = p;
      properties[p].toolType = MotionEvent.TOOL_TYPE_FINGER;
      coords[p] = new MotionEvent.PointerCoords();
      coords[p].x = viewport.getWidth() / 2f + (p == 0 ? -span / 2 : span / 2) + offsetX;
      coords[p].y = viewport.getHeight() / 2f + offsetY;
      coords[p].pressure = 1;
      coords[p].size = 1;
    }
    MotionEvent event = MotionEvent.obtain(down, time, action, count, properties, coords,
        0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
    try { a.dispatchTouchEvent(event); } finally { event.recycle(); }
  }

  private void pinchThumbnails(ReaderCanvasController viewport) throws Exception {
    ReaderSession session = a.readerSession;
    for (boolean reverse : new boolean[] {true, false}) {
      long down = android.os.SystemClock.uptimeMillis();
      ui(() -> {
        dispatchPinchTouch(down, down, MotionEvent.ACTION_DOWN, viewport.getWidth() * .8f, 1, viewport);
        dispatchPinchTouch(down, down + 20, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            viewport.getWidth() * .8f, 2, viewport);
        dispatchPinchTouch(down, down + 40, MotionEvent.ACTION_MOVE, viewport.getWidth() * .6f, 2, viewport);
        dispatchPinchTouch(down, down + 60, MotionEvent.ACTION_MOVE, 10f, 2, viewport);
        check(session instanceof PdfReaderSession pdf ? pdf.canvas.scaling && !pdf.canvas.overview()
            : ((ImageReaderSession) session).canvas.scaling && !((ImageReaderSession) session).canvas.grid(),
            "held pinch remains reversible below the detector minimum span");
        ThumbnailTransition motion = session instanceof PdfReaderSession pdf ? pdf.canvas.thumbnailTransition
            : ((ImageReaderSession) session).canvas.thumbnailTransition;
        check(motion != null && Math.abs(motion.getProgress() - .5f) < .001f
            && motion.getBackgroundAlpha() == 127, "fingers reveal at most half the grid behind an opaque frame");
        check(motion.getGrid().size() <= 64, "transition scene stays bounded");
        RectF before = motion.rect();
        dispatchPinchTouch(down, down + 70, MotionEvent.ACTION_MOVE, 10f, 2, viewport, 40f, 70f);
        check(before.equals(motion.rect()), "translating the pinch centre does not move or reverse the frame");
      });
      // Let an actual frame render while both pointers remain down.
      getUiAutomation().waitForIdle(100, 1000);
      ui(() -> {
        float span = reverse ? viewport.getWidth() * .8f : 10f;
        if (reverse) dispatchPinchTouch(down, down + 80, MotionEvent.ACTION_MOVE, span, 2, viewport);
        ThumbnailTransition held = session instanceof PdfReaderSession pdf ? pdf.canvas.thumbnailTransition
            : ((ImageReaderSession) session).canvas.thumbnailTransition;
        RectF heldRect = held == null ? null : held.rect();
        float progress = held == null ? 0 : held.getProgress();
        int alpha = held == null ? 255 : held.getBackgroundAlpha();
        dispatchPinchTouch(down, down + 100, MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), span, 2, viewport);
        dispatchPinchTouch(down, down + 120, MotionEvent.ACTION_UP, span, 1, viewport);
        check((session instanceof PdfReaderSession pdf ? pdf.canvas.overview()
            : ((ImageReaderSession) session).canvas.grid()) == !reverse, "overview commits only on release past the threshold");
        check((session instanceof PdfReaderSession pdf ? pdf.canvas.currentPage()
            : ((ImageReaderSession) session).canvas.currentPage()) == 1, "pinch keeps the same source page");
        if (!reverse) {
          RectF target = session instanceof PdfReaderSession pdf ? pdf.canvas.pageRect(1)
              : ((ImageReaderSession) session).canvas.gridContentRect(1);
          check(target.left >= 0 && target.top >= 0 && target.right <= viewport.getWidth()
              && target.bottom <= viewport.getHeight(), "selected thumbnail lands inside the viewport");
          if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            check(viewport.getPageMotionActive(), "release animates into the selected cell");
            ThumbnailTransition continuing = session instanceof PdfReaderSession pdf ? pdf.canvas.thumbnailTransition
                : ((ImageReaderSession) session).canvas.thumbnailTransition;
            check(continuing == held && continuing.getProgress() == progress && continuing.getBackgroundAlpha() == alpha
                && Math.abs(continuing.rect().left - heldRect.left) < .01f
                && Math.abs(continuing.rect().top - heldRect.top) < .01f
                && Math.abs(continuing.rect().right - heldRect.right) < .01f
                && Math.abs(continuing.rect().bottom - heldRect.bottom) < .01f,
                "release continues the same position, size and background opacity without restarting");
          }
        }
      });
      until(() -> state(() -> session instanceof PdfReaderSession pdf
          ? !pdf.canvas.zoomTransition.running() : !((ImageReaderSession) session).canvas.zoomTransition.running()));
    }
  }

  private void pinchGridSteps(ReaderCanvasController viewport) throws Exception {
    ReaderSession session = a.readerSession;
    String previous = a.prefs.getString(PageLayouts.KEY, null);
    int previousColumns = PageLayouts.INSTANCE.initialColumns(a.prefs);
    try {
      ui(() -> {
        a.prefs.edit().putString(PageLayouts.KEY, "grid2,grid3,grid4,grid5").apply();
        if (session instanceof PdfReaderSession pdf) pdf.canvas.thumbnails(2);
        else ((ImageReaderSession) session).canvas.thumbnails(2);
      });
      until(() -> state(() -> session instanceof PdfReaderSession pdf ? !pdf.canvas.zoomTransition.running()
          : !((ImageReaderSession) session).canvas.zoomTransition.running()));
      int[] steps = {3, 4, 5, 5, 4, 3, 2, 0};
      for (int i = 0; i < steps.length; i++) {
        boolean inward = i < 4;
        int expected = steps[i];
        // Start spreading above Android's minimum scaling span, before the final move.
        float start = viewport.getWidth() * (inward ? .8f : .5f);
        float middle = viewport.getWidth() * (inward ? .6f : .65f);
        float end = inward ? 10f : viewport.getWidth() * .98f;
        long down = android.os.SystemClock.uptimeMillis();
        ui(() -> {
          dispatchPinchTouch(down, down, MotionEvent.ACTION_DOWN, start, 1, viewport);
          dispatchPinchTouch(down, down + 20,
              MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), start, 2, viewport);
          dispatchPinchTouch(down, down + 40, MotionEvent.ACTION_MOVE, middle, 2, viewport);
          dispatchPinchTouch(down, down + 60, MotionEvent.ACTION_MOVE, end, 2, viewport);
        });
        getUiAutomation().waitForIdle(100, 1000);
        ui(() -> {
          dispatchPinchTouch(down, down + 100,
              MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), end, 2, viewport);
          dispatchPinchTouch(down, down + 120, MotionEvent.ACTION_UP, end, 1, viewport);
        });
        until(() -> state(() -> session instanceof PdfReaderSession pdf ? !pdf.canvas.zoomTransition.running()
            : !((ImageReaderSession) session).canvas.zoomTransition.running()));
        ui(() -> {
          boolean grid = session instanceof PdfReaderSession pdf ? pdf.canvas.overview()
              : ((ImageReaderSession) session).canvas.grid();
          int columns = session instanceof PdfReaderSession pdf ? pdf.canvas.thumbnailColumns
              : ((ImageReaderSession) session).canvas.columns;
          check(expected == 0 ? !grid : grid && columns == expected,
              "one strong pinch changes only one enabled step: inward=" + inward + " expected=" + expected
                  + " columns=" + columns + " grid=" + grid);
        });
      }
    } finally {
      ui(() -> {
        if (previous == null) a.prefs.edit().remove(PageLayouts.KEY).apply();
        else a.prefs.edit().putString(PageLayouts.KEY, previous).apply();
        PageLayouts.INSTANCE.rememberColumns(a.prefs, previousColumns);
      });
    }
  }

  private void pinchMomentum(ReaderCanvasController viewport) throws Exception {
    ReaderSession session = a.readerSession;
    ui(() -> {
      if (session instanceof PdfReaderSession pdf) pdf.canvas.fit();
      else ((ImageReaderSession) session).canvas.zoomTo(PageZoom.Mode.FIT);
    });
    until(() -> state(() -> session instanceof PdfReaderSession pdf ? !pdf.canvas.zoomTransition.running()
        : !((ImageReaderSession) session).canvas.zoomTransition.running()));
    long down = android.os.SystemClock.uptimeMillis();
    ui(() -> {
      float width = viewport.getWidth();
      float density = a.getResources().getDisplayMetrics().density;
      dispatchPinchTouch(down, down, MotionEvent.ACTION_DOWN, width * .8f, 1, viewport);
      dispatchPinchTouch(down, down + 20, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), width * .8f, 2, viewport);
      dispatchPinchTouch(down, down + 40, MotionEvent.ACTION_MOVE, width * .6f, 2, viewport);
      dispatchPinchTouch(down, down + 60, MotionEvent.ACTION_MOVE, width * .6f - 24f * density, 2, viewport);
      dispatchPinchTouch(down, down + 80, MotionEvent.ACTION_MOVE, width * .6f - 48f * density, 2, viewport);
      ThumbnailTransition motion = session instanceof PdfReaderSession pdf ? pdf.canvas.thumbnailTransition
          : ((ImageReaderSession) session).canvas.thumbnailTransition;
      check(motion != null && motion.getProgress() < .5f, "closing pinch has not reached the distance-only threshold");
      dispatchPinchTouch(down, down + 90, MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), width * .6f - 48f * density, 2, viewport);
      dispatchPinchTouch(down, down + 100, MotionEvent.ACTION_UP, width * .6f - 48f * density, 1, viewport);
      check(session instanceof PdfReaderSession pdf ? pdf.canvas.overview() : ((ImageReaderSession) session).canvas.grid(),
          "closing momentum can complete thumbnail entry before the distance threshold");
    });
    until(() -> state(() -> session instanceof PdfReaderSession pdf ? !pdf.canvas.zoomTransition.running()
        : !((ImageReaderSession) session).canvas.zoomTransition.running()));
  }

  public void thumbnailPlacementTests() throws Exception {
    for (String asset : new String[] {"pdf/large.pdf", "comics/many.cbz"}) {
      step("Thumbnail placement, occupied neighbors and document ends: " + asset, () -> {
        File file = new File(a.getFilesDir(), "thumbnail-" + new File(asset).getName());
        try (InputStream in = getTargetContext().getAssets().open(asset);
            OutputStream out = new FileOutputStream(file)) {
          byte[] buffer = new byte[32768];
          int length;
          while ((length = in.read(buffer)) != -1) out.write(buffer, 0, length);
        }
        ReaderSession previous = a.readerSession;
        ui(() -> a.openUri(Uri.fromFile(file), DocumentKind.mime(file.getName())));
        until(() -> state(() -> a.ready && a.readerSession != previous &&
            (a.readerSession instanceof PdfReaderSession || a.readerSession instanceof ImageReaderSession)));
        ReaderSession session = a.readerSession;
        ReaderCanvasController viewport = session instanceof PdfReaderSession pdf ? pdf.canvas
            : ((ImageReaderSession) session).canvas;
        ui(() -> a.display.set(true));
        until(() -> state(() -> viewport.getHeight() == a.root.getHeight()));
        int count = Integer.parseInt(textState(() -> Integer.toString(session instanceof PdfReaderSession pdf
            ? pdf.canvas.pages.size() : ((ImageReaderSession) session).canvas.count)));
        for (int columns : new int[] {2, 3}) {
          for (int page : new int[] {17, 0, count - 1}) {
            ui(() -> {
              if (session instanceof PdfReaderSession pdf) {
                pdf.canvas.fit(); pdf.canvas.columns(columns); pdf.go(page); pdf.canvas.fit();
              } else {
                ImageReaderSession images = (ImageReaderSession) session;
                images.canvas.zoomTo(PageZoom.Mode.FIT); images.canvas.columns = columns;
                images.go(page); images.canvas.zoomTo(PageZoom.Mode.FIT);
              }
            });
            until(() -> state(() -> session instanceof PdfReaderSession pdf ? !pdf.canvas.zoomTransition.running()
                : !((ImageReaderSession) session).canvas.zoomTransition.running()));
            // Warm the future grid while the document is still in reading mode.
            until(() -> state(() -> {
              if (session instanceof PdfReaderSession pdf) {
                if (pdf.canvas.thumbnailPages.isEmpty()) return false;
                for (int p : pdf.canvas.thumbnailPages) {
                  if (pdf.canvas.previews.get(p) == null) return false;
                  if (pdf.canvas.cropEnabled && pdf.canvas.margins[p] == null) return false;
                }
                return !pdf.canvas.overview();
              }
              ImageReaderSession images = (ImageReaderSession) session;
              if (images.canvas.thumbnailPages.isEmpty()) return false;
              for (int p = images.canvas.thumbnailPages.getFirst(); p <= images.canvas.thumbnailPages.getLast(); p++)
                if (images.poster(p) == null) return false;
              return !images.canvas.grid();
            }));
            java.util.Set<Integer> prepared = new java.util.HashSet<>();
            ui(() -> {
              if (session instanceof PdfReaderSession pdf) {
                prepared.addAll(pdf.canvas.previews.snapshot().keySet());
                pdf.canvas.thumbnails();
              } else {
                ImageReaderSession images = (ImageReaderSession) session;
                for (int p = images.canvas.thumbnailPages.getFirst(); p <= images.canvas.thumbnailPages.getLast(); p++)
                  if (images.poster(p) != null) prepared.add(p);
                images.canvas.thumbnails();
              }
            });
            until(() -> state(() -> session instanceof PdfReaderSession pdf ? !pdf.canvas.zoomTransition.running()
                : !((ImageReaderSession) session).canvas.zoomTransition.running()));
            // Every occupied neighbor must have its own decoded preview, including at the ends.
            try { until(() -> state(() -> {
              if (session instanceof PdfReaderSession pdf) {
                int first = pdf.canvas.getLayout().pageAt(pdf.canvas.sy);
                int last = pdf.canvas.getLayout().lastAt(pdf.canvas.sy + viewport.getHeight());
                for (int p = first; p <= last; p++) {
                  RectF rect = pdf.canvas.pageRect(p);
                  // rowAt can include the preceding row, whose image is above the top gap.
                  if (rect.bottom <= 0 || rect.top >= viewport.getHeight()) continue;
                  if (pdf.canvas.previews.get(p) != null) continue;
                  boolean cached = false;
                  for (var entry : pdf.canvas.tiles.snapshot().entrySet()) {
                    var tile = entry.getKey();
                    if (tile.page() == p && tile.x() == 0 && tile.y() == 0
                        && tile.w() == tile.width() && tile.h() == tile.height()
                        && !entry.getValue().isRecycled()) { cached = true; break; }
                  }
                  if (!cached) return false;
                }
                return true;
              }
              ImageReaderSession images = (ImageReaderSession) session;
              if (images.canvas.cells.isEmpty()) return false;
              for (var cell : images.canvas.cells) if (images.poster(cell.page()) == null) return false;
              return true;
            })); } catch (AssertionError error) {
              String detail = textState(() -> {
                if (!(session instanceof PdfReaderSession pdf)) return "gallery";
                StringBuilder missing = new StringBuilder();
                int first = pdf.canvas.getLayout().pageAt(pdf.canvas.sy);
                int last = pdf.canvas.getLayout().lastAt(pdf.canvas.sy + viewport.getHeight());
                for (int p = first; p <= last; p++) if (pdf.canvas.previews.get(p) == null) {
                  int tiles = 0;
                  for (var tile : pdf.canvas.tiles.snapshot().keySet()) if (tile.page() == p) tiles++;
                  missing.append(" page=").append(p).append(" rect=").append(pdf.canvas.pageRect(p))
                      .append(" wanted=").append(pdf.canvas.wantedPages.contains(p))
                      .append(" pending=").append(pdf.canvas.previewPending.contains(p))
                      .append(" tiles=").append(tiles);
                }
                return missing.toString();
              });
              throw new AssertionError(asset + " columns=" + columns + " page=" + page + detail, error);
            }
            ui(() -> {
              RectF target;
              if (session instanceof PdfReaderSession pdf) {
                target = pdf.canvas.pageRect(page);
                check(pdf.canvas.currentPage() == page, "PDF selected page retained");
                if (page == 17) {
                  check(pdf.canvas.getLayout().pageAt(pdf.canvas.sy + pdf.canvas.gap()) ==
                      Math.max(0, page / columns - (columns == 3 ? 1 : 0)) * columns, "PDF neighbors fill the numbered grid");
                  check(Math.abs(target.centerX() - (pdf.canvas.left() + (page % columns) *
                      (pdf.canvas.getLayout().width + pdf.canvas.gap()) + pdf.canvas.getLayout().width / 2f)) < 1,
                      "PDF column follows the page number");
                }
                for (int p : pdf.canvas.wantedPages) {
                  RectF rect = pdf.canvas.pageRect(p);
                  if (rect.bottom > 0 && rect.top < viewport.getHeight())
                    check(prepared.contains(p), "PDF thumbnail was decoded before reducing the page");
                }
              } else {
                ImageReaderSession images = (ImageReaderSession) session;
                target = images.canvas.gridContentRect(page);
                check(images.canvas.currentPage() == page, "gallery selected frame retained");
                int first = images.canvas.cells.get(0).page();
                for (int i = 0; i < images.canvas.cells.size(); i++)
                  check(images.canvas.cells.get(i).page() == first + i, "gallery neighbors have no duplicates or gaps");
                for (var cell : images.canvas.cells)
                  check(prepared.contains(cell.page()), "gallery thumbnail was decoded before reducing the frame");
                if (page == 17) {
                  check(first == Math.max(0, page / columns - (columns == 3 ? 1 : 0)) * columns, "gallery requested row");
                  check(Math.abs(target.centerX() - (page % columns + .5f) * viewport.getWidth() / columns) < 1,
                      "gallery column follows the frame number");
                }
              }
              check(target.left >= 0 && target.top >= 0 && target.right <= viewport.getWidth()
                  && target.bottom <= viewport.getHeight(), "selected thumbnail stays fully visible: "
                      + asset + " columns=" + columns + " page=" + page + " rect=" + target
                      + " viewport=" + viewport.getWidth() + "x" + viewport.getHeight());
              if (page == count - 1) {
                if (session instanceof PdfReaderSession pdf) {
                  check(Math.abs(pdf.canvas.sy - Math.max(0, pdf.canvas.getLayout().total - viewport.getHeight())) < 1,
                      "last PDF grid rows fill the viewport");
                  pdf.canvas.scroll(0, 10000000);
                  check(Math.abs(pdf.canvas.sy - Math.max(0, pdf.canvas.getLayout().total - viewport.getHeight())) < 1,
                      "PDF grid cannot scroll into empty trailing rows");
                } else {
                  GalleryCanvas canvas = ((ImageReaderSession) session).canvas;
                  float top = canvas.top;
                  int anchor = canvas.anchor;
                  canvas.move(10000000);
                  check(anchor == canvas.anchor && Math.abs(top - canvas.top) < 1,
                      "gallery grid cannot scroll into empty trailing rows");
                }
              }
            });
          }
        }
        ui(() -> {
          if (session instanceof PdfReaderSession pdf) {
            pdf.canvas.mode(PdfReadMode.CONTINUOUS); pdf.go(17);
            pdf.canvas.zoomTo(PageZoom.Mode.STRIP_50);
          } else {
            ImageReaderSession images = (ImageReaderSession) session;
            images.canvas.setMode(PdfReadMode.CONTINUOUS); images.go(17);
            images.canvas.zoomTo(PageZoom.Mode.STRIP_50);
          }
        });
        until(() -> state(() -> session instanceof PdfReaderSession pdf ? !pdf.canvas.zoomTransition.running()
            : !((ImageReaderSession) session).canvas.zoomTransition.running()));
        ui(() -> {
          if (session instanceof PdfReaderSession pdf) {
            check(!pdf.canvas.overview() && pdf.canvas.getLayout().columns == 1
                && Math.abs(pdf.canvas.zoom - .5f) < .001f, "PDF half-width strip is one continuous column");
            pdf.go(17, false);
            check(pdf.canvas.currentPage() == 17, "PDF strip scroll starts on the requested page");
            float pageStep = pdf.canvas.pageRect(18).top - pdf.canvas.pageRect(17).top;
            pdf.canvas.scroll(0f, pageStep + 1f);
          } else {
            ImageReaderSession images = (ImageReaderSession) session;
            check(!images.canvas.grid() && images.canvas.step() == 1 && Math.abs(images.canvas.zoom - .5f) < .001f,
                "gallery half-width strip is one continuous column");
            images.go(17);
            check(images.canvas.currentPage() == 17, "gallery strip scroll starts on the requested page");
            images.canvas.move(images.canvas.rowHeight(17) + images.canvas.gap() + 1f);
          }
        });
        try {
          until(() -> state(() -> (session instanceof PdfReaderSession pdf ? pdf.canvas.currentPage()
              : ((ImageReaderSession) session).canvas.currentPage()) > 17));
        } catch (AssertionError failure) {
          throw new AssertionError(textState(() -> asset + " strip scroll: page=" +
              (session instanceof PdfReaderSession pdf ? pdf.canvas.currentPage()
                  : ((ImageReaderSession) session).canvas.currentPage())), failure);
        }
        ui(() -> a.display.set(false));
      });
    }
  }

  public void markdownTests() throws Exception {
    ui(() -> a.prefs.edit().putBoolean("book_scroll", false).putBoolean("book_paged", false).apply());
    bookOpen("markdown-extended.md");
    jsTrue("typeof ReaderMd!=='undefined'");
    js("ReaderMd.renderAll().then(function(){window.qaMdReady=true});true");
    jsTrue("window.qaMdReady===true");
    final String chapter = textState(() -> a.current.chmPath);
    final String pageUrl = textState(() -> a.page.getUrl());
    for (String kind : new String[] {"table", "code", "math", "mermaid"}) {
      step(
          "Markdown " + kind + " expanded Compose viewer, source and clipboard",
          () -> {
            if (kind.equals("code")) {
              // A requested block can leave the viewport before its payload reaches the dialog.
              js("document.querySelector('.md-block[data-md-kind=code]').style.marginTop='10000px';"
                  + "window.scrollTo(0,0);true");
            }
            js(
                "document.querySelector('.md-block[data-md-kind=\""
                    + kind
                    + "\"] [data-md-action=open]').click();true");
            until(
                () ->
                    state(
                        () ->
                            ((BookReaderSession) a.readerSession).inspector
                                    instanceof MarkdownInspectorDialog
                                && ((BookReaderSession) a.readerSession).inspector.isShowing()));
            AtomicReference<MarkdownInspectorDialog> holder = new AtomicReference<>();
            ui(
                () ->
                    holder.set(
                        (MarkdownInspectorDialog) ((BookReaderSession) a.readerSession).inspector));
            MarkdownInspectorDialog inspector = holder.get();
            WebView rendered = inspector.getRendered(), source = inspector.getSource();
            String selector =
                kind.equals("table")
                    ? "table td"
                    : kind.equals("code")
                        ? ".hljs-keyword"
                        : kind.equals("math") ? ".katex" : "svg";
            until(
                () ->
                    state(
                        () ->
                            rendered.getProgress() == 100
                                && MarkdownAssets.EXPANDED_URL.equals(rendered.getUrl())));
            AtomicReference<String> document = new AtomicReference<>();
            ui(
                () -> {
                  var request =
                      new android.webkit.WebResourceRequest() {
                        public Uri getUrl() {
                          return Uri.parse(MarkdownAssets.EXPANDED_URL);
                        }

                        public boolean isForMainFrame() {
                          return true;
                        }

                        public boolean isRedirect() {
                          return false;
                        }

                        public boolean hasGesture() {
                          return true;
                        }

                        public String getMethod() {
                          return "GET";
                        }

                        public java.util.Map<String, String> getRequestHeaders() {
                          return java.util.Map.of();
                        }
                      };
                  var response =
                      rendered.getWebViewClient().shouldInterceptRequest(rendered, request);
                  try (var input = response.getData()) {
                    check(response.getStatusCode() == 200, "expanded document served");
                    document.set(
                        new String(TextCodec.read(input, 2 * 1024 * 1024), StandardCharsets.UTF_8));
                  } catch (IOException error) {
                    throw new AssertionError(error);
                  }
                });
            check(
                !org.jsoup.Jsoup.parse(document.get()).select(selector).isEmpty(),
                "rendered block markup for " + kind + ": "
                    + document.get().substring(Math.max(0, document.get().length() - 800)));
            CountDownLatch painted = new CountDownLatch(1);
            ui(
                () ->
                    rendered.postVisualStateCallback(
                        1,
                        new WebView.VisualStateCallback() {
                          public void onComplete(long id) {
                            painted.countDown();
                          }
                        }));
            check(painted.await(30, TimeUnit.SECONDS), "real WebView painted expanded block");
            if (kind.equals("table") || kind.equals("code")) {
              CountDownLatch found = new CountDownLatch(1);
              AtomicInteger matches = new AtomicInteger();
              ui(
                  () -> {
                    rendered.setFindListener(
                        (active, count, done) -> {
                          if (done) {
                            matches.set(count);
                            found.countDown();
                          }
                        });
                    rendered.findAllAsync(kind.equals("table") ? "Масса" : "kinetic_energy");
                  });
              check(
                  found.await(30, TimeUnit.SECONDS) && matches.get() > 0,
                  "text found in real expanded document");
              ui(
                  () -> {
                    rendered.setFindListener(null);
                    rendered.clearMatches();
                  });
            }
            check(
                MarkdownAssets.EXPANDED_URL.equals(textState(rendered::getUrl)),
                "in-memory viewer URL");
            until(() -> clickAccessibleDescription(a.s(R.string.md_source)));
            until(() -> state(inspector::getShowingSource));
            check(
                "true".equals(js(source, "document.querySelector('.line')!==null")),
                "source line numbers");
            until(() -> clickAccessibleDescription(a.s(R.string.copy)));
            ui(
                () -> {
                  var clipboard =
                      (android.content.ClipboardManager)
                          a.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                  check(
                      clipboard.getPrimaryClip() != null
                          && clipboard.getPrimaryClip().getItemAt(0).getText().length() > 0,
                      "copied source");
                  check(
                      rendered == inspector.getRendered() && source == inspector.getSource(),
                      "stable WebViews");
                });
            until(() -> clickAccessibleDescription(a.s(R.string.close)));
            until(() -> state(() -> !inspector.isShowing()));
            if (kind.equals("code"))
              js("document.querySelector('.md-block[data-md-kind=code]').style.marginTop='';true");
            ui(
                () ->
                    check(
                        chapter.equals(a.current.chmPath) && pageUrl.equals(a.page.getUrl()),
                        "reading chapter preserved"));
          });
    }
    step(
        "Markdown rendering cache remains bounded",
        () -> {
          jsTrue(
              "(function(){var s=ReaderMd.stats();return"
                  + " s.cacheBytes<=4194304&&s.cacheEntries<=32&&s.live<=48&&s.retained===0})()");
        });
  }

  public void bookTests() throws Exception {
    ui(() -> a.prefs.edit().putBoolean("book_scroll", false).putBoolean("book_paged", false).apply());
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
          until(
              () ->
                  state(
                      () ->
                          ((BookReaderSession) a.readerSession).getDialog()
                              instanceof BookDialog.Text));
          until(() -> clickAccessibleDescription(a.s(R.string.close)));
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
          // Exercise a real change on repeated runs: selected radio rows have no click action.
          int font = state(() -> a.prefs.getInt("book_font", 2) == 3) ? 2 : 3;
          int label = font == 3 ? R.string.book_mono : R.string.book_serif;
          String family = font == 3 ? "monospace" : "serif";
          ui(() -> app.reader404.ui.ViewerSettingsUi.INSTANCE.typographyOption(a, 0));
          until(() -> clickAccessibleDescription(a.s(label)));
          until(() -> state(() -> a.ready && a.prefs.getInt("book_font", 0) == font));
          jsTrue("getComputedStyle(document.querySelector('p')).fontFamily.includes('" + family + "')");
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
                r.searchQuery("ORCHID505");
              });
          openBookSearchResult(2, 0);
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
                a.store.places.clear(a.current);
                a.store.places.add(a.current, "Chapter 2", "", "text", false, 0, -1);
              });
          resumeBook("reader.fb2");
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
                r.searchQuery("KINDLE606");
              });
          openBookSearchResult(2, 1);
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
                .putString(app.reader404.reader.PageLayouts.KEY, "strip50,grid3")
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
          ui(() -> check(!a.getWorkspace().getValue().getSourceVisible(), "source hidden"));
        });
    step(
        "DjVu text-layer search integrates with page highlighting",
        () -> {
          ui(
              () -> {
                a.startSearch(false);
                a.changeSearch("DJVU707");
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
                check(a.searchCounter().toString().contains("2"), "two page matches");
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
                var menu = reader.tools();
                check(ReaderToolEntry.find(menu, 8) == null, "no unsupported OCR command");
                check(ReaderToolEntry.find(menu, 13).activate(), "tool 13");
                menu = reader.tools();
                check(ReaderToolEntry.find(menu, 104) == null, "thumbnail columns moved to settings");
                a.prefs.edit().putString(app.reader404.reader.PageLayouts.KEY, "strip50,grid4").apply();
                reader.canvas.columns(4);
                menu = reader.tools();
                check(ReaderToolEntry.find(menu, 21).activate(), "tool 21");
                menu = reader.tools();
                reader.themePages(PageThemeScope.ALL);
                check(
                    reader.canvas.cropEnabled
                        && reader.canvas.thumbnailColumns == 4
                        && reader.canvas.readMode == PdfReadMode.PAGED
                        && reader.canvas.pageColors != null,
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
    File normal = File.createTempFile("qa-reader-", ".pdf", getTargetContext().getCacheDir());
    java.nio.file.Files.copy(pdfFixture("reader.pdf").toPath(), normal.toPath(),
        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    // This scenario checks original page numbers. Other suites deliberately retain
    // their split settings; a fresh document has no old progress or portable profile.
    ui(() -> app.reader404.reader.SpreadSettings.INSTANCE.choose(a.prefs,
        new app.reader404.storage.DocRef(Uri.fromFile(normal).toString()).id(),
        new app.reader404.reader.SpreadSettings.Configuration(
            app.reader404.reader.SpreadSettings.Method.OFF, app.reader404.reader.SpreadSettings.Order.LEFT)));
    File locked = pdfFixture("password.pdf"),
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
          ui(() -> check(!a.getWorkspace().getValue().getSourceVisible(), "binary source is hidden"));
        });
    step(
        "PDF window dispatch reaches Compose through the fullscreen overlay",
        () -> {
          PdfReaderSession reader = (PdfReaderSession) a.readerSession;
          ui(() -> a.display.set(true));
          try {
            until(() -> state(() -> reader.canvas.getWidth() == a.getRoot().getWidth()
                && reader.canvas.getHeight() == a.getRoot().getHeight()));
          } catch (Throwable failure) {
            throw new AssertionError(textState(() -> "fullscreen layout: canvas=" + reader.canvas.getWidth()
                + "x" + reader.canvas.getHeight() + " root=" + a.getRoot().getWidth()
                + "x" + a.getRoot().getHeight() + " screen=" + a.screen
                + " active=" + a.display.active() + " source=" + a.sourceOpen
                + " search=" + a.finding), failure);
          }
          ui(() -> reader.canvas.zoomTo(PageZoom.Mode.FIT));
          until(() -> state(() -> !reader.canvas.zoomTransition.running()));
          AtomicReference<PageZoom.Mode> expected = new AtomicReference<>();
          ui(
              () -> {
                expected.set(
                    PageZoom.next(
                        reader.canvas.zoom,
                        a.prefs,
                        reader.canvas.metrics(reader.canvas.currentPage())));
                View surface = a.getRoot();
                View window = a.getWindow().getDecorView();
                int[] at = new int[2], rootAt = new int[2];
                surface.getLocationOnScreen(at);
                window.getLocationOnScreen(rootAt);
                float x = at[0] - rootAt[0] + surface.getWidth() / 2f;
                float y = at[1] - rootAt[1] + surface.getHeight() / 2f;
                long start = android.os.SystemClock.uptimeMillis();
                int[] actions = {
                  MotionEvent.ACTION_DOWN,
                  MotionEvent.ACTION_UP,
                  MotionEvent.ACTION_DOWN,
                  MotionEvent.ACTION_UP
                };
                int[] delays = {0, 30, 90, 120};
                for (int i = 0; i < actions.length; i++) {
                  MotionEvent event =
                      MotionEvent.obtain(start, start + delays[i], actions[i], x, y, 0);
                  try {
                    check(window.dispatchTouchEvent(event), "Window dispatch accepts touch");
                  } finally {
                    event.recycle();
                  }
                }
              });
          try {
            until(() -> state(() -> !reader.canvas.zoomTransition.running()
                && expected.get().id.equals(reader.canvas.zoomMode)));
          } catch (Throwable failure) {
            throw new AssertionError(textState(() -> "fullscreen double tap: expected=" + expected.get()
                + " actual=" + reader.canvas.zoomMode + " canvas=" + reader.canvas.getWidth()
                + "x" + reader.canvas.getHeight() + " root=" + a.getRoot().getWidth()
                + "x" + a.getRoot().getHeight() + " page=" + reader.canvas.currentPage()
                + " motion=" + reader.canvas.zoomTransition.running()), failure);
          }
          until(() -> state(() -> reader.canvas.tiles.size() > 0));
          ui(() -> a.display.set(false));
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
              });
          String savedId = textState(() -> a.current.id());
          until(() -> {
            var saved = a.store.get(savedId);
            return saved != null && saved.pdfPage == 2;
          });
          ui(
              () -> {
                PdfReaderSession pdf = (PdfReaderSession) a.readerSession;
                pdf.themePages(PageThemeScope.ALL);
                check(pdf.canvas.pageColors != null, "independent PDF page colors");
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
                check(pdf.canvas.pageColors != null, "PDF page theme retained");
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
                              && ((PdfReaderSession) a.readerSession).getOcr().getProgress()
                                  == null));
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
    ServerSocket socket = new ServerSocket(19091, 8, java.net.InetAddress.getByName("127.0.0.1"));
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
            a.setBooleanPreference("network", true, true);
            a.leaveAux();
          });
      until(() -> state(() -> a.ready && a.page != null));
      Thread.sleep(1000);
      check(hits.get() == 0, "Internet access must not enable loopback resources");
      boolean localGranted = android.os.Build.VERSION.SDK_INT < 37 ||
          a.checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK)
              == android.content.pm.PackageManager.PERMISSION_GRANTED;
      ui(
          () -> {
            a.openAux("settings");
            a.setBooleanPreference("network", false, true);
            if (localGranted) a.setBooleanPreference("local_network", true, true);
            a.leaveAux();
          });
      until(() -> state(() -> a.ready && a.page != null));
      if (!localGranted) {
        check(!a.prefs.getBoolean("local_network", false), "local access remains off");
        report.append("SKIP loopback loading with LAN enabled, QA package lacks permission\n");
        return;
      }
      until(() -> hits.get() > 0);
      ui(
          () -> {
            a.openAux("settings");
            a.setBooleanPreference("local_network", false, true);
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
