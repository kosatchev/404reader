package app.reader404.ui;

import app.reader404.AcceptanceRunner;
import app.reader404.MainActivity;
import app.reader404.formats.ComicArchive;
import app.reader404.formats.PdfReadMode;
import app.reader404.media.ImageSettings;
import app.reader404.library.ReaderDataLocation;
import app.reader404.reader.DocumentKind;
import app.reader404.reader.PageZoom;
import app.reader404.reader.SpreadSettings;
import app.reader404.storage.StorageAccess;

import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;

/** Real Android archive decoding and the shared Compose page viewer, using private QA fixtures. */
public final class ComicAcceptance {
  private static final SpreadSettings.Configuration WHOLE = new SpreadSettings.Configuration(SpreadSettings.Method.OFF, SpreadSettings.Order.LEFT);
  private static final SpreadSettings.Configuration LEFT_HALVES = new SpreadSettings.Configuration(SpreadSettings.Method.HALF, SpreadSettings.Order.LEFT);
  public static void run(AcceptanceRunner runner) throws Exception {
    runSources(runner, false);
    runSources(runner, true);
    protectedZip(runner);
    mixedImages(runner, false);
    mixedImages(runner, true);
    animatedHalves(runner);
    halves(runner, 0);
    halves(runner, 1);
  }

  private static void protectedZip(AcceptanceRunner runner) throws Exception {
    runner.step("Encrypted CBZ keeps its password diagnosis through file and SAF routes", () -> {
      File file = new File(runner.a.getFilesDir(), "fixtures/comics/password.cbz");
      for (Uri source : new Uri[] {Uri.fromFile(file),
          DocumentsContract.buildDocumentUri(runner.fixtureAuthority, "root/comics/password.cbz")}) {
        try (ComicArchive archive = ComicArchive.open(runner.getTargetContext(), new StorageAccess(runner.getTargetContext()), source)) {
          archive.extract(0);
          runner.check(false, "encrypted ZIP must not become a readable page");
        } catch (java.io.IOException expected) {
          runner.check("comic_password".equals(expected.getMessage()), "password diagnosis: " + expected.getMessage());
        }
        runner.check(file.isFile(), "encrypted original preserved");
      }
    });
  }

  private static ImageReaderSession open(AcceptanceRunner runner, Uri source, Runnable command) throws Exception {
    AtomicReference<ReaderSession> before = new AtomicReference<>();
    runner.ui(() -> { before.set(runner.a.readerSession); command.run(); });
    runner.until(() -> runner.state(() -> runner.a.ready && runner.a.readerSession != before.get()
        && runner.a.readerSession instanceof ImageReaderSession
        && ((ImageReaderSession) runner.a.readerSession).comic != null
        && runner.a.current.uri.equals(source.toString())));
    return (ImageReaderSession) runner.a.readerSession;
  }

  private static ImageReaderSession configure(AcceptanceRunner runner, ImageReaderSession reader,
      SpreadSettings.Configuration spread) throws Exception {
    org.json.JSONObject settings = new org.json.JSONObject().put("useGlobal", false)
        .put("method", spread.getMethod().name().toLowerCase(java.util.Locale.ROOT))
        .put("order", spread.getOrder() == SpreadSettings.Order.LEFT ? "ltr" : "rtl")
        .put("pageRules", new org.json.JSONObject());
    AtomicReference<app.reader404.storage.DocRef> position = new AtomicReference<>();
    runner.ui(() -> {
      runner.a.savePosition();
      SpreadSettings.INSTANCE.restore(runner.a.prefs, reader.getSpreadIdentity(), settings, name -> name);
      position.set(runner.a.current.copy());
    });
    ComicTestState.persist(runner, position.get());
    return open(runner, Uri.parse(position.get().uri), () -> runner.a.open(position.get().copy(), false, false, false));
  }

