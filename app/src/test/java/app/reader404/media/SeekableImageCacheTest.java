package app.reader404.media;
import static org.junit.Assert.*;
import android.content.*;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.system.*;
import app.reader404.storage.StorageAccess;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowContentResolver;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=29,shadows=SeekableImageCacheTest.SeekBoundary.class)
public class SeekableImageCacheTest {
 @Implements(Os.class) public static class SeekBoundary {
  static final Set<FileDescriptor> streams=Collections.newSetFromMap(new IdentityHashMap<>());
  @Implementation public static long lseek(FileDescriptor fd,long offset,int whence)throws ErrnoException{
   if(streams.contains(fd))throw new ErrnoException("lseek",OsConstants.ESPIPE);return offset;
  }
 }
 private android.content.Context context;private File source;private CountingStorage storage;private ImageCodec codec;private boolean streaming=true;private int descriptorOpens;
 private final Uri uri=Uri.parse("content://reader404.test.power-tiff/scan.tiff");
 static class CountingStorage extends StorageAccess {
  int opens;long bytes;
  CountingStorage(android.content.Context context){super(context);}
  @Override public InputStream open(Uri uri)throws IOException{opens++;return new FilterInputStream(super.open(uri)){
   @Override public int read()throws IOException{int b=in.read();if(b>=0)bytes++;return b;}
   @Override public int read(byte[] b,int start,int length)throws IOException{int n=in.read(b,start,length);if(n>0)bytes+=n;return n;}
  };}
 }
 @Before public void start()throws Exception{
  context=RuntimeEnvironment.getApplication();source=File.createTempFile("power-tiff-source-",".tiff",context.getCacheDir());
  Files.copy(Path.of("../testdata/images/26-wide.tiff"),source.toPath(),StandardCopyOption.REPLACE_EXISTING);
  try(RandomAccessFile data=new RandomAccessFile(source,"rw")){data.setLength(Math.max(data.length(),2*1024*1024));}
  ContentProvider provider=new ContentProvider(){
   public boolean onCreate(){return true;}public Cursor query(Uri u,String[] p,String s,String[] a,String o){return null;}
   public String getType(Uri u){return "image/tiff";}public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
   public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}
   @Override public ParcelFileDescriptor openFile(Uri u,String mode)throws FileNotFoundException{
    descriptorOpens++;var fd=ParcelFileDescriptor.open(source,ParcelFileDescriptor.MODE_READ_ONLY);if(streaming)SeekBoundary.streams.add(fd.getFileDescriptor());return fd;
   }
  };
  var info=new ProviderInfo();info.authority=uri.getAuthority();provider.attachInfo(context,info);ShadowContentResolver.registerProviderInternal(info.authority,provider);
  storage=new CountingStorage(context);codec=new ImageCodec(context,storage);
 }
 @After public void stop(){codec.close();SeekBoundary.streams.clear();source.delete();}
 @Test public void repeatedInputRequestsShouldReuseOneUnchangedSeekableCopy()throws Exception{
  Set<String> copies=new HashSet<>();
  for(int i=0;i<3;i++)try(var input=codec.tiffInput(uri)){assertNotNull(input.cache());copies.add(input.cache().getPath());assertEquals(source.length(),input.cache().length());assertArrayEquals(Files.readAllBytes(source.toPath()),Files.readAllBytes(input.cache().toPath()));}
  System.out.println("TIFF_STREAM_COPY sourceBytes="+source.length()+" inputRequests=3 sourceReads="+storage.opens+" copiedBytes="+storage.bytes+" distinctCopies="+copies.size()+" descriptorOpens="+descriptorOpens);
  assertEquals("Metadata, poster and raster input should reuse one unchanged stream copy",1,storage.opens);
 }
 @Test public void seekableSourceNeedsNoTemporaryCopy()throws Exception{
  streaming=false;try(var input=codec.tiffInput(uri)){assertNull(input.cache());assertEquals(0,storage.opens);assertEquals(0,storage.bytes);}
 }
 @Test public void closingTheCodecRemovesItsRetainedCopy()throws Exception{
  File copy;try(var input=codec.tiffInput(uri)){copy=input.cache();assertNotNull(copy);assertTrue(copy.isFile());}assertTrue(copy.exists());codec.close();assertFalse(copy.exists());
 }
 @Test public void refreshInvalidatesTheRetainedStreamCopy()throws Exception{
  File old;try(var input=codec.tiffInput(uri)){old=input.cache();}
  codec.invalidateSources();try(var input=codec.tiffInput(uri)){assertNotEquals(old,input.cache());assertEquals(2,storage.opens);assertFalse(old.exists());}
 }
 @Test public void retainedStreamCopiesAreBoundedByCount()throws Exception{
  File first=null;
  for(int i=0;i<5;i++)try(var input=codec.tiffInput(uri.buildUpon().appendQueryParameter("source",Integer.toString(i)).build())){if(i==0)first=input.cache();}
  assertNotNull(first);assertFalse(first.exists());
  assertEquals(4,context.getCacheDir().listFiles((d,n)->n.startsWith("image-seekable-")).length);
 }
 @Test public void cancelledInputDoesNotAllocateAFile()throws Exception{
  Thread.currentThread().interrupt();
  try {codec.tiffInput(uri);fail("Interrupted input must not be copied");}catch(InterruptedIOException expected){}finally{Thread.interrupted();}
  assertEquals(0,storage.opens);
 }

}
