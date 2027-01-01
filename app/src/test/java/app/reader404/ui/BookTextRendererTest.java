package app.reader404.ui;

import static org.junit.Assert.*;
import android.net.Uri;
import android.os.Looper;
import android.webkit.*;
import app.reader404.formats.EbookBook;
import java.io.*;
import java.nio.file.Files;
import java.util.Collections;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class BookTextRendererTest {
  private EbookBook book;
  private BookTextRenderer renderer;
  private app.reader404.reader.BookSearch search;
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  @Before public void start() throws Exception {
    var context = RuntimeEnvironment.getApplication();
    File file = File.createTempFile("callback-audit-", ".md", context.getCacheDir());
    Files.writeString(file.toPath(), "# One\n\nFirst chapter.\n\n# Two\n\nSecond chapter.\n");
    book = new EbookBook(file, "callbacks.md", "md", key -> "", null);
    assertEquals(2, book.chapters.size());
    renderer = new BookTextRenderer(context, book, "callback-audit", 360, 640, 100,
        false, false, "", false, new app.reader404.reader.WebAccess(), false, new WebViewPower());
  }
  @After public void stop() throws Exception {
    if (search != null) {
      search.close();
      kotlinx.coroutines.BuildersKt.<kotlin.Unit>runBlocking(kotlin.coroutines.EmptyCoroutineContext.INSTANCE,
          (scope, continuation) -> search.awaitClosed(continuation));
    }
    renderer.close(); Shadows.shadowOf(Looper.getMainLooper()).idle();
    renderer.getReleased().get(5, TimeUnit.SECONDS);
    worker.shutdownNow(); assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS)); book.close();
  }
  private void await(BooleanSupplier done) throws Exception {
    long until = System.currentTimeMillis() + 8000;
    while (System.currentTimeMillis() < until) {
      Shadows.shadowOf(Looper.getMainLooper()).idle(); if (done.getAsBoolean()) return; Thread.sleep(5);
    }
    fail("Renderer request did not settle");
  }
  private WebView browser() { return ReflectionHelpers.getField(renderer, "browser"); }
  private Future<String> begin(int chapter) throws Exception {
    String path = book.chapters.get(chapter);
    Future<String> result = worker.submit(() -> renderer.read(path));
    await(() -> browser() != null && path.equals(Uri.parse(browser().getUrl()).getPath()));
    assertFalse(result.isDone()); return result;
  }
  private void cancel(Future<String> first) throws Exception {
    renderer.cancel();
    try { first.get(5, TimeUnit.SECONDS); fail("Cancelled request succeeded"); }
    catch (ExecutionException expected) { assertTrue(expected.getCause().getMessage().contains("cancelled")); }
  }
  private ValueCallback<String> pageReady() {
    WebView web = browser();
    web.getWebViewClient().onPageFinished(web, web.getUrl());
    var shadow = Shadows.shadowOf(web);
    assertFalse(shadow.getLastEvaluatedJavascript().contains("prompt("));
    return shadow.getLastEvaluatedJavascriptCallback();
  }
  private org.robolectric.fakes.RoboWebMessagePort[] connect() {
    var shadow = Shadows.shadowOf(browser());
    int before = shadow.getCreatedPorts().size();
    pageReady().onReceiveValue("null");
    var ports = shadow.getCreatedPorts();
    assertEquals(before + 1, ports.size());
    return ports.get(before);
  }
  private void complete(String text) throws Exception {
    var pair = connect();
    pair[1].postMessage(new WebMessage(new JSONObject().put("chunk", text).toString()));
    pair[1].postMessage(new WebMessage("{\"done\":true}"));
    assertTrue(pair[0].isClosed());
  }
  @Test public void replacementIgnoresDelayedSetupAndMessagesFromTheRetiredChapter() throws Exception {
    Future<String> first = begin(0);
    ValueCallback<String> late = pageReady();
    cancel(first);
    Future<String> second = begin(0);
    late.onReceiveValue("null");
    assertTrue(Shadows.shadowOf(browser()).getCreatedPorts().isEmpty());
    var pair = connect();
    var queued = pair[0].getWebMessageCallback();
    pair[1].postMessage(new WebMessage("{\"chunk\":\"old\"}"));
    cancel(second);
    assertTrue(pair[0].isClosed());
    Future<String> current = begin(0);
    queued.onMessage(pair[0], new WebMessage("{\"done\":true}"));
    complete("new");
    assertEquals("new", current.get(5, TimeUnit.SECONDS));
  }
  @Test public void streamedTextCannotExceedTheChapterLimit() throws Exception {
    Future<String> current = begin(0);
    var pair = connect();
    WebMessage chunk = new WebMessage(new JSONObject().put("chunk", "x".repeat(32768)).toString());
    for (int i = 0; i < 10; i++) pair[1].postMessage(chunk);
    assertTrue(pair[0].isClosed());
    try { current.get(5, TimeUnit.SECONDS); fail("An oversized chapter must fail the read"); }
    catch (ExecutionException expected) { assertEquals("chm_index_page_limit", expected.getCause().getMessage()); }
  }
  private WebResourceResponse notFound() {
    return new WebResourceResponse("text/plain", "UTF-8", 404, "Not found", Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
  }
  private void staleError(boolean completed) throws Exception {
    Future<String> first = begin(0); String oldUrl = browser().getUrl();
    if (completed) { complete("First chapter text"); assertEquals("First chapter text", first.get(5, TimeUnit.SECONDS)); }
    else cancel(first);
    int chapter = completed ? 1 : 0;
    Future<String> second = begin(chapter); WebView web = browser();
    Object current = ReflectionHelpers.getField(renderer, "running");
    CompletableFuture<String> response = ReflectionHelpers.getField(current, "result");
    web.getWebViewClient().onReceivedHttpError(web, ActivityTest.sourceRequest(oldUrl), notFound());
    String outcome = "pending";
    if (response.isDone()) try { outcome = "success:" + response.get(); }
    catch (ExecutionException failed) { outcome = "failure:" + failed.getCause().getMessage(); }
    System.out.println("STALE_RENDER_CALLBACK retired=" + (completed ? "completed" : "cancelled") + " oldPath="
        + Uri.parse(oldUrl).getPath() + " newPath=" + book.chapters.get(chapter) + " result=" + outcome);
    assertFalse("An old chapter error must not abort the current rendered-text request", response.isDone());
    complete("Second chapter text"); assertEquals("Second chapter text", second.get(5, TimeUnit.SECONDS));
  }
  @Test public void completedPreviousChapterHttpErrorMustNotFailTheNewChapter() throws Exception { staleError(true); }
  @Test public void cancelledChapterHttpErrorMustNotFailItsNewAttempt() throws Exception { staleError(false); }
  @Test public void currentChapterHttpErrorStillFailsItsOwnRequest() throws Exception {
    Future<String> current = begin(0); WebView web = browser();
    web.getWebViewClient().onReceivedHttpError(web, ActivityTest.sourceRequest(web.getUrl()), notFound());
    try { current.get(5, TimeUnit.SECONDS); fail("A current document error must fail the read"); }
    catch (ExecutionException expected) { assertEquals("search_page_http_404", expected.getCause().getMessage()); }
  }
  @Test public void retiredSubresourceErrorDoesNotAbortTheNewChapter() throws Exception {
    Future<String> first = begin(0); String oldUrl = browser().getUrl(); cancel(first);
    Future<String> second = begin(1); WebView web = browser();
    web.getWebViewClient().onReceivedHttpError(web, ActivityTest.sourceRequest(oldUrl + "/style.css", false, "GET"), notFound());
    assertFalse(second.isDone()); complete("Second chapter text");
    assertEquals("Second chapter text", second.get(5, TimeUnit.SECONDS));
  }
  @Test public void normalRenderedTextCompletionReleasesTheRequest() throws Exception {
    Future<String> first = begin(0); complete("First chapter text");
    assertEquals("First chapter text", first.get(5, TimeUnit.SECONDS));
    Future<String> second = begin(1); complete("Second chapter text");
    assertEquals("Second chapter text", second.get(5, TimeUnit.SECONDS));
  }

  @Test public void resumedSearchMustNotKeepAnIncompleteIndexBecauseOfARetiredLoadError() throws Exception {
    search = new app.reader404.reader.BookSearch(RuntimeEnvironment.getApplication(), book);
    search.configure(renderer); search.show(true);
    await(() -> browser() != null && ReflectionHelpers.getField(renderer, "running") != null);
    Object previous = ReflectionHelpers.getField(renderer, "running");
    String oldUrl = browser().getUrl();
    search.foreground(false); search.foreground(true);
    await(() -> {
      Object current = ReflectionHelpers.getField(renderer, "running");
      return current != null && current != previous;
    });
    WebView web = browser();
    web.getWebViewClient().onReceivedHttpError(web, ActivityTest.sourceRequest(oldUrl), notFound());
    Object resumed = ReflectionHelpers.getField(renderer, "running");
    CompletableFuture<String> response = ReflectionHelpers.getField(resumed, "result");
    assertFalse("The resumed chapter must remain active after an obsolete load error", response.isDone());
    complete("First chapter searchable text");
    await(() -> book.chapters.get(1).equals(Uri.parse(browser().getUrl()).getPath()));
    complete("Second chapter searchable text");
    await(() -> !search.getChanges().getValue().getIndexing());
    var first = search.getChanges().getValue().getIndex();
    assertEquals(2, first.indexed());
    assertEquals(0, first.failed());
    search.foreground(false); search.foreground(true);
    await(() -> !search.getChanges().getValue().getIndexing());
    var reused = search.getChanges().getValue().getIndex();
    System.out.println("RESUMED_SEARCH_INDEX indexed=" + first.indexed() + " total=" + first.total()
        + " failed=" + first.failed() + " complete=" + first.complete() + " reusedFailures=" + reused.failed());
    assertEquals("A late error from the retired load must not remove a chapter from the resumed search index", 0, reused.failed());
  }
}
