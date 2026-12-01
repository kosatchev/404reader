package app.reader404.ui;

import app.reader404.WebReaderSession;

import static org.junit.Assert.*;

import android.webkit.WebView;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class WebNavigationTest {
  public org.robolectric.android.controller.ActivityController<android.app.Activity> activity;
  public WebView view;
  public WebReaderSession reader;

  @Before
  public void setup() {
    activity = Robolectric.buildActivity(android.app.Activity.class).setup();
    view = new WebView(activity.get());
    activity.get().setContentView(view);
    reader = new WebReaderSession(view);
  }

  @After
  public void close() {
    reader.close();
    activity.pause().stop().destroy();
  }

  public void visit(String url) {
    view.loadUrl(url);
    Shadows.shadowOf(view).pushEntryToHistory(url);
  }

  @Test
  public void anchorsHaveBoundedHistoryWithinOneHtmlDocument() {
    visit("https://reader.invalid/book.html");
    visit("https://reader.invalid/book.html#two");
    assertTrue(reader.canNavigate(-1));
    assertFalse(reader.canNavigate(1));
    reader.navigate(-1);
    assertEquals("https://reader.invalid/book.html", view.getUrl());
    assertFalse(reader.canNavigate(-1));
    assertTrue(reader.canNavigate(1));
    reader.navigate(1);
    assertEquals("https://reader.invalid/book.html#two", view.getUrl());
  }

  @Test
  public void redirectsAndOtherHtmlFilesAreNotPartOfDocumentHistory() {
    visit("https://reader.invalid/earlier.html");
    visit("https://reader.invalid/book.html");
    visit("https://reader.invalid/book.html#two");
    reader.navigate(-1);
    assertFalse(reader.canNavigate(-1));
    reader.navigate(-1);
    assertEquals("https://reader.invalid/book.html", view.getUrl());
    visit("https://elsewhere.invalid/book.html");
    assertFalse(reader.canNavigate(-1));
  }
}
