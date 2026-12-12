package com.termfold.app.linux

import android.content.Context
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.URL
import java.util.zip.GZIPInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream

/** Debian 13 AppStream artwork. Fetch one archive, never send individual searches. */
internal object StoreIcons {
    private const val SOURCE = "https://deb.debian.org/debian/dists/trixie/main/dep11/icons-64x64.tar.gz"
    private val mutex = Mutex()
    private val key = Regex("[a-z0-9][a-z0-9.+-]{1,100}")
    private var cache: Map<String,File>? = null

    suspend fun load(context: Context): Map<String,File> = withContext(Dispatchers.IO) {
        mutex.withLock {
            cache?.let { return@withLock it }
            val dir = File(context.cacheDir, "trixie-icons")
            try {
                if (!dir.isDirectory) {
                    val staging = File(context.cacheDir, "trixie-icons.tmp")
                    staging.deleteRecursively()
                    check(staging.mkdir())
                    val connection = URL(SOURCE).openConnection()
                    connection.connectTimeout = 10000
                    connection.readTimeout = 30000
                    connection.getInputStream().use { input ->
                        TarArchiveInputStream(GZIPInputStream(input.buffered())).use { tar ->
                            var count = 0
                            while (true) {
                                val entry = tar.nextTarEntry ?: break
                                check(++count <= 10000 && entry.size in 0..524288 && tar.bytesRead < 32000000)
                                val pkg = entry.name.removePrefix("./").substringBefore('_')
                                if (entry.isFile && key.matches(pkg) && entry.name.endsWith(".png")) {
                                    val icon = File(staging, "$pkg.png")
                                    if (!icon.exists()) icon.outputStream().use { tar.copyTo(it) }
                                }
                            }
                            check(count > 0)
                        }
                    }
                    check(staging.renameTo(dir))
                }
                val icons = dir.listFiles().orEmpty().associateBy { it.nameWithoutExtension }.toMutableMap()
                icons["libreoffice-writer"]?.let { icons["libreoffice"] = it }
                icons["neovim-runtime"]?.let { icons["neovim"] = it }
                icons.also { cache = it }
            } catch (e: java.io.IOException) {
                Log.w("StoreIcons","Cannot load Debian artwork", e)
                emptyMap()
            } catch (e: IllegalStateException) {
                Log.w("StoreIcons","Invalid artwork cache", e)
                emptyMap()
            }
        }
    }
}
