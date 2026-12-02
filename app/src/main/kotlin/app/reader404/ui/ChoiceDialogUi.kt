package app.reader404.ui

import app.reader404.R

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.util.function.IntConsumer

internal object ReaderChoices {
    @JvmStatic
    fun show(
        context: Context,
        title: Int,
        labels: Array<String>,
        selected: Int,
        onChoice: IntConsumer,
    ) {
        ReaderDialogHost.show(context) { dismiss ->
            ReaderChoiceDialog(
                context.getString(title),
                labels.toList(),
                selected,
                onChoice = {
                    dismiss()
                    onChoice.accept(it)
                },
                onDismiss = dismiss,
            )
        }
    }
}

@Composable
internal fun ReaderChoiceDialog(
    title: String,
    labels: List<String>,
    selected: Int,
    onChoice: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var completed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                Modifier.selectableGroup()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                labels.forEachIndexed { index, label ->
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .selectable(
                                index == selected,
                                role = Role.RadioButton,
                                onClick = {
                                    if (!completed) {
                                        completed = true
                                        onChoice(index)
                                    }
                                },
                            )
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = index == selected, onClick = null)
                        Text(label, Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
