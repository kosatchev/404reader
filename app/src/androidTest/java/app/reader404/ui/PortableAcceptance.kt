package app.reader404.ui

import app.reader404.AcceptanceRunner
import app.reader404.R
import app.reader404.library.DocumentSnapshot
import app.reader404.library.LibraryBookmark
import app.reader404.library.ReadingBookmark
import app.reader404.library.ReaderDataLocation
import app.reader404.reader.SpreadSettings
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/** Real SQLite, scoped QA files and renderers; the main application's data is never used. */
internal object PortableAcceptance {
    @JvmStatic fun run(r: AcceptanceRunner) {
        val folder=File(r.a.filesDir,"portable-${System.nanoTime()}").apply {mkdirs()}
        val original=File(folder,"source").apply {mkdirs()}
        val copied=File(folder,"copied").apply {mkdirs()}
        val pdf=File(original,"notes.pdf")
        val document=PdfDocument()
        try {
            repeat(3) {page ->
                val sheet=document.startPage(PdfDocument.PageInfo.Builder(400,600,page+1).create())
                sheet.canvas.drawText("A portable reading note: page ${page+1}",24f,60f,Paint().apply {textSize=18f})
                document.finishPage(sheet)
            }
            pdf.outputStream().use {document.writeTo(it)}
        } finally {document.close()}
        fun open(file: File) {
            var previous: ReaderSession?=null
            r.ui {previous=r.a.readerSession;r.a.openUri(Uri.fromFile(file),"application/pdf")}
            r.until {r.state {r.a.ready && r.a.readerSession!==previous && (r.a.readerSession as? PdfReaderSession)?.let {
                it.canvas.getWidth()>0 && it.canvas.getHeight()>0
            }==true}}
        }
        val library=r.a.libraryState.library
        val originalLocation=ReaderDataLocation.selected(r.a.prefs)
        runBlocking {library.setReaderDataLocation(ReaderDataLocation.FOLDERS)}
        r.ui {SpreadSettings.saveDefaults(r.a.prefs,SpreadSettings.DOCUMENTS,
            SpreadSettings.Configuration(SpreadSettings.Method.OFF,SpreadSettings.Order.LEFT))}
        r.step("Folder file uses relative references and preserves a page bookmark") {
            open(pdf)
            r.ui {
                (r.a.readerSession as PdfReaderSession).go(1,false)
            }
            r.until {r.state {(r.a.readerSession as PdfReaderSession).canvas.currentPage()==1}}
            r.ui {r.a.savePosition()}
            var saved: DocumentSnapshot?=null
            r.ui {saved=DocumentSnapshot.capture(r.a.current!!)}
            val snapshot=saved!!
            runBlocking {
                library.addBookmark(LibraryBookmark.capture(ReadingBookmark("",snapshot.restore(),"Useful page","Page 2","page",false,0,1,0)))
                library.flushPortable()
            }
            val metadata=File(original,".404reader")
            r.check(metadata.isFile,"folder data written")
            val json=metadata.readText()
            r.check(!json.contains("file://") && !json.contains("content://"),"portable references")
            r.check(JSONObject(json).getJSONObject("documents").getJSONObject(pdf.name).getJSONArray("bookmarks").length()==1,"bookmark exported")
            r.check(JSONObject(json).getJSONObject("documents").getJSONObject(pdf.name).getJSONObject("progress").getInt("page")==2,"second page exported")
        }
        r.step("Copying the folder restores PDF position and independent bookmark identity") {
            pdf.copyTo(File(copied,pdf.name));File(original,".404reader").copyTo(File(copied,".404reader"))
            open(File(copied,pdf.name))
            r.until {r.state {r.a.current!!.pdfPage==1}}
            var id=""
            r.ui {id=r.a.current!!.id()}
            r.check(runBlocking {library.bookmarkCount(id,"") }==1,"copied bookmark restored")
        }
        r.step("Shared spread controls stay enabled and edit the shared defaults") {
            r.ui {SpreadUi.document(r.a,false,r.a.current!!.id())}
            r.until {r.clickAccessibleDescriptionOrScroll(r.a.s(R.string.spread_half))}
            r.until {r.clickAccessibleDescriptionOrScroll(r.a.s(R.string.spread_right_first))}
            r.until {r.clickAccessibleDescription(r.a.s(R.string.spread_apply))}
            r.check(r.state {SpreadSettings.defaults(r.a.prefs,SpreadSettings.DOCUMENTS).let {
                it.method==SpreadSettings.Method.HALF && it.order==SpreadSettings.Order.RIGHT}},"edited shared defaults")
            r.until {r.state {r.a.ready}}
        }
        r.step("Folder data controls and zoom are reachable from root settings") {
            r.ui {r.a.openAux("settings")}
            r.until {r.clickAccessibleDescriptionOrScroll(r.a.s(R.string.zoom_text_settings))}
            val first="${app.reader404.reader.ZoomSettings.textOptions.first()}%"
            r.until {r.accessibleBounds(first)!=null}
            r.until {r.clickAccessibleDescription(r.a.getString(android.R.string.ok))}
            r.until {r.accessibleBounds(first)==null}
            r.until {r.clickAccessibleDescriptionOrScroll(r.a.s(R.string.portable_folder))}
            r.until {r.accessibleBounds(r.a.s(R.string.portable_apply_profile))!=null}
            r.until {r.clickAccessibleDescription(r.a.getString(android.R.string.ok))}
            r.until {r.accessibleBounds(r.a.s(R.string.portable_apply_profile))==null}
            r.ui {r.a.leaveAux()}
        }
        r.step("SAF provider commits folder metadata and keeps it out of the document list") {
            val storage=r.a.storage
            val tree=android.provider.DocumentsContract.buildTreeDocumentUri(r.fixtureAuthority,"root/portable").toString()
            val path="test-${System.nanoTime()}"
            val operations=app.reader404.storage.FileOperations(storage)
            val parent=operations.create(storage.root(tree),android.provider.DocumentsContract.Document.MIME_TYPE_DIR,path)
            val document=operations.create(parent,"text/plain","notes.txt")
            operations.output(document).use {it.write("A portable SAF reading note".toByteArray())}
            val ref=app.reader404.storage.DocRef(document.toString()).apply {this.tree=tree;this.path="$path/notes.txt";name="notes.txt";mime="text/plain"}
            runBlocking {library.visit(DocumentSnapshot.capture(ref));library.flushPortable()}
            r.check(library.portable.status.value.phase!="error",library.portable.status.value.detail)
            val uri=storage.resolve(tree,"$path/.404reader")
            val data=storage.open(uri).bufferedReader().use {JSONObject(it.readText())}
            r.check(data.getJSONObject("documents").has("notes.txt"),"SAF document exported")
            app.reader404.storage.DirectoryIndex.build(r.a,storage,tree,path,android.os.CancellationSignal()) {}.use {index ->
                r.check(index.named(".404reader")==null,"metadata hidden in index")
            }
            r.check(runCatching {operations.create(storage.root(r.tree),"text/plain","must-stay-read-only.txt")}.isFailure,
                "original fixtures remain read-only")
        }
        r.step("Storage choice saves internally without folder files and returns data to folders") {
            val own=File(folder,"internal-data").apply {mkdirs()}
            val file=File(own,"private.txt").apply {writeText("Keep reading data on this device.")}
            val ref=app.reader404.storage.DocRef(Uri.fromFile(file).toString()).apply {
                name=file.name;mime="text/plain";bookProgress=.6f;bookAnchor="paragraph"
            }
            try {
                r.ui {r.a.openAux("settings")}
                r.until {r.clickAccessibleDescriptionOrScroll(r.a.s(R.string.reader_data_location))}
                r.until {r.clickAccessibleDescription(r.a.s(R.string.reader_data_internal))}
                r.until {ReaderDataLocation.selected(r.a.prefs)==ReaderDataLocation.INTERNAL}
                r.until {r.accessibleBounds(r.a.s(R.string.reader_data_folders))==null}
                runBlocking {
                    library.visit(DocumentSnapshot.capture(ref))
                    library.addBookmark(LibraryBookmark.capture(ReadingBookmark("",ref,"Private note","Paragraph","text",false,0,0,0)))
                    library.flushPortable()
                }
                r.check(!File(own,".404reader").exists(),"no file created in document folder")
                r.check(runBlocking {library.bookmarkCount(ref.id(),"") }==1,"bookmark saved internally")
                r.until {r.clickAccessibleDescriptionOrScroll(r.a.s(R.string.reader_data_location))}
                r.until {r.clickAccessibleDescription(r.a.s(R.string.reader_data_folders))}
                runBlocking {library.barrier()}
                r.until {File(own,".404reader").isFile}
                val saved=JSONObject(File(own,".404reader").readText()).getJSONObject("documents").getJSONObject(file.name)
                r.check(saved.getJSONObject("progress").getString("anchor")=="paragraph","progress exported")
                r.check(saved.getJSONArray("bookmarks").length()==1,"bookmark exported")
                r.ui {r.a.leaveAux()}
            } finally {runBlocking {library.setReaderDataLocation(originalLocation)}}
        }
    }
}
