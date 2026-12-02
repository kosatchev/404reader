package app.reader404.ui

import app.reader404.R
import app.reader404.reader.AppPalette

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun WelcomeContent(openFile: () -> Unit, addFolder: () -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 28.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        item("welcome") {
            Column {
                Image(
                    painterResource(R.drawable.ic_launcher_foreground),
                    null,
                    Modifier.size(80.dp)
                        .background(
                            Color(AppPalette.LAUNCHER_BACKGROUND),
                            RoundedCornerShape(22.dp),
                        ),
                )
                Text(
                    "404reader",
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 14.sp,
                    letterSpacing = 1.68.sp,
                )
                Text(
                    stringResource(R.string.welcome),
                    Modifier.padding(top = 16.dp, bottom = 12.dp),
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    stringResource(R.string.welcome_body),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 17.sp,
                )
                Spacer(Modifier.height(28.dp))
                Button(openFile, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.open_file))
                }
                OutlinedButton(addFolder, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.add_folder))
                }
                Text(
                    stringResource(R.string.formats),
                    Modifier.padding(top = 24.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
internal fun HelpContent() {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 24.dp, top = 24.dp, end = 24.dp, bottom = 32.dp),
    ) {
        item("title") {
            Text(
                "404reader",
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
        item("tagline") {
            Text(
                stringResource(R.string.tagline),
                Modifier.padding(top = 6.dp, bottom = 24.dp),
                color = MaterialTheme.colorScheme.primary,
                fontSize = 16.sp,
            )
        }
        item("help") {
            SelectionContainer {
                Text(
                    stringResource(R.string.help_body),
                    color = MaterialTheme.colorScheme.onBackground,
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                )
            }
        }
    }
}
