package com.termfold.app.ui.screens

import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.background
import com.termfold.app.shell.DebianMirror
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.withStyle
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.termfold.app.BuildConfig
import com.termfold.app.R
import com.termfold.app.core.ShellState
import com.termfold.app.ui.components.BottomNavSpacer
import com.termfold.app.ui.components.GroupLabel
import com.termfold.app.ui.theme.Mono
import com.termfold.app.ui.theme.Palette

/** Settings tab: the state of the bundled Linux environment and app information. */
@Composable
fun SettingsScreen(
    shellState: ShellState,
    folderCount: Int,
    sessionCount: Int,
    onRepairShell: () -> Unit,
    onShowTour: () -> Unit,
    onLegacyImport: (() -> Unit)?,
    modifier: Modifier = Modifier,
    wide: Boolean = false,
    onMigrateShell: () -> Unit = {},
) {
    val context = LocalContext.current
    // The size is measured in the background; everything else is instant.
    val sizeText by androidx.compose.runtime.produceState(
        initialValue = context.getString(R.string.shell_size_calculating),
        shellState,
    ) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { shellSizeText(context) }
    }
    val status = remember(shellState, sizeText) { shellStatus(context, sizeText) }
    val edge = if (wide) 30.dp else 22.dp

    Column(modifier = modifier.fillMaxSize()) {
        Text(
            text = stringResource(R.string.settings_title),
            style = MaterialTheme.typography.titleLarge,
            color = Palette.Text,
            modifier = Modifier.padding(start = edge, end = edge, top = 26.dp),
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = if (wide) 30.dp else 16.dp,
                end = if (wide) 26.dp else 16.dp,
                top = 18.dp,
                bottom = 18.dp,
            ),
        ) {
            if (shellState == ShellState.READY) item {
                Row(Modifier.fillMaxWidth().clickable(onClick = onShowTour).padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    com.termfold.app.ui.components.BrandMark(30.dp)
                    Text(stringResource(R.string.tour_replay), Modifier.weight(1f).padding(horizontal = 12.dp),
                        color = Palette.Text, style = MaterialTheme.typography.labelLarge)
                    androidx.compose.material3.Icon(com.termfold.app.ui.theme.TermFoldIcons.ChevronRight,
                        null, tint = Palette.Accent, modifier = Modifier.size(18.dp))
                }
            }
            if (shellState == ShellState.READY && onLegacyImport != null) item {
                Text(stringResource(R.string.legacy_copy),
                    Modifier.fillMaxWidth().clickable(onClick = onLegacyImport).padding(vertical = 16.dp),
                    color = Palette.Accent, style = MaterialTheme.typography.labelLarge)
            }
            item { GroupLabel(stringResource(R.string.shell_title)) }

            item {
                ShellCard(
                    status = status,
                    shellState = shellState,
                    onRepairShell = onRepairShell,
                    onMigrateShell = onMigrateShell,
                )
            }

            item { Spacer(Modifier.height(20.dp)) }
            item { MirrorPreference() }
            item { com.termfold.app.linux.RepairPreference() }
            item { Spacer(Modifier.height(20.dp)) }
            item { UpdatesCard() }

            item { Spacer(Modifier.height(20.dp)) }
            item { GroupLabel(stringResource(R.string.settings_terminal)) }
            item { ThemePicker() }
            item { ArabicPreference() }

            item { Spacer(Modifier.height(20.dp)) }
            item { GroupLabel(stringResource(R.string.settings_background)) }
            item { BackgroundCard() }

            item { Spacer(Modifier.height(20.dp)) }
            item { GroupLabel(stringResource(R.string.about_title)) }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Palette.Card)
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                ) {
                    InfoLine(
                        label = stringResource(R.string.folders_title),
                        value = "$folderCount",
                    )
                    HairlineDivider()
                    InfoLine(
                        label = stringResource(R.string.sessions_header),
                        value = "$sessionCount",
                    )
                    HairlineDivider()
                    InfoLine(
                        label = stringResource(R.string.version_label),
                        value = BuildConfig.VERSION_NAME,
                        mono = true,
                    )
                }
            }

            item { BottomNavSpacer() }
        }
    }
}

/**
 * The bubble and the "work finished" notifications. Android keeps the final say over both, so
 * each switch also shows when the system is blocking it, with a shortcut to the setting.
 */
