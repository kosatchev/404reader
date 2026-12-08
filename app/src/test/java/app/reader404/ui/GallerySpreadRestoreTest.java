package app.reader404.ui;
import static org.junit.Assert.*;
import android.net.Uri;
import android.os.Looper;
import android.provider.DocumentsContract;
import app.reader404.MainActivity;
import app.reader404.storage.TestFolderProvider;
import app.reader404.storage.DocRef;
import java.io.*;
import java.nio.file.Files;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

/** Actual MainActivity open command and production ViewModel preparation. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=29, qualifiers="en", shadows=ActivityTest.Workers.class)
public class GallerySpreadRestoreTest {
  @Rule public final ReaderUiRule readerUi=new ReaderUiRule();
  private org.robolectric.android.controller.ActivityController<MainActivity> controller;
  private MainActivity app;
  @Before public void start(){controller=Robolectric.buildActivity(MainActivity.class).setup();app=controller.get();}
  @After public void stop(){app.closeReader();app.getLibraryState().clearReading();controller.pause().stop().destroy();}
  private void await(BooleanSupplier done) throws Exception {
    long end=System.currentTimeMillis()+12000;
    while(System.currentTimeMillis()<end){Shadows.shadowOf(Looper.getMainLooper()).idle();if(done.getAsBoolean())return;Thread.sleep(5);}
    fail("Gallery opening did not settle");
  }
  private void open(boolean missingRule) throws Exception {
    File root=new File(app.getFilesDir(),"rule-opening");assertTrue(root.mkdir());
    Files.copy(new File("../testdata/images/1.png").toPath(),new File(root,"present.png").toPath());
    JSONObject rules=new JSONObject();if(missingRule)rules.put("gone.png","whole");
    JSONObject spreads=new JSONObject().put("useGlobal",true).put("pageRules",rules);
    JSONObject data=new JSONObject().put("format","404reader").put("version",1).put("documents",new JSONObject())
      .put("gallery",new JSONObject().put("file","present.png").put("settings",new JSONObject().put("spreads",spreads)));
    Files.writeString(new File(root,".404reader").toPath(),data.toString());
    Uri tree=TestFolderProvider.install(app,root);
    DocRef ref=new DocRef(DocumentsContract.buildDocumentUriUsingTree(tree,"root/present.png").toString());
    ref.name="present.png";ref.mime="image/png";ref.tree=tree.toString();ref.path=ref.name;
    app.open(ref,true,true,false);
    await(()->app.ready||app.getPrompt()!=null);
    System.out.println("ACTUAL_GALLERY_OPEN missingRule="+missingRule+" ready="+app.ready+" reader="+
      (app.readerSession==null?"null":app.readerSession.getClass().getSimpleName())+" prompt="+app.getPrompt());
    assertNull("A saved rule for a removed image must not fail opening a different existing image",app.getPrompt());
    assertTrue(app.ready);assertTrue(app.readerSession instanceof ImageReaderSession);
  }
  @Test public void remainingImageStillOpensAfterAnotherImageWithASpreadRuleIsRemoved() throws Exception {open(true);}
  @Test public void theSameSafGalleryWithoutARemovedImageRuleOpensNormally() throws Exception {open(false);}
}
