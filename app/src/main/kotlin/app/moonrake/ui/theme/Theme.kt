package app.moonrake.ui.theme

import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider

private val Colors = darkColorScheme(
    primary = Ink.Silver, onPrimary = Ink.Night, primaryContainer = Ink.Raised, onPrimaryContainer = Ink.Text,
    secondary = Ink.Silver, onSecondary = Ink.Night, secondaryContainer = Ink.Raised, onSecondaryContainer = Ink.Text,
    tertiary = Ink.Amber, onTertiary = Ink.Night, error = Ink.Red, onError = Ink.Night,
    background = Ink.Night, onBackground = Ink.Text, surface = Ink.Night, onSurface = Ink.Text, surfaceVariant = Ink.Raised, onSurfaceVariant = Ink.Dim,
    surfaceContainerLowest = Ink.Night, surfaceContainerLow = Ink.Surface, surfaceContainer = Ink.Surface, surfaceContainerHigh = Ink.Raised, surfaceContainerHighest = Ink.Raised,
    outline = Ink.Dim, outlineVariant = Ink.Line,
)

private val Texts = Typography(
    displayLarge = Type.Huge, displayMedium = Type.Huge, displaySmall = Type.Figure, headlineLarge = Type.Figure, headlineMedium = Type.Heading, headlineSmall = Type.Heading,
    titleLarge = Type.Heading, titleMedium = Type.Value, titleSmall = Type.Value, bodyLarge = Type.Body, bodyMedium = Type.Body, bodySmall = Type.Small,
    labelLarge = Type.Button, labelMedium = Type.Small, labelSmall = Type.Tab,
)

@Composable
fun MoonrakeTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Colors, typography = Texts) {
    CompositionLocalProvider(
        LocalContentColor provides Ink.Text,
        LocalTextStyle provides Type.Body,
        LocalTextSelectionColors provides TextSelectionColors(handleColor = Ink.Silver, backgroundColor = Ink.Silver.copy(alpha = 0.3f)),
        content = content,
    )
}
