// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import com.lavacrafter.notes.sync.engine.SyncStream
import java.io.InputStream
import java.io.OutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncSlotTest {
    private class FakeStream : SyncStream {
        var aborted = 0
        var closed = 0
        override val input: InputStream = InputStream.nullInputStream()
        override val output: OutputStream = OutputStream.nullOutputStream()
        override fun finishOutput() = Unit
        override fun abort() { aborted++ }
        override fun close() { closed++ }
    }

    private val slot = SyncSlot()

    @Test fun anEmptySlotTakesAnyStream() {
        val claim = slot.offer("b", FakeStream())!!
        assertFalse(claim.isOutgoing)
        assertTrue(slot.isBusy)
        assertNull("one at a time", slot.claim("c", "a"))
        slot.release(claim)
        assertFalse(slot.isBusy)
        assertNotNull(slot.claim("c", "a"))
    }

    @Test fun theSmallerDeviceKeepsItsOwnStream() {
        val own = slot.claim("b", localDeviceId = "a")!!
        val theirs = FakeStream()
        assertNull(slot.offer("b", theirs))
        assertFalse(own.isCancelled)
        assertEquals("the caller still owns it", 0, theirs.aborted + theirs.closed)
    }

    @Test fun theLargerDeviceGivesItsStreamUp() {
        val own = slot.claim("a", localDeviceId = "b")!!
        val stream = FakeStream()
        assertTrue(own.attach(stream))
        val theirs = slot.offer("a", FakeStream())!!
        assertTrue(own.isCancelled)
        assertEquals("a blocked session wakes up", 1, stream.aborted)
        // The end of the session that was given up leaves the slot alone.
        slot.release(own)
        assertTrue(slot.isBusy)
        slot.release(theirs)
        assertFalse(slot.isBusy)
    }

    @Test fun aStreamOpenedForAClaimThatWasGivenUpIsNotUsed() {
        val own = slot.claim("a", localDeviceId = "b")!!
        slot.offer("a", FakeStream())
        assertFalse(own.attach(FakeStream()))
    }

    @Test fun aSecondStreamFromTheSameDeviceReplacesTheFirst() {
        val stream = FakeStream()
        val first = slot.offer("b", stream)!!
        assertNotNull(slot.offer("b", FakeStream()))
        assertTrue(first.isCancelled)
        assertEquals(1, stream.aborted)
    }

    @Test fun anotherDeviceHasToWait() {
        slot.offer("b", FakeStream())
        assertNull(slot.offer("c", FakeStream()))
        val other = SyncSlot()
        other.claim("b", localDeviceId = "z")
        assertNull(other.offer("c", FakeStream()))
    }

    @Test fun aCancelledSessionDoesNotKeepOthersOut() {
        val claim = slot.claim("b", localDeviceId = "a")!!
        slot.cancel("c")
        assertFalse(claim.isCancelled)
        slot.cancel("b")
        assertTrue(claim.isCancelled)
        assertNotNull(slot.offer("b", FakeStream()))
    }
}
