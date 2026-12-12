package com.termfold.app.ui.screens

import android.content.Context
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.termfold.app.shell.ShellTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.termfold.app.R
import com.termfold.app.core.Folder
import com.termfold.app.shell.TerminalHost
import com.termfold.app.ui.components.BareIconButton
import com.termfold.app.ui.components.PhysicalKeyboard
import com.termfold.app.ui.theme.Mono
import com.termfold.app.ui.theme.Palette
import com.termfold.app.ui.theme.TermFoldIcons

/**
 * The terminal screen: a real Debian shell rendered in-app.
 *
 * The shell is a full PTY running inside the bundled Linux environment, so full-screen TUIs such
 * as OpenCode and Pi work here directly. Nothing is handed off to another app.
 */
@Composable
fun TerminalScreen(
    folder: Folder,
    sessionId: String,
    onNewShell: () -> String,
    onBack: () -> Unit,
    onRestart: () -> Unit,
    onDeleteShell: ((String, String?) -> Unit)? = null,
    modifier: Modifier = Modifier,
    filesOpen: Boolean = false,
    onToggleFiles: () -> Unit = {},
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val exited by TerminalHost.exited.collectAsStateWithLifecycle()
    val fontSize by TerminalHost.fontSize.collectAsStateWithLifecycle()
    val generation by TerminalHost.generation.collectAsStateWithLifecycle()

    val windows = remember(folder.sessions) { folder.sessions.filter { it.acpAgentId.isBlank() } }
    var pendingShell by rememberSaveable(folder.id) { mutableStateOf<String?>(null) }
    var selected by rememberSaveable(folder.id, sessionId) { mutableStateOf(sessionId) }
    val active = windows.find { it.id == selected } ?: windows.find { it.id == sessionId } ?: return
    val sessionName = active.name
    val initialCommand = active.command
    var maximized by rememberSaveable { mutableStateOf(false) }
    var tools by remember { mutableStateOf(false) }
    var controlDown by remember { mutableStateOf(false) }
    var altDown by remember { mutableStateOf(false) }
    var terminalView by remember { mutableStateOf<com.termux.view.TerminalView?>(null) }

    val keyboard = LocalSoftwareKeyboardController.current

    // The image key: the picked image is copied into the guest and its path typed at the cursor,
    // which is how terminal agents (Claude Code, OpenCode, Pi) take an image.
    val pickImage = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri -> if (uri != null) TerminalHost.insertImage(context, uri) }

    // Start (or adopt) the session for this folder+session pair. The spec is stable for a given
    // entry, so returning to a live session reuses it rather than restarting PRoot. Keying by the
    // pair is what lets several sessions of one folder keep their shells side by side.
    val sessionKey = TerminalHost.sessionKey(folder.id, active.id)
    val spec = remember(folder.id, folder.path, initialCommand, sessionName) {
        TerminalHost.Spec(
            workspace = folder.path.takeIf { it.isNotBlank() },
            initialCommand = initialCommand,
            title = sessionName,
        )
    }

    LaunchedEffect(sessionKey, spec) {
        TerminalHost.ensureStarted(context, sessionKey, spec)
    }

    // Focus immediately on a tile switch so the first keystroke reaches the new shell.
    LaunchedEffect(sessionKey, terminalView) {
        val view = terminalView ?: return@LaunchedEffect
        if (!view.isAttachedToWindow) androidx.compose.runtime.withFrameNanos { }
        if (view.currentSession === TerminalHost.sessionFor(sessionKey))
            requestTerminalFocus(view, keyboard)
    }

    // The UI hooks are re-registered on every entry, because the previous screen may have left
    // them pointing at a Composable that no longer exists.
    // Search through the scrollback (header button or Ctrl+Shift+F).
    var findOpen by remember { mutableStateOf(false) }
    val findQuery = androidx.compose.foundation.text.input.rememberTextFieldState()
    var matches by remember { mutableStateOf<List<TermMatch>>(emptyList()) }
    var currentMatch by remember { mutableStateOf(-1) }
    fun goTo(index: Int) {
        val view = terminalView ?: return
        if (matches.isEmpty()) return
        currentMatch = (index + matches.size) % matches.size
        scrollToMatch(view, matches[currentMatch])
    }
    fun closeFind() {
        findOpen = false
        matches = emptyList()
        currentMatch = -1
        terminalView?.let { scrollToBottom(it); requestTerminalFocus(it, keyboard) }
    }
    LaunchedEffect(findOpen, generation, terminalView) {
        if (!findOpen) return@LaunchedEffect
        androidx.compose.runtime.snapshotFlow { findQuery.text.toString() }.collect { q ->
            kotlinx.coroutines.delay(120)
            val view = terminalView ?: return@collect
            matches = findInTerminal(view, q)
            // Start from the newest match, the way terminals search upward from the prompt.
            if (matches.isEmpty()) currentMatch = -1 else goTo(matches.lastIndex)
        }
    }

    fun focus(id: String) {
        if (id == active.id) return
        TerminalHost.currentBridge?.setControlKey(false)
        TerminalHost.currentBridge?.setAltKey(false)
        controlDown = false
        altDown = false
        findOpen = false
        matches = emptyList()
        // Transfer native focus during the tap. Waiting for recomposition loses
        // the first keystroke when the keyboard is already on screen.
        terminalView = TerminalHost.selectRunning(TerminalHost.sessionKey(folder.id, id))?.apply {
            isFocusableInTouchMode = true
            requestFocus()
        }
        selected = id
    }

    // Wait for the saved entry before switching. The original preset may run a command.
    LaunchedEffect(windows, pendingShell) {
        val id = pendingShell ?: return@LaunchedEffect
        if (windows.any { it.id == id }) {
            pendingShell = null
            maximized = false
            focus(id)
        }
    }

    DisposableEffect(folder.id) {
        val host = TerminalHost
        val find = { findOpen = true }
        host.onFindRequested = find
        val tap = { requestTerminalFocus(terminalView, keyboard) }
        val back = { onBack() }
        host.onTap = tap
        host.onBackPressed = back
        onDispose {
            // The bubble and the main window can both have this screen; only clear our own hooks.
            if (host.onTap === tap) host.onTap = null
            if (host.onFindRequested === find) host.onFindRequested = null
            if (host.onBackPressed === back) host.onBackPressed = null
            // The keyboard was raised for the terminal, so it leaves with it. Otherwise it stays
            // up over the folder screen and covers half of the session list.
            runCatching { keyboard?.hide() }
            terminalView?.let { view ->
                runCatching {
                    val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE)
                        as? android.view.inputmethod.InputMethodManager
                    imm?.hideSoftInputFromWindow(view.windowToken, 0)
                }
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start))
            .imePadding(),
    ) {
        var closing by remember(sessionKey) { mutableStateOf(false) }
        val running = remember(generation, windows, active) {
            windows.filter { it == active || TerminalHost.sessionFor(TerminalHost.sessionKey(folder.id, it.id))?.isRunning == true }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compact = maxWidth < 700.dp
            if (closing) {
                fun stop(delete: Boolean) {
                    closing = false
                    val next = windows.firstOrNull {
                        it != active && TerminalHost.sessionFor(TerminalHost.sessionKey(folder.id, it.id))?.isRunning == true
                    }
                    TerminalHost.closeSession(sessionKey)
                    if (next == null) onBack() else focus(next.id)
                    if (delete) onDeleteShell?.invoke(active.id, next?.id)
                }
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { closing = false },
                    shape = androidx.compose.ui.graphics.RectangleShape,
                    title = { Text(active.name) },
                    text = { Text(if (onDeleteShell != null) stringResource(R.string.close_shell_body) else "This stops running commands.") },
                    confirmButton = {
                        androidx.compose.material3.TextButton(onClick = { stop(false) }) {
                            Text(stringResource(R.string.close_shell))
                        }
                    },
                    dismissButton = {
                        Row {
                            androidx.compose.material3.TextButton(onClick = { closing = false }) { Text(stringResource(android.R.string.cancel)) }
                            if (onDeleteShell != null) androidx.compose.material3.TextButton(onClick = { stop(true) }) {
                                Text(stringResource(R.string.delete_shell), color = Palette.Pink)
                            }
                        }
                    },
                )
            }
            val liveTitle by TerminalHost.title.collectAsStateWithLifecycle()
            val title = if (exited) stringResource(R.string.terminal_exited)
                else "${folder.name} / ${liveTitle.ifBlank { sessionName }}"
            Column {
                Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                    BareIconButton(TermFoldIcons.Back, stringResource(R.string.cd_back), onBack)
                    val scroll = rememberScrollState()
                    val density = androidx.compose.ui.platform.LocalDensity.current
                    LaunchedEffect(active, scroll.maxValue) {
                        scroll.scrollTo(with(density) { (44 * windows.indexOf(active)).dp.roundToPx() })
                    }
                    Row(Modifier.weight(1f).horizontalScroll(scroll)) {
                        windows.forEachIndexed { i, window ->
                            Box(Modifier.size(44.dp).semantics { contentDescription = window.name }
                                .clickable { focus(window.id) }, contentAlignment = Alignment.Center) {
                                Text((i + 1).toString(), fontFamily = Mono, fontSize = 15.sp,
                                    color = when {
                                        window == active -> Palette.Accent
                                        window in running -> Palette.Text
                                        else -> Palette.TextFaint
                                    })
                                if (window == active) Box(Modifier.align(Alignment.BottomCenter)
                                    .size(22.dp, 2.dp).background(Palette.Accent))
                            }
                        }
                    }
                    BareIconButton(TermFoldIcons.Plus, stringResource(R.string.new_shell_window), {
                        if (pendingShell == null) pendingShell = onNewShell()
                    })
                    BareIconButton(TermFoldIcons.Close, stringResource(R.string.close_shell), { closing = true })
                    if (!compact) Text(title, Modifier.weight(1f).padding(horizontal = 10.dp),
                        fontFamily = Mono, fontSize = 13.sp, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (running.size > 1) {
                        val label = stringResource(if (maximized) R.string.tile_windows else R.string.maximize_window)
                        Box(Modifier.size(44.dp).semantics { contentDescription = label }
                            .clickable { maximized = !maximized }, contentAlignment = Alignment.Center) {
                            Row(Modifier.size(20.dp, 16.dp).border(1.dp, Palette.Text), horizontalArrangement = Arrangement.Center) {
                                if (!maximized) Box(Modifier.size(1.dp, 16.dp).background(Palette.Text))
                            }
                        }
                    }
                    if (!compact) {
                        HeaderToggle(TermFoldIcons.Search, stringResource(R.string.terminal_find), findOpen) {
                            if (findOpen) closeFind() else findOpen = true
                        }
                        PreviewButton(com.termfold.app.shell.Projects.guestPath(context, folder.path))
                        FilesButton(open = filesOpen, onClick = onToggleFiles)
                    }
                    BareIconButton(TermFoldIcons.Sliders, stringResource(R.string.terminal_controls), { tools = !tools })
                }
                if (compact && (tools || exited)) Text(title, Modifier.padding(start = 10.dp, bottom = 4.dp),
                    color = if (exited) Palette.Pink else Palette.TextDim, fontFamily = Mono,
                    fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (tools || exited) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (compact) {
                        HeaderToggle(TermFoldIcons.Search, stringResource(R.string.terminal_find), findOpen) {
                            if (findOpen) closeFind() else findOpen = true
                        }
                        PreviewButton(com.termfold.app.shell.Projects.guestPath(context, folder.path))
                        FilesButton(open = filesOpen, onClick = onToggleFiles)
                    }
                    ToolButton("−", { TerminalHost.onFontStep(-1) })
                    ToolButton("+", { TerminalHost.onFontStep(1) })
                    ToolButton(stringResource(if (exited) R.string.action_restart else R.string.action_reset), onRestart)
                }
            }
        }

        if (findOpen) {
            TerminalFindBar(
                state = findQuery,
                count = matches.size,
                current = currentMatch,
                onPrevious = { goTo(currentMatch - 1) },
                onNext = { goTo(currentMatch + 1) },
                onClose = ::closeFind,
            )
        }

        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val columns = if (maxWidth >= 660.dp) 2 else 1
            // Leave both terminals mounted while the IME opens on portrait phones.
            val rows = if (maxHeight >= 300.dp) 2 else 1
            val capacity = if (maximized) 1 else columns * rows
            val visible = running.take(capacity).toMutableList()
            if (active !in visible) visible[visible.lastIndex] = active
            val theme by ShellTheme.current
            val gap = if (columns == 2) 8.dp else 4.dp
            // Keep every tile under one parent. Moving a focused terminal into another
            // Column during an IME resize would replace its AndroidView and reopen the IME.
            val count = minOf(columns, visible.size)
            val width = ((maxWidth - gap * (count + 1)) / count).coerceAtLeast(0.dp)
            visible.forEachIndexed { index, window ->
                val column = index % count
                val row = index / count
                val depth = if (column + count < visible.size) 2 else 1
                val height = ((maxHeight - gap * (depth - 1)) / depth).coerceAtLeast(0.dp)
                val focused = window == active
                val id = TerminalHost.sessionKey(folder.id, window.id)
                key(id) {
                    Box(
                        Modifier.offset(gap + (width + gap) * column, (height + gap) * row)
                            .size(width, height)
                            .border(1.dp, if (focused) Palette.Accent else Palette.Border)
                            .padding(1.dp).background(androidx.compose.ui.graphics.Color(theme.background)),
                    ) {
                        EmbeddedTerminal(
                            modifier = Modifier.fillMaxSize().padding(vertical = 3.dp),
                            sessionKey = id,
                            focused = focused,
                            fontSizeSp = fontSize,
                            onReady = { view -> terminalView = view },
                            highlights = if (focused && findOpen) matches else emptyList(),
                            currentHighlight = currentMatch,
                        )
                        if (!focused) Box(Modifier.fillMaxSize()
                            .semantics { contentDescription = window.name }.clickable { focus(window.id) })
                    }
                }
            }
        }

        if (!PhysicalKeyboard.inUse) KeyRow(
            controlDown = controlDown,
            altDown = altDown,
            onToggleControl = {
                controlDown = !controlDown
                TerminalHost.currentBridge?.setControlKey(controlDown)
            },
            onToggleAlt = {
                altDown = !altDown
                TerminalHost.currentBridge?.setAltKey(altDown)
            },
            onKey = { key ->
                if (key == SpecialKey.IMAGE) {
                    pickImage.launch(
                        androidx.activity.result.PickVisualMediaRequest(
                            androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly,
                        ),
                    )
                    return@KeyRow
                }
                TerminalHost.currentBridge?.let { bridge ->
                    when (key) {
                        SpecialKey.ESC -> bridge.sendEscape()
                        SpecialKey.TAB -> bridge.sendTab()
                        SpecialKey.ENTER -> bridge.sendEnter()
                        SpecialKey.CTRL_C -> bridge.sendControl('C')
                        SpecialKey.CTRL_D -> bridge.sendControl('D')
                        SpecialKey.PASTE -> TerminalHost.paste(context)
                        SpecialKey.PIPE -> bridge.sendSequence("|")
                        SpecialKey.DASH -> bridge.sendSequence("-")
                        SpecialKey.SLASH -> bridge.sendSequence("/")
                        // Cursor and paging keys are ordinary VT100 escape sequences.
                        SpecialKey.UP -> bridge.sendSequence("\u001b[A")
                        SpecialKey.DOWN -> bridge.sendSequence("\u001b[B")
                        SpecialKey.RIGHT -> bridge.sendSequence("\u001b[C")
                        SpecialKey.LEFT -> bridge.sendSequence("\u001b[D")
                        SpecialKey.HOME -> bridge.sendSequence("\u001b[H")
                        SpecialKey.END -> bridge.sendSequence("\u001b[F")
                        SpecialKey.PAGE_UP -> bridge.sendSequence("\u001b[5~")
                        SpecialKey.PAGE_DOWN -> bridge.sendSequence("\u001b[6~")
                        SpecialKey.IMAGE -> Unit
                    }
                }
            },
        )
    }
}

