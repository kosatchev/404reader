package app.reader404.storage

import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import java.io.*
import java.nio.file.Files
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.UUID

internal class FileNameConflict(val fileName: String) : IOException("file_exists")

/** A move deletes the source only after independent destination and source verification. */
internal open class FileOperations(private val storage: StorageAccess) {
    enum class Collision {
        KEEP_BOTH,
        REPLACE,
        SKIP,
    }

    @JvmRecord
    data class Result(val target: Uri?, val name: String, val moved: Boolean, val skipped: Boolean)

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
        val query =
            DocumentsContract.buildChildDocumentsUriUsingTree(
                parent,
                DocumentsContract.getDocumentId(parent),
            )
        storage.resolver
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
            )
            .use { cursor ->
                if (cursor == null) throw IOException("access")
                while (cursor.moveToNext()) {
                    cancel.throwIfCanceled()
                    if (name == cursor.getString(1))
                        return DocumentsContract.buildDocumentUriUsingTree(
                            parent,
                            cursor.getString(0),
                        )
                }
            }
        return null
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
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var candidate = name
        var i = 1
        while (find(parent, candidate, cancel) != null) {
            cancel.throwIfCanceled()
            candidate = stem + " (" + i++ + ")" + ext
        }
        return candidate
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
        if (existing != null && directory(existing) && policy == Collision.REPLACE)
            throw IOException("file_is_directory")
        if (existing != null && policy == Collision.SKIP) return Result(null, name, false, true)
        if (existing != null && policy == Collision.KEEP_BOTH) {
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
            return Result(destination, storage.name(destination), moved, false)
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
