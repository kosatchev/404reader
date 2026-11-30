package app.reader404;

import static org.junit.Assert.*;
import android.content.Context;
import android.net.Uri;
import android.widget.TextView;
import java.io.*;
import java.nio.file.*;
import java.util.function.BooleanSupplier;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=29, shadows={ActivityTest.Workers.class,ChmActivityTest.ScaledWeb.class})
public class OfficeActivityTest {
  MainActivity app; ActivityController<MainActivity> controller;
  @Before public void setup(){Context c=RuntimeEnvironment.getApplication();c.getSharedPreferences("reader",0).edit().clear().commit();controller=Robolectric.buildActivity(MainActivity.class).setup();app=controller.get();}
  @After public void close(){var d=ShadowAlertDialog.getLatestAlertDialog();if(d!=null)d.dismiss();controller.pause().stop().destroy();}
  void await(BooleanSupplier condition)throws Exception{long until=System.currentTimeMillis()+10000;while(System.currentTimeMillis()<until){Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();if(condition.getAsBoolean())return;Thread.sleep(10);}fail("Document operation timed out");}
  BookReaderSession open(String name,String mime)throws Exception{
    File target=new File(app.getFilesDir(),name);Files.copy(OfficeTest.fixture(name).toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING);app.openUri(Uri.fromFile(target),mime);await(()->app.readerSession instanceof BookReaderSession&&app.current.name.equals(name));var r=(BookReaderSession)app.readerSession;r.intercept(Uri.parse(app.page.getUrl()));app.page.getWebViewClient().onPageFinished(app.page,app.page.getUrl());return r;
  }
  @Test public void allFormatsUseSharedReaderDocumentMarkupAndHideEncodingOverride()throws Exception{
    for(String name:new String[]{"reader.rtf","reader.odt","reader.fodt"}){
      var r=open(name,DocumentKind.mime(name));assertTrue(app.ready);assertTrue(r.isFormattedDocument());assertEquals(app.s(R.string.word_markup),r.source.getContentDescription());assertNull(r.tools(r.source).getMenu().findItem(11));r.source.performClick();await(()->app.sourceText!=null&&app.sourceText.contains("<html"));app.closeSource();
    }
  }
  @Test public void headingsResourcesNotesAndBookmarksUseExistingNavigation()throws Exception{
    for(String name:new String[]{"reader.rtf","reader.odt","reader.fodt"}){
      var r=open(name,DocumentKind.mime(name));var response=r.intercept(Uri.parse(app.page.getUrl()));assertTrue(response.getResponseHeaders().get("Content-Security-Policy").contains("script-src 'none'"));
      String image=r.book.entries.values().stream().map(BookContent.Entry::path).filter(p->p.endsWith(".png")&&p.contains("office-images")).findFirst().orElseThrow();assertEquals(200,r.intercept(Uri.parse(r.book.url(new BookContent.Target(image,"")))).getStatusCode());
      r.open(r.book.contents.get(1).target(),"");app.savePosition();app.store.chmBookmark(app.current,"Second section",true);assertTrue(app.store.chmBookmarks(app.current).stream().anyMatch(b->b.path().equals(app.current.chmPath)));assertFalse(((EbookBook)r.book).noteTargets.isEmpty());
    }
  }
  @Test public void mimeOnlyOpenDocumentAndRtfAreAccepted()throws Exception{
    for(String name:new String[]{"reader.rtf","reader.odt","reader.fodt"}){File target=new File(app.getFilesDir(),"opaque-"+name);Files.copy(OfficeTest.fixture(name).toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING);String opaque=target.getName();File noExtension=new File(app.getFilesDir(),"opaque-"+DocumentKind.extension(name));Files.copy(target.toPath(),noExtension.toPath(),StandardCopyOption.REPLACE_EXISTING);app.openUri(Uri.fromFile(noExtension),DocumentKind.mime(name));await(()->app.readerSession instanceof BookReaderSession&&app.current.name.equals(noExtension.getName()));assertEquals(DocumentKind.extension(name),((BookReaderSession)app.readerSession).book.format);}
  }
  @Test public void encryptedOdtShowsSpecificError()throws Exception{
    File target=new File(app.getFilesDir(),"password.odt");Files.copy(OfficeTest.fixture("password.odt").toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING);app.openUri(Uri.fromFile(target),DocumentKind.mime(target.getName()));await(()->ShadowAlertDialog.getLatestAlertDialog()!=null&&ShadowAlertDialog.getLatestAlertDialog().isShowing());assertEquals(app.s(R.string.document_password),Shadows.shadowOf(ShadowAlertDialog.getLatestAlertDialog()).getMessage());
  }
}