@Composable
private fun BackgroundCard() {
    val context = LocalContext.current
    val notifier = com.termfold.app.notify.Notifier
    var bubbles by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(notifier.bubblesEnabled(context)) }
    var notify by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(notifier.notificationsEnabled(context)) }
    // Re-read what Android allows whenever the user comes back from its settings.
    var bubblesAllowed by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(notifier.bubblesAllowed(context)) }
    var canNotify by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(notifier.canNotify(context)) }
    var unrestricted by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(ignoresBatteryLimits(context)) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                bubblesAllowed = notifier.bubblesAllowed(context)
                canNotify = notifier.canNotify(context)
                unrestricted = ignoresBatteryLimits(context)
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    val bubblesSupported = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Palette.Card)
            .padding(horizontal = 18.dp, vertical = 8.dp),
    ) {
        if (bubblesSupported) {
            SwitchRow(
                title = stringResource(R.string.settings_bubble),
                checked = bubbles,
                onChange = { bubbles = it; notifier.setBubblesEnabled(context, it) },
                warning = if (bubbles && (!bubblesAllowed || !canNotify)) stringResource(R.string.settings_bubble_blocked) else null,
                actionLabel = stringResource(R.string.settings_bubble_allow),
                onAction = {
                    runCatching {
                        context.startActivity(
                            if (!canNotify) notificationSettings(context) else notifier.bubbleSettingsIntent(context),
                        )
                    }
                },
            )
            HairlineDivider()
        }
        SwitchRow(
            title = stringResource(R.string.settings_notify),
            checked = notify,
            onChange = { notify = it; notifier.setNotificationsEnabled(context, it) },
            warning = if (notify && !canNotify) stringResource(R.string.settings_notify_blocked) else null,
            actionLabel = stringResource(R.string.settings_notify_allow),
            onAction = { runCatching { context.startActivity(notificationSettings(context)) } },
        )
        HairlineDivider()
        // Android owns this switch: the row shows its state and opens the system's own dialog.
        SwitchRow(
            title = stringResource(R.string.settings_battery),
            checked = unrestricted,
            onChange = { runCatching { context.startActivity(batteryIntent(context, it)) } },
            warning = if (!unrestricted) stringResource(R.string.settings_battery_off) else null,
            actionLabel = stringResource(R.string.settings_battery_allow),
            onAction = { runCatching { context.startActivity(batteryIntent(context, true)) } },
        )
    }
}

private fun ignoresBatteryLimits(context: android.content.Context): Boolean {
    val power = context.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
    return power?.isIgnoringBatteryOptimizations(context.packageName) == true
}

/** Asking for the exemption shows a one-tap system dialog; taking it back needs the list screen. */
@android.annotation.SuppressLint("BatteryLife")
private fun batteryIntent(context: android.content.Context, exempt: Boolean) =
    if (exempt) {
        android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(android.net.Uri.parse("package:" + context.packageName))
    } else {
        android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    }.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)

private fun notificationSettings(context: android.content.Context) =
    android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)

@Composable
private fun SwitchRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    warning: String?,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = Palette.Text)
            }
            Spacer(Modifier.size(12.dp))
            androidx.compose.material3.Switch(
                checked = checked,
                onCheckedChange = onChange,
                colors = androidx.compose.material3.SwitchDefaults.colors(
                    checkedThumbColor = Palette.OnAccent,
                    checkedTrackColor = Palette.Accent,
                    checkedBorderColor = Palette.Accent,
                    uncheckedThumbColor = Palette.TextDim,
                    uncheckedTrackColor = Palette.Bg,
                    uncheckedBorderColor = Palette.Border,
                ),
            )
        }
        if (warning != null) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    warning,
                    style = MaterialTheme.typography.bodySmall,
                    color = Palette.Yellow,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.size(10.dp))
                Text(
                    actionLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = Palette.Text,
                    modifier = Modifier
                        .background(Palette.Accent.copy(alpha = 0.22f))
                        .clickable(onClick = onAction)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                )
            }
        }
    }
}

/** Terminal colour schemes, each shown as a small live preview of a shell. */
@Composable
internal fun ThemePicker() {
    val context = LocalContext.current
    val current by com.termfold.app.shell.ShellTheme.current
    androidx.compose.foundation.lazy.LazyRow(
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = 2.dp),
    ) {
        items(com.termfold.app.shell.ShellTheme.THEMES.size) { i ->
            val theme = com.termfold.app.shell.ShellTheme.THEMES[i]
            ThemeSwatch(theme, selected = theme.id == current.id) {
                com.termfold.app.shell.ShellTheme.select(context, theme)
            }
        }
    }
}

