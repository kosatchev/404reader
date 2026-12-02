package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.formats.PdfMargins
import app.reader404.media.ImageCodec
import app.reader404.media.ImageSettings
import app.reader404.media.VideoFactory
import app.reader404.storage.DirectoryIndex
import app.reader404.storage.DocRef

import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import java.util.concurrent.TimeUnit
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en", shadows = [ActivityTest.Workers::class])
internal class GalleryVideoComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var factory: VideoFactory
    private val players = ArrayList<GalleryVideoTest.Fake>()

    @Before
    fun start() {
        factory = GalleryVideo.factory
        GalleryVideo.factory = VideoFactory { _, events ->
            GalleryVideoTest.Fake(events).also(players::add)
        }
    }

    @After
    fun stop() {
        GalleryVideo.factory = factory
    }

    private fun await(condition: () -> Boolean) {
        compose.waitUntil(15000) {
            var result = false
            compose.runOnIdle { result = condition() }
            result
        }
    }

    private fun album(): ImageReaderSession {
        val app = compose.activity
        lateinit var session: ImageReaderSession
        compose.runOnIdle {
            app.prefs.edit().putBoolean(ImageSettings.AUTO_VIDEO, false).apply()
            val ref =
                DocRef("file:///compose-video/0.mp4").apply {
                    name = "0.mp4"
                    mime = "video/mp4"
                }
            app.current = ref
            session = ImageReaderSession(app, ref)
            session.active(false)
            session.rows.put(0, DirectoryIndex.Row(0, 0, ref.name, ref.mime, ref.uri, false, -1))
            session.photos.put(
                ref.uri,
                ImageReaderSession.Photo(
                    ImageCodec.Metadata(900, 2000, 1, false, "video"),
                    PdfMargins.Bounds.FULL,
                    "",
                    20000,
                ),
            )
            session.revisions.put(ref.uri, 0)
            session.unavailableVideoPosters.put(ref.uri, 0)
            app.readerSession = session
            app.ready = true
            app.sourceLayout()
            session.video.active(true)
        }
        await { session.canvas.getWidth() > 0 && session.canvas.getHeight() > 0 }
        paint(session)
        await { session.video.viewState.visible }
        return session
    }

    private fun paint(session: ImageReaderSession) {
        compose.runOnIdle {
            val bitmap =
                android.graphics.Bitmap.createBitmap(
                    session.canvas.getWidth(),
                    session.canvas.getHeight(),
                    android.graphics.Bitmap.Config.ARGB_8888,
                )
            session.canvas.draw(android.graphics.Canvas(bitmap))
            bitmap.recycle()
        }
    }

    @Test
    fun stableGalleryFramesDoNotRelayoutTheActivityWindow() {
        val session = album()
        compose.runOnIdle {
            val window = compose.activity.window
            val previous = window.callback
            var changes = 0
            window.callback =
                object : android.view.Window.Callback by previous {
                    override fun onWindowAttributesChanged(
                        attributes: android.view.WindowManager.LayoutParams
                    ) {
                        changes++
                        previous.onWindowAttributesChanged(attributes)
                    }
                }
            val bitmap =
                android.graphics.Bitmap.createBitmap(
                    session.canvas.getWidth(),
                    session.canvas.getHeight(),
                    android.graphics.Bitmap.Config.ARGB_8888,
                )
            try {
                val canvas = android.graphics.Canvas(bitmap)
                repeat(25) { session.canvas.draw(canvas) }
                assertEquals(
                    "A stable video/album frame must not ask WindowManager for layout",
                    0,
                    changes,
                )
            } finally {
                bitmap.recycle()
                window.callback = previous
            }
        }
    }

    @Test
    fun doubleTapOverTheTextureOutsideTheControlsReachesGalleryZoom() {
        val session = album()
        val initial = session.canvas.zoom
        compose.onNodeWithTag("video-overlay").performTouchInput {
            doubleClick(androidx.compose.ui.geometry.Offset(width * .25f, height * .3f))
        }
        compose.runOnIdle {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS)
        }
        paint(session)
        compose.runOnIdle {
            assertTrue("Texture must forward the gallery gesture", session.canvas.zoom > initial)
        }
    }

    @Test
    fun sliderSemanticsFollowSeekabilityChangesWithoutAProgressChange() {
        val session = album()
        compose.onNodeWithTag("video-play").performSemanticsAction(SemanticsActions.OnClick)
        await { players.singleOrNull()?.playing == true }
        compose.onNodeWithTag("video-play").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle {
            players.single().seekable = false
            session.video.refreshControls()
        }
        await { !session.video.viewState.seekable }
        compose.onNodeWithTag("video-progress").assertIsNotEnabled()
        compose.runOnIdle {
            players.single().seekable = true
            session.video.refreshControls()
        }
        await { session.video.viewState.seekable }
        compose.onNodeWithTag("video-progress").assertIsEnabled().performSemanticsAction(
            SemanticsActions.SetProgress
        ) {
            it(.75f)
        }
        compose.runOnIdle { assertEquals(15000, players.single().position) }
    }

    @Test
    fun composeControlsPlaySeekAndMuteTheSinglePlayer() {
        val session = album()
        compose
            .onNodeWithTag("video-play")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        await { players.singleOrNull()?.playing == true }
        compose
            .onNodeWithTag("video-progress", useUnmergedTree = true)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        compose.onNodeWithTag("video-progress").performSemanticsAction(
            SemanticsActions.SetProgress
        ) {
            it(.5f)
        }
        compose.runOnIdle {
            assertEquals(10000, players.single().position)
            assertTrue(players.single().playing)
        }
        compose.onNodeWithTag("video-mute").performClick()
        compose.runOnIdle { assertTrue(players.single().muted) }
        compose.onNodeWithTag("video-play").performSemanticsAction(SemanticsActions.OnClick)
        await { !players.single().playing }
        compose.runOnIdle { assertTrue(session.video.pausedByUser) }
    }

    @Test
    fun returningFromTheLibraryReattachesTheSameTextureAndKeepsOnlyOnePlayerActive() {
        val session = album()
        val texture = session.video.texture
        compose.onNodeWithTag("video-play").performSemanticsAction(SemanticsActions.OnClick)
        await { players.singleOrNull()?.playing == true }
        compose.onNodeWithTag("destination-history").performClick()
        compose.runOnIdle { assertTrue(players.none { it.playing }) }
        compose.onNodeWithTag("destination-home").performClick()
        paint(session)
        compose
            .onNodeWithTag("video-play")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        await { players.count { it.playing } == 1 }
        compose.runOnIdle { assertSame(texture, session.video.texture) }
    }

    @Test
    fun doubleTapOnTheCentreControlReachesGalleryZoomWithoutStartingPlayback() {
        val session = album()
        val initial = session.canvas.zoom
        compose.onNodeWithTag("video-play").assertIsDisplayed().performTouchInput { doubleClick() }
        compose.runOnIdle {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS)
        }
        paint(session)
        compose.runOnIdle {
            assertTrue(players.isEmpty())
            assertTrue(session.canvas.zoom >= initial)
            assertTrue(session.video.controlsVisible)
        }
        compose.onNodeWithTag("video-play").performTouchInput { doubleClick() }
        compose.runOnIdle {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS)
        }
        compose.runOnIdle {
            assertTrue(session.canvas.zoom > initial)
            assertTrue(players.isEmpty())
            assertTrue(session.video.texture.measuredWidth <= 4096)
            assertTrue(session.video.texture.measuredHeight <= 4096)
        }
    }
}
