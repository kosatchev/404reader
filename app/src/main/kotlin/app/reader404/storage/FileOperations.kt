package app.reader404.storage

import android.net.Uri
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import android.provider.DocumentsContract
import java.io.*
import java.nio.file.Files
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.UUID

internal class FileNameConflict(val fileName: String) : IOException("file_exists")

/** A move deletes the source only after independent destination and source verification. */
internal open class FileOperations @JvmOverloads constructor(
    private val storage: StorageAccess,
    private val protectedTarget: (Uri) -> Boolean = { false },
    private val compareReplaced: Boolean = false,
    private val contentCommitted: (previous: Uri?, target: Uri) -> Unit = { _, _ -> },
) {
    enum class Collision {
        KEEP_BOTH,
        REPLACE,
        SKIP,
    }

    @JvmRecord
    data class Result(
        val target: Uri?, val name: String, val moved: Boolean, val skipped: Boolean,
        val previous: Uri? = null, val identical: Boolean = false,
    )

    fun interface Progress {
        @Throws(IOException::class) fun bytes(bytes: Long)
    }

    private fun local(uri: Uri): Boolean = uri.scheme == "file"

    @Throws(IOException::class)
    fun find(parent: Uri, name: String, cancel: CancellationSignal): Uri? {
        if (local(parent)) {
            val file = File(parent.path, name)
            return if (file.exists()) Uri.fromFile(file) else null
        }
        children(parent, cancel).use { cursor ->
            while (cursor.moveToNext()) {
                cancel.throwIfCanceled()
                if (name == cursor.getString(1))
                    return DocumentsContract.buildDocumentUriUsingTree(parent, cursor.getString(0))
            }
        }
        return null
    }

    private fun children(parent: Uri, cancel: CancellationSignal): Cursor {
        cancel.throwIfCanceled()
        val query =
            DocumentsContract.buildChildDocumentsUriUsingTree(
                parent,
                DocumentsContract.getDocumentId(parent),
            )
        return storage.resolver
            .query(
                query,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                ),
                null,
                null,
                null,
                cancel,
            ) ?: throw IOException("access")
    }

    @Throws(IOException::class)
    fun create(parent: Uri, mime: String, name: String): Uri {
        validName(name)
        if (local(parent)) {
            val file = File(parent.path, name)
            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                if (!file.mkdir()) {
                    if (file.exists()) throw FileNameConflict(name)
                    throw IOException("file_create_failed")
                }
            } else if (!file.createNewFile()) throw FileNameConflict(name)
            return Uri.fromFile(file)
        }
        if (mime == DocumentsContract.Document.MIME_TYPE_DIR && find(parent, name, CancellationSignal()) != null)
            throw FileNameConflict(name)
        return DocumentsContract.createDocument(storage.resolver, parent, mime, name)
            ?: throw IOException("file_create_failed")
    }

    @Throws(IOException::class)
    fun renameChecked(source: Uri, parent: Uri?, name: String): Uri {
        validName(name)
        if (parent != null) {
            val existing = find(parent, name, CancellationSignal())
            if (existing != null && DocRef(existing.toString()).id() != DocRef(source.toString()).id())
                throw FileNameConflict(name)
        }
        return try { rename(source, name) }
        catch (_: java.nio.file.FileAlreadyExistsException) { throw FileNameConflict(name) }
    }

    @Throws(IOException::class)
    open fun rename(source: Uri, name: String): Uri {
        validName(name)
        if (local(source)) {
            val old = File(source.path!!)
            val dest = File(old.parentFile, name)
            if (old != dest) Files.move(old.toPath(), dest.toPath())
            return Uri.fromFile(dest)
        }
        return DocumentsContract.renameDocument(storage.resolver, source, name)
            ?: throw IOException("file_rename_failed")
    }

    /** A provider/filesystem move preserves the complete subtree without copy/delete fallback. */
    fun moveDirectory(source: Uri, sourceParent: Uri, parent: Uri, name: String,
        policy: Collision, cancel: CancellationSignal, sameTreePathsChecked: Boolean = false): Result {
        validName(name)
        checkCancelled(cancel)
        if (!directory(source)) throw IOException("file_is_directory")
        if (local(source) && local(parent)) {
            val from = File(source.path!!).canonicalFile.toPath()
            val to = File(parent.path!!).canonicalFile.toPath()
            if (to.startsWith(from)) throw IOException("file_folder_inside")
        } else if (!local(source) && !local(parent) && source.authority == parent.authority) {
            if (DocumentsContract.getDocumentId(source) == DocumentsContract.getDocumentId(parent))
                throw IOException("file_folder_inside")
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                if (DocumentsContract.isChildDocument(storage.resolver, source, parent))
                    throw IOException("file_folder_inside")
            } else if (!sameTreePathsChecked) throw IOException("file_folder_move_unsupported")
        } else throw IOException("file_folder_move_unsupported")
        var targetName = name
        val existing = find(parent, name, cancel)
        if (existing != null) {
            if (DocRef(existing.toString()).id() == DocRef(source.toString()).id()) throw IOException("file_same")
            when (policy) {
                Collision.SKIP -> return Result(null, name, false, true)
                Collision.REPLACE -> throw IOException("file_folder_replace")
                Collision.KEEP_BOTH -> targetName = unique(parent, name, cancel)
            }
        }
        checkCancelled(cancel)
        val target = if (local(source)) {
            val file = File(parent.path!!, targetName)
            try { Files.move(File(source.path!!).toPath(), file.toPath()) }
            catch (error: java.nio.file.FileSystemException) {
                if (error is java.nio.file.FileAlreadyExistsException) throw FileNameConflict(targetName)
                throw IOException("file_folder_move_unsupported", error)
            }
            Uri.fromFile(file)
        } else {
            // Renaming first permits Keep both without overwriting a destination sibling.
            var moving = source
            if (targetName != name) moving = renameChecked(source, sourceParent, targetName)
            try {
                val moved = DocumentsContract.moveDocument(storage.resolver, moving, sourceParent, parent)
                    ?: throw IOException("file_folder_move_unsupported")
                DocumentsContract.buildDocumentUriUsingTree(parent, DocumentsContract.getDocumentId(moved))
            } catch (error: Exception) {
                if (moving != source || targetName != name) {
                    try { renameChecked(moving, sourceParent, name) }
                    catch (rollback: Exception) { error.addSuppressed(rollback) }
                }
                if (error is SecurityException) throw error
                throw IOException("file_folder_move_unsupported", error)
            }
        }
        return Result(target, storage.name(target), true, false)
    }

    @Throws(IOException::class)
    fun delete(uri: Uri) {
        if (local(uri)) Files.delete(File(uri.path!!).toPath())
        else if (!DocumentsContract.deleteDocument(storage.resolver, uri))
            throw IOException("file_delete_failed")
    }

    @Throws(IOException::class)
    fun output(uri: Uri): OutputStream =
        if (local(uri)) FileOutputStream(uri.path)
        else storage.resolver.openOutputStream(uri, "wt") ?: throw IOException("access")

    private fun directory(uri: Uri): Boolean =
        if (local(uri)) File(uri.path!!).isDirectory
        else storage.mime(uri) == DocumentsContract.Document.MIME_TYPE_DIR

    @Throws(IOException::class)
    fun unique(parent: Uri, name: String, cancel: CancellationSignal): String {
        validName(name)
        checkCancelled(cancel)
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        if (local(parent)) {
            // Direct stat calls do not enumerate the local folder for every candidate.
            var candidate = name
            var number = 1L
            while (find(parent, candidate, cancel) != null) {
                checkCancelled(cancel)
                candidate = "$stem (${number++})$ext"
            }
            checkCancelled(cancel)
            return candidate
        }
        val prefix = "$stem ("
        val ending = ")$ext"
        val file = storage.temporaryFile("file-names-", ".db")
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                // Suffixes live on disk, including sparse/high values supplied by the provider.
                db.execSQL("PRAGMA cache_size=-512")
                db.execSQL("PRAGMA temp_store=FILE")
                db.execSQL("CREATE TABLE occupied(suffix INTEGER PRIMARY KEY)")
                var originalTaken = false
                db.beginTransaction()
                try {
                    db.compileStatement("INSERT OR IGNORE INTO occupied(suffix) VALUES(?)").use { insert ->
                        children(parent, cancel).use { cursor ->
                            while (cursor.moveToNext()) {
                                checkCancelled(cancel)
                                val entry = cursor.getString(1) ?: continue
                                if (entry == name) originalTaken = true
                                if (entry.length <= prefix.length + ending.length ||
                                    !entry.startsWith(prefix) || !entry.endsWith(ending)) continue
                                val digits = entry.substring(prefix.length, entry.length - ending.length)
                                val number = digits.toLongOrNull() ?: continue
                                if (number <= 0 || digits != number.toString()) continue
                                insert.bindLong(1, number)
                                insert.executeInsert()
                            }
                        }
                    }
                    checkCancelled(cancel)
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
                if (!originalTaken) return name
                var number = 1L
                db.rawQuery("SELECT suffix FROM occupied ORDER BY suffix", null, cancel).use { cursor ->
                    while (cursor.moveToNext()) {
                        checkCancelled(cancel)
                        if (cursor.getLong(0) != number) break
                        number++
                    }
                }
                checkCancelled(cancel)
                return "$stem ($number)$ext"
            }
        } finally { SQLiteDatabase.deleteDatabase(file) }
    }

    private fun checkCancelled(cancel: CancellationSignal) {
        if (Thread.currentThread().isInterrupted) cancel.cancel()
        cancel.throwIfCanceled()
    }

    @Throws(IOException::class)
    fun digest(uri: Uri, cancel: CancellationSignal): ByteArray =
        storage.open(uri).use { transfer(it, null, cancel) {} }

    @Throws(IOException::class)
    fun copy(
        source: Uri,
        parent: Uri,
        name: String,
        mime: String,
        move: Boolean,
        policy: Collision,
        cancel: CancellationSignal,
        progress: Progress,
    ): Result {
        validName(name)
        cancel.throwIfCanceled()
        if (directory(source)) throw IOException("file_regular_only")
        var name = name
        var existing = find(parent, name, cancel)
        if (
            existing != null &&
                (DocRef(existing.toString()).id() == DocRef(source.toString()).id() ||
                    local(existing) &&
                        local(source) &&
                        File(existing.path!!).canonicalFile == File(source.path!!).canonicalFile)
        )
            throw IOException("file_same")
        // Replace applies to old files, never to another input or output of this command.
        val keepBoth = existing != null && (policy == Collision.KEEP_BOTH ||
            (policy == Collision.REPLACE && protectedTarget(existing)))
        if (existing != null && !keepBoth && directory(existing) && policy == Collision.REPLACE)
            throw IOException("file_is_directory")
        if (existing != null && policy == Collision.SKIP) return Result(null, name, false, true)
        if (keepBoth) {
            name = unique(parent, name, cancel)
            existing = null
        }
        var stage: Uri? = null
        var backup: Uri? = null
        var committed: Uri? = null
        var verifiedCommit = false
        try {
            val staging =
                create(
                    parent,
                    mime.ifEmpty { "application/octet-stream" },
                    ".404reader-" + UUID.randomUUID() + ".part",
                )
            stage = staging
            val expected =
                storage.open(source).use { input ->
                    output(staging).use { output ->
                        transfer(input, output, cancel, progress).also { output.flush() }
                    }
                }
            if (!MessageDigest.isEqual(expected, digest(staging, cancel)))
                throw IOException("file_verify_failed")
            if (move && !MessageDigest.isEqual(expected, digest(source, cancel)))
                throw IOException("file_source_changed")
            val identical = existing != null && compareReplaced &&
                (!local(existing) || File(existing.path!!).length() == File(staging.path!!).length()) &&
                MessageDigest.isEqual(expected, digest(existing, cancel))
            cancel.throwIfCanceled()
            if (existing != null)
                backup = rename(existing, ".404reader-backup-" + UUID.randomUUID())
            else if (find(parent, name, cancel) != null) throw FileNameConflict(name)
            val destination = rename(staging, name)
            committed = destination
            stage = null
            // Validate provider renaming before deleting the recoverable original.
            if (storage.name(destination) != name) throw IOException("file_name_changed")
            if (!MessageDigest.isEqual(expected, digest(destination, cancel)))
                throw IOException("file_verify_failed")
            verifiedCommit = true
            contentCommitted(existing, destination)
            backup?.let {
                try {
                    delete(it)
                    backup = null
                } catch (_: IOException) {
                    /* Preserve recoverable backup. */
                }
            }
            var moved = false
            if (move && !cancel.isCanceled) {
                if (!MessageDigest.isEqual(expected, digest(destination, cancel)))
                    throw IOException("file_verify_failed")
                if (!MessageDigest.isEqual(expected, digest(source, cancel)))
                    throw IOException("file_source_changed")
                delete(source)
                moved = true
            }
            return Result(destination, storage.name(destination), moved, false, existing, identical)
        } finally {
            if (!verifiedCommit)
                committed?.let {
                    try {
                        delete(it)
                        committed = null
                    } catch (_: IOException) {} catch (_: SecurityException) {}
                }
            stage?.let {
                try {
                    delete(it)
                } catch (_: IOException) {} catch (_: SecurityException) {}
            }
            if (committed == null)
                backup?.let {
                    try {
                        rename(it, name)
                    } catch (_: IOException) {} catch (_: SecurityException) {}
                }
        }
    }

    companion object {
        @JvmStatic
        @Throws(IOException::class)
        fun validName(name: String?) {
            if (
                name == null ||
                    name.trim { it <= ' ' }.isEmpty() ||
                    name == "." ||
                    name == ".." ||
                    '/' in name ||
                    '\\' in name ||
                    '\u0000' in name
            )
                throw IOException("file_name_invalid")
        }

        @JvmStatic
        @Throws(IOException::class)
        fun transfer(
            input: InputStream,
            output: OutputStream?,
            cancel: CancellationSignal,
            progress: Progress,
        ): ByteArray {
            val hash =
                try {
                    MessageDigest.getInstance("SHA-256")
                } catch (impossible: NoSuchAlgorithmException) {
                    throw AssertionError(impossible)
                }
            val buffer = ByteArray(65536)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                cancel.throwIfCanceled()
                if (Thread.currentThread().isInterrupted) {
                    cancel.cancel()
                    cancel.throwIfCanceled()
                }
                output?.write(buffer, 0, count)
                hash.update(buffer, 0, count)
                total += count
                progress.bytes(total)
            }
            cancel.throwIfCanceled()
            return hash.digest()
        }
    }
}
