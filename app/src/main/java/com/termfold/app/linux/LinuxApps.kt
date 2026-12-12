package com.termfold.app.linux

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import com.termfold.app.R
import com.termfold.app.shell.ProotCommand
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

internal data class LinuxApp(val pkg: String, val bin: String, val desktop: Boolean, val id: String = "", val image: Boolean = false) {
    val firefox get() = !image && pkg in setOf("firefox","firefox-esr") && bin in setOf("firefox","firefox-esr")
    val command get() = if (image) "/opt/termfold-images/$id/AppRun" else bin
    val valid get() = (!image || (pkg == "image-$id" && id.matches(Regex("[0-9a-f-]{36}")))) &&
        pkg.matches(Regex("[a-z0-9][a-z0-9.+-]{1,100}")) &&
        bin.matches(Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,100}"))
}

internal data class PackageProgress(val stage: String, val fraction: Float? = null) {
    companion object {
        fun parse(line: String): PackageProgress? {
            val parts = line.split(':', limit = 4)
            val stage = when (parts.first()) {
                "dlstatus" -> "Downloading"
                "pmstatus" -> "Installing"
                else -> return null
            }
            val number = parts.getOrNull(2)?.toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
            return PackageProgress(stage, number.coerceIn(0f, 100f) / 100f)
        }
    }
}

internal fun needsRegularUser(script: String, executable: String?): Boolean =
    script == "termfold-display.sh" && executable?.substringAfterLast('/') in
        setOf("vlc", "cvlc", "qvlc", "nvlc", "rvlc")

