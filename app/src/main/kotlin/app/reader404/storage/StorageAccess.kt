package app.reader404.storage

import app.reader404.media.ImageKinds
import app.reader404.reader.DocumentKind

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Environment
import android.os.Process
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.ArrayDeque
import java.util.Collections

internal open class StorageAccess(context: Context) {
    private val application = context.applicationContext
    private val cacheDir = application.cacheDir

    internal fun temporaryFile(prefix: String, suffix: String): File =
        File.createTempFile(prefix, suffix, cacheDir)

    @JvmRecord
    data class Entry(val name: String, val mime: String, val uri: Uri, val directory: Boolean)

    @JvmField val resolver: ContentResolver = context.contentResolver
    private val cache: MutableMap<String, Uri> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, Uri>(128, .75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, Uri>?
                ): Boolean = size > 256
            }
        )

    @JvmOverloads
    fun name(uri: Uri, cancel: CancellationSignal? = null): String {
        if (uri.scheme == "content")
            try {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, cancel).use {
                    cursor ->
                    if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0))
                        return cursor.getString(0)
                }
            } catch (_: Exception) {
                cancel?.throwIfCanceled()
            }
        return uri.lastPathSegment ?: uri.toString()
    }

    fun mime(uri: Uri): String =
        try {
            resolver.getType(uri) ?: ""
        } catch (_: Exception) {
            ""
        }

    @Throws(IOException::class)
    open fun open(uri: Uri): InputStream {
        if (uri.scheme == "file") return FileInputStream(requireNotNull(uri.path))
        if (uri.scheme != "content") throw IOException("unsupported")
        return resolver.openInputStream(uri) ?: throw FileNotFoundException()
    }

    internal open fun openAsset(uri: Uri, cancel: CancellationSignal): AssetFileDescriptor =
        resolver.openAssetFileDescriptor(uri, "r", cancel) ?: throw FileNotFoundException()

    internal open fun hasReadGrant(uri: Uri): Boolean =
        application.checkUriPermission(
            uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED

    fun root(tree: String): Uri {
        val uri = Uri.parse(tree)
        return if (uri.scheme == "file") uri
        else
            DocumentsContract.buildDocumentUriUsingTree(
                uri,
                if (uri.pathSegments.contains("document")) DocumentsContract.getDocumentId(uri)
                else DocumentsContract.getTreeDocumentId(uri),
            )
    }

    @Throws(IOException::class)
    open fun children(tree: String, path: String): List<Entry> {
        val entries = ArrayList<Entry>()
        stream(tree, path, CancellationSignal()) { entry ->
            entries.add(entry)
            remember(tree, if (path.isEmpty()) entry.name else path + "/" + entry.name, entry.uri)
        }
        entries.sortWith(
            Comparator { a, b ->
                var compared = b.directory.compareTo(a.directory)
                if (compared == 0) compared = NaturalOrder.compare(a.name, b.name)
                if (compared == 0) compared = a.uri.toString().compareTo(b.uri.toString())
                compared
            }
        )
        return entries
    }

    @Throws(IOException::class)
    @JvmOverloads
    fun resolve(tree: String, path: String, cancel: CancellationSignal? = null): Uri {
        cancel?.throwIfCanceled()
        val normalized = SafePaths.normalize(path)
        val key = "$tree\n$normalized"
        if (normalized.isEmpty()) return root(tree)
        val treeUri = Uri.parse(tree)
        if (treeUri.scheme == "file") {
            val root = File(requireNotNull(treeUri.path)).canonicalFile
            val file = File(root, normalized).canonicalFile
            if (file != root && !file.path.startsWith(root.path + File.separator))
                throw FileNotFoundException(normalized)
            return Uri.fromFile(file)
        }
        cache[key]?.let {
            return it
        }
        val parent = SafePaths.parent(normalized)
        val name = normalized.substring(if (parent.isEmpty()) 0 else parent.length + 1)
        var result: Uri? = null
        try {
            stream(tree, parent, cancel ?: CancellationSignal()) { entry ->
                if (entry.name == name) {
                    result = entry.uri
                    throw Found()
                }
            }
        } catch (_: Found) {}
        val found = result ?: throw FileNotFoundException(normalized)
        cache[key] = found
        return found
    }

    fun localFile(document: Uri): File? {
        if (document.scheme == "file") return File(requireNotNull(document.path))
        if (document.scheme == "content" && document.authority == "media")
            try {
                resolver
                    .query(document, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)
                    .use { cursor ->
                        if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0))
                            return File(cursor.getString(0))
                    }
            } catch (_: Exception) {}
        return null
    }

    fun relativeDirect(tree: String, document: Uri): String? {
        try {
            val uri = Uri.parse(tree)
            val original = localFile(document) ?: return null
            val base: File
            var expectedId = ""
            if (uri.scheme == "file") base = File(requireNotNull(uri.path))
            else if (uri.authority == "com.android.externalstorage.documents") {
                val id = DocumentsContract.getDocumentId(root(tree))
                val colon = id.indexOf(':')
                if (colon < 0) return null
                val volume = id.substring(0, colon)
                val root =
                    if (volume == "primary") Environment.getExternalStorageDirectory()
                    else File("/storage", volume)
                base = File(root, id.substring(colon + 1))
                val rootPath = root.canonicalPath + File.separator
                val actual = original.canonicalPath
                if (!actual.startsWith(rootPath)) return null
                expectedId = volume + ":" + actual.substring(rootPath.length)
            } else return null
            val prefix = base.canonicalPath + File.separator
            val actual = original.canonicalPath
            if (!actual.startsWith(prefix)) return null
            val relative = actual.substring(prefix.length)
            val resolved = resolve(tree, relative)
            if (expectedId.isNotEmpty() && DocumentsContract.getDocumentId(resolved) != expectedId)
                return null
            return relative
        } catch (_: Exception) {
            return null
        }
    }

    fun relative(tree: String, document: Uri): String? {
        relativeDirect(tree, document)?.let {
            return it
        }
        try {
            val uri = Uri.parse(tree)
            if (uri.authority != document.authority) return null
            val rootId = DocumentsContract.getDocumentId(root(tree))
            val documentId = DocumentsContract.getDocumentId(document)
            if (documentId.startsWith(if (rootId.endsWith(":")) rootId else "$rootId/")) {
                val path = documentId.substring(rootId.length).removePrefix("/")
                val candidate = resolve(tree, path)
                if (DocumentsContract.getDocumentId(candidate) == documentId) return path
            }
            // Opaque IDs are compared against the provider's actual identity.
            val todo = ArrayDeque<String>()
            todo.add("")
            var visited = 0
            while (todo.isNotEmpty() && visited++ < 2000) {
                val dir = todo.removeFirst()
                var found: String? = null
                try {
                    stream(tree, dir, CancellationSignal()) { entry ->
                        val path = if (dir.isEmpty()) entry.name else dir + "/" + entry.name
                        if (DocumentsContract.getDocumentId(entry.uri) == documentId) {
                            found = path
                            remember(tree, path, entry.uri)
                            throw Found()
                        }
                        if (entry.directory && todo.size < 2000) todo.add(path)
                    }
                } catch (_: Found) {
                    return found
                }
            }
        } catch (_: Exception) {}
        return null
    }

    class Found : RuntimeException()

    fun interface Visitor {
        @Throws(IOException::class) fun entry(entry: Entry)
    }

    fun remember(tree: String, path: String, uri: Uri) {
        cache["$tree\n$path"] = uri
    }

    @Throws(IOException::class)
    open fun stream(tree: String, path: String, cancel: CancellationSignal, visitor: Visitor) {
        val dir = resolve(tree, path, cancel)
        if (dir.scheme == "file") {
            Files.newDirectoryStream(File(requireNotNull(dir.path)).toPath()).use { list ->
                for (child in list) {
                    if (Thread.currentThread().isInterrupted) cancel.cancel()
                    cancel.throwIfCanceled()
                    val name = child.fileName.toString()
                    val folder = Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)
                    val mime =
                        if (folder) DocumentsContract.Document.MIME_TYPE_DIR
                        else if (ImageKinds.supported(name, "")) ImageKinds.mime(name)
                        else DocumentKind.mime(name)
                    visitor.entry(Entry(name, mime, Uri.fromFile(child.toFile()), folder))
                }
            }
            return
        }
        val query =
            DocumentsContract.buildChildDocumentsUriUsingTree(
                Uri.parse(tree),
                DocumentsContract.getDocumentId(dir),
            )
        resolver
            .query(
                query,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                ),
                null,
                null,
                null,
                cancel,
            )
            .use { cursor ->
                if (cursor == null) throw IOException("folder")
                while (cursor.moveToNext()) {
                    if (Thread.currentThread().isInterrupted) cancel.cancel()
                    cancel.throwIfCanceled()
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2)
                    visitor.entry(
                        Entry(
                            name,
                            mime ?: "",
                            DocumentsContract.buildDocumentUriUsingTree(
                                Uri.parse(tree),
                                cursor.getString(0),
                            ),
                            mime == DocumentsContract.Document.MIME_TYPE_DIR,
                        )
                    )
                }
            }
    }

    fun flags(uri: Uri, directory: Boolean): Int {
        if (uri.scheme == "file") {
            val file = File(requireNotNull(uri.path))
            return if (file.canWrite())
                (if (directory) DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE
                else DocumentsContract.Document.FLAG_SUPPORTS_WRITE) or
                    DocumentsContract.Document.FLAG_SUPPORTS_DELETE or
                    DocumentsContract.Document.FLAG_SUPPORTS_RENAME
            else 0
        }
        // Query capabilities when an operation is requested, rather than for every scanned row.
        return -1
    }

    fun invalidate() {
        cache.clear()
    }
}
