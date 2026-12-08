package app.reader404.formats;
import static org.junit.Assert.*;
import android.graphics.RectF;
import app.reader404.reader.PageSequence;
import java.util.*;
import java.util.function.BooleanSupplier;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=29)
public class SpreadSearchCacheTest {
  static class Source extends OcrTest.Native {
    int searches,boundReads;long version;
    @Override public Object textVersion(){return version;}
    boolean stopOnThird;
    @Override public List<PdfEngine.Match> search(int page,String query,BooleanSupplier cancelled){
      searches++;List<PdfEngine.Match> result=new ArrayList<>();
      for(int i=0;i<1000;i++)result.add(new PdfEngine.Match(page,i*4,3));return result;
    }
    @Override public List<RectF> bounds(PdfEngine.Match match){
      boundReads++;float x=((match.start()/4)%2==0)? .1f:.6f;
      return List.of(new RectF(x,.1f,x+.1f,.2f));
    }
  }
  private SpreadPdfEngine projected(Source source,boolean whole,PageSequence.Mode mode){
    return new SpreadPdfEngine(source,PageSequence.Companion.create(1,mode,i->whole));
  }
  @Test public void wholePageInAutomaticProjectionMustNotLoadEveryMatchGeometry(){
    Source source=new Source();var engine=projected(source,true,PageSequence.Mode.LEFT_FIRST);
    assertEquals(1000,engine.search(0,"the",()->false).size());
    System.out.println("WHOLE_PROJECTION_SEARCH matches=1000 sourceSearches="+source.searches+" bounds="+source.boundReads);
    assertEquals("A whole source page needs no geometry to classify halves",0,source.boundReads);
  }
  @Test public void twoVirtualHalvesShouldReuseTheSameSourceSearch(){
    Source source=new Source();var engine=projected(source,false,PageSequence.Mode.LEFT_FIRST);
    var left=engine.search(0,"the",()->false);var right=engine.search(1,"the",()->false);
    assertEquals(500,left.size());assertEquals(500,right.size());
    System.out.println("SPLIT_PROJECTION_SEARCH matches=1000 sourceSearches="+source.searches+" bounds="+source.boundReads);
    assertEquals("Walking the two halves should partition one source search",1,source.searches);
  }
  @Test public void directNativeSearchNeedsNoPartitionGeometry(){
    Source source=new Source();assertEquals(1000,source.search(0,"the",()->false).size());
    assertEquals(1,source.searches);assertEquals(0,source.boundReads);
  }
  @Test public void bothReadingOrdersReturnUniqueMatchesOnTheCorrectHalf(){
    for(var order:List.of(PageSequence.Mode.LEFT_FIRST,PageSequence.Mode.RIGHT_FIRST)){
      Source source=new Source();var engine=projected(source,false,order);Set<Integer> starts=new HashSet<>();
      for(int page=0;page<2;page++)for(var match:engine.search(page,"the",()->false)){
        assertEquals(page,match.page());assertTrue(starts.add(match.start()));
        assertEquals((order==PageSequence.Mode.LEFT_FIRST)==(page==0),match.start()/4%2==0);
      }
      assertEquals(1000,starts.size());
    }
  }
  @Test public void cancellationStopsFurtherPartitionBounds(){
    Source source=new Source();var engine=projected(source,false,PageSequence.Mode.LEFT_FIRST);
    assertTrue(engine.search(0,"the",()->source.boundReads>=3).isEmpty());assertEquals(3,source.boundReads);
  }
  @Test public void replacingTextOrQueryInvalidatesTheSharedPageSearch(){
    Source source=new Source();var engine=projected(source,false,PageSequence.Mode.LEFT_FIRST);
    engine.search(0,"the",()->false);engine.search(1,"the",()->false);assertEquals(1,source.searches);
    source.version++;engine.search(1,"the",()->false);assertEquals(2,source.searches);
    engine.search(0,"different",()->false);assertEquals(3,source.searches);
  }
  @Test public void cancelledPartitionIsNeverPublishedAsACompleteCache(){
    Source source=new Source();var engine=projected(source,false,PageSequence.Mode.LEFT_FIRST);
    assertTrue(engine.search(0,"the",()->source.boundReads>=3).isEmpty());
    assertEquals(500,engine.search(1,"the",()->false).size());assertEquals(2,source.searches);
  }

}
