package app.reader404.ui

import app.reader404.reader.AppPalette

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

@Composable
internal fun ReaderTheme(palette: AppPalette, content: @Composable () -> Unit) {
    val colors = if (palette.dark()) darkColorScheme() else lightColorScheme()
    MaterialTheme(
        colorScheme =
            colors.copy(
                primary = Color(palette.accent),
                onPrimary = Color(palette.background),
                primaryContainer = Color(palette.accentContainer),
                onPrimaryContainer = Color(palette.foreground),
                background = Color(palette.background),
                onBackground = Color(palette.foreground),
                surface = Color(palette.surface),
                onSurface = Color(palette.foreground),
                onSurfaceVariant = Color(palette.muted),
                outline = Color(palette.outline),
                secondary = Color(palette.accent),
                onSecondary = Color(palette.background),
                secondaryContainer = Color(palette.accentContainer),
                onSecondaryContainer = Color(palette.foreground),
                tertiary = Color(palette.muted),
                onTertiary = Color(palette.background),
                tertiaryContainer = Color(palette.hintSurface),
                onTertiaryContainer = Color(palette.foreground),
                inverseSurface =
                    Color(
                        if (palette.dark()) AppPalette.forMode(false).surface
                        else AppPalette.forMode(true).surface
                    ),
                inverseOnSurface =
                    Color(
                        if (palette.dark()) AppPalette.forMode(false).foreground
                        else AppPalette.forMode(true).foreground
                    ),
                inversePrimary =
                    Color(
                        if (palette.dark()) AppPalette.forMode(false).accent
                        else AppPalette.forMode(true).accent
                    ),
                surfaceTint = Color(palette.accent),
                surfaceDim = Color(palette.background),
                surfaceBright = Color(palette.surface),
                surfaceContainerLowest = Color(palette.background),
                surfaceContainerLow = Color(palette.surface),
                surfaceContainer = Color(palette.surface),
                surfaceContainerHigh = Color(palette.hintSurface),
                surfaceContainerHighest = Color(palette.hintSurface),
            ),
        content = {
            CompositionLocalProvider(LocalContentColor provides Color(palette.foreground)) {
                content()
            }
        },
    )
}
