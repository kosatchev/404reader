package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.storage.FileDialog

import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en", shadows = [ActivityTest.Workers::class])
internal class FileDialogsComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @org.junit.Before fun attachShareProvider() {
        // Android attaches the manifest provider for each process. Robolectric's
        // temporary files root changes between tests, while AndroidX caches its strategy.
        val app = compose.activity
        val info = requireNotNull(app.packageManager.resolveContentProvider(app.packageName + ".files",
            android.content.pm.PackageManager.GET_META_DATA))
        org.robolectric.Robolectric.buildContentProvider(androidx.core.content.FileProvider::class.java)
            .create(info)
    }

    private fun await(condition: () -> Boolean) {
        compose.waitUntil(15000) {
            var result = false
            compose.runOnIdle { result = condition() }
            result
        }
    }

    private fun folders(): Pair<File, File> {
        val app = compose.activity
        val root = File(app.filesDir, "file-dialog-${System.nanoTime()}").apply { mkdirs() }
        val source = File(root, "source").apply { mkdir() }
        val target = File(root, "target").apply { mkdir() }
        File(source, "readme.txt").writeText("A day on Venus is longer than its year.\n")
        compose.runOnIdle {
            app.store.folder(Uri.fromFile(source).toString(), "Source")
            app.store.folder(Uri.fromFile(target).toString(), "Target")
            app.showScreen("folders")
        }
        await { LibraryTreeTestAccess.folders(app).row(0) != null }
        compose.onNodeWithText("Source").performClick()
        await { app.folderLibrary.directory != null && !LibraryTreeTestAccess.folders(app).loading && LibraryTreeTestAccess.folders(app).count == 3 }
        return source to target
    }

    private fun select(source: File) {
        compose
            .onNodeWithTag("folder-row:${Uri.fromFile(File(source, "readme.txt"))}")
            .performTouchInput { longClick() }
        await { compose.activity.folderLibrary.selectedCount == 1 }
        compose.onNodeWithTag("selection-count").assertIsDisplayed()
        compose.runOnIdle {
            assertNull(compose.activity.libraryState.fileWorkflow.changes.value)
            compose.activity.fileActions.folderMenu()
        }
        await { compose.activity.libraryState.fileWorkflow.changes.value is FileDialog.FolderMenu }
    }

    @Test fun fileRowMenuIsAnchoredAndDoesNotEnterMultipleSelection() {
        val app = compose.activity
        val (source, _) = folders()
        val button = compose.onNodeWithTag("file-menu:readme.txt")
        button.performClick()
        compose.onNode(isPopup()).assertExists()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithTag("file-actions-menu").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, app.folderLibrary.selectedCount)
            val menu = app.libraryState.fileWorkflow.changes.value as FileDialog.DocumentMenu
            assertEquals(Uri.fromFile(File(source, "readme.txt")).toString(), menu.document.restore().uri)
            assertFalse(menu.anchor.isNullOrBlank())
        }
        compose.onNodeWithTag("file-action:rename").performClick()
        compose.onNodeWithTag("file-name").assertTextEquals("readme.txt")
        compose.onNodeWithText(app.s(R.string.cancel)).performClick()
    }

    @Test fun folderActionsUseTheSameSideSubmenuAsDocumentTools() {
        val app = compose.activity
        folders()
        compose.onNodeWithTag("application-menu").performClick()
        val parent = compose.onNodeWithTag("reader-tool:8")
        parent.performClick()
        val child = compose.onNodeWithTag("reader-tool:${R.string.file_create_folder}")
        child.assertIsDisplayed()
        parent.assertIsDisplayed()
        assertTrue(child.fetchSemanticsNode().boundsInRoot.right <= parent.fetchSemanticsNode().boundsInRoot.left)
        compose.runOnIdle { assertNull(app.libraryState.fileWorkflow.changes.value) }
        child.performClick()
        compose.onNodeWithTag("file-name").assertIsDisplayed()
    }

    @Test
    fun selectionCollisionAndDestinationCopyTheFileThroughComposeDialogs() {
        val app = compose.activity
        val (source, target) = folders()
        select(source)
        compose.onNodeWithTag("file-action:copy").performClick()
        await { app.libraryState.fileWorkflow.changes.value is FileDialog.Collision }
        compose.onNodeWithTag("file-collision:0").performClick()
        await {
            app.libraryState.fileWorkflow.destinationTree?.rows?.changes?.value?.let {
                !it.loading && it.row(1) != null
            } == true
        }
        compose.onNode(hasText("Target") and hasAnyAncestor(isDialog())).performClick()
        await {
            (app.libraryState.fileWorkflow.changes.value as? FileDialog.Destination)?.location?.tree == Uri.fromFile(target).toString()
                && app.libraryState.fileWorkflow.destinationTree?.rows?.changes?.value?.loading == false
        }
        compose.onNodeWithTag("file-destination-confirm").assertIsEnabled().performClick()
        await { app.libraryState.files.changes.value.let { it.id != 0L && !it.running } }
        compose.runOnIdle {
            val result = app.libraryState.files.changes.value
            assertNull(result.failure)
            assertEquals(1, result.completed)
            assertTrue(File(source, "readme.txt").exists())
            assertEquals(
                File(source, "readme.txt").readText(),
                File(target, "readme.txt").readText(),
            )
        }
        compose.onNodeWithTag("file-task-close").performClick()
        await { app.libraryState.files.changes.value.id == 0L }
    }

    @Test
    fun destinationTreeSeparatesExpansionFromSelectionAndMovesIntoANestedFolder() {
        val app = compose.activity
        val (source, target) = folders()
        val child = File(target, "Nested").apply { mkdir() }
        select(source)
        compose.onNodeWithTag("file-action:move").performClick()
        compose.onNodeWithTag("file-collision:0").performClick()
        val uri = Uri.fromFile(target).toString()
        await { app.libraryState.fileWorkflow.destinationTree?.rows?.changes?.value?.loading == false }
        compose.onNodeWithTag("file-destination-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("file-destination-expand:$uri").performClick()
        await { app.libraryState.fileWorkflow.destinationTree?.rows?.changes?.value?.windows?.values?.flatten()?.any { it.value.id == Uri.fromFile(child).toString() } == true }
        compose.runOnIdle { assertTrue((app.libraryState.fileWorkflow.changes.value as FileDialog.Destination).location.tree.isEmpty()) }
        compose.onNodeWithTag("file-destination:${Uri.fromFile(child)}").performClick()
        compose.onNodeWithTag("file-destination:$uri").assertIsDisplayed()
        compose.onNodeWithTag("file-destination:${Uri.fromFile(child)}").assertIsSelected()
        compose.onNodeWithTag("file-destination-expand:$uri").performClick()
        await { app.libraryState.fileWorkflow.destinationTree?.rows?.changes?.value?.loading == false }
        compose.onNodeWithTag("file-destination:${Uri.fromFile(child)}").assertDoesNotExist()
        compose.onNodeWithTag("file-destination-confirm").assertIsEnabled()
        compose.onNodeWithTag("file-destination-expand:$uri").performClick()
        await { app.libraryState.fileWorkflow.destinationTree?.rows?.changes?.value?.windows?.values?.flatten()?.any { it.value.id == Uri.fromFile(child).toString() } == true }
        compose.onNodeWithTag("file-destination:${Uri.fromFile(child)}").assertIsSelected()
        compose.onNodeWithTag("file-destination-confirm").assertIsEnabled().performClick()
        await { app.libraryState.files.changes.value.let { it.id != 0L && !it.running } }
        compose.runOnIdle {
            assertNull(app.libraryState.files.changes.value.failure)
            assertFalse(File(source, "readme.txt").exists())
            assertTrue(File(child, "readme.txt").readText().contains("Venus"))
        }
    }

    @Test
    fun occupiedRenameKeepsTheInputAndBothFilesUntilTheNameIsCorrected() {
        val app = compose.activity
        val (source, _) = folders()
        val occupied = File(source, "occupied.txt").apply { writeText("Keep this file.") }
        select(source)
        compose.onNodeWithTag("file-action:rename").performClick()
        compose.onNodeWithTag("file-name").performTextReplacement(occupied.name)
        compose.onNodeWithTag("file-name-confirm").performClick()
        await { (app.libraryState.fileWorkflow.changes.value as? FileDialog.Input)?.failure == R.string.file_exists_error }
        compose.onNodeWithTag("file-name").assert(SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString(occupied.name)))
        compose.onNodeWithText(app.getString(R.string.file_exists_named, occupied.name)).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals("Keep this file.", occupied.readText())
            assertTrue(File(source, "readme.txt").exists())
            assertEquals(0L, app.libraryState.files.changes.value.id)
        }
        compose.onNodeWithTag("file-name").performTextReplacement("renamed.txt")
        compose.onNodeWithTag("file-name-confirm").performClick()
        await { app.libraryState.fileWorkflow.changes.value == null }
        compose.runOnIdle {
            assertFalse(File(source, "readme.txt").exists())
            assertTrue(File(source, "renamed.txt").readText().contains("Venus"))
        }
    }

    @Test
    fun occupiedFolderNameCanBeCorrectedWithoutReopeningTheDialog() {
        val app = compose.activity
        val (source, _) = folders()
        File(source, "Existing").mkdir()
        compose.runOnIdle { app.fileActions.folderMenu() }
        compose.onNodeWithTag("file-action:create").performClick()
        compose.onNodeWithTag("file-name").performTextReplacement("Existing")
        compose.onNodeWithTag("file-name-confirm").performClick()
        await { (app.libraryState.fileWorkflow.changes.value as? FileDialog.Input)?.failure == R.string.file_exists_error }
        compose.onNodeWithTag("file-name").assert(SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("Existing")))
        compose.onNodeWithTag("file-name").performTextReplacement("New folder")
        compose.onNodeWithTag("file-name-confirm").performClick()
        await { app.libraryState.fileWorkflow.changes.value == null }
        compose.runOnIdle { assertTrue(File(source, "Existing").isDirectory); assertTrue(File(source, "New folder").isDirectory) }
    }

    @Test
    fun dismissingCollisionReleasesItsSelectionLeaseAndKeepsTheFiles() {
        val app = compose.activity
        val (source, target) = folders()
        select(source)
        compose.onNodeWithTag("file-action:move").performClick()
        await { app.libraryState.fileWorkflow.changes.value is FileDialog.Collision }
        val plan = (app.libraryState.fileWorkflow.changes.value as FileDialog.Collision).plan
        val index = plan.indexes.single()
        val owners = index.owners.get()
        compose.onNodeWithText(app.getString(R.string.cancel)).performClick()
        await { index.owners.get() == owners - 1 }
        compose.runOnIdle {
            assertTrue(index.db.isOpen)
            assertFalse(app.libraryState.files.busy)
            assertTrue(File(source, "readme.txt").exists())
            assertTrue(target.listFiles()!!.isEmpty())
        }
    }

    @Test
    fun destinationWorkflowAndItsLeaseSurviveActivityRecreation() {
        val app = compose.activity
        val (source, _) = folders()
        select(source)
        compose.onNodeWithTag("file-action:copy").performClick()
        await { app.libraryState.fileWorkflow.changes.value is FileDialog.Collision }
        val workflow = app.libraryState.fileWorkflow
        val index = (workflow.changes.value as FileDialog.Collision).plan.indexes.single()
        compose.onNodeWithTag("file-collision:0").performClick()
        await { workflow.destinationTree?.rows?.changes?.value?.loading == false }
        compose.activityRule.scenario.recreate()
        compose.runOnIdle {
            assertNotSame(app, compose.activity)
            assertSame(workflow, compose.activity.libraryState.fileWorkflow)
            assertTrue(index.db.isOpen)
        }
        compose.onNode(hasText("Target") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.cancel)).performClick()
        await { workflow.changes.value == null }
    }
    @Test
    fun selectionAcrossExpandedFoldersSharesBothUrisAndCancelDoesNotOpenDocuments() {
        val app = compose.activity
        val (source, target) = folders()
        val second = File(target, "planet.txt").apply { writeText("Venus rotates clockwise.") }
        compose.onNodeWithTag("folder-row:${Uri.fromFile(File(source, "readme.txt"))}").performTouchInput { longClick() }
        await { app.folderLibrary.selectedCount == 1 }
        compose.runOnIdle { assertNull(app.libraryState.fileWorkflow.changes.value) }
        await { !LibraryTreeTestAccess.folders(app).loading && LibraryTreeTestAccess.folders(app).windows.values.flatten().any { it.value.id == Uri.fromFile(target).toString() } }
        compose.onNodeWithTag("folder-row:${Uri.fromFile(target)}").performScrollTo().performClick()
        await { LibraryTreeTestAccess.folders(app).windows.values.flatten().any { it.value.id == Uri.fromFile(second).toString() } }
        compose.onNodeWithTag("folder-row:${Uri.fromFile(second)}").performClick()
        await { app.folderLibrary.selectedCount == 2 }
        compose.onNodeWithTag("selection-share").performClick()
        await { org.robolectric.Shadows.shadowOf(app).peekNextStartedActivity() != null }
        compose.runOnIdle {
            val chooser = org.robolectric.Shadows.shadowOf(app).nextStartedActivity
            val send = requireNotNull(
                IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)
            )
            assertEquals(Intent.ACTION_SEND_MULTIPLE, send.action)
            assertEquals(2, send.clipData!!.itemCount)
            assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertNull(app.current)
        }
        compose.runOnIdle { app.fileActions.folderMenu() }
        await { app.libraryState.fileWorkflow.changes.value is FileDialog.FolderMenu }
        compose.onNodeWithTag("file-action:copy").performClick()
        await { app.libraryState.fileWorkflow.changes.value is FileDialog.Collision }
        compose.runOnIdle { assertEquals(2, (app.libraryState.fileWorkflow.changes.value as FileDialog.Collision).plan.indexes.size) }
        compose.onNodeWithText(app.s(R.string.cancel)).performClick()
        compose.onNodeWithTag("selection-move").performClick()
        await { app.libraryState.fileWorkflow.changes.value is FileDialog.Collision }
        compose.runOnIdle {
            assertEquals(2, (app.libraryState.fileWorkflow.changes.value as FileDialog.Collision).plan.indexes.size)
        }
        compose.onNodeWithText(app.s(R.string.cancel)).performClick()
        compose.onNodeWithTag("selection-cancel").performClick()
        await { app.folderLibrary.selectedCount == 0 }
        compose.runOnIdle { assertNull(app.current); assertTrue(second.exists()) }
    }

}
