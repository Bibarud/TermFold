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

// Detect the runtime from its installed layout. Never execute a launcher to inspect it.
private val electronMarkers = listOf(
    "resources/app.asar", "resources/default_app.asar", "resources/app/package.json",
    "chrome-sandbox", "chrome_crashpad_handler", "browser_crashpad_handler"
)

private val electronSuffixes = electronMarkers.map { "/$it" }

private fun electronBundle(dir: File, root: File): Boolean = electronMarkers.any { marker ->
    val file = dir.resolve(marker)
    file.isFile && file.canonicalFile.startsWith(root)
}

private fun electronImage(dir: File): Boolean {
    val root = dir.canonicalFile
    if (electronBundle(dir, root)) return true
    // AppImages can bundle the runtime under usr/lib/<app>, usr/share/<app> or opt/<app>.
    return listOf("usr", "usr/bin", "usr/lib", "usr/lib64", "usr/share", "opt").any { path ->
        val parent = dir.resolve(path)
        if (!parent.isDirectory || !parent.canonicalFile.startsWith(root)) return@any false
        electronBundle(parent, root) || parent.listFiles().orEmpty().asSequence()
            .filter { it.isDirectory }.take(96).any { electronBundle(it, root) }
    }
}

// Resolve only a package's own executables. Never evaluate an Exec line as shell code.
internal fun desktopEntry(root: File, app: LinuxApp): DesktopEntry {
    val fallback = DesktopEntry(app.bin, app.command, app.bin)
    if (!app.desktop) return fallback
    if (app.image) {
        val dir = root.resolve("opt/termfold-images/" + app.id)
        return fallback.copy(electron = dir.canonicalFile.startsWith(root.canonicalFile) && electronImage(dir))
    }
    val manifest = root.resolve("var/lib/dpkg/info/" + app.pkg + ".list")
    if (!manifest.isFile) return fallback
    val guest = root.canonicalFile
    val desktopEntries = mutableListOf<DesktopEntry>()
    var bundled = false
    // Only retain desktop metadata and command candidates, even for large package manifests.
    manifest.forEachLine { path ->
        if (path.startsWith("/usr/share/applications/") && path.endsWith(".desktop")) {
            val file = root.resolve(path.drop(1))
            if (file.isFile && file.length() <= 131072 && file.canonicalFile.startsWith(guest)) {
                parseDesktop(file.readText())?.let { desktopEntries.add(it) }
            }
        } else if (!bundled && path.startsWith('/') && electronSuffixes.any { path.endsWith(it) }) {
            val file = root.resolve(path.drop(1))
            bundled = file.isFile && file.canonicalFile.startsWith(guest)
        }
    }
    fun candidates(bin: String) = if (bin.startsWith('/')) listOf(bin)
        else listOf("/usr/bin/$bin", "/usr/games/$bin")
    val paths = desktopEntries.flatMapTo(mutableSetOf()) { candidates(it.executable) }
    paths.addAll(candidates(app.bin))
    val files = manifest.useLines { lines -> lines.filter { it in paths }.toSet() }
    val entries = desktopEntries.mapNotNull { entry ->
        val path = candidates(entry.executable).firstOrNull { it in files } ?: return@mapNotNull null
        if (!root.resolve(path.drop(1)).canExecute()) return@mapNotNull null
        entry.copy(executable = path)
    }
    val exact = entries.firstOrNull { it.executable.substringAfterLast('/') == app.bin }
    val candidate = exact ?: entries.singleOrNull()?.takeIf { app.bin == app.pkg }
    val path = candidate?.executable ?: candidates(app.bin).firstOrNull { it in files }
        ?: return fallback.copy(electron = bundled)
    // A /usr/bin symlink can lead to an Electron wrapper beside its resources.
    // Keep the original launch path so the wrapper can perform its own setup.
    val resolved = root.resolve(path.drop(1)).canonicalFile
    if (!resolved.startsWith(root.canonicalFile)) return fallback
    val dir = resolved.parentFile ?: return fallback
    val electron = bundled || path == "/usr/bin/chromium" ||
        (dir != guest.resolve("usr/bin") && dir != guest.resolve("usr/games") && electronBundle(dir, guest))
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
    // Firefox ESR enforces a 500 CSS pixel minimum. Leave space for rounding
    // to Gecko app units even if the user increases display scaling.
    val firefox = executable.substringAfterLast('/') in setOf("firefox", "firefox-esr")
    val logicalWidth = when (executable.substringAfterLast('/')) {
        "firefox", "firefox-esr", "chromium", "chromium-browser", "google-chrome", "google-chrome-stable", "chrome" -> 512.0
        else -> 436.0
    }
    val uiScale = (minOf(density * scale, w / logicalWidth, h / 320.0) * percent / 100).coerceIn(1.0, 5.0)
    val fitted = if (firefox) minOf(uiScale, w / logicalWidth).coerceAtLeast(1.0) else uiScale
    return DesktopSize("${w}x$h", (96 * fitted).toInt())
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

/** Reveal the tapped line with room for the rest of its composer, without scaling. */
internal fun keyboardPan(height: Int, overlap: Int, target: Int, margin: Int): Int {
    val covered = overlap.coerceIn(0, height)
    val visible = height - covered
    val clearance = minOf(margin, visible / 3)
    return (target + clearance - visible).coerceIn(0, covered)
}

// Guest output is untrusted. Require a normal HTTPS authority before offering Android handoff.
internal fun desktopLink(line: String): java.net.URI? {
    if (!line.startsWith("TermFoldURL:") || line.length > 4012) return null
    val url = runCatching { java.net.URI(line.removePrefix("TermFoldURL:")) }.getOrNull() ?: return null
    return url.takeIf {
        it.scheme == "https" && it.host != null && it.rawUserInfo == null &&
            (it.port == -1 || it.port in 1..65535)
    }
}
