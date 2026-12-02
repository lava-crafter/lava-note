// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.compute

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review: withTimeout's TimeoutCancellationException is a CancellationException, so callers that rethrow
 * cancellation (live drawing, editors) took a frozen plugin for their own end and stopped for good.
 */
class MathPluginTimeoutTest {
    @Test fun aPluginThatDoesNotAnswerIsAnOrdinaryFailureAndTheCallerGoesOn() = runBlocking {
        val outcomes = mutableListOf<String>()
        // As a caller's loop: cancellation is rethrown, other failures are shown and the loop continues.
        repeat(2) { round ->
            try {
                withPluginTimeout(50) { if (round == 0) awaitCancellation() else "answer" }
                outcomes += "answer"
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                assertTrue(failure is MathPluginTimeoutException && failure is java.io.IOException)
                outcomes += "timeout"
            }
        }
        assertEquals(listOf("timeout", "answer"), outcomes)
        assertTrue(currentCoroutineContext().isActive)
    }

    @Test fun aNullAnswerIsAnAnswerNotATimeout() = runBlocking {
        assertEquals(null, withPluginTimeout<String?>(1_000) { null })
    }
}