/** One key of the extra-keys row. */
private data class ExtraKey(
    val label: String,
    val key: SpecialKey? = null,
    val primary: Boolean = false,
    /** Share of the row on wide screens, relative to a plain key. */
    val weight: Float = 1f,
    /** Keeps firing while held, like a hardware key (the arrows). */
    val repeats: Boolean = false,
)

/**
 * The extra keys a touch keyboard cannot provide, in two rows.
 *
 * The top row is modifiers and the keys that interrupt or complete a command; the bottom row is
 * editing and navigation. On a phone each row keeps its keys at a comfortable fixed size and
 * scrolls if it has to; on a tablet the keys stretch to share the full width, so they are large,
 * evenly spaced targets instead of a small strip in the middle of a wide screen.
 */
@Composable
private fun KeyRow(
    controlDown: Boolean,
    altDown: Boolean,
    onToggleControl: () -> Unit,
    onToggleAlt: () -> Unit,
    onKey: (SpecialKey) -> Unit,
) {
    val top = listOf(
        ExtraKey(stringResource(R.string.key_esc), SpecialKey.ESC),
        ExtraKey(stringResource(R.string.key_tab), SpecialKey.TAB),
        ExtraKey(stringResource(R.string.key_ctrl_c), SpecialKey.CTRL_C),
        ExtraKey(stringResource(R.string.key_ctrl_d), SpecialKey.CTRL_D),
        ExtraKey(stringResource(R.string.key_paste), SpecialKey.PASTE, weight = 1.2f),
        ExtraKey(stringResource(R.string.key_image), SpecialKey.IMAGE, weight = 1.2f),
        ExtraKey(stringResource(R.string.key_enter), SpecialKey.ENTER, primary = true, weight = 1.5f),
    )
    val bottom = listOf(
        ExtraKey(stringResource(R.string.key_home), SpecialKey.HOME),
        ExtraKey(stringResource(R.string.key_end), SpecialKey.END),
        ExtraKey(stringResource(R.string.key_pgup), SpecialKey.PAGE_UP),
        ExtraKey(stringResource(R.string.key_pgdn), SpecialKey.PAGE_DOWN),
        ExtraKey(stringResource(R.string.key_pipe), SpecialKey.PIPE, weight = 0.8f),
        ExtraKey(stringResource(R.string.key_slash), SpecialKey.SLASH, weight = 0.8f),
        ExtraKey(stringResource(R.string.key_dash), SpecialKey.DASH, weight = 0.8f),
        ExtraKey("←", SpecialKey.LEFT, weight = 0.9f, repeats = true),
        ExtraKey("↓", SpecialKey.DOWN, weight = 0.9f, repeats = true),
        ExtraKey("↑", SpecialKey.UP, weight = 0.9f, repeats = true),
        ExtraKey("→", SpecialKey.RIGHT, weight = 0.9f, repeats = true),
    )

    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        val wide = maxWidth >= 600.dp
        val keyHeight = if (wide) 44.dp else 38.dp
        val gap = 3.dp

        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            KeyLine(wide = wide, gap = gap) { stretch ->
                ModifierKey(
                    label = stringResource(R.string.key_ctrl),
                    active = controlDown,
                    height = keyHeight,
                    wide = wide,
                    onClick = onToggleControl,
                    modifier = stretch(1.2f),
                )
                ModifierKey(
                    label = stringResource(R.string.key_alt),
                    active = altDown,
                    height = keyHeight,
                    wide = wide,
                    onClick = onToggleAlt,
                    modifier = stretch(1.2f),
                )
                top.forEach { key ->
                    KeyButton(
                        label = key.label,
                        onClick = { key.key?.let(onKey) },
                        primary = key.primary,
                        height = keyHeight,
                        wide = wide,
                        modifier = stretch(key.weight),
                    )
                }
            }
            KeyLine(wide = wide, gap = gap) { stretch ->
                val navigation = if (wide) bottom else bottom.takeLast(4) + bottom.dropLast(4)
                navigation.forEach { key ->
                    KeyButton(
                        label = key.label,
                        onClick = { key.key?.let(onKey) },
                        repeats = key.repeats,
                        height = keyHeight,
                        wide = wide,
                        modifier = stretch(key.weight),
                    )
                }
            }
        }
    }
}

