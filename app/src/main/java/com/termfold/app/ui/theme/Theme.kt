package com.termfold.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val Square = androidx.compose.foundation.shape.CutCornerShape(0)

@Composable
fun TermFoldTheme(content: @Composable () -> Unit) {
    val light = com.termfold.app.shell.ShellTheme.current.value.light
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.SideEffect {
        val window = (view.context as? android.app.Activity)?.window ?: return@SideEffect
        androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }
    val colors = androidx.compose.runtime.remember(Palette) {
        val base = if (light) androidx.compose.material3.lightColorScheme() else darkColorScheme()
        base.copy(
            primary = Palette.Accent, onPrimary = Palette.OnAccent,
            secondary = Palette.Accent, onSecondary = Palette.OnAccent,
            background = Palette.Bg, onBackground = Palette.Text,
            surface = Palette.Card, onSurface = Palette.Text,
            surfaceVariant = Palette.Field, onSurfaceVariant = Palette.TextDim,
            surfaceContainer = Palette.Card, surfaceContainerHigh = Palette.Card,
            surfaceContainerHighest = Palette.CardPressed, surfaceTint = Palette.Card,
            outline = Palette.Border, outlineVariant = Palette.BorderSoft, error = Palette.Pink,
        )
    }
    MaterialTheme(
        colorScheme = colors,
        typography = TermFoldTypography,
        shapes = androidx.compose.material3.Shapes(
            extraSmall = Square, small = Square, medium = Square, large = Square, extraLarge = Square,
        ),
        content = content,
    )
}
