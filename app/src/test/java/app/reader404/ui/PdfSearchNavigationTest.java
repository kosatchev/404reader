package app.reader404.ui;

import static org.junit.Assert.*;
import android.net.Uri;
import android.graphics.RectF;
import app.reader404.formats.PdfEngine;
import java.io.File;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, shadows = ActivityTest.Workers.class)
public class PdfSearchNavigationTest {
    private final PdfReaderTest fixture = new PdfReaderTest();
    @org.junit.Rule public final ReaderUiRule readerUi = fixture.readerUi;
    private app.reader404.MainActivity a;
    private PdfReaderTest.FakePdf fake;
    @org.junit.Before public void start() { fixture.start(); a = fixture.a; }
    @org.junit.After public void stop() { fixture.stop(); }
    private void await(BooleanSupplier condition) throws Exception { fixture.await(condition); }

    private static class HeldPdf extends PdfReaderTest.FakePdf {
        final boolean holdBounds;
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        HeldPdf(boolean holdBounds) { this.holdBounds = holdBounds; }
        void hold() {
            entered.countDown();
            try { assertTrue("Backend gate was not released", release.await(7, TimeUnit.SECONDS)); }
            catch (InterruptedException e) { throw new AssertionError(e); }
        }
        @Override public List<PdfEngine.Match> search(int page, String query, BooleanSupplier stop) {
            if (!holdBounds && page == 0 && query.equals("needle")) hold();
            return super.search(page, query, stop);
        }
        @Override public List<RectF> bounds(PdfEngine.Match match) {
            if (holdBounds) hold();
            return super.bounds(match);
        }
    }

    private PdfReaderSession openHeld(HeldPdf engine) throws Exception {
        a.pdfFactory = (file, password) -> engine;
        fake = engine;
        File file = new File(a.getFilesDir(), "search-navigation.pdf");
        Files.write(file.toPath(), "%PDF-1.7\nfixture".getBytes(StandardCharsets.UTF_8));
        a.openUri(Uri.fromFile(file), "application/pdf");
        await(() -> a.ready && a.readerSession instanceof PdfReaderSession);
        PdfReaderSession pdf = (PdfReaderSession) a.readerSession;
        pdf.canvas.resize(360, 640);
        return pdf;
    }

    private void drain(PdfReaderSession pdf) throws Exception {
        for (int i = 0; i < 20; i++) {
            pdf.worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        }
    }

    @Test public void newerManualPageSurvivesDelayedWholeDocumentScan() throws Exception {
        HeldPdf engine = new HeldPdf(false);
        PdfReaderSession pdf = openHeld(engine);
        try {
            a.startSearch(false); a.changeSearch("needle");
            assertTrue(engine.entered.await(5, TimeUnit.SECONDS));
            pdf.go(3);
            assertEquals(3, pdf.canvas.currentPage());
            engine.release.countDown();
            drain(pdf);
            assertEquals(3, a.searchTotal);
            assertEquals("A finished old search must not undo a newer page command", 3, pdf.canvas.currentPage());
        } finally { engine.release.countDown(); }
    }

    @Test public void newerManualPageSurvivesDelayedResultGeometry() throws Exception {
        HeldPdf engine = new HeldPdf(true);
        PdfReaderSession pdf = openHeld(engine);
        try {
            a.startSearch(false); a.changeSearch("needle");
            await(() -> engine.entered.getCount() == 0);
            assertFalse(a.busySearch);
            pdf.go(3);
            assertEquals(3, pdf.canvas.currentPage());
            engine.release.countDown();
            drain(pdf);
            assertEquals("Late result bounds must not undo a newer page command", 3, pdf.canvas.currentPage());
        } finally { engine.release.countDown(); }
    }

    @Test public void undisturbedSearchStillRevealsItsFirstResult() throws Exception {
        HeldPdf engine = new HeldPdf(false);
        PdfReaderSession pdf = openHeld(engine);
        try {
            pdf.go(3);
            a.startSearch(false); a.changeSearch("needle");
            assertTrue(engine.entered.await(5, TimeUnit.SECONDS));
            engine.release.countDown(); drain(pdf);
            assertEquals(3, a.searchTotal);
            assertEquals(0, pdf.canvas.currentPage());
            assertEquals(0, pdf.canvas.highlightPage);
        } finally { engine.release.countDown(); }
    }