  private static void animatedHalves(AcceptanceRunner runner) throws Exception {
    runner.step("RAR7 animation classification keeps animated pages whole and preserves a static half", () -> {
      runner.ui(() -> runner.a.prefs.edit().putInt(SpreadSettings.IMAGES, 1)
          .putInt(SpreadSettings.IMAGES + ":order", 0).putString("image_read_mode", "paged").apply());
      Uri source = Uri.fromFile(new File(runner.a.getFilesDir(), "fixtures/comics/mixed-images7.cbr"));
      ImageReaderSession reader = configure(runner,
          open(runner, source, () -> runner.a.openUri(source, DocumentKind.mime("mixed-images7.cbr"))), LEFT_HALVES);
      for (int page : new int[] {5, 6, 7}) {
        runner.ui(() -> reader.go(reader.sequence.index(page, 2)));
        runner.until(() -> runner.state(() -> reader.sequence.isWhole(page)
            && reader.sequence.part(reader.canvas.currentPage()).getSource() == page && reader.poster(reader.canvas.currentPage()) != null));
        runner.check(runner.state(() -> reader.photo(reader.canvas.currentPage()).metadata().animated()), "animated source classified");
      }
      runner.until(() -> runner.state(() -> reader.count == 19));
      runner.ui(() -> reader.go(reader.sequence.index(10, 2)));
      runner.until(() -> runner.state(() -> reader.sequence.part(reader.canvas.currentPage()).getSource() == 10
          && reader.sequence.part(reader.canvas.currentPage()).getHalf() == 2 && reader.poster(reader.canvas.currentPage()) != null));
      runner.ui(() -> runner.a.savePosition());
      app.reader404.storage.DocRef saved = runner.a.current.copy();
      runner.check(saved.pdfPage == 10 && saved.pageHalf == 2, "static half uses physical archive page");
      ImageReaderSession restored = open(runner, source, () -> runner.a.open(saved.copy(), false, false, false));
      runner.until(() -> runner.state(() -> restored.poster(restored.canvas.currentPage()) != null));
      runner.check(runner.state(() -> restored.sequence.part(restored.canvas.currentPage()).getSource() == 10
          && restored.sequence.part(restored.canvas.currentPage()).getHalf() == 2), "static half restored after animated page collapse");
    });
  }

  private static void halves(AcceptanceRunner runner, int order) throws Exception {
    runner.step("Solid RAR7 halves, bookmark and reopen: " + (order == 0 ? "left first" : "right first"), () -> {
      SpreadSettings.Configuration spread = new SpreadSettings.Configuration(SpreadSettings.Method.HALF,
          order == 0 ? SpreadSettings.Order.LEFT : SpreadSettings.Order.RIGHT);
      runner.ui(() -> runner.a.prefs.edit().putInt(SpreadSettings.IMAGES, 1)
          .putInt(SpreadSettings.IMAGES + ":order", order).putString("image_read_mode", "paged").apply());
      for (String name : new String[] {"mixed57.cbr", "fractional7.cbr"}) {
        Uri source = Uri.fromFile(new File(runner.a.getFilesDir(), "fixtures/comics/" + name));
        ImageReaderSession reader = configure(runner,
            open(runner, source, () -> runner.a.openUri(source, DocumentKind.mime(name))), spread);
        int selected = reader.sequence.index(2, 2);
        runner.check(reader.count == 6, name + " has virtual halves");
        runner.ui(() -> reader.go(selected));
        runner.until(() -> runner.state(() -> reader.canvas.currentPage() == selected && reader.poster(selected) != null));
        runner.ui(() -> runner.a.savePosition());
        app.reader404.storage.DocRef saved = runner.a.current.copy();
        runner.check(saved.pdfPage == 2 && saved.pageHalf == 2 && saved.uri.equals(source.toString()), "physical page and half saved");
        app.reader404.library.ReadingBookmark mark = new app.reader404.library.ReadingBookmark(
            "comic-half", saved.copy(), "Right half", "Right half", "page", false, 0, 0, 1);
        runner.ui(() -> { reader.go(0); runner.check(reader.openBookmark(mark), "bookmark accepted"); });
        runner.until(() -> runner.state(() -> reader.canvas.currentPage() == selected));
        ImageReaderSession restored = open(runner, source, () -> runner.a.open(saved.copy(), false, false, false));
        runner.until(() -> runner.state(() -> restored.poster(restored.canvas.currentPage()) != null));
        runner.check(runner.state(() -> restored.sequence.part(restored.canvas.currentPage()).getSource() == 2
            && restored.sequence.part(restored.canvas.currentPage()).getHalf() == 2), "right half survives reopen");
      }
      runner.ui(() -> runner.a.prefs.edit().putInt(SpreadSettings.IMAGES, 0).putInt(SpreadSettings.IMAGES + ":order", 0).apply());
    });
  }

