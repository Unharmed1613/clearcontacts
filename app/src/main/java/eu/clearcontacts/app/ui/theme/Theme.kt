package eu.clearcontacts.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection

/** The color names of this app's screens; the values come from the scheme all clear apps share, in ClearScheme.kt. */
data class ClearColors(
    /** Page background. */
    val page: Color,
    /** Cards, lists, form. */
    val raised: Color,
    /** Tracks of switches and progress bars. */
    val soft: Color,
    /** Side buttons and the circles behind initials: there are many of them, so they are not blue. */
    val quiet: Color,
    /** A card that stands out, such as today's birthdays. */
    val active: Color,
    /** Small things that are on or stand out. */
    val tint: Color,
    /** (+) and main buttons. */
    val action: Color,
    /** Text on [action]. */
    val onAction: Color,
    /** Names and headings. */
    val heading: Color,
    /** Additional details. */
    val body: Color,
    /** Icons and links. */
    val mark: Color,
    /** Errors and destructive actions. */
    val error: Color,
)

private fun ColorScheme.toClearColors(raised: Color) = ClearColors(
    page = background, raised = raised, soft = surfaceContainerHighest, quiet = secondaryContainer, active = primaryContainer,
    tint = tertiaryContainer, action = primary, onAction = onPrimary, heading = onSurface, body = onSurfaceVariant,
    mark = tertiary, error = error,
)

private val Light = ClearLight.toClearColors(raised = ClearLight.surfaceContainerLowest)
private val Dark = ClearDark.toClearColors(raised = ClearDark.surfaceContainerHigh)

val LocalClearColors = staticCompositionLocalOf { Light }

/** Shortcut to the current [ClearColors]. */
val clearColors: ClearColors
    @Composable @ReadOnlyComposable get() = LocalClearColors.current

/**
 * A text without letters, such as a phone number, reads from left to right in Arabic too. Otherwise its groups would
 * stand in reverse order, with the plus sign at the end.
 */
private val AppTypography = Typography().run {
    fun TextStyle.numbersInOrder() = copy(textDirection = TextDirection.ContentOrLtr)
    copy(
        displayLarge = displayLarge.numbersInOrder(), displayMedium = displayMedium.numbersInOrder(), displaySmall = displaySmall.numbersInOrder(),
        headlineLarge = headlineLarge.numbersInOrder(), headlineMedium = headlineMedium.numbersInOrder(), headlineSmall = headlineSmall.numbersInOrder(),
        titleLarge = titleLarge.numbersInOrder(), titleMedium = titleMedium.numbersInOrder(), titleSmall = titleSmall.numbersInOrder(),
        bodyLarge = bodyLarge.numbersInOrder(), bodyMedium = bodyMedium.numbersInOrder(), bodySmall = bodySmall.numbersInOrder(),
        labelLarge = labelLarge.numbersInOrder(), labelMedium = labelMedium.numbersInOrder(), labelSmall = labelSmall.numbersInOrder(),
    )
}

/** Light or dark after the phone; system font. */
@Composable
fun ClearContactsTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalClearColors provides if (darkTheme) Dark else Light) {
        MaterialTheme(colorScheme = if (darkTheme) ClearDark else ClearLight, typography = AppTypography, content = content)
    }
}
