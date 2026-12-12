package com.termfold.app.linux

import org.junit.Assert.*
import org.junit.Test

class LinuxAppTest {
    @Test fun visualTestRequestsAreOnlyRecognizedAtEndOfLatestAgentReply() {
        val reply = com.termfold.app.acp.AcpItem.AgentText(1, "Please check the launcher.\n[test-app]\n")
        val user = com.termfold.app.acp.AcpItem.UserMessage(2, "[test-app]", emptyList())
        assertTrue(requestedTest(listOf(reply)))
        assertFalse(requestedTest(listOf(user)))
        assertFalse(requestedTest(listOf(reply, user)))
        assertFalse(requestedTest(listOf(reply.copy(text = "[test-app] is the marker"))))
        assertFalse(requestedTest(emptyList()))
        val ready = com.termfold.app.acp.AcpUiState(
            phase = com.termfold.app.acp.AcpPhase.READY, acceptsImages = true, items = listOf(reply))
        assertEquals(1L, autoRequest(ready, null, 3, enabled = true))
        assertNull(autoRequest(ready, null, 3, enabled = false))
        assertNull(autoRequest(ready, 1L, 2, enabled = true))
        assertNull(autoRequest(ready, null, 0, enabled = true))
        assertNull(autoRequest(ready.copy(agentBusy = true), null, 3, enabled = true))
        assertNull(autoRequest(ready.copy(restoring = true), null, 3, enabled = true))
        assertNull(autoRequest(ready.copy(acceptsImages = false), null, 3, enabled = true))
    }

    @Test fun retestErrorsAreRedactedBeforeReview() {
        assertEquals("VLC failed\n[redacted]\n[link]",
            repairDetail("VLC failed\nAuthorization: Bearer private\nhttps://example.org/private"))
    }

    @Test fun vlcIdentityOnlyAppliesToDisplayLaunches() {
        for (command in listOf("vlc", "/usr/bin/vlc", "/usr/bin/qvlc", "cvlc")) {
            assertTrue(needsRegularUser("termfold-display.sh", command))
            assertFalse(needsRegularUser("termfold-app-install.sh", command))
        }
        assertFalse(needsRegularUser("termfold-display.sh", "/usr/bin/vlc-wrapper"))
        assertFalse(needsRegularUser("termfold-display.sh", "opencode-rune"))
        assertFalse(needsRegularUser("termfold-inspect.sh", null))
        assertTrue("65534" in repairDraft("vlc", "App ended"))
        assertFalse("65534" in repairDraft("firefox-esr", "App ended"))
    }

    @Test fun desktopLinksPreserveDownloadsAndRejectUnsafeTargets() {
        val url = "https://example.org/releases/rune-arm64.deb?v=2&x=a%20b#download"
        assertEquals(url, desktopLink("TermFoldURL:$url")?.toASCIIString())
        assertNull(desktopLink(url))
        for (invalid in listOf("file:///etc/passwd", "intent://example.org", "http://example.org",
            "https://good.org@bad.org", "https://bad.org:99999", "https:///empty",
            "https://bad.org/\nlog", "https://bad.org/" + "x".repeat(4000))) {
            assertNull(invalid, desktopLink("TermFoldURL:$invalid"))
        }
    }

    @Test fun firefoxModeOnlyForFirefoxLaunchers() {
        assertTrue(LinuxApp("firefox-esr","firefox-esr",true).firefox)
        assertFalse(LinuxApp("firefox-esr","bash",true).firefox)
        assertFalse(LinuxApp("other","firefox",true).firefox)
    }

    @Test fun detectsChildCrashesAndFiltersRepairDraft() {
        assertTrue(isChildFailure("WARNING: process 10 exited on signal 11: tab"))
        assertFalse(isChildFailure("process 10 exited on signal 110"))
        assertFalse(isChildFailure("normal shutdown"))
        val draft = repairDraft("firefox-esr","no fonts\nhttps://example.org/private\nAuthorization: Bearer abc")
        assertTrue("no fonts" in draft)
        assertFalse("abc" in draft)
        assertFalse("example.org" in draft)
    }