@Composable
private fun ThemeSwatch(theme: com.termfold.app.shell.ShellTheme.Theme, selected: Boolean, onClick: () -> Unit) {
    val bg = androidx.compose.ui.graphics.Color(theme.background)
    fun ansi(i: Int) = androidx.compose.ui.graphics.Color(theme.ansi[i])
    val fg = androidx.compose.ui.graphics.Color(theme.foreground)
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono, fontSize = 11.sp, lineHeight = 15.sp)
    Column(
        modifier = Modifier
            .width(176.dp)
            .background(Palette.Card)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) Palette.Accent else Palette.BorderSoft,
                shape = RectangleShape,
            )
            .clickable(onClick = onClick)
            .padding(8.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(bg)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Text(
                androidx.compose.ui.text.buildAnnotatedString {
                    withStyle(androidx.compose.ui.text.SpanStyle(color = ansi(2))) { append("~/app") }
                    withStyle(androidx.compose.ui.text.SpanStyle(color = fg)) { append(" $ ls") }
                },
                style = mono,
            )
            Text(
                androidx.compose.ui.text.buildAnnotatedString {
                    withStyle(androidx.compose.ui.text.SpanStyle(color = ansi(4))) { append("src ") }
                    withStyle(androidx.compose.ui.text.SpanStyle(color = ansi(6))) { append("docs ") }
                    withStyle(androidx.compose.ui.text.SpanStyle(color = fg)) { append("main.py") }
                },
                style = mono,
            )
            Text(
                androidx.compose.ui.text.buildAnnotatedString {
                    withStyle(androidx.compose.ui.text.SpanStyle(color = ansi(1))) { append("error ") }
                    withStyle(androidx.compose.ui.text.SpanStyle(color = ansi(3))) { append("warn ") }
                    withStyle(androidx.compose.ui.text.SpanStyle(color = ansi(5))) { append("ok") }
                },
                style = mono,
            )
        }
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(theme.name, style = MaterialTheme.typography.labelLarge, color = Palette.Text, modifier = Modifier.weight(1f))
            if (selected) {
                androidx.compose.material3.Icon(
                    com.termfold.app.ui.theme.TermFoldIcons.Check, null,
                    tint = Palette.Accent, modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/** What the app knows about the bundled Linux environment. */
@Composable
private fun ShellCard(
    status: ShellStatus,
    shellState: ShellState,
    onRepairShell: () -> Unit,
    onMigrateShell: () -> Unit,
) {
    val ready = shellState == ShellState.READY && status.ready
    val unsupported = shellState == ShellState.UNSUPPORTED || !status.supported

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Palette.Card)
            .padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(
                    if (ready) R.string.shell_ready else R.string.shell_not_ready
                ),
                style = MaterialTheme.typography.titleMedium,
                color = Palette.Text,
            )
        }

        if (unsupported) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.shell_unsupported),
                style = MaterialTheme.typography.bodySmall,
                color = Palette.Pink,
            )
        }

        Spacer(Modifier.height(14.dp))

        InfoLine(label = stringResource(R.string.version_label), value = status.flavour, mono = true)
        HairlineDivider()
        InfoLine(
            label = stringResource(R.string.shell_arch_label),
            value = status.architecture,
            mono = true,
        )
        HairlineDivider()
        InfoLine(
            label = stringResource(R.string.shell_size_label),
            value = status.sizeText,
            mono = true,
        )

        if (!unsupported && !ready) {
            Spacer(Modifier.height(16.dp))
            ActionRow(
                items = listOf(stringResource(R.string.action_repair) to onRepairShell)
            )
        }

        if (ready && status.legacyUbuntu) {
            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.shell_migrate_body),
                style = MaterialTheme.typography.bodySmall,
                color = Palette.TextDim,
            )
            Spacer(Modifier.height(12.dp))
            ActionRow(
                items = listOf(stringResource(R.string.shell_migrate_action) to onMigrateShell)
            )
        }
    }
}

@Composable
private fun ArabicPreference() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("terminal", android.content.Context.MODE_PRIVATE) }
    var arabic by remember { mutableStateOf(prefs.getBoolean("arabic", false)) }
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.arabic_text), Modifier.weight(1f), color = Palette.Text)
            androidx.compose.material3.Switch(checked = arabic, onCheckedChange = {
                arabic = it
                prefs.edit().putBoolean("arabic", it).apply()
            })
        }
    }
}

@Composable
private fun MirrorPreference() {
    val context = LocalContext.current
    var mirror by remember { mutableStateOf(DebianMirror.current(context)) }
    var status by remember { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth()) {
        androidx.compose.material3.OutlinedTextField(
            value = mirror,
            onValueChange = { mirror = it; status = null },
            label = { Text(stringResource(R.string.debian_mirror)) },
            enabled = !saving, singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        status?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall,
            color = if (status == R.string.mirror_failed) Palette.Pink else Palette.TextDim) }
        Row {
            androidx.compose.material3.TextButton(enabled = !saving, onClick = {
                saving = true
                scope.launch {
                    val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { DebianMirror.save(context, mirror) }.isSuccess
                    }
                    if (ok) mirror = DebianMirror.current(context)
                    status = if (ok) R.string.mirror_saved else R.string.mirror_failed
                    saving = false
                }
            }) { Text(stringResource(R.string.mirror_save)) }
            androidx.compose.material3.TextButton(enabled = !saving, onClick = {
                mirror = DebianMirror.DEFAULT
                status = null
            }) { Text(stringResource(R.string.mirror_default)) }
        }
    }
}
