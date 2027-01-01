package app.reader404.ui

import android.net.Uri
import androidx.core.content.pm.PackageInfoCompat
import app.reader404.AcceptanceRunner
import app.reader404.library.DocumentSnapshot
import app.reader404.library.LibraryBookmark
import app.reader404.library.ReaderDataLocation
import app.reader404.library.ReadingBookmark
import app.reader404.reader.DocumentKind
import app.reader404.reader.SpreadSettings
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/** Seed on a baseline QA APK, install its successor with -r, then verify without clearing data. */
internal object UpgradeAcceptance {
    private fun digest(file: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(32768)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                hash.update(buffer, 0, count)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun open(r: AcceptanceRunner, file: File): ImageReaderSession {
        var previous: ReaderSession? = null
        r.ui { previous = r.a.readerSession; r.a.openUri(Uri.fromFile(file), DocumentKind.mime(file.name)) }
        r.until { r.state {
            r.a.ready && r.a.readerSession !== previous &&
                (r.a.readerSession as? ImageReaderSession)?.comic != null &&
                r.a.current?.uri == Uri.fromFile(file).toString()
        } }
        return r.a.readerSession as ImageReaderSession
    }

    @JvmStatic fun run(r: AcceptanceRunner, seed: Boolean) {
        val root = File(r.a.filesDir, "upgrade-v1")
        val marker = File(root, "baseline.json")
        val library = r.a.libraryState.library
        val info = r.getTargetContext().packageManager.getPackageInfo(r.getTargetContext().packageName, 0)
        val versionCode = PackageInfoCompat.getLongVersionCode(info)
        val data = if (seed) JSONObject().put("versionName", info.versionName)
            .put("versionCode", versionCode) else JSONObject(marker.readText())
        val modes = listOf(ReaderDataLocation.FOLDERS, ReaderDataLocation.INTERNAL)
        if (seed) {
            r.check(
                (info.versionName == "0.21.0" && versionCode == 28L) ||
                    (info.versionName == "0.22.0" && versionCode == 29L),
                "seed must run on a supported baseline APK (0.21.0 or 0.22.0)",
            )
            root.mkdirs()
            val sample = File(root, "sample-${System.currentTimeMillis()}").apply { mkdirs() }
            data.put("sample", sample.absolutePath)
            r.ui {
                r.a.prefs.edit().putString("image_read_mode", "paged").apply()
                SpreadSettings.saveDefaults(r.a.prefs, SpreadSettings.IMAGES,
                    SpreadSettings.Configuration(SpreadSettings.Method.OFF, SpreadSettings.Order.LEFT))
            }
            for (mode in modes) r.step("Seed upgrade progress and bookmark in ${mode.id}") {
                val folder = File(sample, mode.id).apply { mkdirs() }
                val file = File(folder, "reader4.cbr")
                r.getTargetContext().assets.open("comics/reader4.cbr").use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
                runBlocking { library.setReaderDataLocation(mode) }
                var reader = open(r, file)
                var snapshot: DocumentSnapshot? = null
                r.ui {
                    SpreadSettings.restore(r.a.prefs, reader.spreadIdentity,
                        JSONObject().put("useGlobal", false).put("method", "off")
                            .put("order", "ltr").put("pageRules", JSONObject())) { it }
                    r.a.savePosition()
                    snapshot = DocumentSnapshot.capture(r.a.current!!)
                }
                runBlocking { library.save(snapshot!!) }
                reader = open(r, file)
                r.check(reader.count == 3, "whole physical pages in seed")
                r.ui { reader.go(2) }
                r.until { r.state { reader.canvas.currentPage() == 2 && reader.poster(2) != null } }
                r.ui { r.a.savePosition(); snapshot = DocumentSnapshot.capture(r.a.current!!) }
                val position = snapshot!!
                val ref = position.restore()
                r.check(ref.pdfPage == 2 && ref.pageHalf == 0, "seed captured the physical page")
                val title = "Upgrade saved page: ${mode.id}"
                val bookmark = runBlocking {
                    library.save(position)
                    for (old in library.bookmarkWindow(ref.id(), "", 0, 32)) library.removeBookmark(old.id)
                    val saved = library.addBookmark(LibraryBookmark.capture(ReadingBookmark(
                        "", ref, title, "Page three", "page", false, 0, 2, 0)))
                    library.flushPortable()
                    library.awaitWrites()
                    saved
                }
                r.check(runBlocking { library.bookmarkCount(ref.id(), "") } == 1, "seed bookmark persisted")
                data.put(mode.id, JSONObject().put("uri", ref.uri).put("id", ref.id())
                    .put("sha256", digest(file)).put("bookmarkId", bookmark.id).put("title", title))
                r.check(File(folder, ".404reader").isFile == (mode == ReaderDataLocation.FOLDERS),
                    "seed uses the requested storage owner")
            }
            checkHistory(r, data, modes)
            val portable = File(sample, "folders/.404reader")
            data.put("portableSha256", digest(portable))
            marker.writeText(data.toString(2) + "\n")
        } else {
            r.step("Package update retains device preferences and both data owners") {
                val sample = File(data.getString("sample"))
                r.check(versionCode > data.getLong("versionCode"), "the target APK version advanced")
                r.check(ReaderDataLocation.selected(r.a.prefs) == ReaderDataLocation.INTERNAL,
                    "device storage preference survived installation")
                r.check(r.a.prefs.getString("image_read_mode", "") == "paged", "reader preference survived installation")
                r.check(digest(File(sample, "folders/.404reader")) == data.getString("portableSha256"),
                    "folder data preserved before opening")
                r.check(!File(sample, "internal/.404reader").exists(), "internal mode has not written folder data")
            }
            // Opening a sample would create a new visit and could hide lost history.
            checkHistory(r, data, modes)
            for (mode in modes) r.step("Updated reader restores ${mode.id} progress and bookmark") {
                val expected = data.getJSONObject(mode.id)
                val file = File(Uri.parse(expected.getString("uri")).path!!)
                r.check(digest(file) == expected.getString("sha256"), "original archive preserved")
                runBlocking { library.setReaderDataLocation(mode) }
                val saved = runBlocking { library.document(expected.getString("id")) }!!.restore()
                r.check(saved.pdfPage == 2 && saved.pageHalf == 0, "repository restored the physical page")
                val reader = open(r, file)
                r.until { r.state {
                    reader.sequence.part(reader.canvas.currentPage()).source == 2 &&
                        reader.poster(reader.canvas.currentPage()) != null
                } }
                val marks = runBlocking { library.bookmarkWindow(saved.id(), "", 0, 32) }
                r.check(marks.size == 1 && marks.single().id == expected.getString("bookmarkId"),
                    "bookmark identity preserved")
                val mark = marks.single()
                r.check(mark.title == expected.getString("title") && mark.document.restore().pdfPage == 2,
                    "bookmark title and location preserved")
                r.ui { reader.go(0); r.check(reader.openBookmark(mark.restore()), "restored bookmark opens") }
                r.until { r.state { reader.sequence.part(reader.canvas.currentPage()).source == 2 } }
            }
            runBlocking { library.setReaderDataLocation(ReaderDataLocation.INTERNAL) }
        }
    }

    private fun checkHistory(r: AcceptanceRunner, data: JSONObject, modes: List<ReaderDataLocation>) {
        r.step("History retains both sample visits in reading order with their bookmarks") {
            val expected = modes.asReversed().map { data.getJSONObject(it.id).getString("id") }
            val rows = runBlocking {
                val library = r.a.libraryState.library
                library.awaitWrites()
                library.window(true, "reader4.cbr", 0, 32).filter { it.id in expected }
            }
            r.check(rows.map { it.id } == expected, "most recent sample first, both visits present")
            r.check(rows.all { it.bookmarks == 1 }, "one bookmark per history entry")
            r.check(rows.all { it.snapshot.restore().pdfPage == 2 }, "history retains the physical page")
        }
    }
}
