package app.reader404

import app.reader404.reader.WebAccess
import app.reader404.formats.OcrCache
import app.reader404.formats.OcrPdfEngine
import app.reader404.formats.OcrProfile
import app.reader404.formats.SiteServer
import app.reader404.formats.TextCodec
import app.reader404.library.DocumentSnapshot
import app.reader404.library.LibraryStore
import app.reader404.media.ImageSettings
import app.reader404.reader.AppPalette
import app.reader404.reader.DocumentLoader
import app.reader404.reader.FindController
import app.reader404.reader.OpenRequest
import app.reader404.reader.OpeningState
import app.reader404.reader.ReaderAppearance
import app.reader404.reader.ReaderViewModel
import app.reader404.reader.ReadingDocument
import app.reader404.reader.ReadingStyle
import app.reader404.reader.ReadingTheme
import app.reader404.reader.SourceLoadState
import app.reader404.reader.SourceRequest
import app.reader404.reader.TextSearch
import app.reader404.storage.DeviceStorage
import app.reader404.storage.DirectoryIndex
import app.reader404.storage.DocRef
import app.reader404.storage.FolderGrantResult
import app.reader404.storage.FolderLocation
import app.reader404.storage.SafePaths
import app.reader404.storage.StorageAccess
import app.reader404.ui.BookReaderSession
import app.reader404.ui.AppSupport
import app.reader404.ui.BookmarkController
import app.reader404.ui.BookmarkLibrary
import app.reader404.ui.ChromeActions
import app.reader404.ui.ReaderDestination
import app.reader404.reader.NavigationMode
import app.reader404.ui.ChromeState
import app.reader404.ui.CodeLayout
import app.reader404.ui.ComicErrors
import app.reader404.ui.DocumentTools
import app.reader404.ui.FileActions
import app.reader404.ui.FolderLibrary
import app.reader404.ui.HistoryList
import app.reader404.ui.ImageReaderSession
import app.reader404.ui.ListFilter
import app.reader404.ui.MarkdownInspector
import app.reader404.ui.PdfReaderSession
import app.reader404.ui.ReaderApp
import app.reader404.ui.ReaderChoices
import app.reader404.ui.ReaderWebSettings
import app.reader404.ui.ReaderWebViewClient
import app.reader404.ui.ReaderDialogs
import app.reader404.ui.ReaderDisplay
import app.reader404.ui.ReaderModal
import app.reader404.ui.ReaderSession
import app.reader404.ui.ReaderScreen
import app.reader404.ui.ScreenSettingsUi
import app.reader404.ui.ReaderTheme
import app.reader404.ui.ReaderToolEntry
import app.reader404.ui.ReaderWorkspaceState
import app.reader404.ui.destroyReaderView
import app.reader404.ui.pageScale
import app.reader404.ui.scrollToCss
import app.reader404.ui.syncQuery
import app.reader404.ui.ReadingThemeUi
import app.reader404.ui.SourceViewClient
import app.reader404.ui.WebReaderSession
import app.reader404.ui.ZimReaderSession
import app.reader404.ui.WrapTransition

import android.content.*
import android.content.ClipboardManager
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.*
import android.view.*
import android.webkit.*
import android.webkit.CookieManager
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import java.io.*
import java.net.*
import java.nio.charset.StandardCharsets
import java.util.*
import java.util.concurrent.*
import java.util.function.*
import kotlinx.coroutines.launch
import org.json.*

internal class MainActivity : androidx.activity.ComponentActivity() {
    private val chrome = mutableStateOf(ChromeState())
    private val chromeActions =
        ChromeActions(
            up = {
                when {
                    screen == "settings" || screen == "help" -> leaveAux()
                    screen == "bookmarks" -> bookmarkLibrary.up()
                    else -> upFolder()
                }
            },
            previous = { moveInDocument(-1) },
            next = { moveInDocument(1) },
            search = { startSearch(standalone) },
            searchChange = ::editSearch,
            closeSearch = { closeSearch() },
            filter = { listFilter.action() },
            filterChange = { listFilter.edit(it) },
            menu = {
                if (screen == "folders" && folderLibrary.selectedCount > 0) fileActions.folderMenu()
                else menuExpanded = true
            },
            clearSelection = { folderLibrary.clearSelection() },
            shareSelection = { fileActions.shareSelection() },
            moveSelection = { fileActions.moveSelection() },
            destination = { target ->
                if (screen != target) {
                    if (screen == "settings") applySettings()
                    showScreen(target)
                }
            },
        )
    val dialogs = ReaderDialogs()
    var prompt by mutableStateOf<ReaderModal?>(null)
        private set

    var menuExpanded by mutableStateOf(false)
    var formatSettings by mutableStateOf(false)
        private set
    var settingsRevision by mutableIntStateOf(0)

    fun dismissPrompt() {
        prompt = null
    }

