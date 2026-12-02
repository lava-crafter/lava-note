// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.compute

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review: with a plugin older than the graph lane, every valid function was reported as text it cannot read. */
class MathFunctionReadFailureTest {
    @Test fun anOlderPluginNeedsAnUpdateItDoesNotFailTheText() {
        val outdated = functionReadFailure("y=x^2", "x", MathCapabilityUnsupportedException())
        assertEquals(MathFunctionStatus.UNSUPPORTED, outdated.status)
        assertTrue(outdated.pluginOutdated)
        // As rethrown with coroutine stack-trace recovery: a copy keeping the message.
        assertTrue(functionReadFailure("y=x^2", "x", IllegalArgumentException(MathCapabilityUnsupportedException.PROTOCOL_UNSUPPORTED)).pluginOutdated)
    }

    @Test fun otherFailuresKeepTheirMeaning() {
        val unreadable = functionReadFailure("y=", "x", IllegalArgumentException("bad input"))
        assertEquals(MathFunctionStatus.UNSUPPORTED, unreadable.status)
        assertFalse(unreadable.pluginOutdated)
        assertEquals(MathFunctionStatus.UNAVAILABLE, functionReadFailure("y=x", "x", java.io.IOException("unbound")).status)
        assertEquals(MathFunctionStatus.UNAVAILABLE, functionReadFailure("y=x", "x", MathPluginTimeoutException(15_000)).status)
    }
}
