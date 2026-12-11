package app.reader404.ui;

import app.reader404.AcceptanceRunner;
import app.reader404.MainActivity;
import app.reader404.formats.ComicArchive;
import app.reader404.formats.PdfReadMode;
import app.reader404.reader.DocumentKind;
import app.reader404.reader.PageZoom;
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
  public static void run(AcceptanceRunner runner) throws Exception {
    runSources(runner, false);
    runSources(runner, true);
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
            AtomicReference<ReaderSession> previous = new AtomicReference<>();
            runner.ui(
                () -> {
                  previous.set(app.readerSession);
                  app.openUri(source, DocumentKind.mime(name));
                });
            runner.until(
                () ->
                    runner.state(
                        () ->
                            app.ready
                                && app.readerSession != previous.get()
                                && app.readerSession instanceof ImageReaderSession
                                && ((ImageReaderSession) app.readerSession).comic != null));
            ImageReaderSession reader = (ImageReaderSession) app.readerSession;
            runner.ui(() -> reader.canvas.setMode(PdfReadMode.PAGED));
            for (int page : new int[] {2, 0, 1, 2}) {
              runner.ui(() -> reader.go(page));
              runner.until(() -> runner.state(() -> reader.canvas.currentPage() == page && reader.poster(page) != null));
              runner.check(
                  runner.state(() -> reader.photo(page) != null && reader.photo(page).error().isEmpty()),
                  "decoded page without error");
            }
            runner.check(
                runner.state(
                    () ->
                        reader.count == 3
                            && app.current.uri.equals(source.toString())
                            && reader.canvas.currentPage() == 2),
                "archive identity and decoded page");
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
                  runner.state(() -> reader.canvas.currentPage() == 2 && reader.poster(2) != null));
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
