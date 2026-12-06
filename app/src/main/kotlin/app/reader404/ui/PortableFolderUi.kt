package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.library.PortableFolderInfo
import app.reader404.library.ReaderDataLocation
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal object PortableFolderUi {
    fun show(app: MainActivity) = ReaderDialogHost.show(app) { dismiss ->
        val library=app.libraryState.library
        val scope=rememberCoroutineScope()
        val status by library.portable.status.collectAsState()
        val internal=ReaderDataLocation.selected(app.prefs)==ReaderDataLocation.INTERNAL
        var info by remember {mutableStateOf<PortableFolderInfo?>(null)}
        var loaded by remember {mutableStateOf(false)}
        var applying by remember {mutableStateOf(false)}
        var saving by remember {mutableStateOf(false)}
        var failure by remember {mutableStateOf(false)}
        LaunchedEffect(status) {
            try {info=library.portableFolderInfo()} catch(_:Exception) {failure=true}
            loaded=true
        }
        AlertDialog(onDismissRequest=dismiss,title={Text(stringResource(R.string.portable_folder))},text={
            Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text(stringResource(if(internal) R.string.reader_data_internal_help else R.string.portable_folder_help))
                if(failure) Text(stringResource(R.string.portable_error))
                info?.let {folder ->
                    Text(folder.label,style=MaterialTheme.typography.titleMedium)
                    Text(stringResource(when(folder.status.phase) {
                        "error" -> R.string.portable_error
                        "unavailable" -> R.string.portable_unavailable
                        "pending","saving" -> R.string.portable_pending
                        "saved" -> R.string.portable_saved
                        "internal" -> R.string.reader_data_internal_saved
                        else -> R.string.portable_ready
                    }))
                    if(folder.status.phase=="error" && folder.status.detail.isNotEmpty())
                        Text(folder.status.detail,style=MaterialTheme.typography.bodySmall)
                    Button(enabled=!saving,onClick={scope.launch {
                        saving=true
                        try {library.savePortableFolder();info=library.portableFolderInfo()}
                        catch(_:Exception) {failure=true}
                        finally {saving=false}
                    }}) {Text(stringResource(if(internal) R.string.reader_data_internal_save else R.string.portable_save))}
                    OutlinedButton(enabled=folder.profile!=null && !saving,onClick={applying=true}) {
                        Text(stringResource(R.string.portable_apply_profile))
                    }
                } ?: if(loaded) Text(stringResource(R.string.portable_choose_folder))
                else CircularProgressIndicator(Modifier.size(24.dp))
            }
        },confirmButton={TextButton(onClick=dismiss) {Text(stringResource(android.R.string.ok))}})
        if(applying) AlertDialog(onDismissRequest={applying=false},title={Text(stringResource(R.string.portable_apply_profile))},
            text={Text(stringResource(R.string.portable_apply_question))},
            confirmButton={TextButton(onClick={scope.launch {
                info?.profile?.let {library.applyPortableProfile(it)}
                app.screenControls.change(ReaderScreen.Options(
                    app.prefs.getBoolean(ReaderScreen.SYSTEM,true),app.prefs.getInt(ReaderScreen.PERCENT,50),
                    app.prefs.getBoolean(ReaderScreen.GESTURE,false),app.prefs.getInt(ReaderScreen.AWAKE,5)))
                applying=false;dismiss();app.applyTheme()
            }}) {Text(stringResource(R.string.spread_apply))}},
            dismissButton={TextButton(onClick={applying=false}) {Text(stringResource(R.string.cancel))}})
    }
}
