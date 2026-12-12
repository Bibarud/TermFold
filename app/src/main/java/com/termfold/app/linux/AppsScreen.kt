package com.termfold.app.linux

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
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
    val installed = remember(revision,c) { LinuxApps.list(c) }
    var edit by remember { mutableStateOf<LinuxApp?>(null) }
    LazyColumn(Modifier.fillMaxSize().navigationBarsPadding(), contentPadding=PaddingValues(18.dp)) {
        item {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("Apps", Modifier.weight(1f), color=Palette.Text, style=MaterialTheme.typography.titleLarge)
                TextButton({ picker.launch(arrayOf("*/*")) }, enabled=!busy) { Text("Import") }
                Button({ edit=LinuxApp("","",true) }, enabled=!busy, shape=RectangleShape) { Text("+ Install") }
            }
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
            if (status.isNotEmpty()) Row(verticalAlignment=Alignment.CenterVertically) {
                Text(status,Modifier.weight(1f).padding(vertical=12.dp),color=Palette.Pink,style=MaterialTheme.typography.bodySmall)
                IconButton({ LinuxApps.message.value = "" }) { Icon(TermFoldIcons.Close,"Dismiss",tint=Palette.Text) }
            }
        }
        items(installed,key={it.id}) { app ->
            Row(Modifier.fillMaxWidth().clickable(enabled=operation?.pkg != app.pkg) { c.startActivity(LinuxApps.intent(c,app)) }.heightIn(min=62.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Icon(if (app.desktop) TermFoldIcons.Grid else TermFoldIcons.Terminal,null,tint=Palette.Accent)
                Text(app.bin,Modifier.weight(1f).padding(horizontal=14.dp),color=Palette.Text)
                TextButton({ LinuxApps.pin(c,app) },enabled=!busy) { Text("Pin") }
                IconButton({ removing=app }, enabled=!busy) {
                    Icon(TermFoldIcons.Trash,"Uninstall " + app.bin,tint=Palette.TextDim)
                }
            }
        }
        item { Text("Discover",Modifier.padding(top=30.dp,bottom=12.dp),color=Palette.Text,style=MaterialTheme.typography.titleMedium) }
        items(LinuxApps.suggestions.filter { app -> operation?.bin != app.bin && installed.none { it.bin==app.bin } }) { app ->
            Row(Modifier.fillMaxWidth().clickable(enabled=!busy) { edit=app }.heightIn(min=56.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Icon(if(app.desktop) TermFoldIcons.Grid else TermFoldIcons.Terminal,null,tint=Palette.TextDim)
                Text(app.bin,Modifier.weight(1f).padding(horizontal=14.dp),color=Palette.Text)
                Text("+",color=Palette.Accent,style=MaterialTheme.typography.titleLarge)
            }
            HorizontalDivider(color=Palette.BorderSoft)
        }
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
            confirmButton={ TextButton({ LinuxApps.install(c,app,source) }, enabled=app.valid && !busy) {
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
            confirmButton={TextButton({edit=null; LinuxApps.install(c,app)},enabled=app.valid && !busy) { Text("Install") }})
    }
}
