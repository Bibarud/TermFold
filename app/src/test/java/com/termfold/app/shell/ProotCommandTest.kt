package com.termfold.app.shell

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.TimeZone

/**
 * The guest has no tzdata until the user installs it, and glibc silently treats an unknown zone
 * name as UTC, so the TZ handed to the guest must work either way.
 */
class ProotCommandTest {
    @Test fun vlcEnvironmentKeepsHomeAndAvoidsRootRuntime() {
        val root = Files.createTempDirectory("desktop-test").toFile()
        try {
            root.resolve("run/user/0").mkdirs()
            val normal = ProotCommand.guestEnvironment(root)
            val player = ProotCommand.guestEnvironment(root, asNobody = true)
            assertEquals("/run/user/0", normal["XDG_RUNTIME_DIR"])
            assertEquals(null, player["XDG_RUNTIME_DIR"])
            assertEquals(normal["HOME"], player["HOME"])
            assertEquals("nobody", player["USER"])
            assertEquals("nobody", player["LOGNAME"])
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun projectEnvironment() {
        val env = ProotCommand.guestEnvironment(cwd = "/root/projects/ledger")
        assertEquals("/root/projects/ledger", env["PWD"])
        assertEquals("root", env["LOGNAME"])
        assertEquals(null, env["DEBIAN_FRONTEND"])
    }

    @Test fun networkResolvers() {
        val v6 = java.net.InetAddress.getByName("2001:db8::1")
        val v4 = java.net.InetAddress.getByName("192.0.2.1")
        val config = ShellRuntime.resolverConfig(listOf(v6, v4, v4))
        assertEquals("nameserver 192.0.2.1", config.lines().first())
        assertEquals("nameserver ${v6.hostAddress}", config.lines()[1])
    }


    @Test
    fun `positive offset without tzdata becomes an inverted POSIX string`() {
        val kolkata = TimeZone.getTimeZone("Asia/Kolkata")
        assertEquals("<+0530>-05:30", ProotCommand.guestTimeZone(rootfs = null, zone = kolkata))
    }

    @Test
    fun `negative offset without tzdata becomes an inverted POSIX string`() {
        val fixed = TimeZone.getTimeZone("GMT-03:00")
        assertEquals("<-0300>+03:00", ProotCommand.guestTimeZone(rootfs = null, zone = fixed))
    }

    @Test
    fun `zone name is used once the guest has tzdata`() {
        val rootfs = Files.createTempDirectory("rootfs").toFile()
        try {
            File(rootfs, "usr/share/zoneinfo/Asia").mkdirs()
            File(rootfs, "usr/share/zoneinfo/Asia/Kolkata").writeText("TZif")
            val kolkata = TimeZone.getTimeZone("Asia/Kolkata")
            assertEquals("Asia/Kolkata", ProotCommand.guestTimeZone(rootfs, kolkata))
        } finally {
            rootfs.deleteRecursively()
        }
    }
}