    @Test fun searchPagesHaveNoGapsOrRepeatedFeaturedApps() {
        val names = (100..148).map { "test-app-$it" }
        val catalog = PackageCatalog(names + listOf("x-test-app","x11-apps"))
        val pages = (0..2).map { catalog.page("TEST-app",it) }
        assertEquals(listOf(true,true,false), pages.map { it.more })
        assertEquals(names + "x-test-app",pages.flatMap { it.rows }.map { it.pkg })
        assertEquals("xclock", catalog.page("x11-apps",0).rows.single().bin)
        assertEquals("x11-apps", catalog.page("xclock",0).rows.single().pkg)
        assertTrue(catalog.page(".*",0).rows.isEmpty())
    }

    @Test fun packageLinksRequireHttpsWithoutCredentials() {
        assertEquals("example.org", packageUrl(" https://example.org/app.deb?x=1 ").host)
        for (url in listOf("file:///a","http://host","https://a@host","https:///file","invalid"))
            assertTrue(runCatching { packageUrl(url) }.isFailure)
    }

    @Test fun parsesAptProgressWithoutShowingRawOutput() {
        assertEquals(PackageProgress("Downloading", .375f), PackageProgress.parse("dlstatus:1:37.5:download"))
        assertEquals(PackageProgress("Installing", 1f), PackageProgress.parse("pmstatus:xclock:101:done"))
        assertNull(PackageProgress.parse("pmstatus:pkg:NaN:error"))
        assertNull(PackageProgress.parse("Installed xclock"))
    }

    @Test fun validatesTypeTwoImagesBeforeExtraction() {
        val file = java.io.File.createTempFile("test-image", ".AppImage")
        try {
            val bytes = java.nio.ByteBuffer.allocate(256).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            bytes.putInt(0, 0x464c457f).put(4, 2).put(5, 1).putShort(8, 0x4941).put(10, 2)
            bytes.putShort(18, 183).putLong(40, 64L).putShort(58, 64).putShort(60, 1)
            bytes.putInt(128, 0x73717368)
            file.writeBytes(bytes.array())
            assertEquals(128L, appImageOffset(file, "arm64"))
            assertTrue(runCatching { appImageOffset(file, "amd64") }.isFailure)
            bytes.putLong(40, Long.MAX_VALUE)
            file.writeBytes(bytes.array())
            assertTrue(runCatching { appImageOffset(file, "arm64") }.isFailure)
            file.writeText("not an image")
            assertTrue(runCatching { appImageOffset(file, "arm64") }.isFailure)
        } finally {
            file.delete()
        }
    }

    @Test fun imageCommandUsesOnlyTheGeneratedId() {
        val id = "01234567-89ab-cdef-abcd-123456789012"
        val app = LinuxApp("image-$id", "Demo", true, id, image = true)
        assertTrue(app.valid)
        assertEquals("/opt/termfold-images/$id/AppRun", app.command)
        assertFalse(app.copy(id = "../other").valid)
        assertFalse(app.copy(pkg = "bash").valid)
    }

    @Test fun acceptsDebianPackageAndSeparateExecutableNames() {
        assertTrue(LinuxApp("x11-apps", "xclock", true).valid)
        assertTrue(LinuxApp("g++", "g++", false).valid)
        assertTrue(LinuxApp("neovim", "nvim", false).valid)
    }

    @Test fun refusesOptionsAndShellFragments() {
        for (name in listOf("", "-f", "../bin/sh", "rm -f", "a;echo", "$(date)", "foo\nbar", "a|b")) {
            assertFalse(LinuxApp(name, "xclock", true).valid)
            assertFalse(LinuxApp("x11-apps", name, true).valid)
        }
    }
}
