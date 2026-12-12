package com.termfold.app.linux

import android.content.Context
import android.net.Uri
import com.termfold.app.files.FileActions
import com.termfold.app.shell.ShellPaths
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

internal data class LocalPackage(
    val file: File,
    val name: String,
    val app: LinuxApp,
    val offset: Long = 0,
) {
    val path get() = "/tmp/" + file.name

    companion object {
        fun read(c: Context, uri: Uri): LocalPackage {
            require(uri.scheme == "content") { "Choose a file from storage." }
            val name = FileActions.displayName(c, uri) ?: "Local file"
            return stage(c, name) { file ->
                val input = c.contentResolver.openInputStream(uri) ?: error("Cannot open this file.")
                input.use { source -> file.outputStream().use { source.copyTo(it, 128 * 1024) } }
            }
        }

        fun download(c: Context, url: String): LocalPackage {
            val link = packageUrl(url)
            return stage(c, link.path.substringAfterLast('/').ifBlank { link.host }) { file ->
                try {
                    downloadPackage(link, file)
                } catch (_: java.io.IOException) {
                    error("Download failed. Check the link, network and available storage.")
                }
            }
        }

        private fun stage(c: Context, name: String, copy: (File) -> Unit): LocalPackage {
            val dir = File(ShellPaths.rootfsDir(c), "tmp").apply { mkdirs() }
            val file = File.createTempFile("tf-import-", ".deb", dir)
            try {
                copy(file)
                val magic = ByteArray(8)
                file.inputStream().use { it.read(magic) }
                val deb = magic.contentEquals("!<arch>\n".toByteArray())
                val process = LinuxApps.process(c, "termfold-inspect.sh", if (deb) "/tmp/" + file.name else "")
                val info = process.inputStream.bufferedReader().use { it.readLines() }
                check(process.waitFor() == 0 && info.isNotEmpty()) {
                    "Cannot read this Debian package. Check the file and try again."
                }
                val arch = info.first()
                if (deb) {
                    val pkg = info[1]
                    check(info[2] == "all" || info[2] == arch) {
                        "This package requires " + info[2] + ". Your Debian system uses " + arch + "."
                    }
                    val bin = info.drop(3).firstOrNull { it == pkg } ?: info.getOrNull(3) ?: pkg
                    val app = LinuxApp(pkg, bin, true)
                    check(app.valid) { "Unsupported Debian package or executable name." }
                    return LocalPackage(file, name, app)
                }
                val offset = appImageOffset(file, arch)
                val label = name.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._+-]"), "-")
                    .dropWhile { !it.isLetterOrDigit() }.take(96).ifEmpty { "AppImage" }
                val id = UUID.randomUUID().toString()
                return LocalPackage(file, name, LinuxApp("image-$id", label, true, id, image = true), offset)
            } catch (error: Throwable) {
                file.delete()
                throw error
            }
        }
    }
}

// A type 2 image stores SquashFS directly after the runtime's ELF section table.
// Never run an imported runtime to find the offset or extract its contents.
internal fun appImageOffset(file: File, arch: String): Long = RandomAccessFile(file, "r").use { input ->
    val unsupported = "Choose a Debian .deb or a type 2 .AppImage."
    require(input.length() >= 64) { unsupported }
    val bytes = ByteArray(64)
    input.readFully(bytes)
    val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    require(header.getInt(0) == 0x464c457f && bytes[5].toInt() == 1 &&
        header.getShort(8).toInt() == 0x4941 && bytes[10].toInt() == 2) { unsupported }
    val wide = bytes[4].toInt() == 2
    val target = when (header.getShort(18).toInt()) {
        62 -> "amd64"
        183 -> "arm64"
        40 -> "armhf"
        else -> error("Unsupported AppImage architecture.")
    }
    require(target == arch && wide == (target != "armhf")) {
        "This AppImage requires $target. Your Debian system uses $arch."
    }
    val start = if (wide) header.getLong(40) else header.getInt(32).toLong() and 0xffffffffL
    val size = header.getShort(if (wide) 58 else 46).toInt() and 0xffff
    val count = header.getShort(if (wide) 60 else 48).toInt() and 0xffff
    val offset = start + size.toLong() * count
    require(start > 0 && offset in 64..(input.length() - 96)) { "Incomplete AppImage." }
    input.seek(offset)
    require(input.readInt() == 0x68737173) { "Missing AppImage filesystem." }
    offset
}
