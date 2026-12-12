package com.termfold.app.ui.screens

import android.annotation.SuppressLint
import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.termux.view.TerminalView
import com.termfold.app.shell.ShellTheme
import com.termfold.app.shell.TerminalHost

/**
 * The live terminal surface.
 *
 * `TerminalView` is a classic Android `View`, so it is hosted through `AndroidView`. Three details
 * matter here:
 *
 *  - a `TerminalView` follows exactly one session, so the view is recreated whenever
 *    that session or the activity owning the display changes;
 *  - the session itself is owned by [TerminalHost], so rotating the device or navigating away and
 *    back re-attaches to the running shell rather than starting a new one;
 *  - the session writes its output from a background thread, so the view has to be told to redraw
 *    whenever the session says the screen changed. Without that the terminal renders its first
 *    frame and then appears frozen.
 *
 * [onReady] hands the live view back to the caller, which is how the surrounding screen raises the
 * soft keyboard on the terminal rather than on some other focusable.
 */
@SuppressLint("ClickableViewAccessibility")
@Composable
fun EmbeddedTerminal(
    modifier: Modifier = Modifier,
    sessionKey: String,
    focused: Boolean,
    fontSizeSp: Int,
    onReady: (TerminalView) -> Unit = {},
    highlights: List<TermMatch> = emptyList(),
    currentHighlight: Int = -1,
) {
    var liveView by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<TerminalView?>(null) }
    TerminalHost.generation.collectAsStateWithLifecycle().value
    val theme by ShellTheme.current
    val px = with(LocalDensity.current) { fontSizeSp.sp.roundToPx().coerceAtLeast(1) }
    val themeBackground = androidx.compose.ui.graphics.Color(theme.background)
    // The window this terminal is in. The main window and the bubble can both show a terminal;
    // whichever is resumed claims the display (see TerminalHost.claimDisplay).
    val owner = androidx.compose.ui.platform.LocalContext.current.findActivity()
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, owner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && owner != null) TerminalHost.claimDisplay(owner)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    fun ownsDisplay() = TerminalHost.displayOwner == null || TerminalHost.displayOwner === owner

    // Focus changes reuse the view. Replacing a process requires a fresh attachment.
    val session = TerminalHost.sessionFor(sessionKey)
    val bridge = TerminalHost.bridgeFor(sessionKey)
    if (session == null || bridge == null) return
    key(session, TerminalHost.displayOwner) {
      // The gutter is drawn in the same background colour, so the shell content sits with
      // comfortable side padding instead of touching the screen edges.
      Box(modifier = modifier.fillMaxSize().background(themeBackground)) {
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp),
            factory = { context ->
                TerminalView(context, null).apply {
                    setBackgroundColor(ShellTheme.windowBackground)

                    // JetBrains Mono has the box-drawing glyphs TUIs draw their frames with, and
                    // reads far better than the platform monospace. It ships as a font resource
                    // (res/font), not an asset; loading it from assets failed silently and left
                    // the terminal on the system font.
                    //
                    // The size must be set first: setTextSize is what creates the view's text
                    // renderer, and setTypeface reads the size back from it (it throws a
                    // NullPointerException otherwise).
                    setTextSize(px)
                    val mono = runCatching {
                        context.resources.getFont(com.termfold.app.R.font.jetbrains_mono)
                    }.getOrNull() ?: Typeface.MONOSPACE
                    setTypeface(mono)
                    isFocusable = focused
                    isFocusableInTouchMode = focused

                    setTerminalViewClient(bridge)
                    attachSession(session)
                    if (ownsDisplay()) TerminalHost.attach(sessionKey, this)
                    liveView = this
                    if (focused) onReady(this)
                }
            },
            // The host keeps a static reference to the view it draws into; drop it with the
            // view, or a closed bubble or main window would stay in memory behind it.
            onRelease = { view ->
                TerminalHost.detach(sessionKey, view)
            },
            update = { view ->
                val gainingFocus = focused && !view.isFocusable
                view.isFocusable = focused
                view.isFocusableInTouchMode = focused
                if (gainingFocus) view.requestFocus()
                view.setBackgroundColor(theme.background)
                if (view.tag != px) {
                    view.setTextSize(px)
                    val prefs = view.context.getSharedPreferences("terminal", android.content.Context.MODE_PRIVATE)
                    if (prefs.getBoolean("arabic", false)) view.foreground = ArabicRuns(view, px)
                    view.tag = px
                }
                if (ownsDisplay()) TerminalHost.attach(sessionKey, view)
                liveView = view
                if (focused) onReady(view)
            },
        )
        // Search matches, drawn over the text in the same padded box as the terminal.
        TerminalHighlights(
            view = liveView,
            matches = highlights,
            current = currentHighlight,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
      }
    }
}

private fun android.content.Context.findActivity(): android.app.Activity? {
    var c: android.content.Context? = this
    while (c is android.content.ContextWrapper) {
        if (c is android.app.Activity) return c
        c = c.baseContext
    }
    return null
}