/**
 * One row of keys. [content] receives a function that turns a weight into the modifier for a
 * key: a share of the full width on wide screens, nothing (natural size, scrolling row) on phones.
 */
@Composable
private fun KeyLine(
    wide: Boolean,
    gap: androidx.compose.ui.unit.Dp,
    content: @Composable androidx.compose.foundation.layout.RowScope.(stretch: (Float) -> Modifier) -> Unit,
) {
    if (wide) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            content { weight -> Modifier.weight(weight) }
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
        ) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                content { Modifier }
            }
        }
    }
}

/**
 * Moves input focus to the terminal and raises the keyboard.
 *
 * The soft keyboard follows the focused view, and the focusable here is the `TerminalView`, which
 * is created outside Compose. So focus is requested on the View directly rather than through the
 * focus system: that is what tells `TerminalView` to return an input connection and therefore
 * what makes the IME appear. The Compose controller is asked first, and the platform input
 * manager is asked directly as a fallback, because either alone can silently do nothing
 * depending on what currently holds focus.
 */
private fun requestTerminalFocus(
    view: com.termux.view.TerminalView?,
    keyboard: androidx.compose.ui.platform.SoftwareKeyboardController?,
) {
    if (view == null || !view.isAttachedToWindow || view.currentSession !== TerminalHost.session) return
    if (!view.requestFocus()) return
    val imm = view.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
    // A visible keyboard may still hold the previous tile's InputConnection.
    if (imm?.isActive(view) == false) imm.restartInput(view)
    // Typing goes to the focused view either way; with a physical keyboard attached the
    // on-screen one would only cover the terminal.
    if (PhysicalKeyboard.inUse) return
    runCatching { keyboard?.show() }
    runCatching {
        imm?.showSoftInput(view, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    }
}

/** Every key the on-screen row can send. */
private enum class SpecialKey {    ESC,
    TAB,
    ENTER,
    CTRL_C,
    CTRL_D,
    PASTE,
    IMAGE,
    UP,
    DOWN,
    LEFT,
    RIGHT,
    HOME,
    END,
    PAGE_UP,
    PAGE_DOWN,
    PIPE,
    DASH,
    SLASH,
}

/** Delay before a held key starts repeating, and the interval between repeats after that. */
private const val REPEAT_DELAY_MS = 380L
private const val REPEAT_INTERVAL_MS = 55L

/**
 * The shared key surface: a visible press state (a lighter fill and a slight sink) and a light
 * haptic tick, so a tap reads as a key press even when the terminal reacts a moment later.
 * [repeats] keys fire again and again while held.
 */
@Composable
private fun KeySurface(
    fill: androidx.compose.ui.graphics.Color,
    pressedFill: androidx.compose.ui.graphics.Color,
    height: androidx.compose.ui.unit.Dp,
    wide: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    repeats: Boolean = false,
    content: @Composable () -> Unit,
) {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    var pressed by remember { mutableStateOf(false) }
    val scale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = androidx.compose.animation.core.tween(70),
        label = "keyScale",
    )
    val currentOnClick by androidx.compose.runtime.rememberUpdatedState(onClick)

    Box(
        modifier = modifier
            .height(height)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .background(if (pressed) pressedFill else fill)
            .pointerInput(repeats) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                        if (repeats) {
                            // Fire now, then keep firing while the finger stays down.
                            currentOnClick()
                            kotlinx.coroutines.coroutineScope {
                                val job = launch {
                                    kotlinx.coroutines.delay(REPEAT_DELAY_MS)
                                    while (true) {
                                        currentOnClick()
                                        kotlinx.coroutines.delay(REPEAT_INTERVAL_MS)
                                    }
                                }
                                tryAwaitRelease()
                                job.cancel()
                            }
                        } else {
                            if (tryAwaitRelease()) currentOnClick()
                        }
                        pressed = false
                    },
                )
            }
            .padding(horizontal = if (wide) 6.dp else 10.dp),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun ModifierKey(
    label: String,
    active: Boolean,
    height: androidx.compose.ui.unit.Dp,
    wide: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    KeySurface(
        fill = if (active) Palette.Accent else Palette.Card,
        pressedFill = if (active) Palette.Accent.copy(alpha = 0.8f) else Palette.CardPressed,
        height = height,
        wide = wide,
        onClick = onClick,
        modifier = modifier,
    ) {
        KeyLabel(label, wide, if (active) Palette.OnAccent else Palette.Text)
    }
}

@Composable
private fun KeyButton(
    label: String,
    onClick: () -> Unit,
    height: androidx.compose.ui.unit.Dp,
    wide: Boolean,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    repeats: Boolean = false,
) {
    KeySurface(
        fill = if (primary) Palette.Accent else Palette.Card,
        pressedFill = if (primary) Palette.Accent.copy(alpha = 0.8f) else Palette.CardPressed,
        height = height,
        wide = wide,
        onClick = onClick,
        modifier = modifier,
        repeats = repeats,
    ) {
        KeyLabel(label, wide, if (primary) Palette.OnAccent else Palette.Text)
    }
}

@Composable
private fun KeyLabel(label: String, wide: Boolean, color: androidx.compose.ui.graphics.Color) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall.copy(
            fontFamily = Mono,
            fontSize = if (wide) 14.sp else 12.sp,
        ),
        color = color,
        maxLines = 1,
    )
}

@Composable
private fun ToolButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .background(Palette.Card)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = Palette.Text,
        )
    }
}
