package app.reader404.ui;

import android.animation.ValueAnimator;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import app.reader404.storage.DocRef;
import androidx.test.core.app.ApplicationProvider;
import java.util.regex.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.util.ReflectionHelpers.ClassParameter;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=29,qualifiers="mdpi")
public class TextPageInputTest {
  private Browser view;
  private TextPages pages;
  private static class Browser extends WebView {
    int current=1, goCalls=0, nativeCancels=0;
    boolean deferHitTest;
    String lastScript;
    ValueCallback<String> pendingHitTest;
    Browser(){super(ApplicationProvider.getApplicationContext());}
    @Override public boolean onTouchEvent(MotionEvent event){
      if(event.getActionMasked()==MotionEvent.ACTION_CANCEL)nativeCancels++;
      return false;
    }
    @Override public void evaluateJavascript(String script,ValueCallback<String> callback){
      lastScript=script;
      if(callback==null)return;
      if(script.contains("document.elementFromPoint")){
        if(deferHitTest)pendingHitTest=callback;else callback.onReceiveValue("false");
        return;
      }
      Matcher next=Pattern.compile("ReaderPages\\.go\\((\\d+)\\)").matcher(script);
      if(next.find()){goCalls++;current=Integer.parseInt(next.group(1));}
      callback.onReceiveValue("{\"page\":"+current+",\"count\":3}");
    }
    void finishHitTest(boolean blocked){
      assertNotNull("A real asynchronous hit-test callback should be pending",pendingHitTest);
      ValueCallback<String> callback=pendingHitTest;pendingHitTest=null;
      callback.onReceiveValue(Boolean.toString(blocked));
    }
  }
  @Before public void setup() throws Exception {
    ValueAnimator.class.getDeclaredMethod("setDurationScale",float.class).invoke(null,0f);
    view=new Browser();view.getSettings().setJavaScriptEnabled(true);
    Shadow.directlyOn(view,View.class,"setFrame",ClassParameter.from(int.class,0),ClassParameter.from(int.class,0),
      ClassParameter.from(int.class,400),ClassParameter.from(int.class,640));
    pages=new TextPages(view,()->true,direction->{fail("No chapter boundary expected");return kotlin.Unit.INSTANCE;},()->kotlin.Unit.INSTANCE);
    pages.ready(new DocRef("file:///audit.txt"));pages.refresh();
    assertEquals(1,pages.getPage());
  }
  @After public void close() throws Exception {
    if(pages!=null)pages.close();if(view!=null)view.destroy();
    ValueAnimator.class.getDeclaredMethod("setDurationScale",float.class).invoke(null,1f);
  }
  @Test public void closingTheViewInvalidatesPendingInputWithoutStartingMoreJavaScript() {
    view.deferHitTest=true;
    event(MotionEvent.ACTION_DOWN,300,200,100);
    view.lastScript=null;
    pages.close();
    view.finishHitTest(false);
    assertFalse(pages.getAvailable());
    assertNull(view.lastScript);
  }
  @Test public void changingChaptersInTheSameViewStillCancelsThumbnails() {
    view.lastScript=null;
    pages.loading();
    assertFalse(pages.getAvailable());
    assertNotNull(view.lastScript);
    assertTrue(view.lastScript.contains("ReaderPages.cancelThumbnails()"));
  }
  private void event(int action,float x,float y,long time){
    MotionEvent event=MotionEvent.obtain(100,time,action,x,y,0);
    try{pages.touch(event);}finally{event.recycle();}
  }
  @Test public void releaseCoordinatesMustCountTowardTheSlowPageSwipe() {
    event(MotionEvent.ACTION_DOWN,300,200,100);
    event(MotionEvent.ACTION_MOVE,260,200,300);
    event(MotionEvent.ACTION_MOVE,220,200,500);
    event(MotionEvent.ACTION_UP,180,200,700);
    System.out.println("TEXT_SWIPE_RELEASE={\"travelAtLastMoveDp\":80,\"travelAtReleaseDp\":120,\"pageBefore\":1,\"pageAfter\":"+pages.getPage()+"}");
    assertEquals("The full 120 dp gesture passed the 96 dp slow-swipe threshold",2,pages.getPage());
  }
  @Test public void aLateAllowedHitTestMustNotLockAnObviouslyHorizontalGestureToTheVerticalAxis() {
    view.deferHitTest=true;
    event(MotionEvent.ACTION_DOWN,300,200,100);
    float drift=ViewConfiguration.get(view.getContext()).getScaledTouchSlop()+4;
    assertTrue(100 > drift*1.3f);
    // WebView can answer after the first MOVE; sideways travel already clearly dominates.
    event(MotionEvent.ACTION_MOVE,200,200+drift,200);
    view.finishHitTest(false);
    event(MotionEvent.ACTION_MOVE,140,202+drift,400);
    event(MotionEvent.ACTION_UP,140,202+drift,600);
    System.out.println("TEXT_SWIPE_HIT_TEST={\"horizontalTravelDp\":160,\"verticalTravelDp\":"+(drift+2)+",\"touchSlopDp\":"+(drift-4)+",\"lateHitTest\":false,\"pageBefore\":1,\"pageAfter\":"+pages.getPage()+"}");
    assertEquals("A delayed allowed hit test should not lose a clear horizontal page swipe",2,pages.getPage());
  }
  @Test public void aLateBlockedHitTestStillProtectsCodeTablesAndInputControls() {
    view.deferHitTest=true;
    event(MotionEvent.ACTION_DOWN,300,200,100);
    event(MotionEvent.ACTION_MOVE,240,212,200);
    view.finishHitTest(true);
    event(MotionEvent.ACTION_MOVE,180,214,400);
    event(MotionEvent.ACTION_UP,180,214,600);
    assertEquals(1,pages.getPage());
  }
  @Test public void cancellingAPageTurnForANewLoadMustNotSendNavigationIntoTheUnloadingDocument() throws Exception {
    ValueAnimator.class.getDeclaredMethod("setDurationScale",float.class).invoke(null,1f);
    pages.turn(1);
    assertTrue("The page turn must still be settling",pages.getSettling());
    assertEquals(0,view.goCalls);
    pages.loading();
    System.out.println("TEXT_SWIPE_CANCEL={\"goCallsAfterLoading\":"+view.goCalls+",\"webPageAfterCancel\":"+view.current+",\"controllerPage\":"+pages.getPage()+"}");
    assertEquals("Retiring the old layout must cancel its pending navigation, rather than finish it",0,view.goCalls);
  }

