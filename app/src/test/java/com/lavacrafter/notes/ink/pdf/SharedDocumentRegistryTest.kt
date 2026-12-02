// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedDocumentRegistryTest {
    private class Doc(val name: String) {
        var closes = 0
    }

    private val opens = AtomicInteger()
    private val closed = ArrayList<Doc>()
    private val registry = SharedDocumentRegistry<String, Doc> { doc ->
        synchronized(closed) {
            doc.closes += 1
            closed += doc
        }
    }

    private fun open(key: String): () -> Doc = { Doc(key).also { opens.incrementAndGet() } }

    @Test
    fun panesOnSameRevisionShareOneDocument() {
        val a = registry.acquire("rev1", open("rev1"))!!
        val b = registry.acquire("rev1", open("rev1"))!!
        val c = registry.acquire("rev1", open("rev1"))!!

        assertEquals(1, opens.get())
        assertSame(a.handle, b.handle)
        assertSame(a.handle, c.handle)
        assertEquals(3, registry.leaseCount("rev1"))
        assertEquals(1, registry.openDocumentCount())
    }

    @Test
    fun documentClosesOnlyAfterLastLeaseReleased() {
        val a = registry.acquire("rev1", open("rev1"))!!
        val b = registry.acquire("rev1", open("rev1"))!!

        a.release()
        assertTrue(closed.isEmpty())
        assertEquals(1, registry.leaseCount("rev1"))

        b.release()
        assertEquals(listOf(b.handle), closed)
        assertEquals(0, registry.openDocumentCount())
    }

    @Test
    fun releaseIsIdempotentAndCannotStealAnotherPanesLease() {
        val a = registry.acquire("rev1", open("rev1"))!!
        val b = registry.acquire("rev1", open("rev1"))!!

        a.release()
        a.release()
        a.release()

        assertTrue(closed.isEmpty())
        assertEquals(1, registry.leaseCount("rev1"))
        b.release()
        assertEquals(1, b.handle.closes)
    }

    @Test
    fun reacquireAfterFullReleaseOpensFreshDocument() {
        val first = registry.acquire("rev1", open("rev1"))!!
        first.release()
        val second = registry.acquire("rev1", open("rev1"))!!

        assertEquals(2, opens.get())
        assertNotSame(first.handle, second.handle)
        assertEquals(1, first.handle.closes)
        assertEquals(0, second.handle.closes)
    }

    @Test
    fun distinctRevisionsAreNeverShared() {
        val old = registry.acquire("rev1", open("rev1"))!!
        val new = registry.acquire("rev2", open("rev2"))!!

        assertNotSame(old.handle, new.handle)
        old.release()
        assertEquals(listOf(old.handle), closed)
        assertEquals(1, registry.leaseCount("rev2"))
    }

    @Test
    fun failedOpenCreatesNoEntryAndLaterOpenRetries() {
        assertNull(registry.acquire("rev1") { null })
        assertEquals(0, registry.openDocumentCount())

        val lease = registry.acquire("rev1", open("rev1"))
        assertEquals(1, registry.leaseCount("rev1"))
        assertEquals(1, opens.get())
        lease!!.release()
    }

    @Test
    fun openFailureWhileSharedDoesNotDisturbExistingDocument() {
        val a = registry.acquire("rev1", open("rev1"))!!
        // An existing entry is reused; the opener must not even be called.
        val b = registry.acquire("rev1") { error("must reuse shared document") }!!
        assertSame(a.handle, b.handle)
        a.release()
        b.release()
        assertEquals(1, a.handle.closes)
    }

    @Test
    fun closeRunsOutsideRegistryLockSoOtherPanesProceed() {
        val closing = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val blocking = SharedDocumentRegistry<String, Doc> {
            closing.countDown()
            proceed.await(5, TimeUnit.SECONDS)
        }
        val lease = blocking.acquire("rev1") { Doc("rev1") }!!
        val pool = Executors.newSingleThreadExecutor()
        try {
            val release = pool.submit { lease.release() }
            assertTrue(closing.await(5, TimeUnit.SECONDS))
            // While close is blocked (e.g. waiting for an in-flight render), acquire must not deadlock.
            val other = blocking.acquire("rev2") { Doc("rev2") }
            assertEquals(1, blocking.leaseCount("rev2"))
            proceed.countDown()
            release.get(5, TimeUnit.SECONDS)
            other!!.release()
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun concurrentPanesOpenExactlyOnceAndCloseExactlyOnce() {
        val panes = 8
        val rounds = 200
        val pool = Executors.newFixedThreadPool(panes)
        try {
            repeat(rounds) { round ->
                val key = "rev$round"
                val barrier = CyclicBarrier(panes)
                val leases = (0 until panes).map {
                    pool.submit<SharedDocumentRegistry<String, Doc>.Lease> {
                        barrier.await()
                        registry.acquire(key, open(key))!!
                    }
                }.map { it.get(5, TimeUnit.SECONDS) }
                assertEquals(1, leases.map { it.handle }.distinct().size)
                val releaseBarrier = CyclicBarrier(panes)
                leases.map { lease ->
                    pool.submit {
                        releaseBarrier.await()
                        lease.release()
                    }
                }.forEach { it.get(5, TimeUnit.SECONDS) }
                assertEquals(1, leases.first().handle.closes)
            }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(rounds, opens.get())
        assertEquals(rounds, closed.size)
        assertEquals(0, registry.openDocumentCount())
    }
}