internal object LinuxApps {
    val suggestions = listOf(
        LinuxApp("firefox-esr","firefox-esr",true), LinuxApp("inkscape","inkscape",true),
        LinuxApp("vlc","vlc",true), LinuxApp("libreoffice","libreoffice",true),
        LinuxApp("x11-apps","xclock",true), LinuxApp("mousepad","mousepad",true),
        LinuxApp("galculator","galculator",true), LinuxApp("gimp","gimp",true),
        LinuxApp("htop","htop",false), LinuxApp("neovim","nvim",false),
        LinuxApp("nano","nano",false), LinuxApp("mc","mc",false),
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private fun prefs(c: Context) = c.getSharedPreferences("linux_launchers", Context.MODE_PRIVATE)
    fun list(c: Context) = prefs(c).all.mapNotNull { (id, data) ->
        val parts = (data as? String)?.split('/') ?: return@mapNotNull null
        if (parts.size == 3) LinuxApp(parts[0],parts[1],parts[2].endsWith("desktop"),id,parts[2].startsWith("image-")).takeIf { it.valid } else null
    }.sortedBy { it.bin }
    val message = MutableStateFlow("")
    val operation = MutableStateFlow<LinuxApp?>(null)
    val progress = MutableStateFlow(PackageProgress("Preparing"))
    val revision = MutableStateFlow(0)
    // Keep the exported entry point stable for shortcuts pinned before document windows.
    private fun intent(c: Context, app: LinuxApp) = Intent(c, LinuxActivity::class.java)
        .setAction(Intent.ACTION_MAIN).putExtra("launcher", app.id)

    fun open(c: Context, app: LinuxApp) {
        val window = Intent(c, LinuxWindowActivity::class.java)
            .setData(Uri.fromParts("termfold-window", app.id, null))
            .putExtra("launcher", app.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
        // Move the whole document without clearing its activity or re-running the launcher.
        // Android also matches the component + data URI if two starts race.
        for (task in c.getSystemService(ActivityManager::class.java).appTasks) {
            try {
                val base = task.taskInfo.baseIntent
                if (base.component == window.component && base.data == window.data) {
                    task.moveToFront()
                    return
                }
            } catch (_: IllegalArgumentException) {
                // The user dismissed this task from Recents during enumeration.
            }
        }
        c.startActivity(window)
    }

    fun pin(c: Context, app: LinuxApp, launcher: Launcher?) {
        val manager = c.getSystemService(ShortcutManager::class.java)
        val info = ShortcutInfo.Builder(c,app.id).setShortLabel(launcher?.entry?.name ?: app.bin)
            .setIcon(launcher?.bitmap?.let(Icon::createWithBitmap) ?: Icon.createWithResource(c,R.mipmap.ic_launcher))
            .setIntent(intent(c,app)).build()
        if (manager?.isRequestPinShortcutSupported != true || !manager.requestPinShortcut(info,null))
            message.value = "This launcher cannot pin shortcuts."
    }

    fun process(c: Context, script: String, vararg args: String): Process {
        val code = c.assets.open(script).bufferedReader().use { it.readText() }.replace("\r\n","\n")
        val argv = listOf("/bin/bash","-c",code,"termfold") + args
        // The fourth display argument is the resolved executable, including absolute .desktop paths.
        val asNobody = needsRegularUser(script, args.getOrNull(3))
        return ProcessBuilder(ProotCommand.build(c,argv, asNobody = asNobody)).apply {
            environment().clear()
            environment().putAll(ProotCommand.hostEnvironment(c))
            redirectErrorStream(true)
        }.start().also { if (script != "termfold-display.sh") it.outputStream.close() }
    }

    val pending = MutableStateFlow<LocalPackage?>(null)

    fun inspect(context: Context, uri: Uri) = inspect(context) { LocalPackage.read(it, uri) }

    fun download(context: Context, url: String) = inspect(context) { LocalPackage.download(it, url) }

    private fun inspect(context: Context, read: (Context) -> LocalPackage) {
        val c = context.applicationContext
        if (pending.value != null || !operation.compareAndSet(null, LinuxApp("local", "Import", false))) return
        message.value = ""
        progress.value = PackageProgress("Reading file")
        scope.launch {
            try {
                pending.value = read(c)
            } catch (e: Exception) {
                message.value = e.message ?: "Cannot read file."
            } finally {
                operation.value = null
            }
        }
    }

    fun discard(local: LocalPackage) {
        if (pending.compareAndSet(local, null)) scope.launch { local.file.delete() }
    }

    fun install(context: Context, app: LinuxApp, local: LocalPackage? = null) =
        change(context, app, false, local)
    fun uninstall(context: Context, app: LinuxApp) = change(context, app, true)

    private fun change(context: Context, app: LinuxApp, remove: Boolean, local: LocalPackage? = null) {
        if (!app.valid || !operation.compareAndSet(null, app)) return
        val c = context.applicationContext
        if (local != null) pending.value = null
        message.value = ""
        progress.value = PackageProgress(when {
            remove -> "Uninstalling"
            local != null -> "Preparing"
            else -> "Updating index"
        })
        scope.launch {
            try {
                val mode = if (app.desktop) "desktop" else "terminal"
                val script = if (remove) "termfold-app-remove.sh" else "termfold-app-install.sh"
                val p = process(c, script, app.pkg, app.bin, mode, local?.path.orEmpty(),
                    if (app.image) app.id else "", (local?.offset ?: 0L).toString())
                val tail = ArrayDeque<String>()
                var firstError: String? = null
                p.inputStream.bufferedReader().forEachLine { line ->
                    val step = PackageProgress.parse(line)
                    if (line == "Extracting AppImage") progress.value = PackageProgress(line)
                    else if (step != null) progress.value = step
                    else if (line.isNotBlank()) {
                        if (firstError == null && (line.startsWith("dpkg: error processing") ||
                                line.startsWith("usermod: cannot lock") || line.startsWith("E: "))) {
                            firstError = line.take(220)
                        }
                        tail.addLast(line.take(220))
                        if (tail.size > 5) tail.removeFirst()
                    }
                }
                check(p.waitFor() == 0) {
                    (listOfNotNull(firstError) + tail).distinct().joinToString("\n").ifBlank { "Package operation failed" }
                }
                if (remove) {
                    val ids = list(c).filter { it.pkg == app.pkg && it.image == app.image }.map { it.id }
                    val editor = prefs(c).edit()
                    ids.forEach { editor.remove(it) }
                    editor.apply()
                    runCatching { c.getSystemService(ShortcutManager::class.java)?.disableShortcuts(ids) }
                        .onFailure { message.value = "Remove the shortcut from your home screen." }
                } else {
                    val id = if (app.image) app.id else list(c).firstOrNull {
                        !it.image && it.bin == app.bin && it.pkg == app.pkg
                    }?.id ?: UUID.randomUUID().toString()
                    val type = if (app.image) "image-$mode" else mode
                    prefs(c).edit().putString(id, "${app.pkg}/${app.bin}/$type").apply()
                }
                revision.value++
            } catch (e: Exception) {
                message.value = e.message ?: "Package operation failed"
            } finally {
                local?.file?.delete()
                operation.value = null
            }
        }
    }
}
