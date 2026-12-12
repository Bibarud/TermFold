package com.termfold.app.linux

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.termfold.app.shell.ShellPaths
import java.io.File

internal data class DesktopEntry(
    val name: String,
    val executable: String,
    val icon: String,
    val electron: Boolean = false,
)

private val program = Regex("""/[A-Za-z0-9_.+@ /-]+""")
private val simple = Regex("[A-Za-z0-9][A-Za-z0-9._+-]*")

internal fun parseDesktop(text: String): DesktopEntry? {
    val fields = text.lineSequence().map { it.trim() }.dropWhile { it != "[Desktop Entry]" }
        .drop(1).takeWhile { !it.startsWith("[") }.filter { '=' in it }
        .associate { it.substringBefore('=') to it.substringAfter('=').trim() }
    if (fields["Type"] != "Application" || fields["Hidden"] == "true" || fields["NoDisplay"] == "true") return null
    val raw = fields["Exec"] ?: return null
    val path = if (raw.startsWith('"')) raw.drop(1).substringBefore('"') else raw.substringBefore(' ')
    if ((!path.matches(simple) && !path.matches(program)) || ".." in path.split('/')) return null
    return DesktopEntry(fields["Name"]?.take(60) ?: path.substringAfterLast('/'), path, fields["Icon"].orEmpty())
}

// Resolve only a package's own executables. Never evaluate an Exec line as shell code.
internal fun desktopEntry(root: File, app: LinuxApp): DesktopEntry {
    val fallback = DesktopEntry(app.bin, app.command, app.bin)
    if (!app.desktop || app.image) return fallback
    val manifest = root.resolve("var/lib/dpkg/info/" + app.pkg + ".list")
    if (!manifest.isFile) return fallback
    val files = manifest.useLines { lines -> lines.filter {
        it.startsWith("/usr/share/applications/") && it.endsWith(".desktop") ||
            it.startsWith("/opt/") || it.startsWith("/usr/bin/") || it.startsWith("/usr/lib/") ||
            it.startsWith("/usr/games/") || it.startsWith("/usr/share/" + app.pkg + "/")
    }.toSet() }
    val entries = files.asSequence().filter { it.startsWith("/usr/share/applications/") && it.endsWith(".desktop") }
        .mapNotNull { path ->
            val file = root.resolve(path.drop(1))
            if (!file.isFile || file.length() > 131072 || !file.canonicalFile.startsWith(root.canonicalFile)) return@mapNotNull null
            val entry = parseDesktop(file.readText()) ?: return@mapNotNull null
            val pathInPackage = files.firstOrNull {
                it == entry.executable || (!entry.executable.startsWith('/') &&
                    it in listOf("/usr/bin/" + entry.executable, "/usr/games/" + entry.executable))
            } ?: return@mapNotNull null
            if (!root.resolve(pathInPackage.drop(1)).canExecute()) return@mapNotNull null
            entry.copy(executable = pathInPackage)
        }.toList()
    val exact = entries.firstOrNull { it.executable.substringAfterLast('/') == app.bin }
    val candidate = exact ?: entries.singleOrNull()?.takeIf { app.bin == app.pkg }
    val path = candidate?.executable ?: files.firstOrNull { it == "/usr/bin/" + app.bin || it == "/usr/games/" + app.bin }
        ?: return fallback
    val dir = root.resolve(path.drop(1)).parentFile ?: return fallback
    val electron = dir.resolve("chrome-sandbox").isFile || dir.resolve("resources/app.asar").isFile ||
        dir.resolve("chrome_crashpad_handler").isFile || path == "/usr/bin/chromium"
    return (candidate ?: fallback).copy(executable = path, electron = electron)
}

internal data class Launcher(val entry: DesktopEntry, val bitmap: Bitmap?)

