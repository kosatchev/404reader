package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.storage.StorageAccess

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en", shadows = [ActivityTest.Workers::class])
internal class FolderComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun await(condition: () -> Boolean) {
        compose.waitUntil(15000) {
            var result = false
            compose.runOnIdle { result = condition() }
            result
        }
    }

    private fun loaded(count: Int) =
        LibraryTreeTestAccess.folders(compose.activity).let {
            !it.loading && it.count == count && (count == 0 || it.windows.isNotEmpty())
        }

    @Test
    fun mixedSelectionIncludesFoldersWithoutOpeningThemOrEnablingFileOnlyActions() {
        val app = compose.activity
        val root = File(app.filesDir, "mixed-selection").apply { mkdirs() }
        val child = File(root, "Child").apply { mkdir() }
        val file = File(root, "note.txt").apply { writeText("A note") }
        compose.runOnIdle { app.store.folder(Uri.fromFile(root).toString(), "Root"); app.showScreen("folders") }
        await { loaded(1) }
        compose.onNodeWithText("Root").performClick()
        await { loaded(3) }
        val folder = compose.onNodeWithTag("folder-row:${Uri.fromFile(child)}")
        val fileRow = compose.onNodeWithTag("folder-row:${Uri.fromFile(file)}")
        val rootRow = compose.onNodeWithTag("folder-row:${Uri.fromFile(root)}")
        val heights = listOf(rootRow, folder, fileRow).map { it.fetchSemanticsNode().boundsInRoot.height }
        compose.onNodeWithTag("file-menu:Child").assertDoesNotExist()
        folder.performTouchInput { longClick() }
        await { app.folderLibrary.selectedCount == 1 }
        compose.waitUntil(15000) {
            compose.onAllNodes(hasTestTag("folder-row:${Uri.fromFile(child)}") and isSelected())
                .fetchSemanticsNodes().isNotEmpty()
        }
        folder.assertIsSelected()
        listOf(rootRow, folder, fileRow).forEachIndexed { index, row ->
            assertEquals(heights[index], row.fetchSemanticsNode().boundsInRoot.height, .1f)
        }
        compose.onNodeWithTag("selection-share").assertIsNotEnabled()
        compose.onNodeWithTag("selection-move").assertIsEnabled()
        compose.onNodeWithTag("folder-row:${Uri.fromFile(file)}").performClick()
        await { app.folderLibrary.selectedCount == 2 }
        compose.runOnIdle { assertNull(app.current) }
        compose.onNodeWithTag("application-menu").performClick()
        compose.onNodeWithTag("file-action:copy").assertIsNotEnabled()
        compose.onNodeWithTag("file-action:move").assertIsEnabled()
        compose.onNodeWithTag("file-action:rename").assertIsNotEnabled()
        compose.runOnIdle { app.libraryState.fileWorkflow.dismiss() }
        folder.performClick()
        await { app.folderLibrary.selectedCount == 1 && app.libraryState.folders.selectedFolderCount.value == 0 }
        compose.onNodeWithTag("selection-share").assertIsEnabled()
        compose.onNodeWithTag("selection-move").assertIsEnabled()
        compose.runOnIdle { app.onBackPressedDispatcher.onBackPressed() }
        await { app.folderLibrary.selectedCount == 0 }
        await { loaded(3) }
        compose.onNodeWithTag("selection-count").assertDoesNotExist()
        listOf(root, child, file).map { compose.onNodeWithTag("folder-row:${Uri.fromFile(it)}") }.forEachIndexed { index, row ->
            assertEquals(heights[index], row.fetchSemanticsNode().boundsInRoot.height, .1f)
        }
    }

    @Test
    fun filteredFavoriteExpandsAndCollapsesWithoutReplacingTheSharedFilter() {
        val app = compose.activity
        val books = File(app.filesDir, "favorite-books").apply { mkdirs() }
        val work = File(app.filesDir, "favorite-work").apply { mkdirs() }
        compose.runOnIdle {
            app.store.folder(Uri.fromFile(books).toString(), "Books")
            app.store.folder(Uri.fromFile(work).toString(), "Work")
            app.showScreen("folders")
        }
        compose.onNodeWithTag("list-filter-action").performClick()
        compose.onNodeWithTag("list-filter-input").performTextInput("WORK")
        await { loaded(1) }
        compose.onNodeWithText("Work").performClick()
        await { app.folderTree == Uri.fromFile(work).toString() }
        compose.runOnIdle {
            assertEquals(Uri.fromFile(work).toString(), app.folderTree)
            assertTrue(app.listFilter.active())
        }
        compose.onNodeWithText("Work").performClick()
        await { loaded(1) }
        compose.runOnIdle { assertEquals("", app.folderTree) }
        compose.onNodeWithTag("list-filter-input").assertTextEquals("WORK")
        compose.onNodeWithText("Work").assertIsDisplayed()
        compose.onNodeWithText("Books").assertDoesNotExist()

    }

    private class LargeStorage(context: Context) : StorageAccess(context) {
        val scans = AtomicInteger()

        override fun stream(
            tree: String,
            path: String,
            cancel: CancellationSignal,
            visitor: Visitor,
        ) {
            scans.incrementAndGet()
            for (i in 1999 downTo 0) {
                cancel.throwIfCanceled()
                visitor.entry(
                    Entry("Page $i.jpg", "image/jpeg", Uri.parse("$tree/page$i.jpg"), false)
                )
            }
        }

        override fun open(uri: Uri): java.io.InputStream = error("Folder UI must not decode images")
    }

    @Test
    fun queuedFolderAndFileActionsAreIgnoredAfterTheirBranchIsCollapsedOrReopened() {
        val app = compose.activity
        val root = File(app.filesDir, "retired-rows").apply { mkdirs() }
        val child = File(root, "Child").apply { mkdir() }
        File(child, "readme.txt").writeText("A file in a nested folder")
        compose.runOnIdle {
            app.store.folder(Uri.fromFile(root).toString(), "Root")
            app.showScreen("folders")
        }
        await { loaded(1) }
        val parent = requireNotNull(LibraryTreeTestAccess.folders(app).row(0))
        compose.onNodeWithText("Root").performClick()
        await { loaded(2) }
        val folder = requireNotNull(LibraryTreeTestAccess.folders(app).row(1))
        compose.onNodeWithText("Child").performClick()
        await { loaded(3) }
        val file = requireNotNull(LibraryTreeTestAccess.folders(app).row(2))
        compose.runOnIdle {
            app.folderLibrary.open(parent)
            app.folderLibrary.open(folder)
            app.folderLibrary.open(file)
            app.folderLibrary.hold(file)
            assertNull(app.current)
            assertEquals(0, app.folderLibrary.selectedCount)
        }
        await { loaded(1) }
        compose.onNodeWithText("Root").performClick()
        await { loaded(2) }
        compose.runOnIdle {
            app.folderLibrary.open(folder)
            app.folderLibrary.hold(file)
            assertEquals("", app.folderPath)
            assertEquals(0, app.folderLibrary.selectedCount)
        }
        compose.onNodeWithText("Child").performClick()
        await { loaded(3) }
        compose.onNodeWithText("readme.txt").performTouchInput { longClick() }
        await { app.folderLibrary.selectedCount == 1 }
    }

    @Test
    fun hugeFolderKeepsABoundedWindowAndRestoresTheViewportAfterChangingTabs() {
        val app = compose.activity
        val storage = LargeStorage(app)
        compose.runOnIdle {
            app.storage = storage
            app.store.folder("file:///compose-folder-${System.nanoTime()}", "Album")
            app.showScreen("folders")
        }
        await { loaded(1) }
        compose.onNodeWithText("Album").performClick()
        await { loaded(2001) }
        compose.onNodeWithTag("folder-items").performScrollToIndex(1401)
        await { LibraryTreeTestAccess.folders(app).row(1401) != null }
        compose.onNodeWithText("Page 1400.jpg").assertIsDisplayed()
        compose.onNodeWithTag("destination-history").performClick()
        compose.onNodeWithTag("destination-folders").performClick()
        await { LibraryTreeTestAccess.folders(app).row(1401) != null }
        compose.onNodeWithText("Page 1400.jpg").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(LibraryTreeTestAccess.folders(app).windows.values.sumOf { it.size } <= 256)
            assertEquals(1, storage.scans.get())
        }
    }

    @Test
    fun filteredFileRowFitsTheScreenAndLongPressSelectsWithoutOpeningIt() {
        val app = compose.activity
        compose.runOnIdle {
            app.storage = LargeStorage(app)
            app.store.folder("file:///compose-selection-${System.nanoTime()}", "Album")
            app.showScreen("folders")
        }
        await { loaded(1) }
        compose.onNodeWithText("Album").performClick()
        await { loaded(2001) }
        compose.onNodeWithTag("list-filter-action").performClick()
        compose.onNodeWithTag("list-filter-input").performTextInput("Page 111.jpg")
        await { loaded(2) }
        compose
            .onNodeWithTag("folder-row:${app.folderTree}/page111.jpg")
            .assertIsDisplayed()
            .performTouchInput { longClick() }
        await { app.folderLibrary.directory?.progress?.value?.selected == 1 }
        compose.runOnIdle {
            assertNull(app.current)
            assertEquals("folders", app.screen)
        }
    }

    @Test
    fun permissionControlsThePhoneRowAndRevocationKeepsFavoriteFolders() {
        val app = compose.activity
        val shadow = org.robolectric.Shadows.shadowOf(app.application)
        compose.runOnIdle {
            shadow.denyPermissions(
                android.Manifest.permission.READ_EXTERNAL_STORAGE,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
            )
            app.store.folder("content://example/tree/added", "Added folder")
            app.showScreen("folders")
        }
        await { loaded(1) }
        compose.onNodeWithText("Added folder").assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.device_storage)).assertDoesNotExist()
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        shadow.grantPermissions(
            android.Manifest.permission.READ_EXTERNAL_STORAGE,
            android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
        )
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        await { loaded(2) }
        compose.onNodeWithText(app.getString(R.string.device_storage)).assertIsDisplayed()
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        shadow.denyPermissions(
            android.Manifest.permission.READ_EXTERNAL_STORAGE,
            android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
        )
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        await { loaded(1) }
        compose.onNodeWithText(app.getString(R.string.device_storage)).assertDoesNotExist()
        compose.onNodeWithText("Added folder").assertIsDisplayed()
    }
}
