package app.reader404.ui

import android.net.Uri
import app.reader404.MainActivity
import app.reader404.library.DocumentSnapshot
import app.reader404.library.ReaderDataLocation
import app.reader404.storage.DocRef
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[29],shadows=[ActivityTest.Workers::class])
internal class GalleryPersistenceTest {
 @get:Rule val readerUi=ReaderUiRule()
 private lateinit var controller:org.robolectric.android.controller.ActivityController<MainActivity>
 private val app get()=controller.get()
 private lateinit var gallery:ImageReaderSession
 private val releases=mutableListOf<CountDownLatch>()
 @Before fun start(){
  controller=Robolectric.buildActivity(MainActivity::class.java).setup()
  app.prefs.edit().putString(ReaderDataLocation.KEY,ReaderDataLocation.INTERNAL.id).commit()
  val file=File(app.filesDir,"energy-progress.png").apply {writeText("metadata-only gallery fixture")}
  val ref=DocRef(Uri.fromFile(file).toString()).apply {name=file.name;mime="image/png"}
  app.current=ref
  gallery=ImageReaderSession(app,ref)
  app.readerSession=gallery
  app.ready=true
  gallery.foreground=true
  app.savePosition()
  readerUi.libraryBarrier(app)
 }
 @After fun stop(){
  releases.forEach {it.countDown()}
  controller.pause().stop().destroy()
 }
 private fun measure(action:()->Unit):Int {
  readerUi.libraryBarrier(app)
  val repository=app.libraryState.library
  val executor=ReflectionHelpers.getField<ExecutorCoroutineDispatcher>(repository,"dispatcher").executor
  val pending=ReflectionHelpers.getField<Set<*>>(repository,"pending")
  val entered=CountDownLatch(1);val release=CountDownLatch(1).also(releases::add)
  executor.execute {entered.countDown();release.await(8,TimeUnit.SECONDS)}
  assertTrue(entered.await(5,TimeUnit.SECONDS))
  val before=pending.size
  val observed=try {action();pending.size-before}finally{release.countDown()}
  readerUi.libraryBarrier(app)
  runBlocking {repository.awaitWrites()}
  assertNotNull(app.store.get(app.current!!.id()))
  return observed
 }
 @Test fun settledForegroundGalleryShouldAcceptOneProgressWrite(){
  val count=measure {gallery.persistSettled()}
  println("GALLERY_SAVE foreground=true action=settled acceptedWrites=$count")
  assertEquals("One settled gallery position should be persisted once",1,count)
 }
 @Test fun stoppedGalleryShouldAcceptOneProgressWrite(){
  gallery.foreground=false
  val count=measure {app.savePosition()}
  println("GALLERY_SAVE foreground=false action=activity-save acceptedWrites=$count")
  assertEquals("The Activity and hidden gallery must not both persist the same snapshot",1,count)
 }
 @Test fun lateSettledCallbackShouldNotTripleTheSameWrite(){
  gallery.foreground=false
  val count=measure {gallery.persistSettled()}
  println("GALLERY_SAVE foreground=false action=settled acceptedWrites=$count")
  assertEquals("A settled callback after pause is owned by the lifecycle save",0,count)
 }
 @Test fun ordinaryForegroundSaveAlreadyAcceptsOneCommand(){
  assertEquals(1,measure {app.savePosition()})
 }
 @Test fun hiddenSettledCallbackDoesNothingWhenSessionIsClosed(){
  gallery.close()
  readerUi.libraryBarrier(app)
  val repository=app.libraryState.library
  val before=repository.changes.value
  gallery.persistSettled()
  readerUi.libraryBarrier(app)
  assertEquals(before,repository.changes.value)
 }
 @Test fun repositoryPersistsOneExplicitSnapshotWithOneCommand(){
  assertEquals(1,measure {app.libraryState.library.persist(DocumentSnapshot.capture(app.current!!))})
 }
}
