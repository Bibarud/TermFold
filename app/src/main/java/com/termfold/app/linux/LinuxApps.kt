package com.termfold.app.linux

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import com.termfold.app.R
import com.termfold.app.shell.ProotCommand
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.util.UUID

internal data class LinuxApp(val pkg: String, val bin: String, val desktop: Boolean, val id: String = "") {
    val valid get() = pkg.matches(Regex("[a-z0-9][a-z0-9.+-]{1,100}")) &&
        bin.matches(Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,100}"))
}

internal object LinuxApps {
    val suggestions = listOf(
        LinuxApp("x11-apps","xclock",true), LinuxApp("mousepad","mousepad",true),
        LinuxApp("galculator","galculator",true), LinuxApp("gimp","gimp",true),
        LinuxApp("htop","htop",false), LinuxApp("neovim","nvim",false),
        LinuxApp("nano","nano",false), LinuxApp("mc","mc",false),
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private fun prefs(c: Context) = c.getSharedPreferences("linux_launchers", Context.MODE_PRIVATE)
    fun list(c: Context) = prefs(c).all.mapNotNull { (id, data) ->
        val parts = (data as? String)?.split('/') ?: return@mapNotNull null
        if (parts.size == 3) LinuxApp(parts[0],parts[1],parts[2]=="desktop",id).takeIf { it.valid } else null
    }.sortedBy { it.bin }
    val message = MutableStateFlow("")
    val installing = MutableStateFlow(false)
    fun intent(c: Context, app: LinuxApp) = Intent(c, LinuxActivity::class.java)
        .setAction(Intent.ACTION_MAIN).putExtra("launcher", app.id)
    fun pin(c: Context, app: LinuxApp) {
        val manager = c.getSystemService(ShortcutManager::class.java)
        val info = ShortcutInfo.Builder(c,app.id).setShortLabel(app.bin)
            .setIcon(Icon.createWithResource(c,R.mipmap.ic_launcher))
            .setIntent(intent(c,app)).build()
        if (manager?.isRequestPinShortcutSupported != true || !manager.requestPinShortcut(info,null))
            message.value = "This launcher cannot pin shortcuts."
    }

    fun process(c: Context, script: String, vararg args: String): Process {
        val code = c.assets.open(script).bufferedReader().use { it.readText() }.replace("\r\n","\n")
        val argv = listOf("/bin/bash","-c",code,"termfold") + args
        return ProcessBuilder(ProotCommand.build(c,argv)).apply {
            environment().clear()
            environment().putAll(ProotCommand.hostEnvironment(c))
            redirectErrorStream(true)
        }.start().also { if (script != "termfold-display.sh") it.outputStream.close() }
    }

    fun install(context: Context, app: LinuxApp) {
        if (!app.valid || !installing.compareAndSet(false,true)) return
        val c = context.applicationContext
        message.value = "Preparing " + app.pkg
        scope.launch {
            try {
                val mode = if (app.desktop) "desktop" else "terminal"
                val p = process(c,"termfold-app-install.sh",app.pkg,app.bin,mode)
                val tail = ArrayDeque<String>()
                p.inputStream.bufferedReader().forEachLine { line ->
                    if (line.isNotBlank()) {
                        tail.addLast(line.take(220))
                        if (tail.size > 5) tail.removeFirst()
                        message.value = tail.last()
                    }
                }
                check(p.waitFor()==0) { tail.joinToString("\n").ifBlank { "Package installation failed" } }
                val id = list(c).firstOrNull { it.bin==app.bin }?.id ?: UUID.randomUUID().toString()
                prefs(c).edit().putString(id, "${app.pkg}/${app.bin}/$mode").apply()
                message.value = "Installed " + app.bin
            } catch (e: Exception) {
                message.value = e.message ?: "Installation failed"
            } finally {
                installing.value = false
            }
        }
    }
}