  private static void mixedImages(AcceptanceRunner runner, boolean saf) throws Exception {
    runner.step("RAR7 solid mixed image bytes, rendering and animation lifecycle: " + (saf ? "SAF" : "file"), () -> {
      String name = "mixed-images7.cbr";
      File file = new File(runner.a.getFilesDir(), "fixtures/comics/" + name);
      Uri source = saf ? DocumentsContract.buildDocumentUri(runner.fixtureAuthority, "root/comics/" + name) : Uri.fromFile(file);
      runner.ui(() -> {
        runner.a.prefs.edit().putInt(SpreadSettings.IMAGES, 0)
            .putString("image_read_mode", "paged").putBoolean(ImageSettings.AUTO_ANIMATION, true).apply();
      });
      ImageReaderSession images = configure(runner,
          open(runner, source, () -> runner.a.openUri(source, DocumentKind.mime(name))), WHOLE);
      runner.check(images.count == 11, "all mixed image pages indexed");
      for (int page = 0; page < images.count; page++) {
        int selected = page;
        String member = images.comic.pages.get(page).name();
        runner.ui(() -> { images.canvas.setMode(PdfReadMode.PAGED); images.go(selected); });
        runner.until(() -> runner.state(() -> images.canvas.currentPage() == selected && images.poster(selected) != null));
        runner.check(runner.state(() -> images.photo(selected) != null && images.photo(selected).error().isEmpty()), member + " renders");
        try (java.io.InputStream original = runner.getTargetContext().getAssets().open(member)) {
          java.io.ByteArrayOutputStream expected = new java.io.ByteArrayOutputStream();
          byte[] buffer = new byte[32768];
          for (int count; (count = original.read(buffer)) != -1;) expected.write(buffer, 0, count);
          runner.check(Arrays.equals(expected.toByteArray(), Files.readAllBytes(new File(images.comic.extract(page).getPath()).toPath())), member + " byte identity");
        }
        if (member.endsWith("14-rotated.jpg")) runner.check(runner.state(() -> images.photo(selected).metadata().orientation() != 1), "JPEG orientation survives extraction");
        if (runner.state(() -> images.photo(selected).metadata().animated())) {
          runner.until(() -> runner.state(() -> images.animation != null && images.animationPage == selected));
          runner.ui(() -> { images.active(false); runner.check(images.animation == null, "background releases animation"); images.active(true); });
        }
      }
      runner.check(images.comic.cacheBytes <= ComicArchive.CACHE_LIMIT && images.comic.cached.size() <= ComicArchive.CACHE_FILES, "mixed image cache remains bounded");
    });
  }

