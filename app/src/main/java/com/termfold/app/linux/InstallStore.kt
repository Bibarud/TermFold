package com.termfold.app.linux

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.termfold.app.ui.theme.*
import kotlinx.coroutines.*

@Composable
internal fun InstallStore(installed: List<LinuxApp>, busy: Boolean, back: () -> Unit,
    pick: () -> Unit, select: (LinuxApp) -> Unit) {
    BackHandler(onBack=back)
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val status by LinuxApps.message.collectAsState()
    val operation by LinuxApps.operation.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var index by rememberSaveable { mutableIntStateOf(0) }
    var link by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var catalog by remember { mutableStateOf(PackageCatalog(emptyList())) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    suspend fun load(refresh: Boolean) {
        loading = true
        failed = false
        try {
            catalog = DebianIndex.load(context.applicationContext, refresh)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
            index = 0
        } finally {
            loading = false
        }
    }
    LaunchedEffect(Unit) { load(false) }
    val icons by produceState<Map<String, java.io.File>>(emptyMap(), catalog) {
        value = StoreIcons.load(context.applicationContext)
    }
    val list = rememberLazyListState()
    var page by remember { mutableStateOf(catalog.page("",0)) }
    var searching by remember { mutableStateOf(false) }
    LaunchedEffect(query,index,catalog) {
        searching = true
        if (query.isNotEmpty() && index == 0) delay(160)
        page = withContext(Dispatchers.Default) { catalog.page(query,index) }
        list.scrollToItem(0)
        searching = false
    }
    val owned = remember(installed) { installed.map { it.pkg }.toSet() }
    fun changePage(delta: Int) {
        focus.clearFocus()
        index += delta
    }
    Column(Modifier.fillMaxSize().padding(horizontal=16.dp).imePadding()) {
        Row(Modifier.padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
            IconButton(back) { Icon(TermFoldIcons.Back,"Back to apps",tint=Palette.Text) }
            Text("Install",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,color=Palette.Text)
            IconButton({ select(LinuxApp(query.trim(),"",true)) },enabled=!busy) {
                Icon(TermFoldIcons.Console,"Manual package",tint=Palette.Text)
            }
            IconButton({ scope.launch { load(true) } },enabled=!loading && !busy) {
                Icon(TermFoldIcons.Refresh,"Refresh Debian index",tint=Palette.Text)
            }
        }
        OutlinedTextField(query,{ query=it.take(101); index=0 },Modifier.fillMaxWidth(),
            placeholder={ Text("Search Debian packages") },shape=RectangleShape,singleLine=true,
            leadingIcon={ Icon(TermFoldIcons.Search,null) },
            trailingIcon={ if (query.isNotEmpty()) IconButton({ query=""; index=0 }) {
                Icon(TermFoldIcons.Close,"Clear search")
            } })
        Row(Modifier.fillMaxWidth().padding(vertical=8.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            OutlinedButton(pick,Modifier.weight(1f),enabled=!busy,shape=RectangleShape) {
                Icon(TermFoldIcons.FolderImport,null,Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("File")
            }
            OutlinedButton({ link="" },Modifier.weight(1f),enabled=!busy,shape=RectangleShape) {
                Icon(TermFoldIcons.Globe,null,Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("URL")
            }
        }
        InstallStatus(operation,status)
        if (loading || searching) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (failed) TextButton({ scope.launch { load(true) } },enabled=!busy) { Text("Load Debian index") }
        LazyColumn(Modifier.weight(1f),state=list) {
            items(page.rows,key={ it.pkg }) { app ->
                val installedHere = app.pkg in owned
                Row(Modifier.fillMaxWidth().clickable(enabled=!busy && !installedHere && !searching) {
                    focus.clearFocus()
                    select(app)
                }.padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
                    val icon = icons[app.pkg]
                    if (icon != null) coil.compose.AsyncImage(icon,null,Modifier.size(40.dp))
                    else LauncherIcon(app.bin,app.bin,null,40.dp,packageFallback=true)
                    Column(Modifier.weight(1f).padding(horizontal=14.dp)) {
                        Text(app.bin,color=Palette.Text,maxLines=1,overflow=TextOverflow.Ellipsis)
                        if (app.pkg != app.bin) Text(app.pkg,color=Palette.TextDim,style=MaterialTheme.typography.bodySmall)
                    }
                    if (installedHere) Icon(TermFoldIcons.Check,"Installed",tint=Palette.TextDim)
                    else Icon(TermFoldIcons.SaveToDevice,"Install "+app.pkg,tint=Palette.Accent)
                }
            }
            if (!searching && !loading && page.rows.isEmpty()) item {
                TextButton({ select(LinuxApp(query.trim(),"",true)) },enabled=!busy) { Text("Enter package manually") }
            }
        }
        if (index > 0 || page.more) Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.SpaceBetween) {
            IconButton({ changePage(-1) },enabled=index>0 && !searching) { Icon(TermFoldIcons.Back,"Previous page",tint=if (index>0) Palette.Accent else Palette.TextDim.copy(alpha=.35f)) }
            Text("Page "+(index+1),color=Palette.TextDim)
            IconButton({ changePage(1) },enabled=page.more && !searching) { Icon(TermFoldIcons.Forward,"Next page",tint=if (page.more) Palette.Accent else Palette.TextDim.copy(alpha=.35f)) }
        }
    }
    link?.let { url ->
        AlertDialog(onDismissRequest={ link=null },shape=RectangleShape,title={ Text("Install from URL") },
            text={ OutlinedTextField(url,{ link=it },label={ Text("HTTPS link") },
                placeholder={ Text(".deb or .AppImage") },shape=RectangleShape,singleLine=true) },
            dismissButton={ TextButton({ link=null }) { Text("Cancel") } },
            confirmButton={ TextButton({ link=null; LinuxApps.download(context,url) },
                enabled=!busy && runCatching { packageUrl(url) }.isSuccess) { Text("Download") } })
    }
}
