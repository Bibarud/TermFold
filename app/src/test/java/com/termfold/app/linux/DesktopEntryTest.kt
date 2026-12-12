package com.termfold.app.linux

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DesktopEntryTest {
    @Test fun keyboardRevealsOnlyObscuredFieldsAndRestoresOnDismiss() {
        assertEquals(0, keyboardPan(2455, 990, 320, 203))
        assertEquals(990, keyboardPan(2455, 990, 2265, 203))
        assertEquals(338, keyboardPan(2455, 990, 1600, 203))
        assertEquals(0, keyboardPan(2455, 0, 2265, 203))
        assertEquals(590, keyboardPan(800, 650, 690, 200))
    }

    @Test fun sharedUpdatesCoverCompleteBands() {
        assertEquals(0..19, frameBands(2455, 0, 2455))
        assertEquals(19..19, frameBands(2455, 2432, 23))
        assertEquals(1..2, frameBands(2455, 128, 256))
        for ((top, count) in listOf(1 to 128, 0 to 0, 128 to 127, 2432 to 24, 2455 to 1)) {
            assertTrue(runCatching { frameBands(2455, top, count) }.isFailure)
        }
    }

    @Test fun recognizesTextCursorAndRejectsArrow() {
        val beam = byteArrayOf(126, 24, 24, 24, 24, 24, 24, 24, 24, 126)
        assertTrue(isTextCursor(8,10,beam))
        assertFalse(isTextCursor(8,10,byteArrayOf(0,64,96,112,120,124,126,96,32,0)))
        assertFalse(isTextCursor(0,0,byteArrayOf()))
    }

    @Test fun wheelMotionIsDirectionalAndDensityIndependent() {
        assertEquals(0, scrollSteps(6f, 1f, 8))
        assertEquals(1, scrollSteps(12f, 1f, 8))
        assertEquals(-2, scrollSteps(-60f, 1f, 8))
        assertEquals(2, scrollSteps(180f, 3f, 24))
    }

    @Test fun firefoxFitsItsToolbarAtNativeResolution() {
        for (name in listOf("firefox", "/usr/bin/firefox-esr")) {
            for (width in listOf(720,1080,1272,1440)) {
                val size = desktopSize(width,2456,3.175f,executable=name)
                assertEquals("${width}x2456",size.geometry)
                assertTrue(width * 96 / size.dpi in 500..600)
                assertTrue(width * 96 / desktopSize(width,2456,3.175f,150,name).dpi >= 500)
            }
        }
        assertEquals(192, desktopSize(2560,1600,2f,executable="firefox").dpi)
    }

    @Test fun usesNativeViewportAndScalesControls() {
        val portrait = desktopSize(1272,2456,3.175f)
        assertEquals("1272x2456",portrait.geometry)
        assertTrue(portrait.dpi in 278..284)
        val browser = desktopSize(1272,2456,3.175f,executable="/usr/bin/chromium")
        assertEquals(portrait.geometry, browser.geometry)
        assertTrue(1272 * 96 / browser.dpi >= 500)
        assertEquals("2560x1600",desktopSize(2560,1600,2f).geometry)
        assertEquals("800x600",desktopSize(800,600,1f).geometry)
    }

    @Test fun resolvesPackageLauncherBeforeSameNamedCli() {
        val root = Files.createTempDirectory("desktop-test").toFile()
        fun put(path: String, contents: String = ""): File = root.resolve(path.drop(1)).apply {
            requireNotNull(parentFile).mkdirs()
            writeText(contents)
        }
        try {
            val bin = "/opt/OpenCode/ai.opencode"
            val entry = "/usr/share/applications/ai.opencode.desktop.desktop"
            put(bin).setExecutable(true)
            put("/opt/OpenCode/chrome-sandbox")
            put("/var/lib/dpkg/info/opencode.list", "$bin\n$entry\n")
            put(entry, "[Desktop Entry]\nName=OpenCode\nType=Application\nIcon=ai.opencode\nExec=$bin %U")
            val app = LinuxApp("opencode","opencode",true)
            assertEquals(DesktopEntry("OpenCode",bin,"ai.opencode",true), desktopEntry(root,app))
            assertEquals("opencode", desktopEntry(root,app.copy(desktop=false)).executable)
            assertEquals("other", desktopEntry(root,app.copy(bin="other")).executable)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun detectsElectronLauncherWithBrowserCrashHandler() {
        val root = Files.createTempDirectory("desktop-launcher").toFile()
        try {
            fun put(path: String, contents: String = "") = root.resolve(path).apply {
                parentFile?.mkdirs()
                writeText(contents)
            }
            put("usr/bin/client").setExecutable(true)
            put("usr/lib/vendor/browser_crashpad_handler")
            put("var/lib/dpkg/info/client.list", "/usr/bin/client\n/usr/lib/vendor/browser_crashpad_handler\n")
            val entry = desktopEntry(root, LinuxApp("client", "client", true))
            assertTrue(entry.electron)
            assertEquals("/usr/bin/client", entry.executable)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun detectsNestedAppImageRuntimeWithoutRunningAppRun() {
        val root = Files.createTempDirectory("appimage-test").toFile()
        try {
            val app = LinuxApp("image-demo", "demo", true, "demo", image = true)
            val marker = root.resolve("opt/termfold-images/demo/usr/lib/vendor/resources/app.asar")
            marker.parentFile?.mkdirs()
            assertFalse(desktopEntry(root, app).electron)
            marker.writeText("fixture")
            val entry = desktopEntry(root, app)
            assertTrue(entry.electron)
            assertEquals(app.command, entry.executable)
            assertFalse(desktopEntry(root, app.copy(desktop=false)).electron)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun ignoresHiddenAndUnsafeEntries() {
        val header = "[Desktop Entry]\nType=Application\nName=Tool\n"
        for (line in listOf("Exec=bad;command","Exec=/opt/../usr/bin/foo","Hidden=true\nExec=foo")) {
            assertNull(parseDesktop(header + line))
        }
        assertEquals("/opt/My App/app",parseDesktop(header + "Exec=\"/opt/My App/app\" %u")?.executable)
    }
}
