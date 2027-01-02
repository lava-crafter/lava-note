// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.math

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacePendingMathEmbedTest {
    private val events = mutableListOf<String>()

    @Test
    fun leavingTheCanvasBeforeTheWriteKeepsItPendingAndTheReturnPlacesItOnce() = runBlocking {
        val loading = CompletableDeferred<Unit>()
        val insert = launch(start = CoroutineStart.UNDISPATCHED) { place(prepare = { loading.await() }) }
        insert.cancel()
        insert.join()
        assertEquals(emptyList<String>(), events)

        place()
        assertEquals(listOf("consume", "write", "shown"), events)
    }

    @Test
    fun leavingTheCanvasDuringTheWriteFinishesItAndLeavesNothingPending() = runBlocking {
        val writing = CompletableDeferred<Unit>()
        val insert = launch(start = CoroutineStart.UNDISPATCHED) { place(write = { writing.await() }) }
        insert.cancel()
        writing.complete(Unit)
        insert.join()
        assertEquals(listOf("consume", "write", "shown"), events)
    }

    @Test
    fun aFailureIsNotTriedAgain() = runBlocking {
        val failure = runCatching { place(prepare = { throw IOException("unreadable") }) }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(listOf("consume"), events)
    }

    private suspend fun place(prepare: suspend () -> Unit = {}, write: suspend () -> Unit = {}) = placePendingMathEmbed(
        prepare = prepare,
        consume = { events += "consume" },
        place = {
            events += "write"
            write()
            events += "shown"
        },
    )
}