  private static void runSources(AcceptanceRunner runner, boolean saf) throws Exception {
    MainActivity app = runner.a;
    File directory = new File(app.getFilesDir(), "fixtures/comics");
    for (String name :
        new String[] {"reader.cbz", "reader4.cbr", "reader5.cbr", "solid4.cbr", "solid5.cbr",
            "reader7.cbr", "solid7.cbr", "mixed57.cbr", "compat7.cbr", "fractional7.cbr"}) {
      runner.step(
          "Comic " + (saf ? "SAF" : "file") + " decoder, navigation and Compose page surface: " + name,
          () -> {
            File fixture = new File(directory, name);
            Uri source = saf
                ? DocumentsContract.buildDocumentUri(runner.fixtureAuthority, "root/comics/" + name)
                : Uri.fromFile(fixture);
            try (ComicArchive archive =
                ComicArchive.open(
                    runner.getTargetContext(),
                    new StorageAccess(runner.getTargetContext()),
                    source)) {
              runner.check(
                  archive.pages.size() == 3 && archive.extractedPages == 0,
                  "metadata index without extraction");
              runner.check(archive.owned == saf, "provider copy ownership");
              runner.check(
                  archive.pages.get(1).name().equals("pages/2.png")
                      && archive.pages.get(2).name().equals("pages/11.png"),
                  "natural page order");
              for (int page : new int[] {2, 0, 1}) {
                File original = new File(directory, archive.pages.get(page).name());
                File extracted = new File(archive.extract(page).getPath());
                runner.check(
                    Arrays.equals(
                        Files.readAllBytes(original.toPath()),
                        Files.readAllBytes(extracted.toPath())),
                    "random extraction matches original image");
              }
              runner.check(
                  archive.cacheBytes <= ComicArchive.CACHE_LIMIT
                      && archive.cached.size() <= ComicArchive.CACHE_FILES,
                  "bounded extraction cache");
            }
            ImageReaderSession reader = open(runner, source, () -> app.openUri(source, DocumentKind.mime(name)));
            runner.ui(() -> { reader.canvas.setMode(PdfReadMode.PAGED); reader.canvas.zoomTo(PageZoom.Mode.FIT); });
            for (int page : new int[] {2, 0, 1, 2}) {
              runner.ui(() -> reader.go(reader.sequence.index(page, 0)));
              runner.until(() -> runner.state(() -> reader.sequence.part(reader.canvas.currentPage()).getSource() == page
                  && reader.poster(reader.canvas.currentPage()) != null));
              runner.check(
                  runner.state(() -> reader.photo(reader.canvas.currentPage()) != null
                      && reader.photo(reader.canvas.currentPage()).error().isEmpty()),
                  "decoded page without error");
            }
            runner.check(
                runner.state(
                    () ->
                        reader.sequence.getSources() == 3
                            && app.current.uri.equals(source.toString())
                            && reader.sequence.part(reader.canvas.currentPage()).getSource() == 2),
                "archive identity and decoded page: " + runner.textState(() ->
                    "count=" + reader.count + ", page=" + reader.canvas.currentPage()
                        + ", uri=" + app.current.uri + ", expected=" + source
                        + ", projection=" + reader.sequence.getMode()
                        + ", setting=" + SpreadSettings.INSTANCE.configuration(app.prefs, SpreadSettings.IMAGES,
                            new app.reader404.storage.DocRef(source.toString()).id()).getMethod()
                        + ", data=" + app.prefs.getString(ReaderDataLocation.KEY, "folders")));
          });
    }
    runner.step(
        "Comic " + (saf ? "SAF" : "file") + " bookmark, reopen and fit preserve the selected archive page",
        () -> {
          ImageReaderSession previous = (ImageReaderSession) app.readerSession;
          runner.ui(
              () -> {
                app.savePosition();
                app.store.places.clear(app.current);
                app.store.places.addPage(app.current, 2);
                app.open(app.current.copy(), false, false, false);
              });
          runner.until(
              () ->
                  runner.state(
                      () ->
                          app.ready
                              && app.readerSession != previous
                              && app.readerSession instanceof ImageReaderSession));
          ImageReaderSession reader = (ImageReaderSession) app.readerSession;
          runner.until(
              () ->
                          runner.state(() -> reader.sequence.part(reader.canvas.currentPage()).getSource() == 2
                              && reader.poster(reader.canvas.currentPage()) != null));
          runner.ui(
              () -> {
                runner.check(
                    app.store.places.pages(app.current).equals(Collections.singletonList(2)),
                    "page bookmark");
                reader.canvas.zoomTo(PageZoom.Mode.FIT);
              });
          runner.until(
              () ->
                  runner.state(
                      () -> reader.canvas.zoomMode.equals("fit") && !reader.canvas.grid()));
        });
  }
}
