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
internal class GalleryVideoCancellationTest {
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

    private fun preparedPausedVideo(): ImageReaderSession {
        val session = album()
        compose.onNodeWithTag("video-play").performSemanticsAction(SemanticsActions.OnClick)
        await { players.singleOrNull()?.playing == true }
        compose.onNodeWithTag("video-play").performSemanticsAction(SemanticsActions.OnClick)
        await { players.singleOrNull()?.playing == false }
        compose.onNodeWithTag("video-progress").assertIsEnabled()
        return session
    }

    @Test fun cancelledSliderDragMustNotBlockThePlayButton() {
        val session = preparedPausedVideo()
        compose.onNodeWithTag("video-progress").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width * .25f, height * .5f))
            moveTo(androidx.compose.ui.geometry.Offset(width * .7f, height * .5f), 160)
            cancel()
        }
        compose.runOnIdle { assertTrue("The drag must have reached the real seek controller", players.single().position > 1000) }
        compose.onNodeWithTag("video-play").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle {
            println("CANCELLED_VIDEO_SEEK playing=${players.single().playing} commanded=${session.video.commandedPlay}")
            assertTrue("Cancelled progress dragging must not leave future Play blocked", players.single().playing)
        }
    }

    @Test fun completedSliderDragStillAllowsManualPlay() {
        preparedPausedVideo()
        compose.onNodeWithTag("video-progress").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width * .25f, height * .5f))
            moveTo(androidx.compose.ui.geometry.Offset(width * .7f, height * .5f), 160)
            up()
        }
        compose.runOnIdle { assertTrue(players.single().position > 1000) }
        compose.onNodeWithTag("video-play").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertTrue(players.single().playing) }
    }

    @Test fun removingTheVideoSurfaceDuringADragMustNotBlockPlaybackOnReturn() {
        val session = preparedPausedVideo()
        compose.onNodeWithTag("video-progress").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width * .25f, height * .5f))
            moveTo(androidx.compose.ui.geometry.Offset(width * .7f, height * .5f), 160)
        }
        compose.runOnIdle {
            assertTrue(players.single().position > 1000)
            compose.activity.returnScreen = "history"
            compose.activity.onBackPressedDispatcher.onBackPressed()
            assertEquals("history", compose.activity.screen)
        }
        compose.onRoot().performTouchInput { cancel() }
        compose.onNodeWithTag("destination-home").performClick()
        paint(session)
        compose.onNodeWithTag("video-play").assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle {
            println("SYSTEM_BACK_VIDEO_SEEK players=${players.size} playing=${players.count { it.playing }} commanded=${session.video.commandedPlay}")
            assertEquals("A cancelled drag on the removed surface must not poison its next player", 1, players.count { it.playing })
        }
    }
}
