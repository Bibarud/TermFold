package com.termfold.app.linux

import android.content.Context
import java.io.File
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun packageUrl(value: String): URL {
    val uri = runCatching { URI(value.trim()) }.getOrNull()
    require(uri != null && uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() &&
        uri.rawUserInfo == null && uri.port <= 65535) { "Enter a direct HTTPS download link." }
    return uri.toURL()
}

internal fun downloadPackage(initial: URL, file: File) {
    var url = initial
    val limit = minOf(2L shl 30, file.usableSpace - (64L shl 20))
    LinuxApps.progress.value = PackageProgress("Downloading")
    repeat(6) {
        val connection = url.openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15000
            connection.readTimeout = 30000
            connection.setRequestProperty("Accept-Encoding", "identity")
            val code = connection.responseCode
            if (code in listOf(301,302,303,307,308)) {
                val location = connection.getHeaderField("Location") ?: error("Invalid redirect.")
                url = packageUrl(URL(url, location).toString())
                return@repeat
            }
            check(code == 200) { "Download failed (HTTP $code)." }
            val size = connection.contentLengthLong
            check(size <= limit) { "File exceeds available space or the 2 GB limit." }
            connection.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    var copied = 0L
                    var last = -1L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        copied += count
                        check(copied <= limit) { "File exceeds available space or the 2 GB limit." }
                        output.write(buffer, 0, count)
                        if (size > 0 && 100 * copied / size != last) {
                            last = 100 * copied / size
                            LinuxApps.progress.value = PackageProgress("Downloading", last / 100f)
                        }
                    }
                    check(size < 0 || copied == size) { "Incomplete download." }
                }
            }
            LinuxApps.progress.value = PackageProgress("Checking package")
            return
        } finally {
            connection.disconnect()
        }
    }
    error("Too many redirects.")
}

internal const val PAGE_SIZE = 24
internal data class PackagePage(val rows: List<LinuxApp>, val more: Boolean)

internal class PackageCatalog(private val names: List<String>) {
    private val featured = LinuxApps.suggestions.associateBy { it.pkg }

    fun page(query: String, index: Int): PackagePage {
        val q = query.lowercase().trim()
        val picks = featured.values.asSequence().filter { q in it.pkg || q in it.bin }
        val rest = names.asSequence().filter { it !in featured }
        val matches = if (q.isEmpty()) rest else
            rest.filter { it.startsWith(q) } + rest.filter { !it.startsWith(q) && q in it }
        val rows = (picks.map { it.pkg } + matches).drop(index * PAGE_SIZE).take(PAGE_SIZE + 1).toList()
        return PackagePage(rows.take(PAGE_SIZE).map { featured[it] ?: LinuxApp(it,it,true) }, rows.size > PAGE_SIZE)
    }
}

internal object DebianIndex {
    private val mutex = Mutex()
    private var cached: PackageCatalog? = null
    private val packageName = Regex("[a-z0-9][a-z0-9.+-]{1,100}")

    // One Debian process per index load. All queries and page changes run in memory.
    suspend fun load(c: Context, refresh: Boolean): PackageCatalog = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!refresh) cached?.let { return@withLock it }
            val process = LinuxApps.process(c,"termfold-catalog.sh",if (refresh) "refresh" else "list")
            val names = process.inputStream.bufferedReader().useLines { lines ->
                lines.filter { packageName.matches(it) }.toSortedSet().toList()
            }
            check(process.waitFor() == 0 && names.isNotEmpty())
            // Browse desktop packages first, retaining the complete index for terminal tools.
            val desktop = c.assets.open("desktop-packages.txt").bufferedReader().useLines { it.toHashSet() }
            val (apps, others) = names.partition { it in desktop }
            PackageCatalog(apps + others).also { cached = it }
        }
    }
}
