package app.reader404.ui;
import static org.junit.Assert.*;
import android.graphics.*;
import android.net.Uri;
import android.os.Looper;
import app.reader404.MainActivity;
import app.reader404.formats.PdfMargins;
import app.reader404.media.ImageCodec;
import app.reader404.storage.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.util.ReflectionHelpers;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=29,shadows=ActivityTest.Workers.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class GalleryBitmapCacheTest {
 private final ActivityTest fixture=new ActivityTest();
 @Rule public final ReaderUiRule readerUi=fixture.readerUi;
 private MainActivity app;
 private ImageReaderSession session;
 private CountingStorage storage;
 private String uri;
 static class CountingStorage extends StorageAccess {
  int opens;
  CountingStorage(android.content.Context context){super(context);}
  @Override public InputStream open(Uri uri)throws IOException{opens++;return super.open(uri);}
 }
 @Before public void start()throws Exception{
  fixture.start();app=fixture.a;storage=new CountingStorage(app);ReflectionHelpers.setField(app,"storage",storage);
  File file=new File(app.getFilesDir(),"power-real.bmp");Files.copy(java.nio.file.Path.of("../testdata/images/11.bmp"),file.toPath(),StandardCopyOption.REPLACE_EXISTING);
  uri=Uri.fromFile(file).toString();DocRef ref=new DocRef(uri);ref.name=file.getName();ref.mime="image/bmp";app.current=ref;
  // Retain the real session without attaching a surface; manual demand is deterministic.
  session=new ImageReaderSession(app,ref);app.ready=true;
  var metadata=session.codec.inspect(Uri.parse(uri),ref.name);assertEquals("bmp",metadata.kind());
  session.photos.put(uri,new ImageReaderSession.Photo(metadata,PdfMargins.Bounds.FULL,""));session.revisions.put(uri,session.imageRevision);
  Bitmap tiny=Bitmap.createBitmap(4,4,Bitmap.Config.ARGB_8888);session.posters.put(uri,new ImageCodec.Raster(tiny,new RectF(0,0,1,1)));
  storage.opens=0;session.foreground=true;
 }
 @After public void stop()throws Exception{
  if(session!=null){session.close();session.decoder.awaitTermination(8,TimeUnit.SECONDS);}fixture.stop();
 }
 private ImageCodec.Raster load(RectF area)throws Exception{
  session.wants=List.of(new ImageReaderSession.Want(0,area,640000,true));session.drain();
  session.decoder.submit(()->{}).get(8,TimeUnit.SECONDS);Shadows.shadowOf(Looper.getMainLooper()).idle();
  var raster=session.regions.get(session.key(uri,area,640000));assertNotNull(raster);return raster;
 }
 @Test public void panningMustReuseAnAlreadyDecodedWholeImage()throws Exception{
  var first=load(new RectF(0,0,.5f,.5f));assertEquals(new RectF(0,0,1,1),first.area());int before=storage.opens;
  var second=load(new RectF(.5f,.5f,1,1));assertEquals(first.area(),second.area());
  assertEquals(first.bitmap().getWidth(),second.bitmap().getWidth());assertEquals(first.bitmap().getHeight(),second.bitmap().getHeight());
  assertTrue(first.bitmap().sameAs(second.bitmap()));
  System.out.println("WHOLE_RASTER_PAN width="+first.bitmap().getWidth()+" height="+first.bitmap().getHeight()+" firstReads="+before+" finalReads="+storage.opens+" regionEntries="+session.regions.snapshot().size()+" cacheBytes="+session.regions.size()+" identical=true");
  assertEquals("Panning at unchanged decode size should reuse the identical whole raster",before,storage.opens);
 }
 @Test public void sameRequestedAreaAlreadyReusesItsBitmap()throws Exception{
  RectF area=new RectF(0,0,.5f,.5f);var first=load(area);int before=storage.opens;
  assertSame(first,load(area));assertEquals(before,storage.opens);
 }
 @Test public void hiddenSessionStartsNoAdditionalImageDecode()throws Exception{
  load(new RectF(0,0,.5f,.5f));int before=storage.opens;session.foreground=false;
  session.wants=List.of(new ImageReaderSession.Want(0,new RectF(.5f,.5f,1,1),640000,true));session.drain();
  session.decoder.submit(()->{}).get(8,TimeUnit.SECONDS);assertEquals(before,storage.opens);
 }
 @Test public void refreshingTheSourceInvalidatesItsOldRaster()throws Exception{
  RectF area=new RectF(0,0,.5f,.5f);var before=load(area);int reads=storage.opens;
  session.refresh();var after=load(area);assertNotSame(before,after);assertTrue(storage.opens>reads);
 }
 @Test public void genuinelyRegionalRasterDoesNotCoverAnUnrelatedViewport(){
  session.photos.put(uri,new ImageReaderSession.Photo(new ImageCodec.Metadata(360,540,1,false,"png"),PdfMargins.Bounds.FULL,""));
  RectF first=new RectF(0,0,.5f,.5f),second=new RectF(.5f,.5f,1,1);
  session.regions.put(session.key(uri,first,640000),new ImageCodec.Raster(Bitmap.createBitmap(16,16,Bitmap.Config.ARGB_8888),first));
  session.wants=List.of(new ImageReaderSession.Want(0,second,640000,true));assertTrue(session.missing());
 }
}