    private val filePicker =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult(), ::pickedFile)
    private val treePicker =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult(), ::pickedTree)
    private val storagePermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            deviceAccess = DeviceStorage.granted(this)
            invalidateFolders()
            if (screen == "folders" || screen == "settings") showScreen(screen)
        }

    fun askStoragePermissions() {
        storagePermissions.launch(
            arrayOf(
                android.Manifest.permission.READ_EXTERNAL_STORAGE,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
            )
        )
    }

    internal val webAccess: WebAccess
        get() = WebAccess.read(this, prefs)

    private val localPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
            if (allowed && WebAccess.granted(this)) {
                setBooleanPreference(WebAccess.LOCAL, true, true)
            } else {
                confirm(s(R.string.local_network), s(R.string.local_network_denied), R.string.settings) {
                    try {
                        startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", packageName, null)))
                    } catch (_: ActivityNotFoundException) {
                        toast(R.string.no_handler)
                    }
                }
            }
        }

    private val readerState: ReaderViewModel by viewModels()
    val libraryState: ReaderViewModel
        get() = readerState

    @JvmField val main: Handler = Handler(Looper.getMainLooper())
    @JvmField val io: ExecutorService = Executors.newFixedThreadPool(3)
    internal lateinit var prefs: SharedPreferences
    lateinit var screenControls: ReaderScreen
    internal lateinit var store: LibraryStore
    internal lateinit var storage: StorageAccess
    internal lateinit var loader: DocumentLoader
    @JvmField
    var pdfFactory: DocumentLoader.PdfFactory =
        DocumentLoader.PdfFactory { file: File, password: String? ->
            OcrPdfEngine.open(this, file, password)
        }
    @JvmField var readerSession: ReaderSession? = null
    private var readingLease: ReadingDocument.Lease? = null
    internal lateinit var server: SiteServer
    lateinit var root: ComposeView
    var loading by mutableStateOf(false)
    var hintVisible by mutableStateOf(false)
    var sourceFailure by mutableStateOf<SourceFailure?>(null)
        private set

    val workspace = mutableStateOf(ReaderWorkspaceState())
    var screenGeneration by mutableIntStateOf(0)
        private set

    var searchFocusRequest by mutableIntStateOf(0)
        private set

    var keyboardDismissRequest by mutableIntStateOf(0)
        private set

    data class SourceFailure(
        val message: Int,
        val primary: Boolean,
        val visit: Boolean,
        val restoring: Boolean,
    )

    @JvmField var page: WebView? = null
    @JvmField var code: WebView? = null
    @JvmField var current: DocRef? = null
    @JvmField var dark: Boolean = false
    @JvmField var ready: Boolean = false
    @JvmField var standalone: Boolean = false
    @JvmField var archive: Boolean = false
    @JvmField var sourceOpen: Boolean = false
    @JvmField var expanded: Boolean = false
    @JvmField var panelsHidden: Boolean = false
    @JvmField var searchCode: Boolean = false
    @JvmField var searchWholeDocument: Boolean = true
    @JvmField var sourceReady: Boolean = false
    @JvmField var hintDismissed: Boolean = false
    @JvmField var settingsReload: Boolean = false
    @JvmField var bg: Int = 0
    @JvmField var fg: Int = 0
    @JvmField var muted: Int = 0
    @JvmField var surface: Int = 0
    @JvmField var accent: Int = 0
    @JvmField var line: Int = 0
    internal lateinit var palette: AppPalette
    @JvmField val display: ReaderDisplay = ReaderDisplay(this)
    @JvmField val bookmarks: BookmarkController = BookmarkController(this)
    @JvmField val bookmarkLibrary: BookmarkLibrary = BookmarkLibrary(this)
    @JvmField val listFilter: ListFilter = ListFilter(this)
    @JvmField val historyList: HistoryList = HistoryList(this)
    @JvmField val folderLibrary: FolderLibrary = FolderLibrary(this)
    @JvmField var screen: String = "home"
    @JvmField var returnScreen: String = ""
    @JvmField var sourceText: String = ""
    val searchInput = TextFieldState()
    @JvmField var query: String = ""
    @JvmField var folderTree: String = ""
    @JvmField var folderPath: String = ""
    @JvmField var pendingRemote: String = ""
    private var pendingRemoteExternal = false
    @JvmField var sourceHtml: String = ""
    val navigation
        get() = readerState.navigation

    @JvmField var loadEpoch: Int = 0
    private var openingToken: Int = 0
    private var lookupGeneration = 0
    @JvmField var sourceEpoch: Int = 0

    private data class SourceBinding(
        val token: Int,
        val epoch: Int,
        val documentEpoch: Int,
        val primary: Boolean,
        val visit: Boolean,
        val restoring: Boolean,
    )

    private var sourceBinding: SourceBinding? = null
    private var appliedSourceEpoch = -1
    @JvmField var finder: TextSearch? = null
    @JvmField var finding: Boolean = false
    @JvmField var busySearch: Boolean = false
    @JvmField var searchCurrent: Int = 0
    @JvmField var searchTotal: Int = 0
    internal lateinit var fileActions: FileActions
    @JvmField var deviceAccess: Boolean = false
    @JvmField var resumed: Boolean = false
    @JvmField var attachFolder: Boolean = false
    @JvmField var touchY: Float = 0f
    @JvmField var touchSingle: Boolean = false
    @JvmField
    val persist: Runnable = Runnable {
        savePosition()
        if (bookmarks.mode() && (standalone || sourceOpen)) bookmarks.sourceMoved()
    }
    @JvmField
    val searchRun: Runnable = Runnable {
        if (finder != null) finder!!.query(query)
    }

    public override fun onCreate(savedInstanceState: Bundle?) {
        prefs = getSharedPreferences("preferences", Context.MODE_PRIVATE)
        if (prefs.getBoolean(WebAccess.LOCAL, false) && !WebAccess.granted(this))
            prefs.edit { remove(WebAccess.LOCAL) }
        dark = isDark()
        setTheme(if (dark) R.style.AppThemeDark else R.style.AppTheme)
        super.onCreate(savedInstanceState)
        screenControls = ReaderScreen(this)
        onBackPressedDispatcher.addCallback(
            this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    isEnabled = false
                    try {
                        if (!handleBack()) onBackPressedDispatcher.onBackPressed()
                    } finally {
                        isEnabled = true
                    }
                }
            },
        )
        store = readerState.store
        storage = readerState.storage
        val applicationContext = applicationContext
        pdfFactory = DocumentLoader.PdfFactory { file, password ->
            OcrPdfEngine.open(applicationContext, file, password)
        }
        fileActions = FileActions(this)
        deviceAccess = DeviceStorage.granted(this)
        loader =
            DocumentLoader(
                applicationContext,
                storage,
                store,
                pdfFactory,
            )
        server = readerState.server
        syncNetworkPolicy()
        server.missingLocal = Runnable {
            main.post(
                Runnable {
                    if (
                        !isDestroyed() &&
                            current != null &&
                            current!!.tree.isEmpty() &&
                            !hintDismissed &&
                            !archive &&
                            !standalone
                    )
                        hintVisible = true
                }
            )
        }
        ServiceWorkerController.getInstance()
            .getServiceWorkerWebSettings()
            .setAllowFileAccess(false)
        ServiceWorkerController.getInstance()
            .getServiceWorkerWebSettings()
            .setAllowContentAccess(false)
        val router = server
        ServiceWorkerController.getInstance()
            .setServiceWorkerClient(
                object : ServiceWorkerClient() {
                    override fun shouldInterceptRequest(
                        r: WebResourceRequest
                    ): WebResourceResponse? {
                        return router.intercept(r.getUrl())
                    }
                }
            )
        build()
        lifecycleScope.launch {
            var previous=""
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                readerState.library.portable.status.collect { status ->
                    if(status.phase=="saved") previous=""
                    if(status.phase=="error" || status.phase=="unavailable") {
                        val key=status.folder+"\n"+status.detail
                        if(key!=previous) {
                            previous=key
                            toast(if(status.phase=="error") R.string.portable_error else R.string.portable_unavailable)
                        }
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                readerState.opening.changes.collect { event -> receiveOpening(event) }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                readerState.source.changes.collect(::receiveSource)
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                readerState.folderGrant.changes.collect { result ->
                    result?.let(::receiveFolderGrant)
                }
            }
        }
        if (savedInstanceState != null) {
            sourceOpen = savedInstanceState.getBoolean("source")
            expanded = savedInstanceState.getBoolean("expanded")
            panelsHidden = savedInstanceState.getBoolean("hidden")
            attachFolder = savedInstanceState.getBoolean("attachFolder")
            pendingRemote = savedInstanceState.getString("pendingRemote", "")
            pendingRemoteExternal = savedInstanceState.getBoolean("pendingRemoteExternal", false)
            settingsReload = savedInstanceState.getBoolean("settingsReload")
            formatSettings = savedInstanceState.getBoolean("formatSettings")
            auxiliary.addAll(savedInstanceState.getStringArrayList("auxiliary").orEmpty())
            display.full = savedInstanceState.getBoolean("fullscreen")
            setSearchQuery(savedInstanceState.getString("query", ""))
            finding = savedInstanceState.getBoolean("finding")
            searchCode = savedInstanceState.getBoolean("searchCode")
            searchWholeDocument = savedInstanceState.getBoolean("searchWholeDocument", true)
            bookmarkLibrary.document = savedInstanceState.getString("bookmarkBook", "")
            folderTree = savedInstanceState.getString("tree", "")
            folderPath = savedInstanceState.getString("path", "")
            listFilter.restore(savedInstanceState)
            returnScreen = savedInstanceState.getString("return", "")
            if (navigation.entries.isEmpty()) navigation.restore(savedInstanceState)
        }
        if (savedInstanceState != null) {
            showScreen(savedInstanceState.getString("screen", "home"))
            val restored = restoreReading()
            readerState.positionLookup?.let {
                awaitPosition(it)
                return
            }
            if (restored) return
        }
        if (readerState.opening.changes.value !is OpeningState.Idle) return
        val incoming = intent.data
        if (incoming != null && savedInstanceState == null) handleIntent(intent)
        else {
            val snapshot = if (savedInstanceState != null) readerState.document() else null
            if (snapshot != null) open(snapshot.restore(), false, false, true)
            else {
                val last = prefs.getString("last", "").orEmpty()
                if (last.isNotEmpty()) {
                    val restoration = lookupGeneration
                    lifecycleScope.launch {
                        val document = readerState.library.document(last)
                        if (restoration == lookupGeneration && !isDestroyed && document != null)
                            open(document.restore(), savedInstanceState == null, false, true)
                    }
                }
            }
        }
    }

    fun isDark(): Boolean = ReaderAppearance.dark(this, prefs)

    fun s(id: Int): String {
        return getString(id)
    }

    fun aboutText(): String {
        return (getApplicationInfo().loadLabel(getPackageManager()).toString() +
            " " +
            s(R.string.app_version) +
            "\n" +
            s(R.string.about_body))
    }

    fun dp(n: Float): Int {
        return Math.round(n * getResources().getDisplayMetrics().density)
    }

    fun build() {
        palette = AppPalette.forMode(dark)
        bg = palette.background
        fg = palette.foreground
        muted = palette.muted
        surface = palette.surface
        accent = palette.accent
        line = palette.outline
        val barStyle = if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
            else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        if (!::root.isInitialized) {
            root =
                ComposeView(this).apply {
                    setViewCompositionStrategy(
                        ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
                    )
                    setContent {
                        val state = chrome.value
                        ReaderTheme(state.palette) {
                            ReaderApp(this@MainActivity, state, chromeActions)
                        }
                    }
                }
            setContentView(root)
        }
        showScreen("home")
        fileActions.attach()
        bookmarks.attach()
        display.systemBars()
    }

    fun keepReadingScreenOn(keep: Boolean) {
        screenControls.videoPlaying(keep)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        screenControls.interaction()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE ||
            event.actionMasked == MotionEvent.ACTION_UP) screenControls.interaction()
        if (screenControls.touch(event)) {
            if (screenControls.interceptedNow) {
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
            }
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    fun dismissKeyboard() {
        keyboardDismissRequest++
    }

    private var readerTextActionMode: ActionMode? = null

    override fun onActionModeStarted(mode: ActionMode) {
        super.onActionModeStarted(mode)
        if (display.active()) mode.finish() else readerTextActionMode = mode
    }

    override fun onActionModeFinished(mode: ActionMode) {
        if (readerTextActionMode === mode) readerTextActionMode = null
        super.onActionModeFinished(mode)
    }

    fun clearReaderTextSelection() {
        readerTextActionMode?.finish()
        val inspector = (readerSession as? BookReaderSession)?.inspector
        inspector?.hideSource()
        for (view in (listOfNotNull(page, code) + inspector?.powerViews().orEmpty()).distinct())
            view.evaluateJavascript("window.getSelection&&window.getSelection().removeAllRanges()", null)
    }

    fun welcome() {
        sourceLayout()
    }

    fun fullscreenReading(): Boolean = chrome.value.fullscreen

    internal fun documentCommandsReady(): Boolean = chrome.value.ready

    fun updateHeader() {
        val aux = screen == "settings" || screen == "help"
        val bookmarkFolder = screen == "bookmarks" && bookmarkLibrary.document.isNotEmpty()
        val label =
            when (screen) {
                "home" -> current?.label() ?: "404reader"
                "folders" -> s(R.string.folders)
                "bookmarks" -> bookmarkLibrary.title()
                "history" -> s(R.string.history)
                "settings" -> s(if (formatSettings) R.string.format_settings else R.string.settings)
                else -> s(R.string.help)
            }
        chrome.value =
            ChromeState(
                palette = palette,
                screen = screen,
                title = label,
                showUp = aux || bookmarkFolder,
                upLabel = if (aux) R.string.back else R.string.up_folder,
                ready = current != null && ready,
                fullscreen = display.active(),
                previous = canMoveInDocument(-1),
                next = canMoveInDocument(1),
                filterAvailable = listFilter.available(),
                filterInput = if (listFilter.active()) listFilter.state().input else null,
                focusRequest = listFilter.focusRequest,
                searchAvailable = current != null && readerSession !is ImageReaderSession,
                documentInput = if (finding && !searchCode) searchInput else null,
                documentSearchFocus = searchFocusRequest,
                selectedCount = if (screen == "folders") folderLibrary.selectedCount else 0,
                selectionEnabled = !fileActions.busy,
                selectionFilesOnly = readerState.folders.selectedFolderCount.value == 0,
                navigationMode = NavigationMode.selected(prefs),
            )
        sourceLayout()
        display.refresh()
        screenControls.refresh()
    }

    fun showScreen(target: String) {
        savePosition()
        if (screen.equals("bookmarks")) bookmarkLibrary.save()
        if (screen.equals("history")) historyList.save()
        if (screen == "folders") folderLibrary.save()
        if (!target.equals("home")) {
            dismissKeyboard()
        }
        listFilter.leave()
        screen = target
        if (target == "settings") menuExpanded = false
        if (target != "settings") formatSettings = false
        if (readerSession is ImageReaderSession)
            (readerSession as ImageReaderSession).active(target.equals("home"))
        (readerSession as? PdfReaderSession)?.active(resumed && target == "home")
        when (target) {
            "folders" -> showFolders()
            "bookmarks" -> bookmarkLibrary.show()
            "history" -> historyList.show()
        }
        screenGeneration++
        updateHeader()
    }

    fun tools(): List<ReaderToolEntry> = buildList {
        fun entry(
            id: Int,
            label: Int,
            enabled: Boolean = true,
            checked: Boolean? = null,
            dividerBefore: Boolean = false,
            action: () -> Unit,
        ) {
            add(ReaderToolEntry(id, s(label), enabled, checked, action = action, dividerBefore = dividerBefore))
        }
        val compact = NavigationMode.selected(prefs) == NavigationMode.COMPACT
        if (compact) for (destination in ReaderDestination.entries)
            entry(destination.label, destination.label) { chromeActions.destination(destination.screen) }
        entry(12, R.string.open_file, dividerBefore = compact, action = ::pickFile)
        if (current != null) {
            entry(R.string.open_with, R.string.open_with, ready) {
                current?.let { DocumentTools.openWith(this@MainActivity, it.copy()) }
            }
            entry(R.string.share_document, R.string.share_document, ready) {
                current?.let { DocumentTools.share(this@MainActivity, it.copy()) }
            }
        }
        if (screen == "folders" && folderTree.isNotEmpty() && folderTree != DeviceStorage.ROOT)
            add(ReaderToolEntry(8, s(R.string.file_actions), enabled = !fileActions.busy,
                children = fileActions.folderTools()))
        if (screen == "history")
            entry(5, R.string.clear_history) {
                confirm(s(R.string.clear_history), s(R.string.history_question), R.string.clear) {
                    lifecycleScope.launch {
                        readerState.library.clearHistory()
                        showScreen("history")
                    }
                }
            }
        if (screen != "settings") entry(7, R.string.settings, dividerBefore = true) { openAux("settings") }
    }

    fun documentTools(): List<ReaderToolEntry> = DocumentTools.entries(this)

    fun toast(id: Int) {
        Toast.makeText(this, s(id), Toast.LENGTH_SHORT).show()
    }

    fun confirm(title: String, message: String, positive: Int, action: Runnable) {
        prompt =
            ReaderModal.Message(
                title,
                message,
                ReaderModal.Action(positive) { action.run() },
                ReaderModal.Action(R.string.cancel),
            )
    }

    fun message(title: Int, body: Int) {
        prompt = ReaderModal.Message(s(title), s(body), ReaderModal.Action(R.string.close))
    }

    fun pickFile() {
        filePicker.launch(
            Intent(Intent.ACTION_OPEN_DOCUMENT)
                .setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE)
                .addFlags(
                    (Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                )
        )
    }

    fun pickTree(attach: Boolean) {
        attachFolder = attach
        val i =
            Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(
                    (Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                )
        treePicker.launch(i)
    }

    fun pickedFile(result: ActivityResult) {
        val data = result.data ?: return
        if (result.resultCode != android.app.Activity.RESULT_OK) return
        val uri = data.data ?: return
        persistGrant(data)
        if (screen != "home") returnScreen = screen
        openUri(uri, data.type)
    }

    fun pickedTree(result: ActivityResult) {
        val data = result.data ?: return
        if (result.resultCode != android.app.Activity.RESULT_OK) return
        val uri = data.data ?: return
        persistGrant(data)
        val snapshot = current?.takeIf { attachFolder }?.let(DocumentSnapshot::capture)
        readerState.folderGrant.accept(
            uri.toString(),
            snapshot,
            snapshot?.let { readerState.reading?.location(it) },
        )
    }

    private fun receiveFolderGrant(result: FolderGrantResult) {
        val snapshot = readerState.folderGrant.canonical(result)
        readerState.folderGrant.acknowledge(result.token)
        if (result.failure != null) {
            message(R.string.open_error, R.string.file_access_error)
            return
        }
        storage.invalidate()
        invalidateFolders()
        val document = snapshot?.restore()
        val activeId = current?.let {
            readerState.reading?.canonical(DocumentSnapshot.capture(it))?.restore()?.id() ?: it.id()
        }
        if (document != null && activeId == document.id()) {
            // The command owns the granted location, never a snapshot of live reading progress.
            if (pendingOpening() || !ready) return
            if (result.path == null) {
                prompt =
                    ReaderModal.Message(
                        "",
                        s(R.string.wrong_folder),
                        ReaderModal.Action(R.string.open_folder) { pickTree(true) },
                        ReaderModal.Action(R.string.cancel),
                    )
            } else {
                val session = readerSession
                val epoch = loadEpoch
                fun reconnect() {
                    if (readerSession !== session || loadEpoch != epoch || pendingOpening()) return
                    savePosition()
                    val latest = current?.let {
                        readerState.reading?.canonical(DocumentSnapshot.capture(it))?.restore() ?: it.copy()
                    } ?: return
                    if (latest.id() != document.id()) return
                    latest.tree = result.uri
                    latest.path = result.path
                    hintDismissed = false
                    open(latest, false, false, true)
                }
                if (session is BookReaderSession && screen == "home") session.withPosition { reconnect() }
                else reconnect()
            }
        } else if (document == null && (current == null || screen == "folders")) {
            folderTree = ""
            folderPath = ""
            showScreen("folders")
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    fun persistGrant(intent: Intent) {
        val uri = intent.getData()
        if (uri == null || !"content".equals(uri.getScheme())) return
        var grants: Int = 0
        if ((intent.getFlags() and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            grants = grants or Intent.FLAG_GRANT_READ_URI_PERMISSION
        if ((intent.getFlags() and Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0)
            grants = grants or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if (grants == 0) return
        try {
            getContentResolver().takePersistableUriPermission(uri, grants)
        } catch (ignored: SecurityException) {}
    }

    fun handleIntent(intent: Intent) {
        var uri = intent.getData()
        if (uri == null) return
        uri = uri.normalizeScheme()
        val scheme = uri.getScheme()
        if (!mutableListOf<String>("content", "file", "http", "https").contains(scheme)) {
            message(R.string.open_error, R.string.unsupported)
            return
        }
        persistGrant(intent)
        openUri(uri, intent.getType(), external = true)
    }

    @JvmOverloads
    fun openUri(uri: Uri, mime: String?, external: Boolean = false) {
        val normalized = uri.normalizeScheme()
        val id = normalized.buildUpon().fragment(null).build().toString()
        val ref = DocRef(id).also { it.mime = mime.orEmpty() }
        awaitPosition(readerState.lookupPosition(DocumentSnapshot.capture(ref), normalized.fragment, external))
    }

    private fun awaitPosition(lookup: ReaderViewModel.PositionLookup) {
        ++lookupGeneration
        lifecycleScope.launch {
            val stored = lookup.result.await()?.restore()
            if (readerState.positionLookup !== lookup || isDestroyed) return@launch
            val next = lookup.document.restore()
            if (stored != null) {
                next.copyProgress(stored)
                if (next.name.isEmpty()) next.name = stored.name
                if (next.mime.isEmpty()) next.mime = stored.mime
            }
            lookup.fragment?.let { next.fragment = it }
            open(next, true, true, false, external = lookup.external)
        }
    }

    @JvmOverloads
    fun open(
        ref: DocRef,
        append: Boolean,
        visit: Boolean,
        restoring: Boolean,
        password: String? = null,
        external: Boolean = false,
    ) {
        bookmarks.documentOpening(ref)
        ++lookupGeneration
        readerState.cancelPositionLookup()
        val requested = Uri.parse(ref.uri)
        if (
            (requested.scheme.equals("http", true) || requested.scheme.equals("https", true)) &&
                !webAccess.allows(requested)
        ) {
            pendingRemote = ref.uri
            pendingRemoteExternal = external
            prompt =
                ReaderModal.Message(
                    "",
                    s(blockedAddressMessage(requested)),
                    ReaderModal.Action(R.string.settings) { openFormatSettings() },
                    ReaderModal.Action(R.string.back) { pendingRemote = "" },
                )
            return
        }
        savePosition()
        if (!restoring && screen in setOf("folders", "history", "bookmarks")) returnScreen = screen
        if (!restoring) showScreen("home")
        loading = true
        readerState.pdfFactory = pdfFactory
        openingToken =
            readerState.opening.open(
                OpenRequest(DocumentSnapshot.capture(ref), append, visit, restoring, password, external)
            )
    }

    private fun receiveOpening(event: OpeningState) {
        when (event) {
            is OpeningState.Available -> {
                val result = readerState.opening.claim(event.token) ?: return
                openingToken = event.token
                ++loadEpoch
                val lease = readerState.install(result)
                try {
                    acceptDocument(event, result.prepared, lease)
                } catch (failure: Exception) {
                    closeReader()
                    readerState.clearReading()
                    loading = false
                    openFailure(failure, Runnable { retryOpening(event.request) })
                }
            }
            is OpeningState.Loading -> {
                openingToken = event.token
                loading = true
            }
            is OpeningState.Failed -> {
                readerState.opening.acknowledge(event.token)
                openingToken = event.token
                loading = false
                if (event.request.restoring) prefs.edit().remove("last").apply()
                val ref = event.request.document.restore()
                if (event.failure.message == "pdf_password")
                    passwordDialog(
                        ref,
                        event.request.append,
                        event.request.visit,
                        event.request.restoring,
                        event.request.password != null,
                        event.request.external,
                    )
                else openFailure(event.failure, Runnable { retryOpening(event.request) })
                // A failed new request must not leave the previous, replaced file on its old engine.
                val active = current?.let { readerState.reading?.canonical(DocumentSnapshot.capture(it)) }
                if (active != null && active.restore().id() != ref.id()) refreshChangedDocument()
            }
            OpeningState.Idle -> Unit
        }
    }

    private fun retryOpening(request: OpenRequest) {
        open(request.document.restore(), request.append, request.visit, false, external = request.external)
    }

    private fun restoreReading(): Boolean {
        val document = readerState.reading ?: return false
        val lease = document.attach()
        if (
            document.needsReload || lease.ref.id() != document.prepared.ref.id() &&
                (document.prepared.chm != null ||
                    document.prepared.pdf == null && !document.prepared.image)
        ) {
            val canonical = lease.ref.copy()
            lease.close()
            open(canonical, false, false, true)
            return true
        }
        ++loadEpoch
        val request = OpenRequest(DocumentSnapshot.capture(lease.ref), false, false, true)
        try {
            acceptDocument(OpeningState.Available(openingToken, request), document.prepared, lease)
        } catch (failure: Exception) {
            closeReader()
            readerState.clearReading()
            openFailure(failure, Runnable { retryOpening(request) })
        }
        return true
    }

    private fun acceptDocument(
        event: OpeningState.Available,
        result: DocumentLoader.Prepared,
        lease: ReadingDocument.Lease,
    ) {
        if (finding) detachFinder()
        ++sourceEpoch
        sourceBinding = null
        closeReader()
        readingLease = lease
        val ref = lease.ref
        val wasStandalone: Boolean = standalone
        current = ref
        if (event.request.external && !event.request.restoring) {
            // ACTION_VIEW supersedes an earlier failure. A background reload must preserve it.
            if ((prompt as? ReaderModal.Message)?.dismissOnExternalOpen == true) dismissPrompt()
            display.full = app.reader404.reader.ExternalOpening.fullscreen(prefs, ref.name, ref.mime, result.animated)
            panelsHidden = false
        }
        if (wasStandalone && !result.text && !(finding && searchCode)) {
            sourceOpen = false
            expanded = false
        }
        standalone = result.text
        archive = result.archive
        ready = false
        sourceReady = false
        sourceText = ""
        sourceHtml = ""
        sourceFailure = null
        navigation.accept(ref, event.request.append, lease.location)
        hintDismissed = false
        hintVisible = result.dependencies
        if (code != null) {
            code!!.destroyReaderView()
            code = null
        }
        if (result.image) {
            readerState.source.cancel()
            sourceOpen = false
            expanded = false
            standalone = false
            sourceReady = false
            val images: ImageReaderSession = ImageReaderSession(this, ref, result.comic)
            readerSession = images
            if (finding) closeSearch()
            ready = true
            commit(event.request.visit)
            loading = false
            sourceLayout()
        } else if (result.pdf != null) {
            readerState.source.cancel()
            sourceOpen = false
            expanded = false
            standalone = false
            sourceReady = false
            val pdf: PdfReaderSession =
                PdfReaderSession(
                    PdfReaderSession.Host(
                        this,
                        palette,
                        readerState.library,
                        ref,
                        Runnable {
                            if (!isDestroyed()) {
                                updateHeader()
                                main.removeCallbacks(persist)
                                main.postDelayed(persist, 500)
                            }
                        },
                        Consumer { url: String? -> this.pdfLink(url) },
                        lease.ocr,
                        lease.route,
                        lease.location,
                    ),
                    result.pdf,
                )
            readerSession = pdf
            ready = true
            commit(event.request.visit)
            loading = false
            sourceLayout()
            if (finding) {
                searchCode = false
                attachFinder()
            }
        } else if (result.zim != null) {
            readerState.source.cancel()
            sourceOpen = false
            expanded = false
            searchCode = false
            val zim = ZimReaderSession(this, result.zim, lease.route, event.request.visit)
            readerSession = zim
            page = zim.view
            zim.start()
            if (result.missingZimPosition) toast(R.string.zim_position_missing)
        } else if (result.chm != null) {
            sourceOpen =
                (event.request.restoring && sourceOpen) ||
                    bookmarks.pendingSource?.ref?.id() == current?.id()
            if (!event.request.restoring || !sourceOpen) expanded = sourceOpen
            if (!sourceOpen) readerState.source.cancel()
            standalone = false
            sourceReady = false
            val chm: BookReaderSession =
                BookReaderSession(
                    this,
                    result.chm,
                    event.request.visit,
                    lease.route,
                    requireNotNull(lease.bookSearch),
                )
            readerSession = chm
            page = chm.view
            chm.start()
        } else if (standalone) {
            if (page != null) {
                page!!.destroyReaderView()
                page = null
            }
            sourceOpen = true
            expanded = true
            sourceLayout()
            loadSource(true, event.request.visit, event.request.restoring)
        } else {
            createPage(loadEpoch, event.request.visit, event.request.restoring, result.cache)
            sourceLayout()
            if (sourceOpen) loadSource(false, false, false)
        }
        updateHeader()
    }

    fun closeReader() {
        bookmarks.dismissDialog()
        ready = false
        val previous = readerSession
        val lease = readingLease
        readingLease = null
        readerSession = null
        try {
            page?.let(webPower::forget)
            if (previous != null) {
                previous.close()
                page = null
            } else if (page != null) {
                page?.destroyReaderView()
                page = null
            }
        } finally {
            if (lease != null) readerState.releaseUi(lease, previous?.released)
        }
    }

    @JvmOverloads
    fun passwordDialog(
        ref: DocRef,
        append: Boolean,
        visit: Boolean,
        restoring: Boolean,
        wrong: Boolean,
        external: Boolean = false,
    ) {
        prompt =
            ReaderModal.Password(
                s(R.string.pdf_password),
                s(if (wrong) R.string.pdf_password_wrong else R.string.pdf_password_prompt),
            ) { password ->
                open(ref, append, visit, restoring, password, external)
            }
    }

    private fun blockedAddressMessage(uri: Uri): Int = when (WebAccess.destination(uri.host)) {
        WebAccess.Destination.LOCAL -> R.string.local_network_off
        WebAccess.Destination.INTERNET -> R.string.network_off
        null -> R.string.unsupported
    }

    fun pdfLink(url: String?) {
        val uri = Uri.parse(url)
        val scheme = uri.getScheme()
        if (!mutableListOf<String>("http", "https", "mailto", "tel").contains(scheme)) {
            toast(R.string.unsupported)
            return
        }
        if (
            ("http".equals(scheme) || "https".equals(scheme)) && !webAccess.allows(uri)
        ) {
            toast(blockedAddressMessage(uri))
            return
        }
        prompt =
            ReaderModal.Message(
                "",
                url.orEmpty(),
                ReaderModal.Action(R.string.pdf_open_link) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (_: ActivityNotFoundException) {
                        toast(R.string.no_handler)
                    }
                },
                ReaderModal.Action(R.string.cancel),
            )
    }

    fun openFailure(e: Exception, retry: Runnable) {
        val reason = e.message
        val comicMessage = ComicErrors.message(reason)

        android.util.Log.e("404reader", "Document opening failed", e)
        var error: Int = R.string.open_error
        if (e is SecurityException) error = R.string.access_error
        else if (e is FileNotFoundException) error = R.string.not_found
        else if ("unsupported".equals(reason)) error = R.string.unsupported
        else if ("archive".equals(reason)) error = R.string.archive_error
        else if ("archive_limit".equals(reason)) error = R.string.archive_limit
        else if (reason == "zim_seek") error = R.string.zim_seek
        else if (reason == "zim_range") error = R.string.zim_range
        else if (reason == "zim_changed") error = R.string.zim_changed
        else if (reason == "zim_limit") error = R.string.zim_limit
        else if (reason == "zim_invalid") error = R.string.zim_invalid
        else if (reason == "zim_first") error = R.string.zim_first
        else if (reason == "zim_folder") error = R.string.zim_folder
        else if (reason == "zim_parts") error = R.string.zim_parts
        else if (reason == "zim_unsupported") error = R.string.zim_unsupported
        else if ("djvu_limit".equals(reason)) error = R.string.djvu_limit
        else if ("djvu_indirect".equals(reason)) error = R.string.djvu_indirect
        else if ("djvu_engine".equals(reason)) error = R.string.djvu_engine
        else if ("djvu_timeout".equals(reason)) error = R.string.djvu_timeout
        else if ("djvu_invalid".equals(reason)) error = R.string.djvu_invalid
        else if (comicMessage != null) error = comicMessage
        else if ("document_password".equals(reason)) error = R.string.document_password
        else if ("document_limit".equals(reason)) error = R.string.document_limit
        else if ("document_unsupported".equals(reason)) error = R.string.document_unsupported
        else if ("document_invalid".equals(reason)) error = R.string.document_invalid
        else if ("word_password".equals(reason)) error = R.string.word_password
        else if ("word_limit".equals(reason)) error = R.string.word_limit
        else if ("word_engine".equals(reason)) error = R.string.word_engine
        else if ("word_unsupported".equals(reason)) error = R.string.word_unsupported
        else if ("word_invalid".equals(reason)) error = R.string.word_invalid
        else if ("pdf_limit".equals(reason)) error = R.string.pdf_limit
        else if ("pdf_pages_limit".equals(reason)) error = R.string.pdf_pages_limit
        else if ("pdf_invalid".equals(reason)) error = R.string.pdf_invalid
        else if ("pdf_engine".equals(reason)) error = R.string.pdf_engine_error
        else if (reason != null && reason.startsWith("book_"))
            error =
                if (reason.equals("book_engine")) R.string.book_engine
                else if (reason.equals("book_timeout")) R.string.book_timeout
                else if (reason.equals("book_drm")) R.string.book_drm
                else if (reason.equals("book_fixed_layout")) R.string.book_fixed_layout
                else if (reason.equals("book_multiple")) R.string.book_multiple
                else if (reason.equals("book_limit")) R.string.book_limit else R.string.book_invalid
        else if ("chm_invalid".equals(reason)) error = R.string.chm_invalid
        else if ("chm_limit".equals(reason)) error = R.string.chm_limit
        else if ("chm_no_pages".equals(reason)) error = R.string.chm_no_pages
        else if ("encoding".equals(reason)) error = R.string.encoding_error
        else if ("limit".equals(reason)) error = R.string.source_limit
        val pdfError: Boolean =
            reason != null &&
                (reason.startsWith("pdf_") ||
                    reason.startsWith("zim_") ||
                    reason.startsWith("chm_") ||
                    reason.startsWith("book_") ||
                    reason.startsWith("djvu_") ||
                    reason.startsWith("word_"))
        prompt =
            ReaderModal.Message(
                s(R.string.open_error),
                s(error),
                ReaderModal.Action(if (pdfError) R.string.error_details else R.string.open_file) {
                    if (pdfError) openErrorDetails(e) else pickFile()
                },
                ReaderModal.Action(R.string.cancel),
                ReaderModal.Action(R.string.retry) { retry.run() },
                dismissOnExternalOpen = true,
            )
    }

    fun openErrorDetails(e: Exception) {
        val stack: StringWriter = StringWriter()
        e.printStackTrace(PrintWriter(stack))
        val details: String =
            (aboutText().split("\n".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()[0] +
                "\nAndroid " +
                Build.VERSION.RELEASE +
                " (API " +
                Build.VERSION.SDK_INT +
                ")" +
                "\n" +
                Build.MANUFACTURER +
                " " +
                Build.MODEL +
                "\nABI " +
                Build.SUPPORTED_ABIS.contentToString() +
                "\n\n" +
                stack)
        prompt =
            ReaderModal.Text(
                s(R.string.error_details),
                details,
                copyText = {
                    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText(s(R.string.error_details), details))
                },
                dismissOnCopy = true,
            )
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    @Suppress("deprecation")
    fun configure(view: WebView, inspector: Boolean) {
        view.setOnLongClickListener { display.active() }
        val w = view.getSettings()
        ReaderWebSettings.apply(view, webAccess.enabled, inspector, archive)
        w.setJavaScriptEnabled(!inspector && prefs.getBoolean("javascript", true))
        view.setBackgroundColor(bg)
        view.setDownloadListener(
            DownloadListener {
                url: String,
                userAgent: String,
                disposition: String,
                mime: String,
                length: Long ->
                toast(R.string.no_downloads)
            }
        )
        view.setWebChromeClient(
            object : WebChromeClient() {
                override fun onProgressChanged(web: WebView, progress: Int) {
                    (web as? app.reader404.ui.EnergyWebView)?.progress(progress)
                }
                override fun onPermissionRequest(r: PermissionRequest) {
                    r.deny()
                }

                override fun onJsPrompt(
                    web: WebView,
                    url: String,
                    message: String,
                    defaultValue: String,
                    result: JsPromptResult,
                ): Boolean {
                    val pages = when (val session = readerSession) {
                        is BookReaderSession -> session.textPages
                        is WebReaderSession -> session.textPages
                        else -> null
                    }
                    if (pages?.prompt(web, message, defaultValue, result) == true) return true
                    if (
                        readerSession is BookReaderSession &&
                            (readerSession as BookReaderSession).view === web &&
                            MarkdownInspector.prompt(
                                (readerSession as BookReaderSession),
                                url,
                                message,
                                defaultValue,
                                result,
                            )
                    )
                        return true
                    return false
                }

                override fun onGeolocationPermissionsShowPrompt(
                    o: String,
                    c: GeolocationPermissions.Callback,
                ) {
                    c.invoke(o, false, false)
                }
            }
        )
        view.setOnScrollChangeListener(
            View.OnScrollChangeListener { v: View, x: Int, y: Int, oldX: Int, oldY: Int ->
                main.removeCallbacks(persist)
                main.postDelayed(persist, 700)
                (readerSession as? WebReaderSession)?.let {
                    it.refreshFooter()
                    display.updateProgress()
                }
                (readerSession as? ZimReaderSession)?.let {
                    it.refreshFooter()
                    display.updateProgress()
                }
            }
        )
        if (inspector) view.settings.javaScriptEnabled = true
        else
            view.setOnTouchListener(
                View.OnTouchListener { v: View, event: MotionEvent ->
                    if (
                        readerSession is WebReaderSession &&
                            (readerSession as WebReaderSession).owns(v) &&
                            (readerSession as WebReaderSession).touch(event)
                    )
                        return@OnTouchListener true
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        touchY = event.getY()
                        touchSingle = true
                    } else if (event.getPointerCount() > 1) touchSingle = false
                    else if (
                        event.getActionMasked() == MotionEvent.ACTION_UP &&
                            touchSingle &&
                            prefs.getBoolean("autohide", false) &&
                            !sourceOpen &&
                            !finding
                    ) {
                        val delta: Float = event.getY() - touchY
                        if (delta < -dp(70f)) hidePanels(true)
                        else if (delta > dp(70f)) hidePanels(false)
                    }
                    false
                }
            )
    }

    fun createPage(epoch: Int, visit: Boolean, restoring: Boolean, archiveCache: File?) {
        page = WebView(this)
        val viewing = requireNotNull(page)
        readerSession = WebReaderSession(viewing)
        configure(viewing, false)
        syncNetworkPolicy()
        server.readingStyle =
            if (ReadingTheme.override(prefs, "html"))
                ReadingStyle(prefs, ReadingThemeUi.palette(this), false)
            else null
        viewing.setBackgroundColor(server.readingStyle?.palette?.background ?: Color.WHITE)
        server.archiveFile = if (archiveCache == null) "" else archiveCache.getAbsolutePath()
        val failed = booleanArrayOf(false)
        val committed = booleanArrayOf(false)
        viewing.setWebViewClient(
            object : ReaderWebViewClient() {
                override fun shouldInterceptRequest(
                    v: WebView,
                    r: WebResourceRequest,
                ): WebResourceResponse? {
                    return server.intercept(r.getUrl())
                }

                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                    val u = r.getUrl()
                    if (!r.isForMainFrame())
                        return !server.internal(u) && !webAccess.allows(u)
                    val scheme = u.getScheme()
                    if (server.internal(u)) {
                        if (
                            sameDocument(
                                u,
                                Uri.parse(if (v.getUrl() == null) "" else v.getUrl()),
                            )
                        )
                            return false
                        followLocal(u)
                        return true
                    }
                    if ("http".equals(scheme) || "https".equals(scheme)) {
                        if (!webAccess.allows(u) || r.hasGesture()) {
                            main.post(Runnable { openUri(u, "text/html") })
                            return true
                        }
                        return false
                    }
                    if ("file".equals(scheme) || "content".equals(scheme)) {
                        if (r.hasGesture())
                            main.post(
                                Runnable { message(R.string.open_error, R.string.outside_root) }
                            )
                        return true
                    }
                    if (
                        !r.hasGesture() ||
                            mutableListOf<String>("javascript", "data", "blob", "intent")
                                .contains(scheme)
                    )
                        return true
                    main.post(
                        Runnable {
                            try {
                                startActivity(Intent(Intent.ACTION_VIEW, u))
                            } catch (e: ActivityNotFoundException) {
                                toast(R.string.no_handler)
                            }
                        }
                    )
                    return true
                }

                override fun onReceivedError(
                    v: WebView,
                    r: WebResourceRequest,
                    e: WebResourceError,
                ) {
                    if (r.isForMainFrame() && epoch == loadEpoch) {
                        failed[0] = true
                        loadPageError(
                            if (archive) R.string.archive_error
                            else if (e.getErrorCode() == WebViewClient.ERROR_FAILED_SSL_HANDSHAKE)
                                R.string.ssl_error
                            else R.string.network_error
                        )
                    }
                }

                override fun onReceivedHttpError(
                    v: WebView,
                    r: WebResourceRequest,
                    e: WebResourceResponse?,
                ) {
                    if (r.isForMainFrame() && epoch == loadEpoch) {
                        failed[0] = true
                        loadPageError(
                            if (archive) R.string.archive_error else R.string.network_error
                        )
                    }
                }

                override fun onReceivedSslError(v: WebView, h: SslErrorHandler, e: SslError) {
                    h.cancel()
                    val top = v.getUrl()
                    if (
                        epoch == loadEpoch &&
                            top != null &&
                            e.getUrl() != null &&
                            sameDocument(
                                Uri.parse(e.getUrl()),
                                Uri.parse(top),
                            )
                    ) {
                        failed[0] = true
                        loadPageError(R.string.ssl_error)
                    }
                }

                override fun doUpdateVisitedHistory(v: WebView, url: String, reload: Boolean) {
                    if (epoch == loadEpoch && viewing === page) updateHeader()
                }

                override fun onPageFinished(v: WebView, url: String?) {
                    if (
                        readerSession is WebReaderSession &&
                            (readerSession as WebReaderSession).owns(v)
                    ) {
                        (readerSession as WebReaderSession).ready()
                    }
                    if (epoch != loadEpoch || viewing !== page || failed[0]) return
                    if (!committed[0]) {
                        committed[0] = true
                        ready = true
                        val webTitle = v.getTitle()
                        if (
                            webTitle != null &&
                                !webTitle.isEmpty() &&
                                !webTitle.startsWith("http") &&
                                !webTitle.startsWith("file:")
                        )
                            current!!.title = webTitle
                        if (current!!.uri.startsWith("http") && !server.internal(Uri.parse(url)))
                            current!!.uri =
                                Uri.parse(url).buildUpon().fragment(null).build().toString()
                        commit(visit)
                        if ((readerSession as? WebReaderSession)?.textPages?.active != true)
                            restoreScroll(v, current!!.x, current!!.y)
                        updateHeader()
                        sourceLayout()
                        loading = false
                    }
                    if (finding && !searchCode) attachFinder()
                }
            }
        )
        val url =
            if (archiveCache == null) server.url(requireNotNull(current))
            else Uri.fromFile(archiveCache).toString()
        viewing.loadUrl(url)
    }

    fun followLocal(uri: Uri) {
        val epoch = loadEpoch
        val generation = ++lookupGeneration
        readerState.cancelPositionLookup()
        savePosition()
        lifecycleScope.launch {
            try {
                val ref =
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        server.reference(uri)
                    }
                if (epoch == loadEpoch && generation == lookupGeneration)
                    awaitPosition(readerState.lookupPosition(DocumentSnapshot.capture(ref)))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (epoch == loadEpoch && generation == lookupGeneration)
                    message(R.string.open_error, R.string.outside_root)
            }
        }
    }

    fun commit(visit: Boolean) {
        val document = current ?: return
        readerState.persist(document, visit)
        prefs.edit().putString("last", document.id()).apply()
        navigation.update(document)
    }

    fun loadPageError(reason: Int, recovering: Boolean = false) {
        if (recovering) {
            prompt = ReaderModal.Message(s(R.string.open_error), s(reason),
                ReaderModal.Action(R.string.back), dismissOnExternalOpen = true)
            return
        }
        ready = false
        loading = false
        prompt =
            ReaderModal.Message(
                s(R.string.open_error),
                s(reason),
                ReaderModal.Action(R.string.retry) {
                    current?.let { open(it.copy(), false, true, false) }
                },
                ReaderModal.Action(R.string.back),
                dismissOnExternalOpen = true,
            )
        sourceLayout()
    }

    fun canMoveInDocument(delta: Int): Boolean {
        return ready &&
            screen.equals("home") &&
            readerSession != null &&
            (readerSession as ReaderSession).canNavigate(delta)
    }

    fun moveInDocument(delta: Int) {
        if (canMoveInDocument(delta)) readerSession?.navigate(delta)
    }

    fun restoreScroll(view: WebView, x: Float, y: Float) {
        // Restore after the first layout, once per load. Anchors have priority over saved offsets.
        if (current != null && !current!!.fragment.isEmpty()) return
        main.postDelayed(
            Runnable {
                if (view === page || view === code) view.scrollToCss(x, y)
            },
            160,
        )
    }

    @JvmOverloads
    fun savePosition(visit: Boolean = false) {
        val document = current ?: return
        if (!ready) return
        if (readerSession != null && !standalone)
            (readerSession as ReaderSession).savePosition(document)
        readerSession?.documentProgress()?.fraction?.takeIf { it.isFinite() }?.let {
            document.overallProgress = it.coerceIn(0f, 1f)
        }
        if (sourceReady) code?.let { document.codeY = it.scrollY / it.pageScale }
        readerState.persist(document, visit || (readerSession as? ImageReaderSession)?.foreground == false)
        navigation.update(document)
    }

    fun toggleSource() {
        if (
            display.active() || !ready ||
                standalone ||
                readerSession != null && !(readerSession as ReaderSession).sourceAvailable()
        )
            return
        if (sourceOpen) closeSource()
        else {
            sourceOpen = true
            expanded = false
            sourceLayout()
            loadSource(false, false, false)
        }
    }

    fun closeSource() {
        if (standalone) return
        bookmarks.sourceClosed()
        savePosition()
        sourceOpen = false
        expanded = false
        ++sourceEpoch
        sourceBinding = null
        readerState.source.cancel()
        if (finding && searchCode) closeSearch()
        if (code != null) {
            code!!.destroyReaderView()
            code = null
        }
        sourceReady = false
        sourceText = ""
        sourceHtml = ""
        sourceLayout()
    }

    private var sourceWrapped = false
    fun refreshSourceWrap(view: WebView) {
        view.evaluateJavascript("document.body.classList.contains('code-wrap')") { result ->
            if (view !== code && !view.isAttachedToWindow) return@evaluateJavascript
            sourceWrapped = result == "true"
            prefs.edit().putBoolean(CodeLayout.WRAP_PREFERENCE, sourceWrapped).apply()
            if (view !== code) code?.let { CodeLayout.restore(it) }
            sourceLayout()
        }
    }

    internal val webPower = app.reader404.ui.WebViewPower()

    fun syncWebActivity() {
        (readerSession as? PdfReaderSession)?.active(resumed && screen == "home")
        (readerSession as? BookReaderSession)?.searchForeground(resumed && screen == "home")
        val inspector = (readerSession as? BookReaderSession)?.inspector
        val inspectorViews = inspector?.powerViews().orEmpty()
        val views = listOfNotNull(page, code) + inspectorViews
        val active = if (!resumed || screen != "home") emptySet() else if (inspectorViews.isNotEmpty()) {
            setOf(if (inspector!!.showingSource) inspector.source else inspector.rendered)
        } else buildSet {
            if (!sourceOpen || !expanded) page?.let { add(it) }
            if (standalone || sourceOpen) code?.let { add(it) }
        }
        webPower.update(views, active)
    }

    fun sourceLayout() {
        if (display.active() && !standalone && sourceOpen) {
            closeSource()
            return
        }
        syncWebActivity()
        (readerSession as? WebReaderSession)?.refreshFooter()
        val visible = readerSession !is ImageReaderSession && (standalone || sourceOpen)
        workspace.value =
            ReaderWorkspaceState(
                session = readerSession,
                source = code,
                sourceVisible = visible,
                expanded = expanded,
                standalone = standalone,
                sourceReady = sourceReady,
                sourceWrapped = sourceWrapped,
                sourceCaption = s(if (archive) R.string.archive_source else R.string.source),
                showControls = panelsHidden && !display.active(),
                showChrome = !((panelsHidden || display.active()) && screen == "home"),
                searchVisible = finding && !display.active(),
                searchTarget =
                    if (searchCode && readerSession !is PdfReaderSession) R.string.search_code else R.string.search,
                searchWholeDocument = searchWholeDocument,
                searchInCode = searchCode,
                counter = searchCounter(),
                counterDescription =
                    if (query.isNotEmpty() && !busySearch && searchTotal == 0)
                        s(R.string.no_matches)
                    else searchCounter(),
            )
        display.refresh()
    }

    fun expandSource() {
        savePosition()
        expanded = !expanded
        sourceLayout()
    }

    fun searchCounter(): String =
        if (query.isEmpty()) getString(R.string.matches, 0, 0)
        else if (busySearch) s(R.string.wait)
        else getString(R.string.matches, searchCurrent, searchTotal)

    fun loadSource(primary: Boolean, visit: Boolean, restoring: Boolean) {
        val ref = current ?: return
        if (!sourceOpen) return
        val epoch = ++sourceEpoch
        sourceReady = false
        sourceFailure = null

        val pdf = readerSession as? PdfReaderSession
        if (pdf != null) {
            readerState.source.cancel()
            val binding = SourceBinding(-1, epoch, loadEpoch, false, false, false)
            sourceBinding = binding
            if (finding && searchCode) detachFinder()
            code?.destroyReaderView(); code = null
            sourceLayout()
            pdf.pageText { payload, failure ->
                if (!sourceAttached(binding)) return@pageText
                if (payload != null) installSourcePayload(binding, payload)
                else showSourceError(failure, false, false, false)
            }
            return
        }
        val token =
            readerState.source.select(
                SourceRequest(
                    DocumentSnapshot.capture(ref),
                    palette,
                    archive,
                    webAccess,
                ),
                readerState.reading,
            )
        sourceBinding = SourceBinding(token, epoch, loadEpoch, primary, visit, restoring)
        receiveSource(readerState.source.changes.value)
    }

    /** Reuse an attached load, or restore an already ready inspector without loading it twice. */
    fun restoreSourceBookmark() {
        val source = code
        if (sourceReady && source != null) bookmarks.sourceReady(source)
        else if (sourceBinding?.let(::sourceAttached) != true || sourceFailure != null)
            loadSource(standalone, false, true)
    }

    private fun sourceAttached(binding: SourceBinding): Boolean =
        binding.epoch == sourceEpoch &&
            binding.documentEpoch == loadEpoch &&
            sourceOpen &&
            !isDestroyed

    private fun receiveSource(state: SourceLoadState) {
        val binding = sourceBinding ?: return
        if (!sourceAttached(binding) || appliedSourceEpoch == binding.epoch) return
        when (state) {
            is SourceLoadState.Available -> {
                if (state.token != binding.token) return
                installSourcePayload(binding, state.payload)
            }
            is SourceLoadState.Failed -> {
                if (state.token != binding.token) return
                appliedSourceEpoch = binding.epoch
                showSourceError(state.message, binding.primary, binding.visit, binding.restoring)
            }
            else -> Unit
        }
    }

    private fun installSourcePayload(binding: SourceBinding, payload: app.reader404.reader.SourcePayload) {
        if (!sourceAttached(binding)) return
        if (finding && searchCode) detachFinder()
        appliedSourceEpoch = binding.epoch
        sourceText = payload.text
        sourceHtml = payload.html
        sourceReady = false
        code?.destroyReaderView()
        val sourceView = app.reader404.ui.EnergyWebView(this, webPower)
        code = sourceView
        configure(sourceView, true)
        sourceView.webViewClient =
            SourceViewClient(
                payload.rendered,
                Runnable {
                    if (!sourceAttached(binding) || sourceView !== code) return@Runnable
                    sourceReady = true
                    CodeLayout.restore(sourceView) { refreshSourceWrap(sourceView) }
                    if (binding.primary) {
                        ready = true
                        commit(binding.visit)
                        loading = false
                    }
                    restoreScroll(sourceView, 0f, current!!.codeY)
                    main.postDelayed(
                        {
                            if (sourceView === code && sourceAttached(binding))
                                bookmarks.sourceReady(sourceView)
                        },
                        200,
                    )
                    sourceLayout()
                    if (finding && searchCode) attachFinder()
                },
                Runnable {
                    if (sourceAttached(binding) && sourceView === code)
                        showSourceError(
                            R.string.source_error,
                            binding.primary,
                            binding.visit,
                            binding.restoring,
                        )
                },
            )
        sourceLayout()
        sourceView.loadUrl(SourceViewClient.DOCUMENT_URL)
        if (payload.plain) toast(R.string.plain_source)
    }

    fun showSourceError(message: Int, primary: Boolean, visit: Boolean, restoring: Boolean) {
        ++sourceEpoch
        sourceReady = false
        code?.destroyReaderView()
        code = null
        sourceFailure = SourceFailure(message, primary, visit, restoring)
        if (primary) {
            loading = false
            if (restoring) prefs.edit().remove("last").apply()
        }
        sourceLayout()
    }

    fun copySource() {
        if (!sourceReady) return
        try {
            check(sourceText.toByteArray(StandardCharsets.UTF_8).size <= 512 * 1024)
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(
                ClipData.newPlainText(current!!.name, sourceText)
            )
            toast(R.string.copied)
        } catch (e: Exception) {
            message(R.string.copy, R.string.copy_failed)
        }
    }

    fun startSearch(inCode: Boolean) {
        if (inCode && !sourceReady || !inCode && !ready) return
        detachFinder()
        searchCode = inCode || standalone
        searchWholeDocument = true
        finding = true
        setSearchQuery("")
        searchFocusRequest++
        updateHeader()
        attachFinder()
    }

    fun setSearchScope(wholeDocument: Boolean) {
        if (searchWholeDocument == wholeDocument) return
        searchWholeDocument = wholeDocument
        detachFinder()
        attachFinder()
        sourceLayout()
    }

    fun attachFinder() {
        val existing = finder
        if (existing is app.reader404.ui.BookTextSearch && existing.reader === readerSession) {
            existing.pageReady()
            return
        }
        detachFinder()
        if (!finding) return
        val result: TextSearch.Result =
            TextSearch.Result { current: Int, total: Int, busy: Boolean ->
                searchCurrent = current
                searchTotal = total
                busySearch = busy
                updateCounter()
            }
        if (searchCode) {
            if (code == null || !sourceReady) return
            finder = FindController(requireNotNull(code), result, palette.accent)
        } else {
            if (readerSession == null) return
            finder = if (readerSession is PdfReaderSession)
                (readerSession as PdfReaderSession).find(result, searchWholeDocument)
            else (readerSession as ReaderSession).find(result)
        }
        finder!!.query(query)
    }

    fun detachFinder() {
        main.removeCallbacks(searchRun)
        if (finder != null) {
            finder!!.close()
            finder = null
        }
    }

    private fun setSearchQuery(value: String) {
        query = value
        searchInput.syncQuery(value)
    }

    fun editSearch(value: String) {
        if (finding && value != query) changeSearch(value)
    }

    fun changeSearch(value: String) {
        setSearchQuery(value)
        main.removeCallbacks(searchRun)
        if (finder != null) {
            busySearch = query.isNotEmpty()
            finder?.query(query)
        }
        updateCounter()
    }

    fun updateCounter() {
        updateHeader()
    }

    fun closeSearch() {
        finding = false
        setSearchQuery("")
        detachFinder()
        dismissKeyboard()
        updateHeader()
    }

    fun hidePanels(hidden: Boolean) {
        panelsHidden = hidden
        updateHeader()
        sourceLayout()
    }

    fun showFolders() {
        if (folderTree == DeviceStorage.ROOT && !DeviceStorage.granted(this)) folderTree = ""
        folderLibrary.show()
    }

    fun invalidateFolders() = readerState.folders.invalidate()

    fun openEntry(entry: StorageAccess.Entry) {
        if (entry.directory) {
            folderPath = if (folderPath.isEmpty()) entry.name else folderPath + "/" + entry.name
            showScreen("folders")
        } else {
            val location = FolderLocation(folderTree, folderPath)
            val page = readerState.folders.current
            lifecycleScope.launch {
                val ref =
                    readerState.library.document(entry.uri.toString())?.restore()
                        ?: DocRef(entry.uri.toString())
                if (
                    screen != "folders" ||
                        readerState.folders.current !== page ||
                        folderTree != location.tree ||
                        folderPath != location.path
                )
                    return@launch
                ref.name = entry.name
                ref.mime = entry.mime
                ref.tree = location.tree
                ref.path =
                    if (location.path.isEmpty()) entry.name else location.path + "/" + entry.name
                returnScreen = "folders"
                open(ref, true, true, false)
            }
        }
    }

    fun upFolder() {
        if (folderPath.isEmpty())
            folderTree =
                if (folderTree.startsWith("file:") && DeviceStorage.granted(this))
                    DeviceStorage.ROOT
                else ""
        else folderPath = SafePaths.parent(folderPath)
        showScreen("folders")
    }

    val auxiliary: ArrayDeque<String> = ArrayDeque<String>()

    fun openAux(target: String) {
        savePosition()
        auxiliary.addLast(screen)
        if (target == "settings") formatSettings = false
        showScreen(target)
    }

    fun openFormatSettings() {
        if (screen != "settings") openAux("settings")
        formatSettings = true
        updateHeader()
    }

    fun leaveAux() {
        if (screen == "settings" && formatSettings) {
            formatSettings = false
            updateHeader()
            return
        }
        if (screen.equals("settings")) applySettings()
        val target = if (auxiliary.isEmpty()) "home" else auxiliary.removeLast()
        showScreen(target)
    }

    fun imagePreloadLabel(): String? {
        val n: Int = ImageSettings.preload(prefs)
        return if (n == 0) s(R.string.image_preload_none)
        else getString(R.string.image_preload_screens, n)
    }

    fun ocrQualityDialog() {
        val profiles = OcrProfile.entries.toTypedArray()
        ReaderChoices.show(
            this,
            R.string.ocr_quality,
            arrayOf<String>(s(R.string.ocr_fast), s(R.string.ocr_best)),
            OcrProfile.selected(prefs).ordinal,
            IntConsumer { index: Int ->
                val selected = profiles[index]
                prefs.edit().putString("ocr_profile", selected.id).apply()
                if (readerSession is PdfReaderSession)
                    (readerSession as PdfReaderSession).ocrProfileChanged(selected)
            },
        )
    }

    fun clearOcrCache() {
        if (readerSession is PdfReaderSession) (readerSession as PdfReaderSession).cancelOcr()
        val app = getApplicationContext()
        io.execute(
            Runnable {
                try {
                    OcrCache.clear(app)
                    val portableSaved=kotlinx.coroutines.runBlocking {readerState.library.clearPortableOcr()}
                    main.post(
                        Runnable {
                            if (isDestroyed()) return@Runnable
                            if (readerSession is PdfReaderSession)
                                (readerSession as PdfReaderSession).refreshOcr()
                            toast(if(portableSaved) R.string.ocr_cleared else R.string.portable_error)
                        }
                    )
                } catch (e: RuntimeException) {
                    main.post(
                        Runnable {
                            if (!isDestroyed()) toast(R.string.ocr_error)
                        }
                    )
                }
            }
        )
    }

    fun showLicenses() {
        val assets = applicationContext.assets
        lifecycleScope.launch {
            try {
                val notice =
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        listOf(
                                "READER",
                                "PDF",
                                "OCR",
                                "CHM",
                                "EBOOKS",
                                "MOBI",
                                "DJVU",
                                "IMAGES",
                                "VIDEO",
                                "WORD",
                                "OFFICE",
                                "COMICS",
                                "ZIM",
                                "MARKDOWN",
                            )
                            .joinToString("\n\n") { name ->
                                String(
                                    TextCodec.read(
                                        assets.open("NOTICE_$name.txt"),
                                        2 * 1024 * 1024,
                                    ),
                                    StandardCharsets.UTF_8,
                                )
                            }
                    }
                prompt =
                    ReaderModal.Text(
                        s(R.string.pdf_licenses),
                        notice,
                        copyText = {
                            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                .setPrimaryClip(
                                    ClipData.newPlainText(s(R.string.pdf_licenses), notice)
                                )
                        },
                    )
            } catch (_: IOException) {
                toast(R.string.open_error)
            }
        }
    }

    fun setBooleanPreference(key: String, on: Boolean, reload: Boolean) {
        if (key == WebAccess.LOCAL && on && Build.VERSION.SDK_INT >= 37 && !WebAccess.granted(this)) {
            val permission = android.Manifest.permission.ACCESS_LOCAL_NETWORK
            if (shouldShowRequestPermissionRationale(permission)) {
                confirm(s(R.string.local_network), s(R.string.local_network_desc), R.string.local_network_allow) {
                    localPermission.launch(permission)
                }
            } else {
                localPermission.launch(permission)
            }
            return
        }
        savePosition()
        prefs.edit().putBoolean(key, on).apply()
        if (reload) {
            settingsReload = true
            syncNetworkPolicy()
            ++loadEpoch
            ++sourceEpoch
            openingToken = readerState.opening.cancel()
            sourceBinding = null
            readerState.source.cancel()
            detachFinder()
            closeReader()
        }
    }

    fun applySettings() {
        if (pendingRemote.isNotEmpty() && webAccess.allows(pendingRemote.toUri())) {
            val remote = pendingRemote
            val external = pendingRemoteExternal
            pendingRemote = ""
            pendingRemoteExternal = false
            settingsReload = false
            openUri(Uri.parse(remote), "text/html", external)
            return
        }
        pendingRemote = ""
        pendingRemoteExternal = false
        if (settingsReload && current != null) {
            settingsReload = false
            if (!pendingOpening()) open(current!!.copy(), false, false, false)
        }
    }

    internal fun pendingOpening(): Boolean {
        val pending = readerState.opening.changes.value
        return readerState.positionLookup != null || pending is OpeningState.Loading || pending is OpeningState.Available
    }

    private fun syncNetworkPolicy() {
        server.access = webAccess
        ServiceWorkerController.getInstance().serviceWorkerWebSettings
            .setBlockNetworkLoads(!server.access.enabled)
    }

    /** File commands invalidate retained engines even when their reader is behind the folder list. */
    fun refreshChangedDocument(): Boolean {
        val document = readerState.reading ?: return false
        if (!document.needsReload || current == null) return false
        if (!pendingOpening()) reloadCurrentDocument()
        return true
    }

    private fun reloadCurrentDocument() {
        savePosition()
        val ref = current ?: return
        val snapshot = DocumentSnapshot.capture(ref)
        val canonical = readerState.reading?.canonical(snapshot) ?: snapshot
        open(canonical.restore(), false, false, true)
    }

    fun applyTheme() {
        savePosition()
        syncNetworkPolicy()
        dark = isDark()
        setTheme(if (dark) R.style.AppThemeDark else R.style.AppTheme)
        detachFinder()
        closeReader()
        if (code != null) {
            code!!.destroyReaderView()
            code = null
        }
        invalidateFolders()
        ready = false
        val ref = if (current == null) null else current!!.copy()
        val destination = screen
        build()
        if (ref != null && !restoreReading()) open(ref, false, false, false)
        showScreen(destination)
        settingsReload = false
    }

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (focused) display.systemBars()
    }

    fun confirmResetProgress(all: Boolean) {
        confirm(
            s(if (all) R.string.reset_all_progress else R.string.reset_document_progress),
            s(
                if (all) R.string.reset_all_progress_question
                else R.string.reset_document_progress_question
            ),
            R.string.clear,
            Runnable { resetProgress(all) },
        )
    }

    fun resetProgress(all: Boolean) {
        if (!all && current == null) return
        val id = if (all) null else current!!.id()
        val lookup = readerState.positionLookup?.takeIf { it.document.restore().affectedByProgressReset(id) }
        if (lookup != null) {
            ++lookupGeneration
            readerState.cancelPositionLookup()
        }
        savePosition()
        val resetCurrent: Boolean = current != null && (!all || current!!.readingDocument())
        if (resetCurrent) {
            main.removeCallbacks(persist)
            closeReader()
            readerState.clearPlaybackProgress(current!!.id())
            if (code != null) {
                WrapTransition.cancel(requireNotNull(code))
                code!!.destroyReaderView()
                code = null
            }
            sourceReady = false
            current!!.clearProgress()
        }
        for (entry in navigation.entries) if (
            if (all) entry.readingDocument()
            else current != null && entry.id().equals(current!!.id())
        )
            entry.clearProgress()
        val document = current?.copy()
        val epoch = loadEpoch
        if (resetCurrent) {
            ready = false
            readerState.remember(requireNotNull(document))
        }
        val cleared = readerState.resetProgress(id)
        if (lookup != null)
            awaitPosition(readerState.lookupPosition(lookup.document, lookup.fragment, lookup.external, cleared))
        lifecycleScope.launch {
            cleared.await()
            if (resetCurrent && epoch == loadEpoch && document != null) {
                readerState.persist(document)
                navigation.update(document)
                if (screen == "settings") settingsReload = true
                else if (!pendingOpening()) open(document, false, false, true)
            }
            toast(R.string.progress_reset)
        }
    }

    private fun handleBack(): Boolean {
        if (prompt != null) {
            dismissPrompt()
            return true
        }
        if (menuExpanded) {
            menuExpanded = false
            return true
        }
        if (dialogs.dismissLast()) return true
        if (screen.equals("settings") || screen.equals("help")) {
            leaveAux()
            return true
        }
        if (screen == "folders" && folderLibrary.selectedCount > 0) {
            folderLibrary.clearSelection()
            return true
        }
        if (listFilter.back()) return true
        // Library tabs are destinations, not another entry in the reading history.
        if (screen != "home") return false
        if (readerSession != null && (readerSession as ReaderSession).dismissTransientUI())
            return true
        ++lookupGeneration
        val cancelledLookup = readerState.cancelPositionLookup()
        if (readerSession?.cancelNavigation() == true) return true
        if (cancelledLookup || readerState.opening.changes.value !is OpeningState.Idle) {
            openingToken = readerState.opening.cancel()
            loading = false
            if (current != null && (readerSession == null || readerState.reading?.needsReload == true)) {
                settingsReload = false
                reloadCurrentDocument()
            }
            updateHeader()
            return true
        }
        if (finding) {
            closeSearch()
            return true
        }
        if (!standalone && sourceOpen) {
            closeSource()
            return true
        }
        if (display.active()) {
            display.set(false)
            return true
        }
        if (panelsHidden) {
            hidePanels(false)
            return true
        }
        if (readerSession?.dismissOverview() == true) return true
        if (!returnScreen.isEmpty()) {
            val previous = returnScreen
            returnScreen = ""
            showScreen(previous)
            return true
        }
        return false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        savePosition()
        outState.putString("current", if (current == null) "" else current!!.id())
        outState.putString("screen", screen)
        outState.putBoolean("attachFolder", attachFolder)
        outState.putString("pendingRemote", pendingRemote)
        outState.putBoolean("pendingRemoteExternal", pendingRemoteExternal)
        outState.putBoolean("settingsReload", settingsReload)
        outState.putBoolean("formatSettings", formatSettings)
        outState.putStringArrayList("auxiliary", ArrayList(auxiliary))
        if (screen == "folders") folderLibrary.save()
        if (screen == "history") historyList.save()
        if (screen == "bookmarks") bookmarkLibrary.save()
        outState.putBoolean("source", sourceOpen)
        outState.putBoolean("expanded", expanded)
        outState.putBoolean("hidden", panelsHidden)
        outState.putBoolean("fullscreen", display.full)
        outState.putBoolean("finding", finding)
        outState.putBoolean("searchCode", searchCode)
        outState.putBoolean("searchWholeDocument", searchWholeDocument)
        // An IME edit may arrive immediately before saving, ahead of the search collector.
        outState.putString("query", searchInput.text.toString())
        outState.putString("bookmarkBook", bookmarkLibrary.document)
        outState.putString("tree", folderTree)
        outState.putString("path", folderPath)
        listFilter.save(outState)
        outState.putString("return", returnScreen)
        navigation.save(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (prefs.getBoolean(WebAccess.LOCAL, false) && !WebAccess.granted(this)) {
            setBooleanPreference(WebAccess.LOCAL, false, true)
            if (screen != "settings") applySettings()
        }
        screenControls.foreground(true)
        syncWebActivity()
        val grant: Boolean = DeviceStorage.granted(this)
        if (grant != deviceAccess) {
            deviceAccess = grant
            storage.invalidate()
            DirectoryIndex.invalidate()
            invalidateFolders()
            if (
                !grant && (folderTree.startsWith("file:") || folderTree.equals(DeviceStorage.ROOT))
            ) {
                folderTree = ""
                folderPath = ""
            }
            if (screen.equals("folders") || screen.equals("settings")) showScreen(screen)
        }
        if (readerSession is ImageReaderSession)
            (readerSession as ImageReaderSession).active(screen.equals("home"))
    }

    override fun onPause() {
        resumed = false
        screenControls.foreground(false)
        syncWebActivity()
        if (readerSession is ImageReaderSession) (readerSession as ImageReaderSession).active(false)
        super.onPause()
    }

    override fun onStop() {
        savePosition()
        if (readerSession is ImageReaderSession) (readerSession as ImageReaderSession).active(false)
        super.onStop()
    }

    override fun onDestroy() {
        screenControls.close()
        ++loadEpoch
        ++sourceEpoch
        main.removeCallbacksAndMessages(null)
        sourceBinding = null
        server.missingLocal = null
        if (::fileActions.isInitialized) fileActions.close()
        io.shutdownNow()
        closeReader()
        code?.destroyReaderView()
        webPower.update(emptyList(), emptySet())
        super.onDestroy()
    }

    companion object {
        @JvmStatic
        fun sameDocument(a: Uri, b: Uri): Boolean {
            return a.buildUpon().fragment(null).build().equals(b.buildUpon().fragment(null).build())
        }
    }
}