    @Test public void explicitNextResultStillNavigatesAfterManualPageChange() throws Exception {
        HeldPdf engine = new HeldPdf(false);
        PdfReaderSession pdf = openHeld(engine);
        try {
            a.startSearch(false); a.changeSearch("needle");
            assertTrue(engine.entered.await(5, TimeUnit.SECONDS));
            engine.release.countDown(); drain(pdf);
            pdf.go(3);
            a.finder.next(true); drain(pdf);
            assertEquals(2, pdf.canvas.currentPage());
            assertEquals(2, a.searchCurrent);
        } finally { engine.release.countDown(); }
    }

    @Test public void closingSearchDiscardsItsDelayedReveal() throws Exception {
        HeldPdf engine = new HeldPdf(false);
        PdfReaderSession pdf = openHeld(engine);
        try {
            a.startSearch(false); a.changeSearch("needle");
            assertTrue(engine.entered.await(5, TimeUnit.SECONDS));
            pdf.go(3); a.closeSearch();
            engine.release.countDown(); drain(pdf);
            assertEquals(3, pdf.canvas.currentPage());
            assertEquals(-1, pdf.canvas.highlightPage);
            assertNull(a.finder);
        } finally { engine.release.countDown(); }
    }
    private PdfReaderSession openMultilineText() throws Exception {
        return openHeld(new HeldPdf(false) {
            @Override public String text(int page) {
                StringBuilder text = new StringBuilder();
                for (int line = 1; line <= 40; line++)
                    text.append("Page ").append(page + 1).append(" line ").append(line).append('\n');
                return text.toString();
            }
        });
    }

    private org.jsoup.nodes.Document servedPdfText() throws Exception {
        a.toggleSource(); await(() -> a.code != null);
        var source = a.code;
        var response = source.getWebViewClient().shouldInterceptRequest(source,
            ActivityTest.sourceRequest(SourceViewClient.DOCUMENT_URL));
        assertEquals(200, response.getStatusCode());
        String html = new String(response.getData().readAllBytes(), StandardCharsets.UTF_8);
        source.getWebViewClient().onPageFinished(source, SourceViewClient.DOCUMENT_URL);
        assertTrue(a.sourceReady);
        return org.jsoup.Jsoup.parse(html);
    }

    @Test public void pdfTextMarkupHasTargetsNeededByItsBookmarkCaptureAndRestore() throws Exception {
        openMultilineText();
        var document = servedPdfText();
        assertTrue(a.sourceText.contains("Page 1 line 5"));
        assertTrue(BookmarkController.CAPTURE.contains("querySelectorAll('.line,.md-line')"));
        assertTrue(BookmarkController.lineScript(5).contains("querySelectorAll('.line,.md-line')[4]"));
        assertTrue("The actual PDF text document must expose a target for saved line 5; found "
            + document.select(".line,.md-line").size(), document.select(".line,.md-line").size() >= 5);
    }

    @Test public void ordinaryCodeMarkupDoesExposeBookmarkLineTargets() throws Exception {
        String text = "first\nsecond\nthird\nfourth\nfifth";
        var document = org.jsoup.Jsoup.parse(app.reader404.formats.CodeRenderer.render(text, false));
        assertEquals(5, document.select(".line,.md-line").size());
        assertEquals("fifth", document.select(".line,.md-line").get(4).text());
    }

    @Test public void pdfTextMarkupPreservesTheExtractedText() throws Exception {
        openMultilineText();
        var document = servedPdfText();
        assertEquals(a.sourceText, document.select("pre").first().wholeText());
        assertTrue(document.select("pre").first().wholeText().contains("Page 1 line 40"));
    }

    @Test public void touchingTheSamePageRetiresAutomaticRevealWithoutCancellingResults() throws Exception {
        HeldPdf engine = new HeldPdf(false);
        PdfReaderSession pdf = openHeld(engine);
        try {
            pdf.go(3);
            a.startSearch(false); a.changeSearch("needle");
            assertTrue(engine.entered.await(5, TimeUnit.SECONDS));
            long now = android.os.SystemClock.uptimeMillis();
            for (int action : new int[]{android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_CANCEL}) {
                var event = android.view.MotionEvent.obtain(now, now, action, 180, 320, 0);
                pdf.canvas.touch(event); event.recycle();
            }
            engine.release.countDown(); drain(pdf);
            assertEquals(3, a.searchTotal);
            assertEquals(3, pdf.canvas.currentPage());
        } finally { engine.release.countDown(); }
    }

}
