package com.termfold.app.linux

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Android can start a replacement activity before the old display has released the profile. */
internal object DisplaySessions {
    private class Gate(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val gates = mutableMapOf<String, Gate>()

    suspend fun run(key: String, session: suspend () -> Unit) {
        val gate = synchronized(gates) {
            gates.getOrPut(key) { Gate() }.also { it.users++ }
        }
        try {
            gate.mutex.withLock { session() }
        } finally {
            synchronized(gates) {
                if (--gate.users == 0) gates.remove(key)
            }
        }
    }
}
