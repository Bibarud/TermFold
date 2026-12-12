package com.termfold.app.linux

import org.junit.Assert.*
import org.junit.Test

class LinuxAppTest {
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
