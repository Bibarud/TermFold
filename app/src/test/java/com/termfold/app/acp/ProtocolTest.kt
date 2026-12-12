package com.termfold.app.acp

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class ProtocolTest {
    @Test fun explainsOnlyCodexMountFailuresAndKeepsTheOriginalError() {
        val message = "error building bubblewrap command: cannot establish app-server socket mount isolation"
        val detail = explainSandboxError("codex-acp", message)
        assertTrue(detail.contains("never ran"))
        assertTrue(detail.endsWith(message))
        assertEquals(message, explainSandboxError("other", message))
        assertEquals("permission denied", explainSandboxError("codex-acp", "permission denied"))
    }

    @Test fun permissionsKeepWireIdsAndContext() {
        val params = JSONObject("""{"toolCall":{"title":"Run","rawInput":{"command":"pwd"}},"options":[
            {"optionId":"once","kind":"allow_once","name":"Once"},{"optionId":"deny","kind":"reject_once"}]}""")
        val first = parsePermission("1", params)!!
        val next = parsePermission(1, params)!!
        assertEquals("pwd", first.detail)
        assertEquals("deny", first.options.last().name)
        val state = AcpUiState(phase = AcpPhase.READY, permissions = listOf(first, next))
        assertFalse(state.canSwitch)
        assertEquals("1", state.pendingPermission!!.requestId)
        assertEquals(1, state.copy(permissions = state.permissions.drop(1)).pendingPermission!!.requestId)
        assertNull(parsePermission(3, JSONObject()))
    }

    @Test fun sessionsDoNotMix() {
        assertFalse(acceptsSession("first", "other"))
        assertTrue(acceptsSession("current", "current"))
        assertFalse(AcpUiState(phase = AcpPhase.READY, restoring = true).canSwitch)
    }

    @Test fun editsHideUnchangedLines() {
        val diff = JSONObject().put("path", "a.kt").put("oldText", "one\ntwo\nthree").put("newText", "one\n2\nthree")
        assertEquals("a.kt\n- two\n+ 2", diffPreview(diff))
    }
}
