package com.termfold.app.linux

import android.graphics.*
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import com.termfold.app.ui.theme.TermFoldIcons
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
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
class LinuxActivity : ComponentActivity() {
    private var display: Desktop? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra("launcher")
        val app = LinuxApps.list(this).firstOrNull { it.id == id } ?: return finish()
        enableEdgeToEdge()
        setContent {
            TermFoldTheme {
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
                    var status by remember { mutableStateOf("Starting "+app.bin+"…") }
                    Column(Modifier.fillMaxSize().background(Palette.Bg).safeDrawingPadding()) {
                        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                            Text(app.bin, Modifier.weight(1f).padding(start=12.dp),color=Palette.Text)
                            IconButton({ display?.keyboard() }) { Icon(TermFoldIcons.Keyboard, "Keyboard", tint = Palette.Text) }
                            IconButton({ finish() }) { Icon(TermFoldIcons.Close, "Close", tint = Palette.Text) }
                        }
                        if (status.isNotEmpty()) Text(status,Modifier.padding(12.dp),color=Palette.TextDim,maxLines=6)
                        AndroidView(factory={ Desktop(this@LinuxActivity,app) { status=it }.also { display=it } },
                            modifier=Modifier.fillMaxSize())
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

private class Desktop(val host: LinuxActivity, val app: LinuxApp, val status: (String)->Unit) : View(host) {
    private val socket = LocalSocket()
    private val events=Channel<(Framebuffer)->Unit>(256)
    private val paint=Paint(Paint.FILTER_BITMAP_FLAG)
    private val bounds=RectF()
    @Volatile private var process: Process? = null
    @Volatile private var closed=false
    private var frame: Framebuffer?=null
    private var started=false
    init {
        isFocusableInTouchMode=true
        setBackgroundColor(Color.BLACK)
    }

    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        if (started || w<1 || h<1) return
        started=true
        val scale=(1280f/maxOf(w,h)).coerceAtMost(1.5f)
        val geometry="${(w*scale).toInt().coerceIn(640,1280)/2*2}x${(h*scale).toInt().coerceIn(480,1280)/2*2}"
        host.lifecycleScope.launch(Dispatchers.IO) {
            val number=kotlin.random.Random.nextInt(100,32000).toString()
            val guest="/tmp/tf-$number"
            val dir=File(ShellPaths.rootfsDir(context),guest.drop(1))
            if (!dir.mkdir()) {
                post { status("Cannot create display directory. Reopen the app.") }
                return@launch
            }
            val log=java.util.concurrent.atomic.AtomicReference("")
            try {
                val p=LinuxApps.process(context,"termfold-display.sh",number,guest,geometry,app.command)
                process=p
                if (closed) { p.outputStream.close(); return@launch }
                launch {
                    runCatching { p.inputStream.bufferedReader().forEachLine { if(it.isNotBlank()) log.set(it.take(240)) } }
                }
                val path=File(dir,"view")
                withTimeout(30000) {
                    while(!path.exists() && p.isAlive) delay(80)
                }
                check(p.isAlive) { "Display failed to start" }
                socket.connect(LocalSocketAddress(path.path,LocalSocketAddress.Namespace.FILESYSTEM))
                val fb=Framebuffer(socket.inputStream,socket.outputStream)
                fb.connect()
                post {
                    frame=fb
                    status("")
                    requestFocus()
                }
                // X clients can map their first window before the first incremental request.
                // Repaint during startup even if the user has not touched the screen yet.
                launch {
                    runCatching {
                        for (ms in listOf(500L, 1200L, 2400L)) {
                            delay(ms)
                            if (closed) break
                            fb.request(false)
                        }
                    }
                }
                launch { runCatching { for (event in events) event(fb) } }
                fb.pump { postInvalidateOnAnimation() }
            } catch (e: Exception) {
                if (!closed) post { status("App ended. "+log.get().ifEmpty { e.message ?: "Display closed" }) }
            } finally {
                close()
                val guestProcess = process
                if (guestProcess != null && !guestProcess.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) {
                    guestProcess.destroy()
                }
                dir.deleteRecursively()
            }
        }
    }
    fun close() {
        closed=true
        events.close()
        runCatching { process?.outputStream?.close() }
        runCatching { socket.shutdownInput() }
        runCatching { socket.shutdownOutput() }
        runCatching { socket.close() }
    }
    override fun onDraw(canvas: Canvas) {
        val image=frame?.bitmap ?: return
        val scale=minOf(width.toFloat()/image.width,height.toFloat()/image.height)
        val dx=(width-image.width*scale)/2
        val dy=(height-image.height*scale)/2
        bounds.set(dx,dy,width-dx,height-dy)
        synchronized(image) { canvas.drawBitmap(image,null,bounds,paint) }
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val image=frame?.bitmap ?: return true
        if (bounds.isEmpty) return true
        val x=((e.x-bounds.left)*image.width/bounds.width()).toInt()
        val y=((e.y-bounds.top)*image.height/bounds.height()).toInt()
        val buttons=when(e.actionMasked) {
            MotionEvent.ACTION_CANCEL,MotionEvent.ACTION_UP -> 0
            else -> if (e.isButtonPressed(MotionEvent.BUTTON_SECONDARY) || e.pointerCount>1) 4 else 1
        }
        if (events.trySend { it.pointer(x,y,buttons) }.isFailure && buttons == 0) {
            host.lifecycleScope.launch { runCatching { events.send { it.pointer(x,y,0) } } }
        }
        return true
    }
    fun keyboard() {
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
