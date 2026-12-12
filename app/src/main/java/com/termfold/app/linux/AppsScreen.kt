package com.termfold.app.linux

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.termfold.app.ui.theme.*

@Composable
fun AppsScreen() {
    val c = LocalContext.current
    val operation by LinuxApps.operation.collectAsState()
    val local by LinuxApps.pending.collectAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) LinuxApps.inspect(c, uri)
    }
    val busy = operation != null
    val revision by LinuxApps.revision.collectAsState()
    var removing by remember { mutableStateOf<LinuxApp?>(null) }
    val status by LinuxApps.message.collectAsState()
    var store by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val installed = remember(revision,c) { LinuxApps.list(c) }
    var edit by remember { mutableStateOf<LinuxApp?>(null) }
    var options by remember { mutableStateOf<LinuxApp?>(null) }
    var compatibility by remember { mutableStateOf<LinuxApp?>(null) }
    val launchers by produceState<Map<String, Launcher>>(emptyMap(), installed, revision) {
        value = withContext(Dispatchers.IO) { installed.associate { it.id to launcher(c, it) } }
    }
    if (store) {
        InstallStore(installed, busy, { store=false }, { picker.launch(arrayOf("*/*")) }, { edit=it })
    } else LazyVerticalGrid(GridCells.Adaptive(96.dp), Modifier.fillMaxSize().navigationBarsPadding(),
        contentPadding=PaddingValues(16.dp), verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item(span={ GridItemSpan(maxLineSpan) }) {
            Column {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("Apps", Modifier.weight(1f), color=Palette.Text, style=MaterialTheme.typography.titleLarge)
                    Button({ store=true }, shape=RectangleShape) { Text("+ Install") }
                }
                InstallStatus(operation, status)
            }
        }
        items(installed,key={it.id}) { app ->
            val meta = launchers[app.id]
            val title = meta?.entry?.name ?: app.bin
            Box {
                AppTile(title, app.bin, meta, operation?.pkg != app.pkg,
                    onOptions={ if (!busy) options=app }) {
                    c.startActivity(LinuxApps.intent(c,app))
                }
                IconButton({ options=app }, enabled=!busy, modifier=Modifier.align(Alignment.TopEnd).size(32.dp)) {
                    Icon(TermFoldIcons.More,"Options for $title",Modifier.size(18.dp),tint=Palette.TextDim)
                }
            }
        }
    }
    options?.let { app ->
        val meta = launchers[app.id]
        AlertDialog(onDismissRequest={ options=null },shape=RectangleShape,
            title={ Text(meta?.entry?.name ?: app.bin) }, confirmButton={},
            text={ Column {
                TextButton({ options=null; LinuxApps.pin(c,app,meta) },Modifier.fillMaxWidth()) { Text("Pin to home screen") }
                if (app.desktop && !app.firefox) TextButton({ options=null; compatibility=app },Modifier.fillMaxWidth()) { Text("Electron compatibility") }
                TextButton({ options=null; removing=app },Modifier.fillMaxWidth()) { Text("Uninstall",color=Palette.Pink) }
            } })
    }
    compatibility?.let { app ->
        ElectronDialog(app, onDismiss={ compatibility=null }, onChoice={ compatibility=null })
    }
    removing?.let { app ->
        val names = installed.filter { it.pkg == app.pkg }.joinToString { it.bin }
        AlertDialog(onDismissRequest={ removing=null },shape=RectangleShape,
            title={ Text("Uninstall " + (if (app.image) app.bin else app.pkg) + "?") },
            text={ Text(if (app.image) "The original AppImage stays in storage."
                else "Removes the Debian package and its launchers (" + names + "). Your files stay in place.") },
            dismissButton={ TextButton({ removing=null }) { Text("Cancel") } },
            confirmButton={ TextButton({ removing=null; LinuxApps.uninstall(c,app) },enabled=!busy) {
                Text("Uninstall",color=Palette.Pink)
            } })
    }
    local?.let { source ->
        var bin by remember(source) { mutableStateOf(source.app.bin) }
        var desktop by remember(source) { mutableStateOf(true) }
        val app = source.app.copy(bin=bin.trim(), desktop=desktop)
        AlertDialog(onDismissRequest={ LinuxApps.discard(source) }, shape=RectangleShape,
            title={ Text(if (app.image) "Import AppImage" else "Install " + app.pkg) },
            text={
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text(source.name, maxLines=2, color=Palette.TextDim)
                    OutlinedTextField(bin,{ bin=it },label={ Text(if (app.image) "Launcher name" else "Executable") },
                        singleLine=true, shape=RectangleShape, isError=!app.valid)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("Graphical app", Modifier.weight(1f))
                        Switch(desktop,{ desktop=it })
                    }
                    Text("Only install files you trust. Apps can access your Debian files.",
                        style=MaterialTheme.typography.bodySmall)
                }
            },
            dismissButton={ TextButton({ LinuxApps.discard(source) }) { Text("Cancel") } },
            confirmButton={ TextButton({ store=false; LinuxApps.install(c,app,source) }, enabled=app.valid && !busy) {
                Text("Install")
            } })
    }
    edit?.let { initial ->
        var pkg by remember { mutableStateOf(initial.pkg) }
        var bin by remember { mutableStateOf(initial.bin) }
        var desktop by remember { mutableStateOf(initial.desktop) }
        val app=LinuxApp(pkg.trim(),bin.trim().ifEmpty { pkg.trim() },desktop)
        AlertDialog(onDismissRequest={edit=null},shape=RectangleShape,title={Text("Install from Debian")},
            text={
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(pkg,{ pkg=it },label={Text("Package")},singleLine=true,shape=RectangleShape)
                    OutlinedTextField(bin,{ bin=it },placeholder={Text(pkg)},label={Text("Executable")},singleLine=true,shape=RectangleShape)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("Graphical app",Modifier.weight(1f))
                        Switch(desktop,{desktop=it})
                    }
                    Text(if (desktop) "The first install also downloads the X11 desktop tools. Graphics support depends on the device."
                        else "Opens in a terminal. The first session may install the Debian toolchain.",
                        style=MaterialTheme.typography.bodySmall)
                }
            },
            dismissButton={TextButton({edit=null}) { Text("Cancel") }},
            confirmButton={TextButton({edit=null; store=false; LinuxApps.install(c,app)},enabled=app.valid && !busy) { Text("Install") }})
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppTile(title: String, bin: String, meta: Launcher?, enabled: Boolean,
    onOptions: (() -> Unit)? = null, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().combinedClickable(enabled=enabled,onLongClick=onOptions,onClick=onClick)
        .padding(vertical=12.dp,horizontal=4.dp), horizontalAlignment=Alignment.CenterHorizontally) {
        LauncherIcon(title, bin, meta, 52.dp)
        Spacer(Modifier.height(9.dp))
        Text(title, color=Palette.Text, textAlign=TextAlign.Center, maxLines=2, overflow=TextOverflow.Ellipsis,
            style=MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun LauncherIcon(title: String, bin: String, meta: Launcher?, size: androidx.compose.ui.unit.Dp,
    description: String? = null, packageFallback: Boolean = false) {
    val icon = meta?.bitmap
    if (icon != null) Image(icon.asImageBitmap(),description,Modifier.size(size))
    else {
        val symbol = when (bin) {
            "firefox-esr", "chromium" -> TermFoldIcons.Globe
            "inkscape" -> TermFoldIcons.Pencil
            "libreoffice" -> TermFoldIcons.Files
            "vlc" -> TermFoldIcons.Camera
            "xclock" -> TermFoldIcons.History
            "mousepad" -> TermFoldIcons.Pencil
            "galculator" -> TermFoldIcons.Grid
            "gimp" -> TermFoldIcons.Image
            "htop" -> TermFoldIcons.Console
            "nvim" -> TermFoldIcons.Terminal
            "nano" -> TermFoldIcons.FileText
            "mc" -> TermFoldIcons.Folder
            else -> if (packageFallback) TermFoldIcons.Grid else null
        }
        Box(Modifier.size(size).background(Palette.Field), contentAlignment=Alignment.Center) {
            if (symbol != null) Icon(symbol,description,Modifier.size(size * .56f),tint=Palette.Accent)
            else Text(title.take(2).uppercase(),color=Palette.Accent,style=MaterialTheme.typography.titleLarge)
        }
    }
}

@Composable
internal fun ElectronDialog(app: LinuxApp, onDismiss: () -> Unit, onChoice: (Boolean) -> Unit) {
    val prefs = LocalContext.current.getSharedPreferences("linux_display",0)
    fun choose(value: Boolean) {
        prefs.edit().putBoolean(app.id, value).apply()
        onChoice(value)
    }
    AlertDialog(onDismissRequest=onDismiss,shape=RectangleShape,
        title={ Text("Electron compatibility") },
        text={ Text("Run " + app.bin + " without Electron’s internal sandbox? Only enable this for trusted apps. Web content could access your Linux files.") },
        confirmButton={ TextButton({ choose(true) }) { Text("Enable") } },
        dismissButton={ TextButton({ choose(false) }) { Text("Keep sandbox") } })
}

@Composable
internal fun InstallStatus(operation: LinuxApp?, status: String) {
    operation?.let { app ->
        val step by LinuxApps.progress.collectAsState()
        val fraction = step.fraction
        Row(Modifier.padding(top=20.dp,bottom=8.dp), verticalAlignment=Alignment.CenterVertically) {
            Text(app.bin, Modifier.weight(1f), color=Palette.Text, maxLines=1)
            Text(step.stage + (fraction?.let { "  " + (it*100).toInt() + "%" } ?: ""),
                color=Palette.Accent, style=MaterialTheme.typography.labelMedium)
        }
        val bar = Modifier.fillMaxWidth().padding(bottom=14.dp)
        if (fraction == null) LinearProgressIndicator(bar)
        else LinearProgressIndicator(progress={ fraction }, modifier=bar)
    }
    if (status.isNotEmpty()) RepairAction("Linux package operation",status)
    if (status.isNotEmpty()) Row(verticalAlignment=Alignment.CenterVertically) {
        Text(status,Modifier.weight(1f).padding(vertical=12.dp),color=Palette.Pink,style=MaterialTheme.typography.bodySmall)
        IconButton({ LinuxApps.message.value = "" }) { Icon(TermFoldIcons.Close,"Dismiss",tint=Palette.Text) }
    }
}
