package com.termfold.app.linux

import android.graphics.*
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Alignment
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Bundle
import android.text.InputType
import android.view.*
import android.view.inputmethod.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import com.termfold.app.ui.theme.TermFoldIcons
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import com.termfold.app.core.Folder
import com.termfold.app.core.Session
import com.termfold.app.shell.*
import com.termfold.app.ui.screens.TerminalScreen
import com.termfold.app.ui.theme.Palette
import com.termfold.app.ui.theme.TermFoldTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.File
import java.util.UUID

/** Accept only an opaque ID of a locally installed launcher, never command text from intents. */
/** Legacy pinned shortcuts still target this component and supply only a launcher ID. */
class LinuxActivity : android.app.Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra("launcher")
        LinuxApps.list(this).firstOrNull { it.id == id }?.let { LinuxApps.open(this, it) }
        finish()
    }
}

class LinuxWindowActivity : ComponentActivity() {
    private var display: Desktop? = null
    private var camera by mutableStateOf<Job?>(null)
    private var microphone by mutableStateOf<Job?>(null)
    internal fun stopInputs() {
        camera?.cancel()
        microphone?.cancel()
        camera = null
        microphone = null
    }
    override fun onPause() {
        stopInputs()
        super.onPause()
    }
    private fun enableInput(video: Boolean) {
        val current = display ?: return
        val dir = current.mediaDir ?: return
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        val job = lifecycleScope.launch(Dispatchers.IO) {
            try {
                if (video) streamDesktopCamera(applicationContext,dir) else recordDesktopAudio(dir)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("TermFoldMedia","Input unavailable",e)
                runOnUiThread {
                    android.widget.Toast.makeText(this@LinuxWindowActivity,"Input unavailable",android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
        if (video) camera = job else microphone = job
        job.invokeOnCompletion {
            runOnUiThread {
                if (camera === job) camera = null
                if (microphone === job) microphone = null
            }
        }
    }
    var testing = false
        private set
    private var pendingLink by mutableStateOf<java.net.URI?>(null)

    fun requestLink(link: java.net.URI) {
        if (hasWindowFocus() && pendingLink == null && !isFinishing) pendingLink = link
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra("launcher")
        val app = LinuxApps.list(this).firstOrNull { it.id == id } ?: return finish()
        enableEdgeToEdge()
        setContent {
            TermFoldTheme {
                pendingLink?.let { link ->
                    AlertDialog(
                        onDismissRequest = { pendingLink = null },
                        shape = androidx.compose.ui.graphics.RectangleShape,
                        title = { Text("Open ${link.host} on Android?") },
                        text = { Text(link.toASCIIString(), Modifier.verticalScroll(rememberScrollState())) },
                        confirmButton = {
                            TextButton(onClick = {
                                pendingLink = null
                                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse(link.toASCIIString()))
                                    .addCategory(android.content.Intent.CATEGORY_BROWSABLE)
                                try {
                                    startActivity(intent)
                                } catch (_: android.content.ActivityNotFoundException) {
                                    android.widget.Toast.makeText(this, "No browser available", android.widget.Toast.LENGTH_LONG).show()
                                }
                            }) { Text("Open") }
                        },
                        dismissButton = { TextButton(onClick = { pendingLink = null }) { Text("Cancel") } }
                    )
                }
                if (!app.desktop) {
                    var sessions by remember { mutableStateOf(listOf(Session(app.id,app.bin,app.command,0))) }
                    val folder = Folder("apps-"+app.id, app.bin, File(ShellPaths.rootfsDir(this),"root").path,0,sessions)
                    TerminalScreen(folder,app.id,onNewShell={
                        val next=UUID.randomUUID().toString()
                        sessions=sessions+Session(next,"Shell","",0)
                        next
                    },onBack={finish()},onRestart={TerminalHost.restart(this)},
                        modifier=Modifier.background(Palette.Bg).statusBarsPadding())
                } else {
                    val settings = remember { getSharedPreferences("linux_display",0) }
                    val metadata by produceState<Launcher?>(null,app) {
                        value = withContext(Dispatchers.IO) { launcher(this@LinuxWindowActivity, app) }
                    }
                    val resolved = metadata ?: return@TermFoldTheme
                    val entry = resolved.entry
                    LaunchedEffect(resolved) {
                        @Suppress("DEPRECATION")
                        setTaskDescription(android.app.ActivityManager.TaskDescription(entry.name, resolved.bitmap))
                    }
                    var firefoxMode by remember { mutableStateOf<Boolean?>(null) }
                    if (app.firefox && firefoxMode == null) {
                        AlertDialog(onDismissRequest={ finish() }, shape=androidx.compose.ui.graphics.RectangleShape,
                            title={ Text("Firefox tabs") },
                            text={ Text("If tabs crash while loading fonts, compatibility mode turns off Firefox’s content sandbox for this launch. Web pages could access your Linux files. Only use it with trusted content.") },
                            confirmButton={ TextButton({ firefoxMode=false }) { Text("Keep sandbox") } },
                            dismissButton={ TextButton({ firefoxMode=true }) { Text("Compatibility mode") } })
                        return@TermFoldTheme
                    }
                    var electron by remember {
                        mutableStateOf(if (app.firefox) false else if (entry.electron && !settings.contains(app.id)) null else settings.getBoolean(app.id,false))
                    }
                    if (electron == null) {
                        ElectronDialog(app, onDismiss={ finish() }, onChoice={ electron=it })
                        return@TermFoldTheme
                    }
                    var pointer by remember { mutableStateOf(false) }
                    val scaleKey = "scale-" + app.id
                    val mobileKey = "mobile-sites-" + app.id
                    val phone = resources.configuration.smallestScreenWidthDp < 600
                    val mobileSites = remember { app.firefox && settings.getBoolean(mobileKey,phone) }
                    val scalePercent = remember { settings.getInt(scaleKey,100) }
                    var sizing by remember { mutableStateOf(false) }
                    val cameraPermission = androidx.activity.compose.rememberLauncherForActivityResult(
                        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
                    ) { granted -> if (granted) lifecycleScope.launch { lifecycle.withResumed { enableInput(true) } } }
                    val micPermission = androidx.activity.compose.rememberLauncherForActivityResult(
                        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
                    ) { granted -> if (granted) lifecycleScope.launch { lifecycle.withResumed { enableInput(false) } } }
                    if (sizing) {
                        var value by remember { mutableIntStateOf(settings.getInt(scaleKey,100)) }
                        var mobile by remember { mutableStateOf(settings.getBoolean(mobileKey,phone)) }
                        AlertDialog(onDismissRequest={ sizing=false }, title={ Text("Display and devices") },
                            shape=androidx.compose.ui.graphics.RectangleShape, text={
                                Column(Modifier.verticalScroll(rememberScrollState())) {
                                    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                                        TextButton({ value-=10 },enabled=value>70) { Text("−") }
                                        Text("$value%",Modifier.weight(1f),textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                                        TextButton({ value+=10 },enabled=value<150) { Text("+") }
                                    }
                                    if (app.firefox) Row(verticalAlignment=Alignment.CenterVertically) {
                                        Text("Request mobile sites",Modifier.weight(1f))
                                        androidx.compose.material3.Switch(mobile,{ mobile=it })
                                    }
                                    Text("Applies next time this app opens.")
                                    HorizontalDivider(Modifier.padding(vertical=12.dp))
                                    Text("Inputs are shared with your Linux environment until you leave this window.")
                                    TextButton({
                                        if (microphone != null) microphone?.cancel()
                                        else micPermission.launch(android.Manifest.permission.RECORD_AUDIO)
                                    },enabled = display?.mediaDir?.resolve("input")?.exists() == true) {
                                        Text(if (microphone == null) "Enable microphone" else "Stop microphone")
                                    }
                                    TextButton({
                                        if (camera != null) camera?.cancel()
                                        else cameraPermission.launch(android.Manifest.permission.CAMERA)
                                    },enabled = display?.mediaDir != null) {
                                        Text(if (camera == null) "Enable camera" else "Stop camera")
                                    }
                                    if (camera != null) androidx.compose.foundation.text.selection.SelectionContainer {
                                        Text("/tmp/${display?.mediaDir?.name}/camera.mjpeg")
                                    }
                                }
                            },confirmButton={ TextButton({
                                val editor = settings.edit().putInt(scaleKey,value)
                                if (app.firefox) editor.putBoolean(mobileKey,mobile)
                                editor.apply()
                                sizing=false
                            }) { Text("Save") } },dismissButton={ TextButton({ sizing=false }) { Text("Cancel") } })
                    }
                    // null means the desktop has not yet drawn application content.
                    var childError by remember { mutableStateOf<String?>(null) }
                    var status by remember { mutableStateOf<String?>(null) }
                    var attempt by remember { mutableIntStateOf(0) }
                    var repairRequest by remember { mutableIntStateOf(0) }
                    Box(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize().background(Palette.Bg)
                            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))) {
                            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                                Spacer(Modifier.width(12.dp))
                                LauncherIcon(entry.name, app.bin, resolved, 28.dp, entry.name)
                                Spacer(Modifier.weight(1f))
                                RepairAction(app.pkg, status?.takeIf { it.isNotBlank() } ?: childError.orEmpty(),
                                    repairRequest, test = { restart ->
                                        if (restart) {
                                            stopInputs()
                                            display?.close()
                                            display = null
                                            status = null
                                            childError = null
                                            attempt++
                                        }
                                        testing = true
                                        try {
                                            withTimeoutOrNull(45000) {
                                                while (status == null) delay(200)
                                                if (restart) delay(1500)
                                                if (status == "" && childError == null) display?.snapshot() else null
                                            }
                                        } finally { testing = false }
                                    })
                                IconButton({ sizing=true }) { Icon(TermFoldIcons.Sliders,"Display size and devices",
                                    tint=if (camera != null || microphone != null) Palette.Accent else Palette.Text) }
                                IconButton({
                                    pointer=!pointer
                                    display?.showPointer(pointer)
                                }) {
                                    Icon(TermFoldIcons.Pointer,if (pointer) "Hide pointer" else "Show pointer",
                                        tint=if (pointer) Palette.Accent else Palette.TextDim)
                                }
                                IconButton({ display?.toggleKeyboard() }) { Icon(TermFoldIcons.Keyboard, "Keyboard", tint = Palette.Text) }
                                IconButton({ finish() }) { Icon(TermFoldIcons.Close, "Close", tint = Palette.Text) }
                            }
                            Box(Modifier.fillMaxSize()) {
                                val density = LocalDensity.current
                                val safe = WindowInsets.systemBars.union(WindowInsets.displayCutout)
                                val overlap = (WindowInsets.ime.getBottom(density) - safe.getBottom(density)).coerceAtLeast(0)
                                key(attempt) {
                                    val generation = attempt
                                    AndroidView(factory={
                                        Desktop(this@LinuxWindowActivity,entry,when {
                                            firefoxMode==true -> "firefox"
                                            electron==true -> "electron"
                                            else -> "standard"
                                        },scalePercent,mobileSites,pointer,{
                                            if (attempt == generation && childError == null) childError=it
                                        }) { if (attempt == generation) status=it }.also { display=it }
                                    }, modifier=Modifier.fillMaxSize(), update = { it.keyboardOverlap(overlap) })
                                }
                                val failure=status?.takeIf { it.isNotBlank() }
                                if (failure != null) Column(Modifier.fillMaxSize().background(Palette.Bg)
                                    .verticalScroll(rememberScrollState()).padding(12.dp)) {
                                    RepairButton { repairRequest++ }
                                    Text(failure,color=Palette.TextDim)
                                } else if (childError != null) {
                                    Row(Modifier.fillMaxWidth().background(Palette.Bg),
                                        verticalAlignment=Alignment.CenterVertically) {
                                        RepairButton { repairRequest++ }
                                        Spacer(Modifier.weight(1f))
                                        IconButton({ childError=null }) { Icon(TermFoldIcons.Close,"Dismiss",tint=Palette.Text) }
                                    }
                                }
                            }
                        }
                        AnimatedVisibility(visible = status == null, enter = EnterTransition.None,
                            exit = fadeOut(tween(150))) {
                            Box(Modifier.fillMaxSize().background(Palette.Bg)
                                .pointerInput(Unit) { detectTapGestures { } },
                                contentAlignment = Alignment.Center) {
                                LauncherIcon(entry.name, app.bin, resolved, 76.dp, entry.name)
                                androidx.compose.material3.LinearProgressIndicator(
                                    modifier = Modifier.offset(y = 62.dp).width(64.dp).height(2.dp),
                                    color = Palette.Accent, trackColor = Palette.Field)
                            }
                        }
                    }
                }
            }
        }
    }
    override fun onDestroy() {
        display?.close()
        super.onDestroy()
    }
}

