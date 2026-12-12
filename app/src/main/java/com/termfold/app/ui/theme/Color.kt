package com.termfold.app.ui.theme

import androidx.compose.ui.graphics.Color

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import com.termfold.app.shell.ShellTheme

// One immutable set per theme. Snapshot reads invalidate only the places using these colours.
val Palette by derivedStateOf { AppPalette(ShellTheme.current.value) }

class AppPalette(theme: ShellTheme.Theme) {
    val Bg = Color(theme.background)
    val Text = Color(theme.foreground)
    private fun tone(amount: Float) = lerp(Bg, Text, amount)
    private val black = theme.id == "amoled"
    val Card = if (black) Bg else tone(.045f)
    val CardPressed = tone(.14f)
    val NavBg = Bg
    val Field = if (black) Bg else tone(.08f)
    val Border = tone(.26f)
    val BorderSoft = tone(.15f)
    val Accent = when (theme.id) {
        "dracula" -> Color(theme.ansi[4])
        "solarized-dark" -> Color(theme.ansi[6])
        "nord" -> Color(theme.ansi[6])
        "light" -> Color(0xFFAA3D00)
        else -> Color(theme.cursor)
    }
    val AccentSoft = Accent.copy(alpha = .13f)
    val TextDim = tone(.84f)
    val TextFaint = tone(.72f)
    val OnAccent = if (Accent.luminance() > .179f) Color.Black else Color.White
    val Green = Color(theme.ansi[2])
    val Purple = Color(theme.ansi[5])
    val Blue = Color(theme.ansi[4])
    val Yellow = Color(theme.ansi[3])
    val Pink = Color(theme.ansi[if (theme.light) 1 else 9])
    val FolderTints = listOf(Accent, Blue, Green, Yellow, Purple, Pink)
    val TermOut = Text
}

/** Maps a stored tint index onto the palette, tolerating stale indices. */
fun folderTint(index: Int): Color =
    Palette.FolderTints[index.mod(Palette.FolderTints.size)]
