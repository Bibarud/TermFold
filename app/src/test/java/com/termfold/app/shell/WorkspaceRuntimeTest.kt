package com.termfold.app.shell

import org.junit.Assert.*
import org.junit.Test

class WorkspaceRuntimeTest {
    private val sources = """
        # http://deb.debian.org/debian
        URIs: http://deb.debian.org/debian
        Signed-By: /usr/share/keyrings/debian-archive-keyring.pgp
        URIs: http://deb.debian.org/debian-security
        URIs: https://example.org/other
    """.trimIndent()

    @Test fun mirrorRoundTripPreservesOtherSourcesAndKeyring() {
        val next = "https://mirror.example.org:443/archive"
        val edited = DebianMirror.rewrite(sources, DebianMirror.DEFAULT, next)
        assertTrue(edited.contains("URIs: $next/debian-security"))
        assertTrue(edited.contains("URIs: $next/debian\n"))
        assertTrue(edited.startsWith("# http://deb.debian.org/debian"))
        assertEquals(sources, DebianMirror.rewrite(edited, next, DebianMirror.DEFAULT))
    }

    @Test fun invalidSourcesAreRejected() {
        for (url in listOf("file:///tmp", "https://user@example.org", "ftp://example.org",
            "https://example.org\nTrusted: yes", "https://example.org?a=2")) {
            assertTrue(runCatching { DebianMirror.rewrite(sources, DebianMirror.DEFAULT, url) }.isFailure)
        }
    }

    @Test fun supportedLinuxImages() {
        for (abi in listOf("armeabi-v7a", "arm64-v8a", "x86_64")) {
            assertEquals(abi, ShellConfig.rootfsAbi(abi))
        }
        assertNull(ShellConfig.rootfsAbi("x86"))
    }
}