private class Desktop(val host: LinuxWindowActivity, val entry: DesktopEntry, val launchMode: String, private val scalePercent: Int,
    private val mobileSites: Boolean, @Volatile private var pointerVisible: Boolean, val childFailure: (String)->Unit, val status: (String)->Unit) : android.widget.FrameLayout(host) {
    private val socket = LocalSocket()
    private val frames = LocalSocket()
    private val events=Channel<(Framebuffer)->Unit>(256)
    private val paint=Paint(Paint.FILTER_BITMAP_FLAG)
    private val screen = SurfaceView(host)
    @Volatile private var surfaceReady = false
    private val surfaceLock = Any()
    private val repaints = Channel<Unit>(Channel.CONFLATED)
    private val bounds=RectF()
    @Volatile private var process: Process? = null
    @Volatile var mediaDir: File? = null
        private set
    private var sound: Job? = null
    @Volatile private var closed=false
    @Volatile private var renderer: Process? = null
    @Volatile private var frame: Framebuffer?=null
    private val rune = entry.executable.substringAfterLast('/') == "opencode-rune"

    private suspend fun startRenderer(dir: File) {
        val libs = context.applicationInfo.nativeLibraryDir
        val server = File(libs, "libvirglserver.so")
        if (!server.canExecute()) return
        val socketFile = File(dir, "gpu")
        val probe = File(dir, "probe")
        context.assets.open("gl-probe-arm64").use { src -> probe.outputStream().use { src.copyTo(it) } }
        probe.setExecutable(true)
        val command = "exec -a virgl_test_server_android \"\$1\" --socket-path \"\$2\""
        val child = ProcessBuilder("/system/bin/sh", "-c", command, "termfold", server.path, socketFile.path)
            .directory(dir)
            .redirectErrorStream(true)
            .apply { environment()["LD_LIBRARY_PATH"] = libs }
            .start()
        renderer = child
        child.outputStream.close()
        host.lifecycleScope.launch(Dispatchers.IO) {
            runCatching { child.inputStream.bufferedReader().forEachLine { line ->
                if (line.startsWith("Failed")) android.util.Log.w("TermFoldGL", line.take(180))
            } }
        }
        repeat(40) {
            if (closed || !child.isAlive || socketFile.exists()) return
            delay(20)
        }
    }
    private var started=false
    init {
        isFocusableInTouchMode=true
        screen.holder.setFormat(PixelFormat.RGB_565)
        screen.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                surfaceReady = true
                host.lifecycleScope.launch(Dispatchers.IO) { present() }
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                synchronized(surfaceLock) { surfaceReady = false }
            }
        })
        addView(screen, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        if (started || w<1 || h<1) return
        started=true
        host.lifecycleScope.launch(Dispatchers.IO) {
            for (request in repaints) present()
        }
        val viewport = desktopSize(w,h,resources.displayMetrics.density,scalePercent,entry.executable)
        val geometry = viewport.geometry
        val dpi = viewport.dpi
        val current = display?.mode
        val hz = display?.supportedModes?.filter {
            it.physicalWidth == current?.physicalWidth && it.physicalHeight == current?.physicalHeight
        }?.maxOfOrNull { it.refreshRate } ?: 60f
        host.window.attributes = host.window.attributes.apply { preferredRefreshRate = hz }
        if (android.os.Build.VERSION.SDK_INT >= 35) setRequestedFrameRate(hz)
        val fps = kotlin.math.round(hz).toInt().coerceIn(1, 240)
        host.lifecycleScope.launch(Dispatchers.IO) {
            val key = host.intent.dataString ?: return@launch
            DisplaySessions.run(key) { if (!closed) runDisplay(geometry, dpi, fps, w.toLong() * h) }
        }
    }

    private suspend fun runDisplay(geometry: String, dpi: Int, fps: Int, pixels: Long) = coroutineScope {
        val number=kotlin.random.Random.nextInt(100,32000).toString()
        val guest="/tmp/tf-$number"
        val dir=File(ShellPaths.rootfsDir(context),guest.drop(1))
        if (!dir.mkdir()) {
            post { status("Cannot create display directory. Reopen the app.") }
            return@coroutineScope
        }
        val log=java.util.concurrent.atomic.AtomicReference("")
        try {
            runCatching { android.system.Os.mkfifo(File(dir,"camera.mjpeg").path, 384) }
            mediaDir = dir
            runCatching { startRenderer(dir) }.onFailure { android.util.Log.w("TermFoldGL","GPU bridge unavailable",it) }
            if (closed) return@coroutineScope
            val fast = android.os.Build.VERSION.SDK_INT >= 30 &&
                android.os.Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a" && pixels <= 6_000_000 &&
                runCatching {
                    val helper = File(dir,"capture")
                    context.assets.open("x-frame-arm64").use { src -> helper.outputStream().use { src.copyTo(it) } }
                    helper.setExecutable(true)
                }.getOrDefault(false)
            val p=LinuxApps.process(context,"termfold-display.sh",number,guest,geometry,entry.executable,
                dpi.toString(), launchMode, fps.toString(),
                if (mobileSites) android.os.Build.VERSION.RELEASE.substringBefore('.').toIntOrNull()?.toString() ?: "10" else "")
            process=p
            if (closed) { p.outputStream.close(); return@coroutineScope }
            launch {
                runCatching { p.inputStream.bufferedReader().forEachLine { if(it.isNotBlank()) {
                    if (it == "TermFoldAudio: ready") {
                        if (!closed && sound == null) sound = launch(Dispatchers.IO) {
                            try { playDesktopAudio(dir) }
                            catch (e: Exception) {
                                if (!closed) android.util.Log.w("TermFoldMedia","Audio unavailable",e)
                            }
                        }
                    } else if (it.startsWith("TermFoldURL:")) {
                        desktopLink(it)?.let { link -> post { if (!closed) host.requestLink(link) } }
                    } else if (it.startsWith("TermFoldGL:")) {
                        android.util.Log.i("TermFoldGL",it.take(200))
                        if (it == "TermFoldGL: software") renderer?.destroy()
                    } else {
                        val line = it.take(300)
                        val tail = (log.get() + "\n" + line).lines().takeLast(12).joinToString("\n")
                        log.set(tail)
                        if (isChildFailure(line)) post { childFailure(tail) }
                    }
                } } }
            }
            val path=File(dir,"view")
            withTimeout(30000) {
                while(!path.exists() && p.isAlive) delay(80)
            }
            check(p.isAlive) { "Display failed to start" }
            socket.connect(LocalSocketAddress(path.path,LocalSocketAddress.Namespace.FILESYSTEM))
            val fb=Framebuffer(socket.fileDescriptor,socket.outputStream)
            fb.shared=fast
            fb.connect()
            frame=fb
            if (fast && android.os.Build.VERSION.SDK_INT >= 30) launch {
                try {
                    val endpoint = File(dir, "frames")
                    withTimeout(2000) { while (!endpoint.exists() && !closed) delay(20) }
                    if (!closed) readFrames(endpoint,fb)
                } catch (ex: Exception) {
                    if (!closed) android.util.Log.w("TermFoldGL", "Using socket frames",ex)
                } finally {
                    runCatching { frames.close() }
                    fb.shared=false
                    if (!closed) runCatching { fb.request(false) }
                }
            }
            post {
                invalidate()
                requestFocus()
                // A deliberately blank window must still be reachable.
                if (starting && !closed) postDelayed(reveal, 25000)
            }
            // X clients can map their first window before the first incremental request.
            // Repaint during startup even if the user has not touched the screen yet.
            launch {
                runCatching {
                    val attempts = if (rune) 5 else 3
                    for (step in 0 until attempts) {
                        delay(if (rune) 2000L + step * 1000L else when (step) { 0 -> 500L; 1 -> 1200L; else -> 2400L })
                        if (closed) break
                        if (rune) {
                            if (!starting) break
                            // Rune can park its first render even with pointer motion.
                            // A bare Shift wakes its event loop without typing or clicking.
                            synchronized(fb) {
                                if (starting && !closed) {
                                    fb.key(0xffe1, true)
                                    fb.key(0xffe1, false)
                                }
                            }
                        }
                        if (!rune || !fb.shared) fb.request(false)
                    }
                }
            }
            launch { runCatching { for (event in events) event(fb) } }
            fb.pump { present() }
        } catch (e: Exception) {
            if (!closed) {
                // The launcher records a successful client exit before tearing down X.
                if (File(dir, "client-closed").isFile) {
                    post {
                        if (isAttachedToWindow) {
                            if (host.testing) status("App closed during verification.") else host.finish()
                        }
                    }
                    return@coroutineScope
                }
                delay(150)
                val detail = log.get().trim().ifEmpty { e.message ?: "Display closed" }
                post { status("App ended.\n" + detail) }
            }
        } finally {
            close()
            val guestProcess = process
            if (guestProcess != null && !guestProcess.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) {
                guestProcess.destroy()
            }
            dir.deleteRecursively()
        }
    }
    fun close() {
        closed=true
        mediaDir = null
        sound?.cancel()
        host.runOnUiThread { if (isAttachedToWindow) host.stopInputs() }
        post {
            removeCallbacks(reveal)
            removeCallbacks(hold)
            removeCallbacks(checkKeyboard)
            removeCallbacks(coast)
        }
        events.close()
        repaints.close()
        renderer?.destroy()
        runCatching { frames.shutdownInput() }
        runCatching { frames.close() }
        runCatching { process?.outputStream?.close() }
        runCatching { socket.shutdownInput() }
        runCatching { socket.shutdownOutput() }
        runCatching { socket.close() }
    }
    // Read only this guest's framebuffer, never the Android display or the repair chat.
    suspend fun snapshot(): Bitmap? = withContext(Dispatchers.Default) {
        val source = frame ?: return@withContext null
        if (closed || !source.hasContent()) return@withContext null
        val scale = minOf(1f, 1280f / maxOf(source.width, source.height))
        val bitmap = Bitmap.createBitmap((source.width * scale).toInt().coerceAtLeast(1),
            (source.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        source.draw(Canvas(bitmap), 0f, 0f, scale, Paint(Paint.FILTER_BITMAP_FLAG))
        bitmap.takeUnless { closed }
    }
    @androidx.annotation.RequiresApi(30)
    private fun readFrames(endpoint: File, fb: Framebuffer) {
        frames.connect(LocalSocketAddress(endpoint.path,LocalSocketAddress.Namespace.FILESYSTEM))
        val size = fb.width * fb.height * 4L
        // Linux MFD_CLOEXEC | MFD_ALLOW_SEALING. Prevent the guest from resizing
        // the mapping while Android reads it, even on an unexpected client exit.
        val fd = android.system.Os.memfd_create("termfold-frame", 0x0001 or 0x0002)
        try {
            android.system.Os.ftruncate(fd, size)
            val addSeals = 1033
            val sealSize = 1 or 2 or 4 // F_SEAL_SEAL | F_SEAL_SHRINK | F_SEAL_GROW
            check(android.system.Os.fcntlInt(fd, addSeals, sealSize) == 0)
            java.io.FileInputStream(fd).use { stream ->
                val data = stream.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, size)
                frames.setFileDescriptorsForSend(arrayOf(fd))
                val output = frames.outputStream
                output.write(1)
                frames.setFileDescriptorsForSend(null)
                val input = java.io.DataInputStream(frames.inputStream)
                val header = ByteArray(4)
                frames.soTimeout = 3000
                var first = true
                while (!closed) {
                    input.readFully(header)
                    val top = ((header[0].toInt() and 255) shl 8) or (header[1].toInt() and 255)
                    val count = ((header[2].toInt() and 255) shl 8) or (header[3].toInt() and 255)
                    fb.copyRows(data, top, count)
                    if (first) {
                        frames.soTimeout = 0 // An idle application may go indefinitely without changes.
                        android.util.Log.i("TermFoldGL", "Shared display active")
                        first = false
                    }
                    output.write(if (rune && starting) 2 else 1)
                    present()
                }
            }
        } finally {
            if (fd.valid()) android.system.Os.close(fd)
        }
    }

    @Volatile private var starting = true
    private val reveal = object : Runnable {
        override fun run() {
            if (!closed && starting) {
                starting = false
                removeCallbacks(this)
                status("")
            }
        }
    }

    // Present on the reader thread without involving Compose or the UI thread.
    private fun present() {
        val image = frame ?: return
        synchronized(surfaceLock) {
            if (closed || !surfaceReady) return
            val canvas = screen.holder.lockCanvas() ?: return
            try {
                val scale = minOf(canvas.width.toFloat()/image.width, canvas.height.toFloat()/image.height)
                val dx = (canvas.width-image.width*scale)/2f
                val dy = (canvas.height-image.height*scale)/2f
                val offset = pan
                if (dx > 0 || dy > 0 || offset > 0) canvas.drawColor(Color.BLACK)
                paint.isFilterBitmap = scale != 1f
                image.draw(canvas, dx, dy - offset, scale, paint)
            } finally {
                screen.holder.unlockCanvasAndPost(canvas)
            }
            if (starting && image.hasContent()) post(reveal)
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val image=frame ?: return
        val scale=minOf(width.toFloat()/image.width,height.toFloat()/image.height)
        val dx=(width-image.width*scale)/2f
        val dy=(height-image.height*scale)/2f
        bounds.set(dx,dy-pan,width-dx,height-dy-pan)
        if (pointerVisible) {
            canvas.save()
            canvas.translate(dx+cursorX*scale, dy-pan+cursorY*scale)
            canvas.scale(resources.displayMetrics.density,resources.displayMetrics.density)
            arrowPaint.style=Paint.Style.STROKE
            arrowPaint.color=Color.WHITE
            canvas.drawPath(arrow,arrowPaint)
            arrowPaint.style=Paint.Style.FILL
            arrowPaint.color=Color.BLACK
            canvas.drawPath(arrow,arrowPaint)
            canvas.restore()
        }
    }
    private var cursorX = 0
    private var cursorY = 0
    private val arrowPaint=Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth=2f }
    private val arrow=Path().apply {
        moveTo(0f,0f)
        lineTo(15f,11f)
        lineTo(6f,12f)
        lineTo(2f,19f)
        close()
    }
    private val velocity = VelocityTracker.obtain()
    private var speed = 0f
    private var remainder = 0f
    private var lastFlingTime = 0L
    private val coast = object: Runnable {
        override fun run() {
            if (closed) return
            val now = android.os.SystemClock.uptimeMillis()
            val elapsed = (now-lastFlingTime).coerceIn(1, 50)
            lastFlingTime = now
            remainder += speed * elapsed / 1000f
            val steps = remainder.toInt()
            remainder -= steps
            wheel(mouseX,mouseY,steps)
            speed *= kotlin.math.exp(-elapsed/145f)
            if (kotlin.math.abs(speed)>3) postOnAnimation(this)
        }
    }
    private val checkKeyboard = Runnable {
        if (!closed && frame?.textCursor == true && hasWindowFocus()) keyboard()
    }
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var mouseX = 0
    private var mouseY = 0
    private var dragging = false
    private var scrolling = false
    private var sentSteps = 0
    private val hold = Runnable {
        if (!scrolling && !dragging) {
            dragging = true
            val x = mouseX
            val y = mouseY
            events.trySend { it.pointer(x, y, 1) }
        }
    }

    private fun wheel(x: Int, y: Int, steps: Int) {
        if (steps == 0) return
        events.trySend { fb ->
            repeat(kotlin.math.abs(steps).coerceAtMost(12)) {
                fb.pointer(x, y, if (steps > 0) 16 else 8)
                fb.pointer(x, y, 0)
            }
        }
    }

    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.actionMasked != MotionEvent.ACTION_SCROLL || bounds.isEmpty) return super.onGenericMotionEvent(e)
        val image = frame ?: return false
        wheel(((e.x-bounds.left)*image.width/bounds.width()).toInt(),
            ((e.y-bounds.top)*image.height/bounds.height()).toInt(),
            -e.getAxisValue(MotionEvent.AXIS_VSCROLL).toInt())
        return true
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val image=frame ?: return true
        if (bounds.isEmpty) return true
        val x=((e.x-bounds.left)*image.width/bounds.width()).toInt()
        val y=((e.y-bounds.top)*image.height/bounds.height()).toInt()
        cursorX=x
        cursorY=y
        if (pointerVisible) postInvalidateOnAnimation()
        val button=if (e.isButtonPressed(MotionEvent.BUTTON_SECONDARY)) 4 else 1
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                removeCallbacks(coast)
                removeCallbacks(checkKeyboard)
                velocity.clear()
                velocity.addMovement(e)
                downX=e.x
                downY=e.y
                mouseX=x
                mouseY=y
                scrolling=false
                sentSteps=0
                dragging=e.getToolType(0)!=MotionEvent.TOOL_TYPE_FINGER
                if (dragging) events.trySend { it.pointer(x,y,button) }
                else postDelayed(hold,ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> {
                velocity.addMovement(e)
                val dx=kotlin.math.abs(e.x-downX)
                val dy=kotlin.math.abs(e.y-downY)
                if (!dragging && !scrolling && maxOf(dx,dy)>touchSlop) {
                    removeCallbacks(hold)
                    scrolling=dy>=dx
                    if (!scrolling) hold.run()
                }
                if (scrolling) {
                    val steps=scrollSteps(downY-e.y,resources.displayMetrics.density,touchSlop)
                    wheel(mouseX,mouseY,steps-sentSteps)
                    sentSteps=steps
                } else if (dragging) events.trySend { it.pointer(x,y,button) }
            }
            MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold)
                if (scrolling && e.actionMasked==MotionEvent.ACTION_UP) {
                    velocity.addMovement(e)
                    velocity.computeCurrentVelocity(1000)
                    speed=(-velocity.yVelocity/(28f*resources.displayMetrics.density)).coerceIn(-65f,65f)
                    if (kotlin.math.abs(speed)>16f) {
                        remainder=0f
                        lastFlingTime=android.os.SystemClock.uptimeMillis()
                        postOnAnimation(coast)
                    }
                }
                if (!scrolling) {
                    val click = !dragging && e.actionMasked==MotionEvent.ACTION_UP
                    if (click) {
                        // Keep the target in unshifted display coordinates, even on a second tap.
                        targetY = y.toFloat() / image.height
                        postDelayed(checkKeyboard,150)
                    }
                    val finish: (Framebuffer) -> Unit = {
                        if (click) it.pointer(x,y,button)
                        it.pointer(x,y,0)
                    }
                    if (events.trySend(finish).isFailure) {
                        host.lifecycleScope.launch { runCatching { events.send(finish) } }
                    }
                }
                dragging=false
                scrolling=false
            }
        }
        return true
    }
    fun showPointer(visible: Boolean) {
        pointerVisible = visible
        if (visible && cursorX == 0 && cursorY == 0) {
            cursorX = (frame?.width ?: 0)/2
            cursorY = (frame?.height ?: 0)/2
        }
        invalidate()
    }

    @Volatile private var pan = 0
    private var targetY = 1f

    fun keyboardOverlap(overlap: Int) {
        val image = frame ?: return
        if (height == 0 || width == 0) return
        val scale = minOf(width.toFloat() / image.width, height.toFloat() / image.height)
        val target = height / 2f + (targetY - .5f) * image.height * scale
        val next = keyboardPan(height, overlap, target.toInt(), (64 * resources.displayMetrics.density).toInt())
        if (pan == next) return
        // Pan inside the fixed canvas. Moving SurfaceView itself can obscure the toolbar.
        bounds.offset(0f, (pan - next).toFloat())
        pan = next
        repaints.trySend(Unit)
        invalidate()
    }

    fun toggleKeyboard() {
        removeCallbacks(checkKeyboard)
        val visible = androidx.core.view.ViewCompat.getRootWindowInsets(this)
            ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
        if (visible) context.getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(windowToken, 0)
        else keyboard()
    }

    private fun keyboard() {
        requestFocus()
        context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this,InputMethodManager.SHOW_IMPLICIT)
    }
    override fun onCheckIsTextEditor()=true
    override fun onCreateInputConnection(info: EditorInfo): InputConnection {
        info.inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        info.imeOptions=EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return object: BaseInputConnection(this,false) {
            override fun commitText(text:CharSequence?,newCursorPosition:Int):Boolean {
                val keys=text?.toString()?.codePoints()?.toArray() ?: return false
                return events.trySend { fb ->
                    for (key in keys) {
                        val symbol=if(key==10) 0xff0d else if(key>255) 0x01000000 or key else key
                        fb.key(symbol,true);fb.key(symbol,false)
                    }
                }.isSuccess
            }
            override fun deleteSurroundingText(beforeLength:Int,afterLength:Int):Boolean =
                events.trySend { fb -> repeat(beforeLength.coerceIn(0,256)) { fb.key(0xff08,true);fb.key(0xff08,false) } }.isSuccess
        }
    }
    override fun dispatchKeyEvent(e:KeyEvent):Boolean {
        val symbol=when(e.keyCode) {
            KeyEvent.KEYCODE_ENTER -> 0xff0d
            KeyEvent.KEYCODE_TAB -> 0xff09
            KeyEvent.KEYCODE_ESCAPE -> 0xff1b
            KeyEvent.KEYCODE_DEL -> 0xff08
            KeyEvent.KEYCODE_CTRL_LEFT,KeyEvent.KEYCODE_CTRL_RIGHT -> 0xffe3
            KeyEvent.KEYCODE_SHIFT_LEFT,KeyEvent.KEYCODE_SHIFT_RIGHT -> 0xffe1
            KeyEvent.KEYCODE_DPAD_LEFT -> 0xff51
            KeyEvent.KEYCODE_DPAD_UP -> 0xff52
            KeyEvent.KEYCODE_DPAD_RIGHT -> 0xff53
            KeyEvent.KEYCODE_DPAD_DOWN -> 0xff54
            else -> e.getUnicodeChar(e.metaState and KeyEvent.META_CTRL_MASK.inv())
        }
        if (symbol<=0) return super.dispatchKeyEvent(e)
        val down=e.action==KeyEvent.ACTION_DOWN
        return events.trySend { it.key(symbol,down) }.isSuccess
    }
}