internal fun launcher(c: Context, app: LinuxApp): Launcher {
    val root = ShellPaths.rootfsDir(c)
    val entry = runCatching { desktopEntry(root, app) }.getOrNull() ?: DesktopEntry(app.bin, app.command, app.bin)
    val bitmap = runCatching {
        val files = sequence {
            if (app.image) {
                val dir = root.resolve("opt/termfold-images/" + app.id)
                yield(dir.resolve(".DirIcon"))
                yieldAll(dir.listFiles()?.filter { it.extension == "png" }.orEmpty())
            }
            for (name in listOf(entry.icon, app.bin, app.pkg).distinct()) {
                if (name.startsWith("/usr/share/") || name.startsWith("/opt/")) yield(root.resolve(name.drop(1)))
                if (!simple.matches(name)) continue
                val png = name.removeSuffix(".png") + ".png"
                for (size in listOf(128, 256, 96, 64, 512, 48, 32)) {
                    yield(root.resolve("usr/share/icons/hicolor/" + size + "x" + size + "/apps/" + png))
                }
                yield(root.resolve("usr/share/pixmaps/" + png))
            }
        }
        val icon = files.firstOrNull { it.isFile && it.length() in 1..4_194_304 &&
            it.canonicalFile.startsWith(root.canonicalFile) } ?: return@runCatching null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(icon.path, opts)
        if (opts.outWidth !in 1..4096 || opts.outHeight !in 1..4096) return@runCatching null
        opts.inJustDecodeBounds = false
        opts.inSampleSize = (maxOf(opts.outWidth, opts.outHeight) / 192).coerceAtLeast(1)
        BitmapFactory.decodeFile(icon.path, opts)
    }.getOrNull()
    return Launcher(entry, bitmap)
}

internal data class DesktopSize(val geometry: String, val dpi: Int)

internal fun desktopSize(width: Int, height: Int, density: Float, percent: Int = 100, executable: String = ""): DesktopSize {
    // Keep the display pixel-for-pixel. Cap exceptionally large external displays so
    // two RGB565 buffers and the GPU texture fit inside the Android heap.
    val scale = minOf(1.0, 8192.0 / maxOf(width, height),
        kotlin.math.sqrt(12_000_000.0 / width / height))
    val w = (width * scale).toInt().coerceAtLeast(2) / 2 * 2
    val h = (height * scale).toInt().coerceAtLeast(2)
    // Chromium enforces a minimum window width of 500 logical pixels.
    val logicalWidth = when (executable.substringAfterLast('/')) {
        "chromium", "chromium-browser", "google-chrome", "google-chrome-stable", "chrome" -> 512.0
        else -> 436.0
    }
    val uiScale = (minOf(density * scale, w / logicalWidth, h / 320.0) * percent / 100).coerceIn(1.0, 5.0)
    return DesktopSize("${w}x$h", (96 * uiScale).toInt())
}

internal fun scrollSteps(delta: Float, density: Float, slop: Int): Int {
    val distance = kotlin.math.abs(delta) - slop
    if (distance <= 0) return 0
    val count = 1 + (distance / (28f * density)).toInt()
    return if (delta > 0) count else -count
}

// RichCursor uses a one-bit alpha mask. An I-beam has a narrow, straight spine
// with caps above and below, unlike an arrow, hand or horizontal resize handle.
internal fun isTextCursor(width: Int, height: Int, mask: ByteArray): Boolean {
    if (width < 2 || height < 7) return false
    val stride = (width+7)/8
    if (mask.size != stride*height) return false
    val left = IntArray(height) { width }
    val right = IntArray(height) { -1 }
    for (y in 0 until height) for (x in 0 until width) {
        if (mask[y*stride+x/8].toInt() and (128 shr (x%8)) != 0) {
            left[y] = minOf(left[y], x)
            right[y] = x
        }
    }
    val top = right.indexOfFirst { it >= 0 }
    val bottom = right.indexOfLast { it >= 0 }
    if (bottom-top < 6) return false
    val mid = (top + bottom)/2
    val spine = right[mid]-left[mid]+1
    val span = bottom-top+1
    if (spine !in 1..(span/3) || right.max()-left.min()+1 > span*0.8) return false
    val center = left[mid]+right[mid]
    return (top+span/3..bottom-span/3).all {
        kotlin.math.abs(left[it]+right[it]-center) <= 2 && right[it]-left[it]+1 in 1..(spine+1)
    }
}
