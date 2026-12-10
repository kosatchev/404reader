package app.reader404.storage

import android.content.*
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import app.reader404.library.*
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 29])
internal class FolderMoveProviderTest {
    private class Provider(private val base: File) : FileNameTest.Provider() {
        private fun file(id: String) = if (id == "root") base else File(base, id.removePrefix("root/"))
        private fun rows(ids: List<String>, columns: Array<out String>?): Cursor {
            val cursor = MatrixCursor(columns ?: arrayOf("document_id", "_display_name", "mime_type", "flags"))
            for (id in ids) cursor.newRow().also { row ->
                val file = file(id)
                for (column in cursor.columnNames) row.add(when (column) {
                    "document_id" -> id
                    "_display_name" -> file.name
                    "mime_type" -> if (file.isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else "text/plain"
                    "flags" -> DocumentsContract.Document.FLAG_SUPPORTS_MOVE or DocumentsContract.Document.FLAG_SUPPORTS_RENAME
                    else -> null
                })
            }
            return cursor
        }
        override fun queryDocument(id: String, projection: Array<out String>?) = rows(listOf(id), projection)
        override fun queryChildDocuments(id: String, projection: Array<out String>?, sortOrder: String?) =
            rows(requireNotNull(file(id).list()).map { "$id/$it" }, projection)
        override fun renameDocument(id: String, name: String): String {
            val file = file(id)
            val next = File(file.parentFile, name)
            Files.move(file.toPath(), next.toPath())
            return "root/" + next.relativeTo(base).invariantSeparatorsPath
        }
        override fun moveDocument(id: String, parent: String, targetParent: String): String {
            val file = file(id)
            val next = File(file(targetParent), file.name)
            Files.move(file.toPath(), next.toPath())
            return "root/" + next.relativeTo(base).invariantSeparatorsPath
        }
    }

    @Test fun aSafFolderMoveRebasesNestedDocumentUrisAndBookmarks() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("preferences", 0).edit().putString(ReaderDataLocation.KEY, ReaderDataLocation.INTERNAL.id).commit()
        val base = File(context.cacheDir, "saf-move-${System.nanoTime()}").apply { mkdir() }
        val source = File(base, "source").apply { mkdir() }
        File(source, "book.txt").writeText("A SAF document")
        File(base, "target").mkdir()
        val authority = "reader404.test.folder-move"
        val provider = Provider(base)
        val info = ProviderInfo().apply {
            this.authority = authority; exported = true; grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"; writePermission = readPermission
        }
        provider.attachInfo(context, info)
        val bridge = object : ContentProvider() {
            override fun onCreate() = true
            override fun query(uri: Uri, columns: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?) =
                provider.query(uri, columns, null as Bundle?, null)
            override fun getType(uri: Uri) = provider.getType(uri)
            override fun call(method: String, arg: String?, extras: Bundle?) = provider.call(method, arg, extras)
            override fun insert(uri: Uri, values: ContentValues?): Uri? = error("unused")
            override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<out String>?) = error("unused")
            override fun delete(uri: Uri, where: String?, args: Array<out String>?) = error("unused")
        }
        bridge.attachInfo(context, info)
        ShadowContentResolver.registerProviderInternal(authority, bridge)
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "root")
        fun uri(path: String) = DocumentsContract.buildDocumentUriUsingTree(tree, "root/$path")
        val library = LibraryRepository(LibraryStore(context))
        val tasks = FileTasks(this, library)
        try {
            val book = DocRef(uri("source/book.txt").toString()).apply {
                name = "book.txt"; this.tree = tree.toString(); path = "source/book.txt"; y = 91f
            }
            library.visit(DocumentSnapshot.capture(book))
            library.addBookmark(LibraryBookmark("", DocumentSnapshot.capture(book), "Mark", "", "text", false, 0, 0, 1))
            val folder = DocRef(uri("source").toString()).apply {
                name = "source"; mime = DocumentsContract.Document.MIME_TYPE_DIR; this.tree = tree.toString(); path = "source"
            }
            assertTrue(tasks.transfer(StorageAccess(context), emptyList(), DocumentSnapshot.capture(folder),
                FileDestination(tree.toString(), "target", uri("target")), true, FileOperations.Collision.KEEP_BOTH, setOf(book.id())))
            withTimeout(10000) { while (tasks.busy) delay(5) }
            val result = tasks.changes.value
            assertNull(result.failure)
            assertEquals("A SAF document", File(base, "target/source/book.txt").readText())
            val next = requireNotNull(result.relocated[book.id()]).restore()
            assertEquals(uri("target/source/book.txt").toString(), next.uri)
            assertEquals("target/source/book.txt", next.path)
            assertEquals(91f, library.document(next.id())!!.restore().y, 0f)
            assertEquals(1, library.bookmarkCount(next.id(), ""))
        } finally {
            tasks.close(); tasks.awaitClosed(); library.close(); base.deleteRecursively()
        }
    }
}
