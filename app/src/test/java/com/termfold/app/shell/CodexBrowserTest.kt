package com.termfold.app.shell

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CodexBrowserTest {
    @get:Rule val rootfs = TemporaryFolder()
    private val config get() = File(rootfs.root, "root/.codex/config.toml")

    @Test fun freshInstallRegistersTheBrowserOnce() {
        repeat(2) { CodexBrowser.install(rootfs.root) }
        val text = config.readText()
        assertEquals(1, text.lines().count { it == "[mcp_servers.termfold-browser]" })
        assertTrue(text.contains("command = \"/opt/node/bin/node\""))
        assertTrue(text.contains("""args = ["/usr/local/bin/termfold-browser", "mcp"]"""))
        assertFalse(text.contains("sandbox"))
    }

    @Test fun upgradeKeepsExistingSettingsAndRespectsLaterRemoval() {
        val old = "[mcp_servers.other]\ncommand = 'other'"
        config.parentFile!!.mkdirs()
        config.writeText(old)
        CodexBrowser.install(rootfs.root)
        assertTrue(config.readText().startsWith(old + "\n\n[mcp_servers.termfold-browser]"))
        config.writeText(old)
        CodexBrowser.install(rootfs.root)
        assertEquals(old, config.readText())
    }

    @Test fun leavesCustomOrDisabledEntriesAlone() {
        val old = "[mcp_servers.'termfold-browser']\ncommand = 'custom'\nenabled = false\n"
        config.parentFile!!.mkdirs()
        config.writeText(old)
        CodexBrowser.install(rootfs.root)
        assertEquals(old, config.readText())
    }

    @Test fun leavesInlineTablesIntact() {
        val old = "mcp_servers = { other = { command = 'other' } }"
        config.parentFile!!.mkdirs()
        config.writeText(old)
        CodexBrowser.install(rootfs.root)
        assertEquals(old, config.readText())
    }
}