  @Test public void theLastNormalInputFrameCanCrossTheSlowSwipeThreshold() {
    event(MotionEvent.ACTION_DOWN,300,200,100);
    for(int i=1;i<=31;i++)event(MotionEvent.ACTION_MOVE,300-3*i,200,100+16*i);
    event(MotionEvent.ACTION_UP,204,200,612);
    assertEquals(2,pages.getPage());
    assertEquals(1,view.goCalls);
    assertEquals(1,view.nativeCancels);
  }
  @Test public void anAllowedReplyAfterTheLastMoveClaimsTheCurrentGestureOnce() {
    view.deferHitTest=true;
    event(MotionEvent.ACTION_DOWN,300,200,100);
    event(MotionEvent.ACTION_MOVE,180,200,400);
    assertEquals(0,view.nativeCancels);
    view.finishHitTest(false);
    assertEquals(1,view.nativeCancels);
    event(MotionEvent.ACTION_UP,180,200,600);
    assertEquals(2,pages.getPage());
    assertEquals(1,view.goCalls);
    assertEquals(1,view.nativeCancels);
  }
  @Test public void aReplyAfterReleaseCannotReviveTheOldGesture() {
    view.deferHitTest=true;
    event(MotionEvent.ACTION_DOWN,300,200,100);
    event(MotionEvent.ACTION_MOVE,180,200,400);
    event(MotionEvent.ACTION_UP,180,200,600);
    view.finishHitTest(false);
    assertEquals(1,pages.getPage());
    assertEquals(0,view.goCalls);
    assertEquals(0,view.nativeCancels);
  }
  @Test public void anOldReplyCannotAllowANewerBlockedGesture() {
    view.deferHitTest=true;
    event(MotionEvent.ACTION_DOWN,300,200,100);
    ValueCallback<String> old=view.pendingHitTest;
    event(MotionEvent.ACTION_UP,300,200,150);
    event(MotionEvent.ACTION_DOWN,300,200,200);
    event(MotionEvent.ACTION_MOVE,180,200,400);
    old.onReceiveValue("false");
    assertEquals(0,view.nativeCancels);
    view.finishHitTest(true);
    event(MotionEvent.ACTION_UP,180,200,600);
    assertEquals(1,pages.getPage());
    assertEquals(0,view.goCalls);
  }
  @Test public void verticalMotionKeepsItsAxisWhenTheReplyIsLate() {
    view.deferHitTest=true;
    event(MotionEvent.ACTION_DOWN,300,200,100);
    event(MotionEvent.ACTION_MOVE,299,300,200);
    view.finishHitTest(false);
    event(MotionEvent.ACTION_MOVE,140,340,400);
    event(MotionEvent.ACTION_UP,140,340,600);
    assertEquals(1,pages.getPage());
    assertEquals(0,view.nativeCancels);
  }
  @Test public void loadingAndPinchingRetirePendingHitTests() {
    for(boolean load:new boolean[]{true,false}) {
      view.deferHitTest=true;
      event(MotionEvent.ACTION_DOWN,300,200,100);
      event(MotionEvent.ACTION_MOVE,180,200,400);
      if(load){pages.loading();pages.ready(new DocRef("file:///replacement.txt"));}
      else pages.beginPinch(3,false,200,300);
      view.finishHitTest(false);
      assertEquals(0,view.nativeCancels);
      assertEquals(0,view.goCalls);
    }
  }
  @Test public void cancelledPointerCoordinatesCannotCommitTheSwipe() {
    event(MotionEvent.ACTION_DOWN,300,200,100);
    event(MotionEvent.ACTION_MOVE,180,200,400);
    event(MotionEvent.ACTION_CANCEL,0,0,600);
    assertEquals(1,pages.getPage());
    assertEquals(0,view.goCalls);
  }
  @Test public void closingOrReplacingTheLayoutAbortsAnInFlightTurn() throws Exception {
    ValueAnimator.class.getDeclaredMethod("setDurationScale",float.class).invoke(null,1f);
    for(boolean close:new boolean[]{false,true}) {
      pages.turn(1);
      assertTrue(pages.getSettling());
      if(close)pages.close();else pages.ready(new DocRef("file:///replacement.txt"));
      assertFalse(pages.getSettling());
      assertEquals(0,view.goCalls);
    }
  }
  @Test public void aNewTouchExplicitlyFinishesTheAcceptedTurnOnce() throws Exception {
    ValueAnimator.class.getDeclaredMethod("setDurationScale",float.class).invoke(null,1f);
    pages.turn(1);
    assertTrue(pages.getSettling());
    event(MotionEvent.ACTION_DOWN,300,200,100);
    assertFalse(pages.getSettling());
    assertEquals(2,pages.getPage());
    event(MotionEvent.ACTION_CANCEL,300,200,200);
    assertEquals(1,view.goCalls);
  }
  @Test public void startingAPinchExplicitlyFinishesTheAcceptedTurnOnce() throws Exception {
    ValueAnimator.class.getDeclaredMethod("setDurationScale",float.class).invoke(null,1f);
    pages.turn(1);
    pages.beginPinch(3,false,200,300);
    assertFalse(pages.getSettling());
    assertEquals(2,pages.getPage());
    assertEquals(1,view.goCalls);
  }

}
