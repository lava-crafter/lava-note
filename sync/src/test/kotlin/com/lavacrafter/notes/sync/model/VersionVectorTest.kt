// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionVectorTest {

    @Test
    fun comparesVersions() {
        val a1 = VersionVector.EMPTY.increment(1)
        val a2 = a1.increment(1)
        val a1b1 = a1.increment(2)
        assertEquals(Ordering.EQUAL, a1.compare(VersionVector.of(1L to 1L)))
        assertEquals(Ordering.BEFORE, a1.compare(a2))
        assertEquals(Ordering.AFTER, a2.compare(a1))
        assertEquals(Ordering.CONCURRENT, a2.compare(a1b1))
        assertEquals(Ordering.BEFORE, VersionVector.EMPTY.compare(a1))
        assertTrue(a1b1.dominates(a1))
        assertFalse(a1.dominates(a1b1))
    }

    @Test
    fun mergeTakesTheLargerCounterOfEachInstance() {
        val merged = VersionVector.of(1L to 3L, 2L to 1L).merge(VersionVector.of(2L to 5L, 3L to 1L))
        assertEquals(VersionVector.of(1L to 3L, 2L to 5L, 3L to 1L), merged)
        assertEquals(listOf(1L to 3L, 2L to 5L, 3L to 1L), merged.entries)
    }

    @Test
    fun rejectsInvalidCounters() {
        assertThrows(IllegalArgumentException::class.java) { VersionVector.of(1L to 0L) }
        assertThrows(IllegalArgumentException::class.java) { VersionVector.of(1L to 1L, 1L to 2L) }
    }

    @Test
    fun contentHashIsSha256() {
        val hash = ContentHash.of("abc".toByteArray())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hash.toHex())
        assertTrue(hash.matches("abc".toByteArray()))
        assertFalse(hash.matches("abd".toByteArray()))
        assertEquals(hash, ContentHash.fromBytes(hash.toByteArray()))
        assertThrows(IllegalArgumentException::class.java) { ContentHash.fromBytes(ByteArray(31)) }
    }
}
