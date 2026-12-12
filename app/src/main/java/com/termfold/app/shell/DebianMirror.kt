package com.termfold.app.shell

import android.content.Context
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object DebianMirror {
    const val DEFAULT = "http://deb.debian.org"
    private const val KEY = "debian_mirror"
    private fun preferences(context: Context) = context.getSharedPreferences("terminal", Context.MODE_PRIVATE)
    fun current(context: Context) = preferences(context).getString(KEY, DEFAULT) ?: DEFAULT

    // Only rewrite the two managed deb822 URI fields. Keep comments, suites and keyrings intact.
    internal fun rewrite(source: String, previous: String, input: String): String {
        val uri = URI(input)
        require(uri.scheme in listOf("http", "https") && uri.host != null && uri.userInfo == null &&
            uri.query == null && uri.fragment == null && uri.port in -1..65535 && uri.port != 0)
        val pattern = Regex("""(?m)^(URIs:[ \t]+)\Q$previous\E(/debian(?:-security)?)[ \t]*$""")
        require(pattern.containsMatchIn(source))
        return pattern.replace(source) { it.groupValues[1] + input + it.groupValues[2] }
    }

    private fun apply(root: File, previous: String, next: String) {
        val file = File(root, "etc/apt/sources.list.d/debian.sources")
        require(file.canonicalFile == file.absoluteFile && file.isFile)
        val updated = rewrite(file.readText(), previous, next)
        val temp = File.createTempFile("mirror", ".tmp", file.parentFile)
        try {
            temp.writeText(updated)
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    fun save(context: Context, value: String) {
        val next = value.trim().trimEnd('/').ifBlank { DEFAULT }
        apply(ShellPaths.rootfsDir(context), current(context), next)
        preferences(context).edit().putString(KEY, next).apply()
    }

    fun install(context: Context, root: File) {
        val next = current(context)
        if (next != DEFAULT) apply(root, DEFAULT, next)
    }
}
