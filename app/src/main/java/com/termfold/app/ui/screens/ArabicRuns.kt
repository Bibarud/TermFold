package com.termfold.app.ui.screens

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import com.termux.terminal.TextStyle
import com.termux.terminal.WcWidth
import com.termux.view.TerminalView

/** Termux normally scales each non-monospace letter independently. Shape Arabic words
 * together with Android's Arabic fallback font, inside their existing terminal columns.
 * Only the drawing changes. Selection uses the original logical cells and indices.
 */
internal class ArabicRuns(private val view: TerminalView, size: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size.toFloat()
        textLocale = java.util.Locale.forLanguageTag("ar")
    }

    override fun draw(canvas: Canvas) {
        val emulator = view.mEmulator ?: return
        if (view.isSelectingText || emulator.isReverseVideo) return
        val buffer = emulator.screen
        val palette = emulator.mColors.mCurrentColors
        val width = view.mRenderer.fontWidth
        val height = view.mRenderer.fontLineSpacing
        for (y in 0 until emulator.mRows) {
            val row = y + view.topRow
            val line = buffer.allocateFullLineIfNecessary(buffer.externalToInternalRow(row))
            val chars = line.mText
            val used = line.spaceUsed
            var col = 0
            var i = 0
            while (i < used && col < emulator.mColumns) {
                val cp = Character.codePointAt(chars, i, used)
                if (!arabic(cp)) {
                    col += WcWidth.width(cp).coerceAtLeast(0)
                    i += Character.charCount(cp)
                    continue
                }
                val start = i
                val left = col
                val style = line.getStyle(col)
                while (i < used && col < emulator.mColumns && line.getStyle(col) == style) {
                    val code = chars[i].code
                    if (!arabic(code) && !(code == 32 && i + 1 < used && arabic(chars[i + 1].code))) break
                    col += WcWidth.width(code).coerceAtLeast(0)
                    i++
                }
                if (col == left || TextStyle.decodeEffect(style) != 0) continue
                val fg = TextStyle.decodeForeColor(style)
                val bg = TextStyle.decodeBackColor(style)
                val baseline = (y + 1) * height.toFloat()
                val advance = paint.getRunAdvance(chars, start, i, start, i, true, i)
                if (advance <= 0f) continue
                canvas.save()
                canvas.translate(left * width, baseline)
                val span = (col - left) * width
                canvas.clipRect(0f, -height * .8f, span, height * .2f)
                paint.color = palette.getOrNull(bg) ?: bg
                canvas.drawPaint(paint)
                canvas.scale(span / advance, 1f)
                paint.color = palette.getOrNull(fg) ?: fg
                canvas.drawTextRun(chars, start, i - start, start, i - start, 0f, 0f, true, paint)
                canvas.restore()
                if (row == emulator.cursorRow && emulator.shouldCursorBeVisible() && emulator.cursorCol in left until col) {
                    val x = (left + col - emulator.cursorCol) * width
                    paint.color = palette[TextStyle.COLOR_INDEX_CURSOR]
                    canvas.drawRect(x - 2f, baseline - height * .8f, x, baseline + height * .2f, paint)
                }
            }
        }
    }

    private fun arabic(code: Int) = code in 0x0600..0x06FF || code in 0x0750..0x077F ||
        code in 0x08A0..0x08FF || code == 0x200C || code == 0x200D

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated by Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
