package app.reader404.ui
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.reader404.MainActivity
import app.reader404.library.ReaderDataLocation
import app.reader404.storage.DocRef
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[29],qualifiers="en",shadows=[ActivityTest.Workers::class])
internal class StartupRestoreTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    private val app get()=compose.activity
    private var release: CountDownLatch?=null
    @After fun unblock(){release?.countDown()}
    private fun await(done:()->Boolean)=compose.waitUntil(12000) {
        var ready=false;compose.runOnIdle {ready=done()};ready
    }
    private fun book(name: String)=DocRef(Uri.fromFile(File(app.filesDir,name).apply {
        writeText("<!doctype html><meta charset='utf-8'><h1>$name</h1><p>Choose the requested article.</p>")
    }).toString()).apply {this.name=name;mime="text/html"}
    private fun delayedRestore():Pair<DocRef,DocRef> {
        lateinit var old:DocRef;lateinit var next:DocRef
        val entered=CountDownLatch(1);val gate=CountDownLatch(1);release=gate
        lateinit var owner:app.reader404.reader.ReaderViewModel
        compose.runOnIdle {
            assertNull(app.current)
            old=book("previous.html");next=book("chosen.html")
            app.prefs.edit().putString(ReaderDataLocation.KEY,ReaderDataLocation.INTERNAL.id).putString("last",old.id()).commit()
            app.store.save(old);owner=app.libraryState
            val io=ReflectionHelpers.getField<ExecutorCoroutineDispatcher>(owner.library,"dispatcher")
            io.executor.execute {entered.countDown();check(gate.await(15,TimeUnit.SECONDS))}
        }
        assertTrue(entered.await(5,TimeUnit.SECONDS))
        compose.activityRule.scenario.recreate()
        compose.runOnIdle {
            assertSame(owner,app.libraryState)
            assertNull(app.current)
            assertEquals(old.id(),app.prefs.getString("last",""))
        }
        return old to next
    }
    private fun finish() {
        await {app.page!=null&&app.readerSession is WebReaderSession}
        compose.runOnIdle {app.page!!.let {it.webViewClient.onPageFinished(it,it.url)}}
        await {app.ready}
    }
    @Test fun aNewUriRequestMustWinOverTheDelayedStartupRestoration() {
        val (old,next)=delayedRestore()
        compose.runOnIdle {app.openUri(Uri.parse(next.uri),next.mime)}
        release!!.countDown();finish()
        compose.runOnIdle {
            println("STARTUP_RESTORE uriRequest=true previous=${old.name} wanted=${next.name} actual=${app.current!!.name}")
            assertEquals("The user's newer URI request must supersede automatic last-document restoration",next.id(),app.current!!.id())
        }
    }

    @Test fun aSelectedUriSurvivesRecreationDuringItsPositionLookup() {
        val (_, next) = delayedRestore()
        compose.runOnIdle {
            app.openUri(Uri.parse(next.uri).buildUpon().fragment("part").build(), next.mime)
            assertTrue(app.pendingOpening())
        }
        compose.activityRule.scenario.recreate()
        release!!.countDown()
        finish()
        compose.runOnIdle {
            assertEquals(next.id(), app.current!!.id())
            assertEquals("part", app.current!!.fragment)
        }
    }

    @Test fun backCancelsOnlyThePositionLookupAndLeavesTheCurrentSearchOpen() {
        val current = book("active.html")
        val next = book("cancelled.html")
        compose.runOnIdle { app.open(current, true, true, false) }
        finish()
        compose.runOnIdle {
            app.startSearch(false)
            app.changeSearch("article")
            val finder = requireNotNull(app.finder)
            app.openUri(Uri.parse(next.uri), next.mime)
            assertTrue(app.pendingOpening())
            app.onBackPressedDispatcher.onBackPressed()
            assertFalse(app.pendingOpening())
            assertSame(finder, app.finder)
            assertTrue(app.finding)
            assertEquals("article", app.query)
            assertEquals(current.id(), app.current!!.id())
        }
    }
    @Test fun aNewAcceptedOpenMustNotBeReplacedByTheStartupLookup() {
        val (old,next)=delayedRestore()
        compose.runOnIdle {app.open(next,true,true,false)}
        release!!.countDown();finish()
        compose.runOnIdle {
            println("STARTUP_RESTORE uriRequest=false previous=${old.name} wanted=${next.name} actual=${app.current!!.name}")
            assertEquals("An accepted user open must supersede the older automatic restore",next.id(),app.current!!.id())
        }
    }
    @Test fun withoutANewerUserCommandTheLastDocumentRestoresNormally() {
        val (old,_)=delayedRestore();release!!.countDown();finish()
        compose.runOnIdle {assertEquals(old.id(),app.current!!.id())}
    }
    @Test fun aUserOpenAfterRestorationFinishesWorksNormally() {
        val (_,next)=delayedRestore();release!!.countDown();finish()
        compose.runOnIdle {app.openUri(Uri.parse(next.uri),next.mime)}
        await {app.current?.id()==next.id()&&app.page!=null};finish()
        compose.runOnIdle {assertEquals(next.id(),app.current!!.id())}
    }
}
