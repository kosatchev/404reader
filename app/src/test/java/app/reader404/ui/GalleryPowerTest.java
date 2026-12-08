package app.reader404.ui;

import static org.junit.Assert.*;
import android.os.Looper;
import app.reader404.MainActivity;
import app.reader404.formats.PdfReadMode;
import java.time.Duration;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=29, shadows=ActivityTest.Workers.class)
public class GalleryPowerTest {
    private final GalleryVideoTest fixture = new GalleryVideoTest();
    @Rule public final ReaderUiRule readerUi = fixture.readerUi;
    private MainActivity app;
    private ImageReaderSession session;
    @Before public void start() { fixture.setup(); app = fixture.a; }
    @After public void stop() { fixture.close(); }
    private void gallery() {
        fixture.album(30); session = fixture.session;
        session.foreground = true;
        session.animationsEnabled = false;
        session.canvas.setMode(PdfReadMode.CONTINUOUS);
        session.canvas.resize(180, 320);
        // Compose retains the document surface during Activity.onPause/onStop.
        session.canvas.attach();
        fixture.paint();
    }
    private void fling() {
        session.canvas.scroller.fling(0, 0, 0, 6000, 0, 0, -1000000, 1000000);
        session.canvas.postInvalidateOnAnimation();
        assertFalse(session.canvas.scroller.isFinished());
    }
    @Test public void pausingTheGalleryMustStopItsInertialFrameChain() {
        gallery(); fling();
        fixture.controller.pause().stop();
        assertFalse(session.foreground);
        assertTrue("The hidden gallery must finish its scroller as the PDF controller does", session.canvas.scroller.isFinished());
    }
    @Test public void pausedGalleryMustNotMoveItsReadingPositionOnLaterFrames() {
        gallery(); fling();
        fixture.controller.pause().stop();
        int before = session.canvas.anchor;
        float top = session.canvas.top;
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400));
        System.out.println("PAUSED_GALLERY_MOTION anchorBefore="+before+" anchorAfter="+session.canvas.anchor
            +" topBefore="+top+" topAfter="+session.canvas.top+" currentY="+session.canvas.scroller.getCurrY());
        assertEquals("A frame after pause must not advance the hidden gallery", before, session.canvas.anchor);
        assertEquals(top, session.canvas.top, .01f);
    }
    @Test public void detachingTheGalleryAlreadyStopsInertia() {
        gallery(); fling(); session.canvas.detach();
        assertTrue(session.canvas.scroller.isFinished());
    }
    @Test public void visibleGalleryInertiaStillAdvancesTheViewport() {
        gallery(); fling();
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200));
        assertTrue(session.canvas.scroller.getCurrY() > 0);
    }
    @Test public void aPausedVideoReleasesItsBackendAndLeavesNoRepeatingTicker() {
        gallery(); session.video.togglePlay();
        assertEquals(1, fixture.players.size());
        session.active(false);
        var player = fixture.players.get(0);
        assertFalse(player.playing); assertEquals(1, player.closes);
        long position = player.position;
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20));
        assertEquals(1, fixture.players.size());
        assertEquals(position, player.position);
        assertFalse(session.video.commandedPlay);
    }
}
