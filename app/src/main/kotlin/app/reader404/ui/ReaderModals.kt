package app.reader404.ui

import app.reader404.R

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

internal sealed interface ReaderModal {
    data class Number(
        val title: String,
        val initial: Int,
        val maximum: Int,
        val select: (Int) -> Unit,
    ) : ReaderModal

    data class Ocr(val description: String, val start: (Boolean) -> Unit) : ReaderModal

    data class Text(
        val title: String,
        val text: String,
        val dismissOnCopy: Boolean = false,
        val copyText: () -> Unit,
    ) : ReaderModal

    data class Action(val label: Int, val run: Runnable = Runnable {})

    data class Message(
        val title: String,
        val message: String,
        val positive: Action,
        val negative: Action? = null,
        val neutral: Action? = null,
        val dismissOnExternalOpen: Boolean = false,
    ) : ReaderModal {
        fun activate(label: Int): Boolean {
            val action =
                listOfNotNull(positive, negative, neutral).firstOrNull { it.label == label }
                    ?: return false
            action.run.run()
            return true
        }
    }

    class Password(val title: String, val description: String, private val open: (String) -> Unit) :
        ReaderModal {
        fun submit(value: String) = open(value)
    }
}

@Composable
internal fun ReaderModalContent(modal: ReaderModal?, dismiss: () -> Unit) {
    when (modal) {
        is ReaderModal.Message ->
            AlertDialog(
                onDismissRequest = dismiss,
                title = { if (modal.title.isNotEmpty()) Text(modal.title) },
                text = { Text(modal.message) },
                confirmButton = {
                    TextButton({
                        dismiss()
                        modal.positive.run.run()
                    }) {
                        Text(stringResource(modal.positive.label))
                    }
                },
                dismissButton = {
                    Row {
                        modal.neutral?.let { action ->
                            TextButton({
                                dismiss()
                                action.run.run()
                            }) {
                                Text(stringResource(action.label))
                            }
                        }
                        modal.negative?.let { action ->
                            TextButton({
                                dismiss()
                                action.run.run()
                            }) {
                                Text(stringResource(action.label))
                            }
                        }
                    }
                },
            )
        is ReaderModal.Password -> {
            val password = remember(modal) { TextFieldState() }
            AlertDialog(
                onDismissRequest = dismiss,
                title = { Text(modal.title) },
                text = {
                    Column {
                        Text(modal.description)
                        OutlinedSecureTextField(
                            state = password,
                            modifier = Modifier.testTag("pdf-password"),
                            label = { Text(modal.title) },
                            textObfuscationMode = TextObfuscationMode.Hidden,
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        {
                            val value = password.text.toString()
                            password.edit { replace(0, length, "") }
                            dismiss()
                            modal.submit(value)
                        },
                        Modifier.testTag("pdf-password-open"),
                    ) {
                        Text(stringResource(R.string.open_file))
                    }
                },
                dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.cancel)) } },
            )
        }
        is ReaderModal.Number -> {
            var input by
                remember(modal) {
                    val text = modal.initial.toString()
                    mutableStateOf(TextFieldValue(text, TextRange(0, text.length)))
                }
            var invalid by remember(modal) { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = dismiss,
                title = { Text(modal.title) },
                text = {
                    OutlinedTextField(
                        input,
                        {
                            input = it
                            invalid = false
                        },
                        singleLine = true,
                        label = { Text(modal.title) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        isError = invalid,
                        supportingText = {
                            if (invalid)
                                Text(stringResource(R.string.pdf_page_range, modal.maximum))
                        },
                        modifier = Modifier.testTag("reader-page-number"),
                    )
                },
                confirmButton = {
                    TextButton(
                        {
                            val page = input.text.toIntOrNull()
                            if (page == null || page !in 1..modal.maximum) invalid = true
                            else {
                                dismiss()
                                modal.select(page - 1)
                            }
                        },
                        Modifier.testTag("reader-page-go"),
                    ) {
                        Text(stringResource(R.string.pdf_go))
                    }
                },
                dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.cancel)) } },
            )
        }
        is ReaderModal.Ocr -> {
            var skip by remember(modal) { mutableStateOf(true) }
            AlertDialog(
                onDismissRequest = dismiss,
                title = { Text(stringResource(R.string.ocr_document)) },
                text = {
                    Column {
                        Text(modal.description)
                        Row(Modifier.fillMaxWidth().clickable { skip = !skip }) {
                            Checkbox(skip, { skip = it }, Modifier.testTag("ocr-skip"))
                            Text(
                                stringResource(R.string.ocr_skip_ready),
                                Modifier.padding(top = 12.dp),
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        {
                            dismiss()
                            modal.start(skip)
                        },
                        Modifier.testTag("ocr-start"),
                    ) {
                        Text(stringResource(R.string.ocr_start))
                    }
                },
                dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.cancel)) } },
            )
        }
        is ReaderModal.Text -> {
            // Bound each text layout, including a page containing one very long logical line.
            val chunks = remember(modal) { textChunks(modal.text) }
            AlertDialog(
                onDismissRequest = dismiss,
                title = { Text(modal.title) },
                text = {
                    SelectionContainer {
                        LazyColumn(Modifier.heightIn(max = 440.dp).testTag("reader-page-text")) {
                            items(chunks) { Text(it, style = MaterialTheme.typography.bodyLarge) }
                        }
                    }
                },
                confirmButton = { TextButton(dismiss) { Text(stringResource(R.string.close)) } },
                dismissButton = {
                    TextButton(
                        {
                            if (modal.dismissOnCopy) dismiss()
                            modal.copyText()
                        },
                        Modifier.testTag("reader-copy-text"),
                    ) {
                        Text(stringResource(R.string.pdf_copy_text))
                    }
                },
            )
        }
        null -> Unit
    }
}

/** Keep UTF-16 surrogate pairs intact at the bounded paragraph layout boundary. */
internal fun textChunks(text: String): List<String> = buildList {
    var start = 0
    while (start < text.length) {
        var end = minOf(start + 4096, text.length)
        if (end < text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate())
            end--
        add(text.substring(start, end))
        start = end
    }
}
