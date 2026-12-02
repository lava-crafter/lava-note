// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileAccountingCaptureTest {
    @Test fun stableBracketUsesOneAttempt() {
        val result = captureProfileAccounting({ 7L }, { 42L }, { it })
        assertTrue(result.coherent)
        assertEquals(1, result.attempts)
        assertEquals(42L, result.lifetime)
    }

    @Test fun racedReadIsReplacedOnlyByACompleteStableBracket() {
        val generations = listOf(1L, 2L, 2L, 2L).iterator()
        var physical = 0L
        val result = captureProfileAccounting({ generations.next() }, { ++physical }, { it })
        assertTrue(result.coherent)
        assertEquals(2, result.attempts)
        assertEquals(2L, result.allocator)
        assertEquals(2L, result.lifetime)
    }

    @Test fun continuousMutationIsBoundedAndRemainsIncoherent() {
        var generation = 0L
        val result = captureProfileAccounting({ generation++ }, { "physical" }, { it }, maxAttempts = 3)
        assertFalse(result.coherent)
        assertEquals(3, result.attempts)
        assertEquals(6L, generation)
    }

    @Test(expected = IllegalArgumentException::class) fun zeroAttemptsIsNotAllowed() {
        captureProfileAccounting({ 0L }, { 0L }, { it }, maxAttempts = 0)
    }
}
