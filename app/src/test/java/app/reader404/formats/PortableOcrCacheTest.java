package app.reader404.formats;
import static org.junit.Assert.*;
import android.graphics.RectF;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import app.reader404.ui.ActivityTest;
import app.reader404.ui.ReaderUiRule;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=29,shadows=ActivityTest.Workers.class)
public class PortableOcrCacheTest {
  private final OcrTest fixture=new OcrTest();
  @Rule public final ReaderUiRule readerUi=fixture.readerUi;
  private OcrTest.Harness h;
  private final AtomicInteger reads=new AtomicInteger();
  @Before public void start(){ fixture.before();h=fixture.new Harness("power-portable-"+UUID.randomUUID());fixture.owned.add(h); }
  @After public void stop() throws Exception { fixture.after(); }
  private OcrPage page(){
    var b=new OcrPage.Builder();
    for(int i=0;i<600;i++){
      int column=i%20,row=i/20;
      b.word("needle",new RectF(.01f+column*.049f,.01f+row*.032f,.045f+column*.049f,.031f+row*.032f),column==0);
    }
    return b.build();
  }
  private void exercise(){
    for(int i=0;i<8;i++){
      assertTrue(h.engine.text(0).startsWith("needle"));
      var matches=h.engine.search(0,"needle",()->false);assertEquals(600,matches.size());
      assertFalse(h.engine.bounds(matches.get(i)).isEmpty());
      assertNotNull(h.engine.select(0,.02f,.02f,null));
    }
  }
  @Test public void unchangedPortableOcrMustNotBeParsedAgainForEveryTextOperation(){
    String json=page().json();
    h.engine.portable((profile,revision,page)->{reads.incrementAndGet();try { return OcrPage.parse(json); } catch(org.json.JSONException failure) { throw new IllegalArgumentException(failure); }},
      (profile,revision,page,result,epoch)->{},()->kotlin.Unit.INSTANCE);
    exercise();
    System.out.println("PORTABLE_OCR_REPEATED_OPS operations=32 wordsPerPage=600 jsonChars="+json.length()+" portableReads="+reads.get()+" recognizerCalls="+h.calls.get());
    assertTrue("The unchanged portable OCR layer should be reused between text, search, bounds and selection",reads.get()<=1);
  }
  @Test public void locallyCachedOcrAlreadyAvoidsPortableReads(){
    h.cache.put(h.engine.fingerprint(),OcrProfile.FAST,"revision-fast",0,page(),OcrCache.epoch());
    h.engine.portable((profile,revision,page)->{reads.incrementAndGet();return null;},
      (profile,revision,page,result,epoch)->{},()->kotlin.Unit.INSTANCE);
    exercise();assertEquals(0,reads.get());assertEquals(0,h.calls.get());
  }
  @Test public void changingProfileUsesTheOtherPortableLayer(){
    h.engine.portable((profile,revision,page)->{reads.incrementAndGet();return OcrTest.recognized(profile);},
      (profile,revision,page,result,epoch)->{},()->kotlin.Unit.INSTANCE);
    assertTrue(h.engine.text(0).contains("FAST"));h.engine.profile(OcrProfile.BEST);
    assertTrue(h.engine.text(0).contains("BEST"));assertEquals(2,reads.get());
  }
  @Test public void missingPortableLayerStillUsesNativeTextWithoutRecognition(){
    h.engine.portable((profile,revision,page)->{reads.incrementAndGet();return null;},
      (profile,revision,page,result,epoch)->{},()->kotlin.Unit.INSTANCE);
    assertEquals("NATIVE404",h.engine.text(1));assertEquals(1,reads.get());assertEquals(0,h.calls.get());
  }
  @Test public void changedPortableGenerationAndClearedCacheReplaceTheRememberedLayer(){
    var generation=new java.util.concurrent.atomic.AtomicLong();
    h.engine.portable((profile,revision,page)->{reads.incrementAndGet();return OcrTest.recognized(profile);},
      (profile,revision,page,result,epoch)->{},()->kotlin.Unit.INSTANCE,()->generation.get());
    var first=h.engine.layer(0);assertSame(first,h.engine.layer(0));
    generation.incrementAndGet();assertNotSame(first,h.engine.layer(0));assertEquals(2,reads.get());
    OcrCache.clear(fixture.context);h.engine.layer(0);assertEquals(3,reads.get());
  }
  @Test public void registeringAnotherPortableSourceInvalidatesTheRememberedLayer(){
    h.engine.portable((profile,revision,page)->OcrTest.recognized(profile),(p,r,n,s,e)->{},()->kotlin.Unit.INSTANCE);
    var before=h.engine.layer(0);var version=h.engine.textVersion();
    h.engine.portable((profile,revision,page)->OcrTest.recognized(profile),(p,r,n,s,e)->{},()->kotlin.Unit.INSTANCE);
    assertNotSame(before,h.engine.layer(0));assertNotEquals(version,h.engine.textVersion());
  }

}
