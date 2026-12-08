package app.reader404.ui;
import static org.junit.Assert.*;
import android.net.Uri;
import android.os.*;
import app.reader404.MainActivity;
import app.reader404.R;
import app.reader404.storage.*;
import java.io.*;
import java.nio.file.Files;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=29,qualifiers="en",shadows=ActivityTest.Workers.class)
public class GalleryScanLifecycleTest {
  @Rule public final ReaderUiRule readerUi=new ReaderUiRule();
  private org.robolectric.android.controller.ActivityController<MainActivity> controller;
  private MainActivity app;
  private ImageReaderSession gallery;
  private File root;
  private final CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
  @Before public void start() throws Exception {
    controller=Robolectric.buildActivity(MainActivity.class).setup();app=controller.get();DirectoryIndex.invalidate();
    root=new File(app.getFilesDir(),"gallery-scan");assertTrue(root.mkdir());
    for(int i=1;i<=2;i++)Files.copy(new File("../testdata/images/1.png").toPath(),new File(root,i+".png").toPath());
  }
  @After public void stop() throws Exception {
    release.countDown();idleWorkers();controller.pause().stop().destroy();DirectoryIndex.invalidate();
  }
  private void await(BooleanSupplier done) throws Exception {
    long end=System.currentTimeMillis()+12000;
    while(System.currentTimeMillis()<end){Shadows.shadowOf(Looper.getMainLooper()).idle();if(done.getAsBoolean())return;Thread.sleep(5);}
    fail("Gallery scan did not settle");
  }
  private void idleWorkers() throws Exception {
    ThreadPoolExecutor pool=(ThreadPoolExecutor)app.io;
    await(()->pool.getActiveCount()==0&&pool.getQueue().isEmpty());
    Shadows.shadowOf(Looper.getMainLooper()).idle();
  }
  private void scan(boolean failFirst) throws Exception {
    AtomicInteger scans=new AtomicInteger();
    app.storage=new StorageAccess(app) {
      @Override public void stream(String tree,String path,CancellationSignal cancel,Visitor visitor) throws IOException {
        int attempt=scans.incrementAndGet();
        if(attempt==1){
          entered.countDown();
          try{if(!release.await(15,TimeUnit.SECONDS))throw new IOException("Probe timeout");}
          catch(InterruptedException e){throw new IOException(e);}
          if(failFirst)throw new IOException("Retired scan failed after the retry already succeeded");
        }
        for(int i=1;i<=(attempt==1?1:2);i++){
          cancel.throwIfCanceled();
          visitor.entry(new Entry(i+".png","image/png",Uri.fromFile(new File(root,i+".png")),false));
        }
      }
    };
    DocRef ref=new DocRef(Uri.fromFile(new File(root,"1.png")).toString());
    ref.name="1.png";ref.mime="image/png";ref.tree=Uri.fromFile(root).toString();ref.path=ref.name;
    app.current=ref;app.ready=true;
    gallery=new ImageReaderSession(app,ref);app.readerSession=gallery;
    gallery.active(false); // Isolate metadata scanning from image decoding.
    assertTrue(entered.await(5,TimeUnit.SECONDS));
  }
  @Test public void aRetiredScanFailureMustNotReplaceTheNewSuccessfulGalleryStatus() throws Exception {
    scan(true);gallery.refresh();
    await(()->gallery.index!=null&&gallery.index.images==2);
    DirectoryIndex current=gallery.index;
    String title=gallery.getFooter().getTitle();
    assertNotEquals(app.s(R.string.image_folder_unavailable),title);
    release.countDown();idleWorkers();
    System.out.println("RETIRED_GALLERY_SCAN images="+gallery.index.images+" sameIndex="+(current==gallery.index)+" before="+title+" after="+gallery.getFooter().getTitle());
    assertSame(current,gallery.index);
    assertEquals("An obsolete failed scan must not replace the successful retry's footer",title,gallery.getFooter().getTitle());
  }
  @Test public void aRetiredSuccessfulScanCannotReplaceTheNewerIndex() throws Exception {
    scan(false);gallery.refresh();await(()->gallery.index!=null&&gallery.index.images==2);
    DirectoryIndex current=gallery.index;
    release.countDown();idleWorkers();assertSame(current,gallery.index);assertEquals(2,gallery.count);
  }
  @Test public void theCurrentScanFailureIsStillReported() throws Exception {
    scan(true);release.countDown();idleWorkers();
    assertNull(gallery.index);assertEquals(app.s(R.string.image_folder_unavailable),gallery.getFooter().getTitle());
  }
}
