package app.reader404.library

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.CancellationSignal
import android.util.JsonReader
import android.util.JsonWriter
import app.reader404.formats.ComicArchive
import app.reader404.formats.OcrPage
import app.reader404.formats.OcrProfile
import app.reader404.formats.OcrCache
import app.reader404.formats.OcrPdfEngine
import app.reader404.media.VideoKinds
import app.reader404.reader.SpreadSettings
import app.reader404.storage.*
import java.io.*
import java.util.UUID
import java.security.MessageDigest
import java.security.DigestInputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal data class PortableStatus(val folder: String = "", val phase: String = "idle", val detail: String = "")
internal data class PortableFolderInfo(val label: String,val status: PortableStatus,val profile: String?)

/** Folder files are the portable record; SQLite is its streaming index and pending-write journal. */
internal class PortableLibrary(
    context: Context,
    private val library: LibraryStore,
    private val scope: CoroutineScope,
    private val revised: () -> Unit,
) : AutoCloseable {
    private val context=context.applicationContext
    private val storage=StorageAccess(this.context)
    private val operations=FileOperations(storage)
    private val index=PortableIndex(this.context)
    val ocrRevision: Long get() = index.ocrRevision
    private val edits=PortableEdits(index)
    private val prefs=this.context.getSharedPreferences("preferences",Context.MODE_PRIVATE)
    private val lock=Any()
    private var importing=false
    @Volatile private var closed=false
    private var flushJob: Job?=null
    private var active: DocumentSnapshot?=null
    private var selected: Folder?=null
    private var directory: DirectoryIndex?=null
    private val state=MutableStateFlow(PortableStatus())
    val status=state.asStateFlow()
    private val preferences=SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if(key!=null && !importing && !closed) scope.launch {
            synchronized(lock) {
                active?.restore()?.let { ref ->
                    val folder=location(ref) ?: return@let
                    try {
                    if(key in PortableSettings.keys) index.put(folder.key,"P","","",PortableSettings.profile(prefs))
                    if(key in PortableSettings.keys || key.startsWith("spread") || binding(folder,ref.name,key)!=null)
                        changed(library.get(ref.id()) ?: ref)
                    } catch(failure:Exception) {state.value=PortableStatus(folder.key,"error",failure.message.orEmpty())}
                }
            }
        }
    }
    init { prefs.registerOnSharedPreferenceChangeListener(preferences) }
    private data class Folder(val tree: String,val path: String) {
        val key get() = "$tree\n$path"
        fun child(name: String) = if(path.isEmpty()) name else "$path/$name"
    }
    private fun internal()=ReaderDataLocation.selected(prefs)==ReaderDataLocation.INTERNAL
    private fun single(folder: Folder)=folder.tree.startsWith("reader-document:")
    // A standalone URI can identify an existing tree document. Keep the export mapping
    // for the tree, including while its pending write still needs to enumerate bookmarks.
    private fun mapDocument(ref: DocRef, folder: Folder, name: String = ref.name) {
        if (!single(folder)) index.map(ref.id(), folder.key, name)
    }
    private fun label(folder: Folder): String = active?.restore()?.takeIf {location(it)==folder}?.let {
        if(single(folder)) it.label() else null
    } ?: folder.path.substringAfterLast('/').ifEmpty {
        library.folderName(folder.tree) ?: Uri.parse(folder.tree).lastPathSegment?.substringAfterLast('/') ?: folder.tree
    }
    private fun gallery(ref: DocRef)=VideoKinds.gallery(ref.name,ref.mime) && !ComicArchive.supported(ref.name,ref.mime)
    private fun location(ref: DocRef): Folder? {
        if(ref.tree.isNotEmpty() && ref.tree!=DeviceStorage.ROOT)
            return Folder(ref.tree,SafePaths.parent(ref.path))
        val file=storage.localFile(Uri.parse(ref.uri))
        return file?.parentFile?.let { Folder(Uri.fromFile(it).toString(),"") }
            ?: ref.id().takeIf {it.isNotEmpty()}?.let {Folder("reader-document:"+Uri.encode(it),"")}
    }
    private fun identity(ref: DocRef)=if(gallery(ref) && ref.tree.isNotEmpty()) "folder\n${ref.tree}\n${SafePaths.parent(ref.path)}" else ref.id()
    private fun family(ref: DocRef)=if(gallery(ref) || ComicArchive.supported(ref.name,ref.mime)) SpreadSettings.IMAGES else SpreadSettings.DOCUMENTS
    private fun root(folder: Folder)=storage.resolve(folder.tree,folder.path)
    private fun reference(folder: Folder,name: String): DocRef? {
        PortableJson.name(name)
        val resolved=try {
            val cached=DirectoryIndex.cached(folder.tree,folder.path)
            if(cached!=null) cached.use { it.named(name)?.let { row -> Uri.parse(row.uri) } }
                ?: storage.resolve(folder.tree,folder.child(name))
            else storage.resolve(folder.tree,folder.child(name))
        } catch(_:FileNotFoundException) {return null}
        storage.localFile(resolved)?.let {if(!it.isFile) return null}
        // resolve() checks canonical containment. Keep the caller's spelling for identity:
        // Android's /data/user/0 and /data/data can refer to the same directory.
        val base=Uri.parse(folder.tree)
        val uri=if(base.scheme=="file") Uri.fromFile(File(base.path,folder.child(name))) else resolved
        return DocRef(uri.toString()).apply { tree=folder.tree;path=folder.child(name);this.name=name;mime=app.reader404.reader.DocumentKind.mime(name) }
    }
    private fun folders(action: (Folder)->Unit) {
        index.readableDatabase.rawQuery("SELECT tree,path FROM folders ORDER BY id",null).use { c ->
            while(c.moveToNext()) action(Folder(c.getString(0),c.getString(1)))
        }
    }
    private fun loaded(folder: Folder)=index.readableDatabase.rawQuery("SELECT loaded FROM folders WHERE id=?",arrayOf(folder.key))
        .use {if(it.moveToFirst()) it.getInt(0) else 0}
    private fun mark(folder: Folder, dirty: Boolean) {
        val external=dirty && !internal() && !single(folder)
        index.writableDatabase.update("folders",ContentValues().apply {put("dirty",if(external) 1 else 0)},"id=?",arrayOf(folder.key))
        if(external) schedule()
    }
    private fun schedule() {
        if(closed) return
        flushJob?.cancel()
        flushJob=scope.launch { delay(900);synchronized(lock) {flushLocked()} }
    }
    fun prepare(ref: DocRef) = synchronized(lock) {
        if(ref.name.isEmpty()) ref.name=storage.name(Uri.parse(ref.uri))
        active=DocumentSnapshot.capture(ref)
        val folder=location(ref)
        selected=folder
        if(folder==null) {state.value=PortableStatus(ref.label(),"unavailable");return@synchronized}
        ensure(folder)
        if(loaded(folder)==1) {materialize(folder,ref);restoreSettings(folder,ref)}
    }
    fun ensureDocument(ref: DocRef)=synchronized(lock) { location(ref)?.let(::ensure) }
    fun prepareFolder(tree: String,path: String)=synchronized(lock) {
        if(tree.isNotEmpty() && tree!=DeviceStorage.ROOT) {
            selected=Folder(tree,SafePaths.normalize(path));ensure(selected!!)
        }
    }
    fun favorite(tree: String,title: String)=synchronized(lock) {
        if(tree==DeviceStorage.ROOT || tree.isEmpty()) return@synchronized
        val folder=Folder(tree,"");ensure(folder)
        if(loaded(folder)!=1) return@synchronized
        val data=index.get(folder.key,"F") ?: JSONObject().put("id",UUID.randomUUID().toString())
        data.put("title",title).put("favorite",true)
        index.put(folder.key,"F","","",data)
        if(index.get(folder.key,"P")==null) index.put(folder.key,"P","","",PortableSettings.profile(prefs))
        mark(folder,true)
    }
    fun unfavorite(tree: String)=synchronized(lock) {
        if(tree==DeviceStorage.ROOT || tree.isEmpty()) return@synchronized
        val folder=Folder(tree,"");ensure(folder)
        if(loaded(folder)!=1) return@synchronized
        val data=index.get(folder.key,"F") ?: JSONObject().put("id",UUID.randomUUID().toString())
        data.put("favorite",false);index.put(folder.key,"F","","",data);mark(folder,true)
    }
    private fun ensure(folder: Folder) {
        if(loaded(folder)!=0) return
        index.writableDatabase.insertWithOnConflict("folders",null,ContentValues().apply {
            put("id",folder.key);put("tree",folder.tree);put("path",folder.path)
        },android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE)
        if(internal() || single(folder)) {
            seed(folder)
            if(index.get(folder.key,"F")==null) index.put(folder.key,"F","","",JSONObject()
                .put("id",UUID.randomUUID().toString()).put("title",label(folder)))
            index.writableDatabase.update("folders",ContentValues().apply {put("loaded",1);put("dirty",0)},"id=?",arrayOf(folder.key))
            state.value=PortableStatus(folder.key,if(internal()) "internal" else "unavailable")
            return
        }
        try {
            val parent=root(folder)
            val file=operations.find(parent,PortableJson.NAME,CancellationSignal())
            seed(folder)
            if(index.get(folder.key,"F")==null) {
                val title=if(folder.path.isEmpty()) library.folderName(folder.tree) else null
                index.put(folder.key,"F","","",JSONObject().put("id",UUID.randomUUID().toString())
                    .put("title",title ?: storage.name(parent)).put("favorite",title!=null))
            }
            if(file!=null) {
                if(parent.scheme=="content") {
                    directory?.close()
                    directory=DirectoryIndex.build(context,storage,folder.tree,folder.path,CancellationSignal()) { }
                }
                read(folder,file)
            } else index.put(folder.key,"Z","","",JSONObject().put("hash",""))
            index.writableDatabase.update("folders",ContentValues().apply {put("loaded",1)},"id=?",arrayOf(folder.key))
            state.value=PortableStatus(folder.key,"ready")
        } catch(failure:Exception) {
            index.writableDatabase.update("folders",ContentValues().apply {put("loaded",2)},"id=?",arrayOf(folder.key))
            state.value=PortableStatus(folder.key,"error",failure.message.orEmpty())
        }
    }
    /** Adopt only saved state, never enumerate every document/image in the directory. */
    private fun seed(folder: Folder) {
        library.readableDatabase.rawQuery("SELECT data FROM docs WHERE tree=? OR tree=''",arrayOf(folder.tree)).use { cursor ->
            while(cursor.moveToNext()) {
                val ref=DocRef.fromJson(JSONObject(cursor.getString(0)))
                if(location(ref)!=folder || ref.name.isEmpty()) continue
                // While a folder file is unreadable, local saves still reach LibraryStore.
                // Reconcile those writes before merging a repaired file or exporting a new one.
                if(ref.readingPositionKnown && (!gallery(ref) || library.places.count(ref)>0 || ref.videoPosition>0)) {
                    val data=index.get(folder.key,"D",ref.name) ?: JSONObject()
                        .put("id",UUID.randomUUID().toString())
                        .put("settings",captureSettings(folder,ref,JSONObject()))
                    val position=data.optJSONObject("progress")
                    if(position==null || ref.progressUpdatedAt>position.optLong("updatedAt") ||
                        !edits.acceptsProgress(folder.key,ref.name,position.optLong("updatedAt"))) {
                        data.put("progress",PortablePosition.write(ref))
                            .put("metadata",JSONObject().put("title",ref.title).put("author",ref.author).put("mime",ref.mime))
                        index.put(folder.key,"D",ref.name,"",data)
                        mapDocument(ref,folder)
                    }
                }
                library.readableDatabase.rawQuery("SELECT path,data FROM chapter_progress WHERE uri=?",arrayOf(ref.id())).use { chapters ->
                    while(chapters.moveToNext()) {
                        val path=chapters.getString(0)
                        val prior=index.get(folder.key,"C",ref.name,path)
                        val chapter=DocRef.fromJson(JSONObject(chapters.getString(1)))
                        if(prior==null || chapter.progressUpdatedAt>prior.optLong("updatedAt"))
                            index.put(folder.key,"C",ref.name,path,PortablePosition.write(chapter))
                    }
                }
                val time=library.historyTime(ref.id())
                if(time>(index.get(folder.key,"H",ref.name)?.optLong("openedAt") ?: 0L))
                    index.put(folder.key,"H",ref.name,"",JSONObject().put("file",ref.name).put("openedAt",time))
            }
        }
    }
    private fun newer(incoming: JSONObject,local: DocRef?): Boolean = local==null || !local.readingPositionKnown ||
        local.progressUpdatedAt>0 && incoming.optLong("updatedAt")>local.progressUpdatedAt
    private fun mergePosition(folder: Folder,name: String,data: JSONObject,ref: DocRef,local: DocRef?): DocRef? {
        if(!edits.acceptsProgress(folder.key,name,data.optLong("updatedAt")))
            return if(local!=null) null else ref.copy().apply {
                clearProgress();progressUpdatedAt=edits.progressReset(folder.key,name)
            }
        return if(newer(data,local)) PortablePosition.read(data,ref) else null
    }
    private fun retainedPosition(folder: Folder,name: String): JSONObject {
        val local=documentRef(folder,name) ?: Uri.parse(folder.tree).takeIf {it.scheme=="file"}?.let {
            library.get(Uri.fromFile(File(it.path,folder.child(name))).toString())
        }
        return PortablePosition.write(local ?: DocRef("").apply {
            this.name=name;progressUpdatedAt=edits.progressReset(folder.key,name)
        })
    }
    private fun importPosition(ref: DocRef) {
        val chapter=ref.chmPath.takeIf {it.isNotEmpty()}?.let {library.chapter(ref,it)}
        library.save(ref)
        if(chapter!=null && (chapter.progressUpdatedAt==0L || chapter.progressUpdatedAt>ref.progressUpdatedAt))
            library.saveChapter(chapter)
    }

    private fun bookmarkId(data: JSONObject)=data.getString("id").also {
        if(it.isEmpty() || it.length>512) throw IOException("portable_bookmark")
    }
    private fun mergeBookmark(folder: Folder,name: String,ref: DocRef,data: JSONObject,deleteMissing: Boolean=true) {
        val publicId=bookmarkId(data)
        if(edits.bookmarkDeleted(folder.key,name,publicId)) return
        val own=library.bookmarkDocument(publicId)?.id()==ref.id()
        val local=index.get(folder.key,"I",name,publicId)?.optString("localId")?.takeIf {
            it.isNotEmpty() && library.bookmarkDocument(it).let { owner -> owner == null || owner.id() == ref.id() }
        }
            ?: if(own) publicId else UUID.nameUUIDFromBytes("${folder.key}\n$name\n$publicId".toByteArray(Charsets.UTF_8)).toString()
        val prior=index.get(folder.key,"B",name,local)
        val present=library.bookmarkDocument(local)!=null
        val time=data.optLong("updatedAt",data.optLong("createdAt"))
        val oldTime=prior?.optLong("updatedAt") ?: library.readableDatabase.rawQuery(
            "SELECT created FROM reading_bookmarks WHERE id=?",arrayOf(local)).use {if(it.moveToFirst()) it.getLong(0) else 0}
        if(!present || time>oldTime) BookmarkStore.write(library.writableDatabase,PortablePosition.bookmark(data,ref).copy(id=local))
        val stableId = prior?.optString("portableId")?.takeIf { it.isNotEmpty() } ?: publicId
        index.put(folder.key,"B",name,local,JSONObject().put("portableId",stableId).put("updatedAt",maxOf(time,oldTime)))
        index.put(folder.key,"I",name,publicId,JSONObject().put("localId",local))
        if(deleteMissing) index.writableDatabase.delete("records","folder=? AND kind='M' AND doc=? AND entry=?",arrayOf(folder.key,name,publicId))
    }
    private fun materialize(folder: Folder,ref: DocRef) {
        val data=index.get(folder.key,"D",ref.name) ?: return
        val local=library.get(ref.id())
        val mapped=index.readableDatabase.rawQuery("SELECT 1 FROM documents WHERE uri=? AND folder=? AND name=?",arrayOf(ref.id(),folder.key,ref.name))
            .use {it.moveToFirst()}
        val missing=index.readableDatabase.rawQuery("SELECT 1 FROM records WHERE folder=? AND kind='M' AND doc=? LIMIT 1",arrayOf(folder.key,ref.name))
            .use {it.moveToFirst()}
        if(local!=null && local.readingPositionKnown && (mapped || single(folder)) && !missing) return
        val position=data.optJSONObject("progress")
        if(position!=null) mergePosition(folder,ref.name,position,ref,local)?.let {restored ->importPosition(restored.apply {
            data.optJSONObject("metadata")?.let {title=it.optString("title");author=it.optString("author")}
        })}
        mapDocument(ref,folder)
        index.each(folder.key,"C",ref.name) {_,chapter,progress ->
            if(edits.acceptsProgress(folder.key,ref.name,progress.optLong("updatedAt")) && newer(progress,library.chapter(ref,chapter)))
                library.saveChapter(PortablePosition.read(progress,ref).apply {chmPath=chapter})
        }
        index.each(folder.key,"M",ref.name) {_,_,bookmark ->mergeBookmark(folder,ref.name,ref,bookmark,false)}
        index.delete(folder.key,"M",ref.name)
    }
    private fun objectValue(reader: JsonReader,limited: PortableJson.Limited): JSONObject {
        limited.record()
        return PortableJson.value(reader) as? JSONObject ?: throw IOException("portable_object")
    }
    private fun read(folder: Folder,file: Uri) {
        val cache=index.writableDatabase;val db=library.writableDatabase
        val keepLocal=cache.rawQuery("SELECT dirty FROM folders WHERE id=?",arrayOf(folder.key)).use {it.moveToFirst() && it.getInt(0)==1}
        cache.beginTransaction();db.beginTransaction();importing=true
        try {
            val digest=MessageDigest.getInstance("SHA-256")
            val utf8=Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            InputStreamReader(DigestInputStream(PortableJson.Input(storage.open(file)),digest),utf8).buffered().use { input ->
                val limited=PortableJson.Limited(input)
                JsonReader(limited).use { reader ->
                    var format=false;var version=false
                    reader.beginObject()
                    while(reader.hasNext()) {
                        val key=reader.nextName()
                        when(key) {
                            "format" -> {if(reader.nextString()!="404reader") throw IOException("portable_format");format=true}
                            "version" -> {if(reader.nextInt()!=PortableJson.VERSION) throw IOException("portable_version");version=true}
                            "folder","profile","gallery" -> {
                                val data=objectValue(reader,limited)
                                var merged=data
                                val kind=when(key){"folder"->"F";"profile"->"P";else->"G"}
                                val previous=index.get(folder.key,kind)
                                if(keepLocal && key!="gallery" && previous!=null) merged=previous
                                if(key=="gallery") {
                                    val name=data.optString("file",data.optJSONObject("position")?.optString("file").orEmpty())
                                    if(name.isNotEmpty()) {
                                        val ref=reference(folder,name)
                                        data.optJSONObject("position")?.let {position ->
                                            if(ref==null) {
                                                if(!edits.acceptsProgress(folder.key,name,position.optLong("updatedAt")))
                                                    data.put("position",retainedPosition(folder,name).put("file",name))
                                                return@let
                                            }
                                            val local=library.get(ref.id())
                                            val restored=mergePosition(folder,name,position,ref,local)
                                            if(restored!=null) {importPosition(restored);data.put("position",PortablePosition.write(restored).put("file",name))}
                                            else if(local!=null) data.put("position",PortablePosition.write(local).put("file",name))
                                        }
                                    }
                                    val prior=index.get(folder.key,"G")
                                    if(prior!=null && prior.optJSONObject("position").let {it!=null &&
                                        edits.acceptsProgress(folder.key,prior.optString("file",it.optString("file")),it.optLong("updatedAt")) &&
                                        it.optLong("updatedAt")>=(data.optJSONObject("position")?.optLong("updatedAt") ?: 0)}) merged=prior
                                    if(keepLocal) prior?.optJSONObject("settings")?.let {merged.put("settings",it)}
                                }
                                index.put(folder.key,when(key){"folder"->"F";"profile"->"P";else->"G"},"","",merged)
                            }
                            "documents" -> {
                                reader.beginObject()
                                while(reader.hasNext()) {
                                    val name=PortableJson.name(reader.nextName())
                                    val ref=reference(folder,name)
                                    val local=ref?.let {library.get(it.id())}
                                    val previous=index.get(folder.key,"D",name)
                                    val header=JSONObject()
                                    reader.beginObject()
                                    while(reader.hasNext()) when(val field=reader.nextName()) {
                                        "bookmarks" -> {
                                            reader.beginArray()
                                            while(reader.hasNext()) {
                                                val data=objectValue(reader,limited)
                                                val publicId=bookmarkId(data)
                                                if(edits.bookmarkDeleted(folder.key,name,publicId)) continue
                                                if(ref!=null) {
                                                    mergeBookmark(folder,name,ref,data)
                                                } else index.put(folder.key,"M",name,publicId,data)
                                            }
                                            reader.endArray()
                                        }
                                        "chapterProgress" -> {
                                            reader.beginObject()
                                            while(reader.hasNext()) {
                                                val chapter=reader.nextName();val data=objectValue(reader,limited)
                                                val prior=ref?.let {library.chapter(it,chapter)}
                                                if(edits.acceptsProgress(folder.key,name,data.optLong("updatedAt")) && newer(data,prior)) {
                                                    index.put(folder.key,"C",name,chapter,data)
                                                    if(ref!=null) library.saveChapter(PortablePosition.read(data,ref).apply {chmPath=chapter})
                                                }
                                            }
                                            reader.endObject()
                                        }
                                        else -> {limited.record();header.put(field,PortableJson.value(reader))}
                                    }
                                    reader.endObject()
                                    if(ref!=null) {
                                        val position=header.optJSONObject("progress")
                                        val restored=if(position==null) ref.takeIf {local==null}?.apply {
                                            readingPositionKnown=false
                                        } else mergePosition(folder,name,position,ref,local)
                                        if(restored!=null) {
                                            header.optJSONObject("metadata")?.let {restored.title=it.optString("title");restored.author=it.optString("author")}
                                            importPosition(restored)
                                        }
                                        (restored ?: local)?.takeIf {it.readingPositionKnown}?.let {
                                            header.put("progress",PortablePosition.write(it))
                                        }
                                        mapDocument(ref,folder,name)
                                    } else header.optJSONObject("progress")?.let {position ->
                                        if(!edits.acceptsProgress(folder.key,name,position.optLong("updatedAt")))
                                            header.put("progress",retainedPosition(folder,name))
                                    }
                                    if(keepLocal) for(field in listOf("settings","metadata"))
                                        previous?.optJSONObject(field)?.let {header.put(field,it)}
                                    index.put(folder.key,"D",name,"",header)
                                }
                                reader.endObject()
                            }
                            "history" -> {
                                reader.beginArray()
                                while(reader.hasNext()) {
                                    val data=objectValue(reader,limited);val name=PortableJson.name(data.getString("file"))
                                    if(!edits.acceptsHistory(folder.key,name,data.optLong("openedAt"))) continue
                                    val time=maxOf(data.optLong("openedAt"),index.get(folder.key,"H",name)?.optLong("openedAt") ?: 0)
                                    data.put("openedAt",time);index.put(folder.key,"H",name,"",data)
                                    reference(folder,name)?.let { ref ->
                                        // History windows join documents. Metadata is not a saved position:
                                        // a later progress record must still be free to restore this file.
                                        if(library.get(ref.id())==null) library.save(ref.apply {readingPositionKnown=false})
                                        db.insertWithOnConflict("history",null,ContentValues().apply {
                                            put("uri",ref.id());put("time",maxOf(time,library.historyTime(ref.id())))
                                        },android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
                                    }
                                };reader.endArray()
                            }
                            "ocr" -> readOcr(folder,reader,limited,keepLocal)
                            else -> {limited.record();index.put(folder.key,"X","",key,JSONObject().put("value",PortableJson.value(reader)))}
                        }
                    }
                    reader.endObject()
                    if(!format || !version || reader.peek()!=android.util.JsonToken.END_DOCUMENT) throw IOException("portable_format")
                }
            }
            val meta=index.get(folder.key,"F")
            if(meta?.optBoolean("favorite")==true) {
                val uri=if(folder.path.isEmpty()) folder.tree else root(folder).toString()
                val wanted=DocRef(root(folder).toString()).id()
                val known=library.readableDatabase.rawQuery("SELECT uri FROM folders",null).use {cursor ->
                    var found=false
                    while(cursor.moveToNext() && !found) found=try {
                        DocRef(storage.root(cursor.getString(0)).toString()).id()==wanted
                    } catch(_:IllegalArgumentException) {false}
                    found
                }
                if(!known) library.folder(uri,meta.optString("title",storage.name(root(folder))))
            }
            index.put(folder.key,"Z","","",JSONObject().put("hash",digest.digest().joinToString("") {"%02x".format(it)}))
            cache.setTransactionSuccessful();db.setTransactionSuccessful()
        } finally { importing=false;db.endTransaction();cache.endTransaction() }
        library.places.revision++
        revised()
    }
    private fun readOcr(folder: Folder,reader: JsonReader,limited: PortableJson.Limited,keepLocal: Boolean) {
        reader.beginObject()
        while(reader.hasNext()) {
            val name=PortableJson.name(reader.nextName());var fingerprint=""
            reader.beginObject()
            while(reader.hasNext()) when(reader.nextName()) {
                "fingerprint" -> fingerprint=reader.nextString()
                "pages" -> {
                    reader.beginObject()
                    while(reader.hasNext()) {
                        val page=reader.nextName().toIntOrNull()?.takeIf {it>0} ?: throw IOException("portable_page")
                        reader.beginObject()
                        while(reader.hasNext()) {
                            val profile=reader.nextName()
                            if(profile !in setOf("fast","best")) throw IOException("portable_ocr_profile")
                            val data=objectValue(reader,limited)
                            OcrPage.parse(data.getJSONObject("result").toString())
                            index.put(folder.key,"T",name,"$page:$profile",data)
                        };reader.endObject()
                    };reader.endObject()
                }
                else -> reader.skipValue()
            };reader.endObject()
            if(fingerprint.isEmpty() || fingerprint.length>128) throw IOException("portable_ocr_fingerprint")
            if(!keepLocal || index.get(folder.key,"V",name)==null)
                index.put(folder.key,"V",name,"",ocrVersion(fingerprint))
            index.each(folder.key,"T",name) {_,entry,data ->
                if(!keepLocal || index.get(folder.key,"O",name,entry)==null)
                    index.put(folder.key,"O",name,entry,data.put("fingerprint",fingerprint))
            }
            index.delete(folder.key,"T",name)
        };reader.endObject()
    }
    private fun binding(folder: Folder,name: String,key: String): String? {
        var result:String?=null
        index.each(folder.key,"A",name) {_,logical,data -> if(data.optString("key")==key) result=logical}
        return result
    }
    private fun captureSettings(folder: Folder,ref: DocRef,previous: JSONObject): JSONObject {
        val data=JSONObject(previous.toString())
        data.put("spreads",SpreadSettings.portable(prefs,family(ref),identity(ref)) { source ->
            if(gallery(ref)) {if(single(folder)) source else storage.name(Uri.parse(source))} else ((source.toIntOrNull() ?: 0)+1).toString()
        })
        if (gallery(ref)) index.get(folder.key,"U","","spreadRules")?.let { unresolved ->
            val rules = data.getJSONObject("spreads").getJSONObject("pageRules")
            for (name in unresolved.keys()) if (!rules.has(name)) rules.put(name, unresolved.get(name))
        }
        index.each(folder.key,"A",ref.name) {_,logical,record ->
            val key=record.getString("key")
            if(prefs.contains(key)) data.put(logical,prefs.all[key])
        }
        return data
    }
    private fun restoreSettings(folder: Folder,ref: DocRef) {
        val data=if(gallery(ref)) index.get(folder.key,"G")?.optJSONObject("settings")
            else index.get(folder.key,"D",ref.name)?.optJSONObject("settings")
        importing=true
        try {
            data?.optJSONObject("spreads")?.let { spreads ->
                val unresolved = JSONObject()
                SpreadSettings.restore(prefs,identity(ref),spreads) { page ->
                    when {
                        !gallery(ref) -> ((page.toIntOrNull() ?: 1)-1).coerceAtLeast(0).toString()
                        single(folder) -> page
                        else -> {
                            val resolved = try { reference(folder,PortableJson.name(page))?.uri }
                                catch (_: FileNotFoundException) { null }
                            if (resolved == null) unresolved.put(page,spreads.getJSONObject("pageRules").get(page))
                            resolved
                        }
                    }
                }
                if (gallery(ref)) index.put(folder.key,"U","","spreadRules",unresolved)
            }
        } finally {importing=false}
    }
    fun preference(ref: DocRef,logical: String,key: String): String?=synchronized(lock) {
        val folder=location(ref) ?: return@synchronized prefs.getString(key,"")
        ensure(folder)
        index.put(folder.key,"A",ref.name,logical,JSONObject().put("key",key))
        val value=index.get(folder.key,"D",ref.name)?.optJSONObject("settings")
        if(value?.has(logical)==true) {
            importing=true
            try {prefs.edit().putString(key,value.getString(logical)).apply()} finally {importing=false}
        }
        prefs.getString(key,"")
    }
    fun annotationsChanged(ref: DocRef) = changed(ref, recordProgress=false)

    fun changed(ref: DocRef,visit: Boolean=false,recordProgress: Boolean=ref.readingPositionKnown)=synchronized(lock) {
        if(closed || importing) return@synchronized
        val folder=location(ref) ?: return@synchronized
        ensure(folder)
        if(loaded(folder)!=1) return@synchronized
        try {
        if(recordProgress && active?.restore()?.id()==ref.id()) active=DocumentSnapshot.capture(ref)
        val name=ref.name.ifEmpty {storage.name(Uri.parse(ref.uri))}
        if(!single(folder)) PortableJson.name(name)
        if(recordProgress && gallery(ref)) {
            val prior=index.get(folder.key,"G") ?: JSONObject()
            prior.put("file",name).put("position",PortablePosition.write(ref).put("file",name))
            prior.put("settings",captureSettings(folder,ref,prior.optJSONObject("settings") ?: JSONObject()))
            index.put(folder.key,"G","","",prior)
        }
        if(!gallery(ref) || library.places.count(ref)>0 || ref.videoPosition>0) {
            val data=index.get(folder.key,"D",name) ?: JSONObject().put("id",UUID.randomUUID().toString())
            data.put("metadata",JSONObject().put("title",ref.title).put("author",ref.author).put("mime",ref.mime))
            if(ref.readingPositionKnown) data.put("progress",PortablePosition.write(ref))
            data.put("settings",captureSettings(folder,ref,data.optJSONObject("settings") ?: JSONObject()))
            index.put(folder.key,"D",name,"",data);mapDocument(ref,folder,name)
        }
        if(recordProgress && ref.chmPath.isNotEmpty()) index.put(folder.key,"C",name,ref.chmPath,PortablePosition.write(ref))
        if(visit) index.put(folder.key,"H",name,"",JSONObject().put("file",name).put("openedAt",System.currentTimeMillis()))
        val meta=index.get(folder.key,"F") ?: JSONObject().put("id",UUID.randomUUID().toString())
        if(recordProgress) meta.put("lastOpened",name)
        index.put(folder.key,"F","","",meta)
        if(index.get(folder.key,"P")==null) index.put(folder.key,"P","","",PortableSettings.profile(prefs))
        mark(folder,true)
        state.value=PortableStatus(folder.key,if(internal()) "internal" else if(single(folder)) "unavailable" else "pending")
        } catch(failure:Exception) {
            state.value=PortableStatus(folder.key,"error",failure.message.orEmpty())
        }
    }
    fun ocrRead(ref: DocRef,fingerprint: String,profile: OcrProfile,revision: String,page: Int): OcrPage?=synchronized(lock) {
        val folder=location(ref) ?: return@synchronized null
        val data=index.get(folder.key,"O",ref.name,"${page+1}:${profile.id}") ?: return@synchronized null
        if(data.optString("fingerprint")!=fingerprint || data.optString("revision")!=revision) return@synchronized null
        OcrPage.parse(data.getJSONObject("result").toString())
    }
    private fun ocrVersion(fingerprint: String)=JSONObject().put("fingerprint",fingerprint)
        .put("generation",UUID.randomUUID().toString())
    private fun putOcr(folder: Folder,name: String,fingerprint: String,profile: OcrProfile,revision: String,page: Int,result: String,
        binding: String?=null) {
        val version=index.get(folder.key,"V",name)
        if(binding!=null && (version?.optString("generation")!=binding || version?.optString("fingerprint")!=fingerprint)) return
        val data=JSONObject().put("fingerprint",fingerprint).put("revision",revision)
            .put("languages",JSONArray(listOf("rus","eng"))).put("result",JSONObject(result))
        val prior=index.get(folder.key,"O",name,"${page+1}:${profile.id}")
        if(prior?.toString()==data.toString() && version?.optString("fingerprint")==fingerprint) return
        val db=index.writableDatabase
        db.beginTransaction()
        try {
            if(version?.optString("fingerprint")!=fingerprint)
                index.put(folder.key,"V",name,"",ocrVersion(fingerprint))
            index.put(folder.key,"O",name,"${page+1}:${profile.id}",data)
            db.update("folders",ContentValues().apply {put("dirty",if(internal() || single(folder)) 0 else 1)},"id=?",arrayOf(folder.key))
            db.setTransactionSuccessful()
        } finally {db.endTransaction()}
    }
    fun adoptOcr(ref: DocRef,engine: OcrPdfEngine): String=synchronized(lock) {
        val folder=location(ref) ?: return@synchronized ""
        ensure(folder)
        var binding=""
        try {
            val previous=index.get(folder.key,"V",ref.name)
            val version=ocrVersion(engine.fingerprint())
            index.put(folder.key,"V",ref.name,"",version)
            binding=version.getString("generation")
            // Keep the local owner across a failed folder import and its later retry.
            // No external data or saved OCR is written until the folder is ready.
            if(previous?.optString("fingerprint")!=engine.fingerprint() || loaded(folder)!=1) mark(folder,true)
            if(loaded(folder)==1)
                engine.eachSaved {profile,revision,page,result ->putOcr(folder,ref.name,engine.fingerprint(),profile,revision,page,result,binding)}
        }
        catch(error:Exception) {state.value=PortableStatus(folder.key,"error",error.message.orEmpty())}
        binding
    }
    @JvmOverloads
    fun ocrWrite(snapshot: DocumentSnapshot,fingerprint: String,profile: OcrProfile,revision: String,page: Int,result: String,epoch: Long,
        binding: String?=null) {
        if(closed) return
        scope.launch {synchronized(lock) {
            if(epoch!=OcrCache.epoch()) return@synchronized
            val ref=snapshot.restore();val folder=location(ref) ?: return@synchronized
            ensure(folder);if(loaded(folder)!=1) return@synchronized
            try {putOcr(folder,ref.name,fingerprint,profile,revision,page,result,binding)}
            catch(error:Exception) {state.value=PortableStatus(folder.key,"error",error.message.orEmpty())}
        }}
    }
    fun finishOcr() {if(!closed) scope.launch {flush()}}
    fun clearOcr()=synchronized(lock) {folders {folder ->ensure(folder);if(loaded(folder)==1) {index.delete(folder.key,"O");mark(folder,true)}}}
    fun pending()=synchronized(lock) {index.readableDatabase.rawQuery("SELECT 1 FROM folders WHERE dirty=1 OR loaded=2 LIMIT 1",null).use {it.moveToFirst()}}
    private fun documentRef(folder: Folder,name: String): DocRef? = index.readableDatabase.rawQuery(
        "SELECT uri FROM documents WHERE folder=? AND name=?",arrayOf(folder.key,name)).use {
        if(it.moveToFirst()) library.get(it.getString(0)) else null
    }
    private fun write(folder: Folder,file: File) {
        JsonWriter(PortableJson.Output(file.outputStream()).bufferedWriter(Charsets.UTF_8)).use { writer ->
            writer.setIndent("  ");writer.beginObject().name("format").value("404reader").name("version").value(PortableJson.VERSION.toLong())
            for((name,kind) in listOf("folder" to "F","profile" to "P","gallery" to "G")) {
                writer.name(name);PortableJson.write(writer,index.get(folder.key,kind) ?: JSONObject())
            }
            writer.name("documents").beginObject()
            index.each(folder.key,"D") {name,_,header ->
                val ref=documentRef(folder,name)
                writer.name(name).beginObject()
                for(key in header.keys()) {writer.name(key);PortableJson.write(writer,header.get(key))}
                writer.name("chapterProgress").beginObject()
                index.each(folder.key,"C",name) {_,chapter,data ->writer.name(chapter);PortableJson.write(writer,data)}
                writer.endObject().name("bookmarks").beginArray()
                if(ref!=null) {
                    var offset=0
                    while(true) {
                        val marks=library.places.window(ref,"",offset,64)
                        for(mark in marks) {
                            val data=PortablePosition.bookmark(mark)
                            val mapping=index.get(folder.key,"B",name,mark.id) ?: JSONObject()
                                .put("portableId",mark.id).put("updatedAt",mark.created).also {
                                    index.put(folder.key,"B",name,mark.id,it)
                                    index.put(folder.key,"I",name,mark.id,JSONObject().put("localId",mark.id))
                                }
                            data.put("id",mapping.getString("portableId")).put("updatedAt",mapping.optLong("updatedAt",mark.created))
                            PortableJson.write(writer,data)
                        }
                        if(marks.size<64) break
                        offset+=marks.size
                    }
                }
                index.each(folder.key,"M",name) {_,_,data ->PortableJson.write(writer,data)}
                writer.endArray().endObject()
            }
            writer.endObject().name("history").beginArray()
            index.each(folder.key,"H") {_,_,data ->PortableJson.write(writer,data)}
            writer.endArray().name("ocr").beginObject()
            var current="";var page="";var selected="";var fingerprint=""
            index.each(folder.key,"O") {name,entry,data ->
                if(name!=selected) {
                    selected=name
                    fingerprint=index.get(folder.key,"V",name)?.getString("fingerprint") ?: data.getString("fingerprint")
                }
                // Every exported page must belong to the single declared source version.
                // Other versions remain locally identifiable, never relabelled by export.
                if(data.getString("fingerprint")!=fingerprint) return@each
                if(name!=current) {
                    if(current.isNotEmpty()) {writer.endObject().endObject().endObject()}
                    writer.name(name).beginObject().name("fingerprint").value(fingerprint).name("pages").beginObject()
                    current=name;page=""
                }
                val number=entry.substringBefore(':')
                if(number!=page) {
                    if(page.isNotEmpty()) writer.endObject()
                    writer.name(number).beginObject();page=number
                }
                writer.name(entry.substringAfter(':'))
                PortableJson.write(writer,JSONObject(data.toString()).apply {remove("fingerprint")})
            }
            if(current.isNotEmpty()) writer.endObject().endObject().endObject()
            writer.endObject()
            index.each(folder.key,"X") {_,key,data ->writer.name(key);PortableJson.write(writer,data.opt("value"))}
            writer.endObject()
        }
        if(file.length()>PortableJson.MAX_FILE) throw IOException("portable_limit")
    }
    private fun flushLocked() {
        if(internal()) {
            index.writableDatabase.update("folders",ContentValues().apply {put("dirty",0)},null,null)
            state.value=PortableStatus(selected?.key.orEmpty(),"internal")
            return
        }
        index.readableDatabase.rawQuery("SELECT tree,path FROM folders WHERE dirty=1 AND loaded=1",null).use { cursor ->
            while(cursor.moveToNext()) {
                val folder=Folder(cursor.getString(0),cursor.getString(1))
                if(single(folder)) {mark(folder,false);continue}
                var temp: File?=null
                try {
                    state.value=PortableStatus(folder.key,"saving")
                    val existing=operations.find(root(folder),PortableJson.NAME,CancellationSignal())
                    val expected=index.get(folder.key,"Z")?.optString("hash").orEmpty()
                    if(existing!=null && hash(existing)!=expected) read(folder,existing)
                    temp=File.createTempFile("portable-",".json",context.cacheDir)
                    write(folder,temp)
                    val result=operations.copy(Uri.fromFile(temp),root(folder),PortableJson.NAME,"application/octet-stream",false,
                        FileOperations.Collision.REPLACE,CancellationSignal()) { }
                    if(result.name!=PortableJson.NAME) throw IOException("portable_name")
                    index.put(folder.key,"Z","","",JSONObject().put("hash",hash(Uri.fromFile(temp))))
                    mark(folder,false)
                    state.value=PortableStatus(folder.key,"saved")
                } catch(error:Exception) {
                    state.value=PortableStatus(folder.key,"error",error.message.orEmpty())
                } finally {temp?.delete()}
            }
        }
    }
    private fun hash(uri: Uri): String {
        val digest=MessageDigest.getInstance("SHA-256")
        DigestInputStream(PortableJson.Input(storage.open(uri)),digest).use {input ->
            val buffer=ByteArray(32768);while(input.read(buffer)>=0) { }
        }
        return digest.digest().joinToString("") {"%02x".format(it)}
    }
    fun flush()=synchronized(lock) {flushJob?.cancel();flushJob=null;flushLocked()}
    fun bookmarkChanged(ref: DocRef,id: String) = synchronized(lock) {
        location(ref)?.let {folder ->
            val data=index.get(folder.key,"B",ref.name,id) ?: JSONObject().put("portableId",id)
            data.put("updatedAt",System.currentTimeMillis())
            index.put(folder.key,"B",ref.name,id,data)
        }
        annotationsChanged(library.get(ref.id()) ?: ref)
    }
    fun bookmarkRemoving(ref: DocRef,id: String)=synchronized(lock) {
        val folder=location(ref) ?: return@synchronized
        ensure(folder)
        val publicId=index.get(folder.key,"B",ref.name,id)?.optString("portableId") ?: id
        fun remove(alias: String) {
            edits.deleteBookmark(folder.key,ref.name,alias)
            index.writableDatabase.delete("records","folder=? AND kind='M' AND doc=? AND entry=?",arrayOf(folder.key,ref.name,alias))
        }
        remove(publicId)
        index.each(folder.key,"I",ref.name) { _, alias, mapping ->
            if (alias != publicId && mapping.optString("localId") == id) remove(alias)
        }
    }
    fun progressClearing(id: String?)=synchronized(lock) {
        val now=System.currentTimeMillis()
        library.readableDatabase.rawQuery(if(id==null) "SELECT data FROM docs" else "SELECT data FROM docs WHERE uri=?",
            id?.let {arrayOf(it)}).use {cursor ->
            while(cursor.moveToNext()) {
                val ref=DocRef.fromJson(JSONObject(cursor.getString(0)))
                if(id==null && !ref.readingDocument()) continue
                val folder=location(ref) ?: continue
                var through=maxOf(now,ref.progressUpdatedAt)
                index.each(folder.key,"C",ref.name) {_,_,data ->through=maxOf(through,data.optLong("updatedAt"))}
                library.readableDatabase.rawQuery("SELECT data FROM chapter_progress WHERE uri=?",arrayOf(ref.id())).use {chapters ->
                    while(chapters.moveToNext()) through=maxOf(through,JSONObject(chapters.getString(0)).optLong("progressUpdatedAt"))
                }
                edits.clearProgress(folder.key,ref.name,through)
            }
        }
    }
    fun progressCleared(id: String?)=synchronized(lock) {
        library.readableDatabase.rawQuery(if(id==null) "SELECT data FROM docs" else "SELECT data FROM docs WHERE uri=?",
            id?.let {arrayOf(it)}).use {cursor ->
            while(cursor.moveToNext()) {
                val ref=DocRef.fromJson(JSONObject(cursor.getString(0)))
                if(id==null && !ref.readingDocument()) continue
                location(ref)?.let {folder ->index.delete(folder.key,"C",ref.name)}
                changed(ref)
            }
        }
    }
    fun historyClearing(id: String?)=synchronized(lock) {
        val now=System.currentTimeMillis()
        library.readableDatabase.rawQuery("SELECT d.data,h.time FROM docs d JOIN history h ON h.uri=d.uri"+
            if(id==null) "" else " WHERE d.uri=?",id?.let {arrayOf(it)}).use {cursor ->
            while(cursor.moveToNext()) {
                val ref=DocRef.fromJson(JSONObject(cursor.getString(0)))
                val folder=location(ref) ?: continue
                edits.clearHistory(folder.key,ref.name,maxOf(now,cursor.getLong(1),index.get(folder.key,"H",ref.name)?.optLong("openedAt") ?: 0))
            }
        }
        if(id==null) folders {folder ->
            index.each(folder.key,"H") {name,_,data ->
                edits.clearHistory(folder.key,name,maxOf(now,data.optLong("openedAt")))
            }
        }
    }
    fun historyCleared(id: String?)=synchronized(lock) {
        if(id!=null) library.get(id)?.let {ref ->location(ref)?.let {folder ->index.delete(folder.key,"H",ref.name);mark(folder,true)}}
        folders {folder ->
            if(id==null) index.delete(folder.key,"H")
            else index.readableDatabase.rawQuery("SELECT name FROM documents WHERE uri=? AND folder=?",arrayOf(id,folder.key)).use {
                if(it.moveToFirst()) index.delete(folder.key,"H",it.getString(0))
            }
            if(loaded(folder)==1) mark(folder,true)
        }
    }
    fun prepareKnownDocuments(id: String?=null)=synchronized(lock) {
        library.readableDatabase.rawQuery(if(id==null) "SELECT data FROM docs" else "SELECT data FROM docs WHERE uri=?",
            id?.let {arrayOf(it)}).use {cursor ->
            while(cursor.moveToNext()) location(DocRef.fromJson(JSONObject(cursor.getString(0))))?.let(::ensure)
        }
    }

    fun prepareFolderRelocation(change: app.reader404.storage.FolderRelocation) = synchronized(lock) {
        library.readableDatabase.rawQuery("SELECT data FROM docs", null).use { cursor ->
            while (cursor.moveToNext()) {
                val ref = DocRef.fromJson(JSONObject(cursor.getString(0)))
                if (change.contains(ref)) location(ref)?.let(::ensure)
            }
        }
        // Finish pending writes while the old paths still exist; the directory move carries them.
        flush()
    }

    fun folderRelocated(change: app.reader404.storage.FolderRelocation) = synchronized(lock) {
        val source = change.source
        val target = change.target
        val db = index.writableDatabase
        db.beginTransaction()
        try {
            db.rawQuery("SELECT tree,path FROM folders ORDER BY id", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val from = Folder(cursor.getString(0), cursor.getString(1))
                    val to = if (from.tree == source.tree && source.tree.isNotEmpty() &&
                        (from.path == source.path || from.path.startsWith(source.path + "/")))
                        Folder(target.tree, target.path + from.path.removePrefix(source.path))
                    else if (Uri.parse(source.uri).scheme == "file" && Uri.parse(from.tree).scheme == "file") {
                        val oldRoot = File(Uri.parse(source.uri).path!!).toPath().normalize()
                        val root = File(Uri.parse(from.tree).path!!).toPath().normalize()
                        if (!root.startsWith(oldRoot)) continue
                        val newRoot = File(Uri.parse(target.uri).path!!).toPath().normalize()
                        Folder(Uri.fromFile(newRoot.resolve(oldRoot.relativize(root)).toFile()).toString(), from.path)
                    } else continue
                    if (from == to) continue
                    db.execSQL("UPDATE OR REPLACE records SET folder=? WHERE folder=?", arrayOf(to.key, from.key))
                    db.execSQL("UPDATE OR REPLACE documents SET folder=? WHERE folder=?", arrayOf(to.key, from.key))
                    db.updateWithOnConflict("folders", ContentValues().apply {
                        put("id", to.key); put("tree", to.tree); put("path", to.path)
                    }, "id=?", arrayOf(from.key), android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
                    if (selected == from) selected = to
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        index.invalidateOcr()
        directory?.close(); directory = null
        storage.invalidate()
        active = active?.restore()?.let { if (change.contains(it)) DocumentSnapshot.capture(change.apply(it, storage)) else DocumentSnapshot.capture(it) }
        selected?.let { state.value = state.value.copy(folder = it.key) }
    }

    fun folderDocumentRelocated(old: String, ref: DocRef) = synchronized(lock) {
        val folder = location(ref) ?: return@synchronized
        if (old != ref.id()) index.writableDatabase.delete("documents", "uri=?", arrayOf(old))
        mapDocument(ref, folder)
        restoreSettings(folder, ref)
    }
    /** Transfer metadata after the already verified user file command completes. */
    fun copiedBookmark(source: DocRef,destination: DocRef,original: String,copied: String,created: Long)=synchronized(lock) {
        val from=location(source) ?: return@synchronized
        val to=location(destination) ?: return@synchronized
        val mapping=index.get(from.key,"B",source.name,original) ?: JSONObject()
            .put("portableId",original).put("updatedAt",created)
        if(index.get(to.key,"B",destination.name,copied)==null)
            index.put(to.key,"B",destination.name,copied,mapping)
        index.put(to.key,"I",destination.name,mapping.getString("portableId"),JSONObject().put("localId",copied))
    }

    fun transferred(source: DocRef,destination: DocRef,move: Boolean,visit: Boolean=false)=synchronized(lock) {
        val from=location(source) ?: return@synchronized
        val to=location(destination) ?: return@synchronized
        ensure(to)
        if(from==to && source.name==destination.name) return@synchronized
        for(kind in listOf("D","C","O","V","A","B","I","M","H",PortableEdits.KIND)) {
            // Copied bookmarks have their own local IDs; a copy is not a reading visit.
            if (!move && kind in setOf("B","I","H")) continue
            // Reopening via the tree keeps its original document ID and settings.
            if (kind=="D" && single(from) && source.id()==destination.id() &&
                index.get(to.key,"D",destination.name)!=null) continue
            index.each(from.key,kind,source.name) {_,entry,data ->
                if(kind=="D" && !move) data.put("id",UUID.randomUUID().toString())
                if(kind=="H") data.put("file",destination.name)
                if(kind==PortableEdits.KIND) edits.merge(to.key,destination.name,entry,data)
                else index.put(to.key,kind,destination.name,entry,data)
            }
            if(move) index.delete(from.key,kind,source.name)
        }
        val ref=library.get(destination.id()) ?: destination
        mapDocument(ref,to,destination.name)
        restoreSettings(to,ref)
        if(move) {
            if(source.id()!=destination.id()) index.writableDatabase.delete("documents","uri=?",arrayOf(source.id()))
            val meta=index.get(from.key,"F")
            if(meta?.optString("lastOpened")==source.name) {meta.remove("lastOpened");index.put(from.key,"F","","",meta)}
            val gallery=index.get(from.key,"G")
            if(gallery?.optString("file")==source.name) {
                gallery.remove("file");gallery.remove("position");index.put(from.key,"G","","",gallery)
            }
            mark(from,true)
        }
        changed(ref,visit)
    }
    fun saved(previous: DocRef?,ref: DocRef,visit: Boolean)=synchronized(lock) {
        val target=location(ref)
        if(previous!=null && target!=null && !single(target) && location(previous)!=target)
            transferred(previous,ref,true,visit)
        else changed(ref,visit)
    }
    fun setLocation(value: ReaderDataLocation)=synchronized(lock) {
        if(value==ReaderDataLocation.selected(prefs)) return@synchronized
        index.invalidateOcr()
        flushJob?.cancel();flushJob=null
        if(!prefs.edit().putString(ReaderDataLocation.KEY,value.id).commit()) throw IOException("preference_write")
        directory?.close();directory=null
        index.writableDatabase.update("folders",ContentValues().apply {
            put("loaded",0);put("dirty",if(value==ReaderDataLocation.FOLDERS) 1 else 0)
        },null,null)
        if(value==ReaderDataLocation.INTERNAL) state.value=PortableStatus(selected?.key.orEmpty(),"internal")
        else {
            folders {folder ->ensure(folder)}
            flushLocked()
            selected?.takeIf(::single)?.let {state.value=PortableStatus(it.key,"unavailable")}
        }
    }
    fun retry(ref: DocRef)=synchronized(lock) {
        val folder=location(ref) ?: return@synchronized
        if(loaded(folder)==2) {
            index.writableDatabase.update("folders",ContentValues().apply {put("loaded",0)},"id=?",arrayOf(folder.key))
            ensure(folder)
        }
        changed(ref);flush()
    }
    fun profile(ref: DocRef): JSONObject?=synchronized(lock) {location(ref)?.let {index.get(it.key,"P")}}
    fun applyProfile(value: JSONObject) {PortableSettings.apply(prefs,value)}
    fun folderInfo(): PortableFolderInfo?=synchronized(lock) {
        val folder=selected ?: return@synchronized null
        ensure(folder)
        val title=index.get(folder.key,"F")?.optString("title").orEmpty()
            .ifEmpty {if(internal() || single(folder)) label(folder) else folder.path.ifEmpty {storage.name(root(folder))}}
        val state=state.value.takeIf {it.folder==folder.key} ?: PortableStatus(folder.key,
            if(internal()) "internal" else if(single(folder)) "unavailable" else if(loaded(folder)==2) "error" else index.readableDatabase.rawQuery("SELECT dirty FROM folders WHERE id=?",arrayOf(folder.key))
                .use {if(it.moveToFirst() && it.getInt(0)==1) "pending" else "ready"})
        PortableFolderInfo(title,state,index.get(folder.key,"P")?.toString())
    }
    fun saveSelected()=synchronized(lock) {
        val folder=selected ?: return@synchronized
        if(loaded(folder)==2) {
            index.writableDatabase.update("folders",ContentValues().apply {put("loaded",0)},"id=?",arrayOf(folder.key))
            ensure(folder)
        }
        if(loaded(folder)!=1) return@synchronized
        seed(folder)
        val meta=index.get(folder.key,"F") ?: JSONObject().put("id",UUID.randomUUID().toString())
        if(!meta.has("title")) meta.put("title",if(internal() || single(folder)) label(folder) else storage.name(root(folder)))
        index.put(folder.key,"F","","",meta)
        index.put(folder.key,"P","","",PortableSettings.profile(prefs));mark(folder,true);flush()
    }
    override fun close()=synchronized(lock) {
        if(closed) return@synchronized
        prefs.unregisterOnSharedPreferenceChangeListener(preferences)
        flush();closed=true;directory?.close();directory=null;index.close()
    }
}
