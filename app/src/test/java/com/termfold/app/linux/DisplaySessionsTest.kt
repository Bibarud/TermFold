package com.termfold.app.linux

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class DisplaySessionsTest {
    @Test fun rapidReopenWaitsOnlyForTheSameApp() = runBlocking {
        withTimeout(3000) {
            val events = mutableListOf<String>()
            val exit = CompletableDeferred<Unit>()
            val old = launch(start=CoroutineStart.UNDISPATCHED) {
                DisplaySessions.run("firefox") {
                    exit.await()
                    events.add("closed")
                }
            }
            val next = launch(start=CoroutineStart.UNDISPATCHED) {
                DisplaySessions.run("firefox") { events.add("reopened") }
            }
            DisplaySessions.run("editor") { events.add("editor") }
            assertEquals(listOf("editor"), events)
            exit.complete(Unit)
            joinAll(old, next)
            assertEquals(listOf("editor","closed","reopened"), events)
        }
    }

    @Test fun cancellationReleasesTheProfile() = runBlocking {
        val old = launch(start=CoroutineStart.UNDISPATCHED) {
            DisplaySessions.run("app") { awaitCancellation() }
        }
        old.cancelAndJoin()
        withTimeout(3000) { DisplaySessions.run("app") {} }
    }
}
