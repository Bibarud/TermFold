package com.termfold.app.shell

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellRecoveryTest {
    @Test fun recoversBothPtyAndProotInterrupts() {
        assertTrue(shouldRecoverPrompt(-2, promptOnly = false))
        assertTrue(shouldRecoverPrompt(130, promptOnly = false))
    }

    @Test fun doesNotLoopOrMaskUnrelatedExits() {
        for (status in listOf(-2, 130)) assertFalse(shouldRecoverPrompt(status, promptOnly = true))
        for (status in listOf(0, 1, 2, -9, 127, 137, 143))
            assertFalse(shouldRecoverPrompt(status, promptOnly = false))
    }
}
