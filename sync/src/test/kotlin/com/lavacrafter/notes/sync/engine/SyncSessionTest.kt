// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.state.InMemorySyncStateStore
import com.lavacrafter.notes.sync.wire.Close
import com.lavacrafter.notes.sync.wire.CloseBody
import com.lavacrafter.notes.sync.wire.CloseCode
import com.lavacrafter.notes.sync.wire.DataBody
import com.lavacrafter.notes.sync.wire.Done
import com.lavacrafter.notes.sync.wire.DoneBody
import com.lavacrafter.notes.sync.wire.Hello
import com.lavacrafter.notes.sync.wire.HelloBody
import com.lavacrafter.notes.sync.wire.IndexUpdateBody
import com.lavacrafter.notes.sync.wire.WireFrame
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncSessionTest {
    private val clock = TestClock()
    private val a = Device("device-a", instanceId = 0xA1, indexId = 0xA2, clock)
    private val b = Device("device-b", instanceId = 0xB1, indexId = 0xB2, clock)
    private val random = Random(7)

    private fun key(id: String, type: String = SET_TYPE) = ObjectKey(type, id)

    private fun sync(config: SyncConfig = SyncConfig()): Link = Link(a, b, random, config).also {
        it.runToEnd()
        assertNull(it.failure)
        assertTrue("both sessions finish", it.finished)
    }

    @Test
    fun firstSyncCopiesObjectsBothWays() {
        a.editLines(key("1")) { setOf("a1") }
        b.editLines(key("2")) { setOf("b1") }

        sync()

        assertConverged(a, b)
        assertEquals(setOf("a1"), b.lines(key("1")))
        assertEquals(setOf("b1"), a.lines(key("2")))
    }

    @Test
    fun concurrentEditsAreMergedOnceByTheSmallerDevice() {
        a.editLines(key("1")) { setOf("base") }
        sync()
        a.editLines(key("1")) { it!! + "from-a" }
        b.editLines(key("1")) { it!! - "base" + "from-b" }

        val link = sync()

        assertConverged(a, b)
        assertEquals(setOf("from-a", "from-b"), a.lines(key("1")))
        assertEquals(1, link.sessionA.stats.merges)
        assertEquals(0, link.sessionB.stats.merges)
        val ancestor = a.state.ancestor(b.id, key("1"))
        assertEquals(ContentHash.of(a.repository.objects.getValue(key("1"))), ancestor!!.hash)
        assertEquals(ancestor.hash, b.state.ancestor(a.id, key("1"))!!.hash)
    }

    @Test
    fun equalContentReachedIndependentlyNeedsNoMerge() {
        a.editLines(key("1")) { setOf("same") }
        b.editLines(key("1")) { setOf("same") }

        val link = sync()

        assertConverged(a, b)
        assertEquals(0, link.sessionA.stats.merges + link.sessionB.stats.merges)
        assertEquals(0, link.sessionA.stats.objectsFetched + link.sessionB.stats.objectsFetched)
    }

    @Test
    fun deletionSpreadsAndAnEditBeatsADeletion() {
        a.editLines(key("gone")) { setOf("x") }
        a.editLines(key("kept")) { setOf("y") }
        sync()
        a.put(key("gone"), null)
        a.put(key("kept"), null)
        b.editLines(key("kept")) { it!! + "edited" }

        sync()

        assertConverged(a, b)
        assertNull(b.lines(key("gone")))
        assertEquals(setOf("y", "edited"), a.lines(key("kept")))
    }

    @Test
    fun opaqueObjectsKeepTheNewerVersion() {
        a.put(key("m", OPAQUE_TYPE), "old".toByteArray())
        sync()
        a.put(key("m", OPAQUE_TYPE), "a".toByteArray())
        b.put(key("m", OPAQUE_TYPE), "b-newer".toByteArray())

        sync()

        assertConverged(a, b)
        assertEquals("b-newer", String(a.repository.objects.getValue(key("m", OPAQUE_TYPE))))
    }

    @Test
    fun reconnectExchangesOnlyChangedEntries() {
        repeat(100) { i -> a.editLines(key("$i")) { setOf("v$i") } }
        sync()
        a.editLines(key("5")) { it!! + "more" }

        val link = sync()

        assertConverged(a, b)
        assertEquals(1, link.sessionA.stats.recordsSent)
        assertEquals(1, link.sessionB.stats.recordsSent)
        assertEquals(1, link.sessionA.stats.objectsServed)
        assertEquals(0, link.sessionA.stats.resetsSent + link.sessionB.stats.resetsSent)
    }

    @Test
    fun idleReconnectSendsNothing() {
        repeat(10) { i -> b.editLines(key("$i")) { setOf("v$i") } }
        sync()

        val link = sync()

        assertEquals(0, link.sessionA.stats.recordsSent + link.sessionB.stats.recordsSent)
        assertTrue(link.framesToA.none { it.body is DataBody } && link.framesToB.none { it.body is DataBody })
    }

    @Test
    fun changedIndexIdResendsTheWholeIndex() {
        repeat(20) { i -> a.editLines(key("$i")) { setOf("v$i") } }
        sync()
        a.rebuildIndex(newIndexId = 0xA3)

        val link = sync()

        assertConverged(a, b)
        // B saw the new index ID in Hello, dropped A's old entries and asked from the start.
        assertEquals(20, link.sessionA.stats.recordsSent)
        assertEquals(20, b.state.peerRecords(a.id).size)
        // A lost what it knew of B, so B resends too; versions are unchanged, so nothing is fetched.
        assertEquals(0, link.sessionA.stats.objectsFetched + link.sessionB.stats.objectsFetched)
        assertEquals(0, link.sessionA.stats.merges + link.sessionB.stats.merges)
    }

    @Test
    fun resumePointBeyondTheIndexGetsAWholeIndexWithReset() {
        repeat(5) { i -> a.editLines(key("$i")) { setOf("v$i") } }
        sync()
        // A's index lost its newest entries without a new index ID (a broken store): B asks for
        // entries after a sequence A never reached, so A resends everything and says so.
        val shrunk = InMemorySyncStateStore(a.state.instanceId, a.state.indexId)
        val (kept, lost) = a.state.localRecordsAfter(0).let { it.take(2) to it.drop(2) }
        kept.forEach { shrunk.putLocalRecord(it.copy(sequence = shrunk.localSequence + 1)) }
        lost.forEach { a.repository.objects.remove(it.key) }
        a.replaceState(shrunk, rescan = false)

        val link = sync()

        assertEquals(1, link.sessionA.stats.resetsSent)
        assertEquals(1, link.sessionB.stats.resetsReceived)
        assertConverged(a, b)
    }

    @Test
    fun restoredPeerIsMergedWithoutTheOldAncestor() {
        a.editLines(key("1")) { setOf("old") }
        sync()
        val backup = a.repository.objects.mapValues { it.value.copyOf() }
        b.editLines(key("1")) { setOf("new") }
        sync()
        // A restores the backup: its data goes back in time and its sync state starts over.
        a.repository.objects.clear()
        a.repository.objects.putAll(backup)
        a.replaceState(InMemorySyncStateStore(instanceId = 0xA9, indexId = 0xAA))

        sync()

        assertConverged(a, b)
        // With the old ancestor "old"→"new" would read as A reverting B; without it nothing is lost.
        assertEquals(setOf("old", "new"), a.lines(key("1")))
    }

    @Test
    fun deferredMergeWaitsForTheNextSession() {
        a.editLines(key("1")) { setOf("base") }
        sync()
        a.editLines(key("1")) { it!! + "a" }
        b.editLines(key("1")) { it!! + "b" }
        a.repository.busy += key("1")

        val link = sync()

        assertEquals(setOf(key("1")), link.sessionA.deferredKeys)
        assertEquals(setOf("base", "a"), a.lines(key("1")))
        assertEquals(setOf("base", "b"), b.lines(key("1")))

        a.repository.busy.clear()
        sync()

        assertConverged(a, b)
        assertEquals(setOf("base", "a", "b"), b.lines(key("1")))
    }

    @Test
    fun largeObjectsTravelInChunks() {
        val big = ByteArray(10_000) { (it % 251).toByte() }
        a.put(key("big", OPAQUE_TYPE), big)

        val link = sync(SyncConfig(chunkBytes = 1_000))

        assertTrue(big.contentEquals(b.repository.objects.getValue(key("big", OPAQUE_TYPE))))
        assertEquals(10, link.framesToB.count { it.body is DataBody })
    }

    @Test
    fun objectsAboveTheLimitAreDeferred() {
        a.put(key("big", OPAQUE_TYPE), ByteArray(5_000))

        val link = sync(SyncConfig(maxObjectBytes = 4_000))

        assertEquals(setOf(key("big", OPAQUE_TYPE)), link.sessionB.deferredKeys)
        assertNull(b.repository.objects[key("big", OPAQUE_TYPE)])
    }

    @Test
    fun manyObjectsRespectTheRequestWindowAndBatchLimit() {
        repeat(300) { i -> a.editLines(key("$i")) { setOf("v$i") } }

        val link = sync(SyncConfig(maxRequestsInFlight = 3, maxRecordsPerUpdate = 50))

        assertConverged(a, b)
        assertEquals(6, link.framesToB.count { it.body is IndexUpdateBody })
    }

    @Test
    fun localChangeDuringTheSessionIsSentInIt() {
        a.editLines(key("1")) { setOf("x") }
        val link = Link(a, b, random)
        repeat(4) { link.step() }
        a.editLines(key("2")) { setOf("during") }
        link.localChanged(a)
        link.runToEnd()

        assertTrue(link.finished)
        assertEquals(setOf("during"), b.lines(key("2")))
    }

    @Test
    fun changeAfterTheLastConfirmedDoneIsReportedAsUnsent() {
        a.editLines(key("1")) { setOf("x") }
        val link = Link(a, b, random)
        // Deliver to b first, until the next frame for a is a Done that mirrors one a already sent:
        // a ends the session when it reads it.
        fun mirrorsOneSentByA(frame: WireFrame?): Boolean {
            val done = (frame?.body as? DoneBody)?.done ?: return false
            return link.sentByA.any { (it.body as? DoneBody)?.done == Done(done.peerSequence, done.localSequence) }
        }
        while (!mirrorsOneSentByA(link.peekTo(a))) {
            check(link.deliverTo(b) || link.deliverTo(a)) { "no mirrored Done on its way to a" }
        }
        // A local change while that Done is on its way: a announces it, but b ends the session on
        // a's earlier Done and never reads the announcement.
        a.editLines(key("2")) { setOf("late") }
        link.localChanged(a)
        link.runToEnd()

        assertTrue(link.finished)
        assertNull(b.lines(key("2")))
        assertTrue(link.sessionA.hasUnsentChanges)
        assertFalse(link.sessionB.hasUnsentChanges)

        sync()

        assertConverged(a, b)
    }

    @Test
    fun requestedBytesStayWithinTheBudget() {
        repeat(6) { i -> a.put(key("o$i", OPAQUE_TYPE), ByteArray(3_000) { (it + i).toByte() }) }
        a.put(key("huge", OPAQUE_TYPE), ByteArray(20_000) { it.toByte() })
        val config = SyncConfig(maxBytesInFlight = 7_000, chunkBytes = 1_000)
        val link = Link(a, b, random, config)

        var mostRequests = 0
        while (link.step()) {
            val session = link.sessionB
            assertTrue("${session.bytesInFlight} bytes requested", session.bytesInFlight <= 7_000 || session.requestsInFlight == 1)
            mostRequests = maxOf(mostRequests, session.requestsInFlight)
        }

        assertTrue(link.finished)
        assertEquals(2, mostRequests)
        assertConverged(a, b)
    }

    @Test
    fun contentWrittenBeforeItsIndexEntryIsAdopted() {
        a.editLines(key("1")) { setOf("v1") }
        sync()
        a.editLines(key("1")) { setOf("v2") }
        // b wrote a's new content, and the process died before the index entry was stored.
        b.repository.objects[key("1")] = encodeSet(setOf("v2"))

        sync()

        assertConverged(a, b)
    }

    @Test
    fun unsupportedProtocolVersionIsRefused() {
        val session = a.session()
        session.start()

        val reply = session.receive(WireFrame(HelloBody(Hello(99, "device-b", 1, 2))))

        assertEquals(SyncSession.Status.FAILED, session.status)
        assertEquals(CloseCode.UNSUPPORTED_VERSION, (reply.single().body as CloseBody).close.code)
    }

    @Test
    fun ownDeviceIdIsRefused() {
        val session = a.session()
        session.start()

        val reply = session.receive(WireFrame(HelloBody(Hello(1, "device-a", 1, 2))))

        assertEquals(CloseCode.WRONG_PEER, (reply.single().body as CloseBody).close.code)
    }

    @Test
    fun peerCloseEndsTheSession() {
        val session = a.session()
        session.start()

        val reply = session.receive(WireFrame(CloseBody(Close(CloseCode.PROTOCOL_ERROR, "bad"))))

        assertTrue(reply.isEmpty())
        assertEquals(SyncSession.Status.FAILED, session.status)
        assertNotNull(session.failure)
    }

    @Test
    fun contentThatDoesNotMatchItsHashFailsTheSession() {
        val liar = object : ObjectRepository by b.repository {
            override fun read(key: ObjectKey, hash: ContentHash): ByteArray? = "abd".toByteArray()
        }
        b.editLines(key("1")) { setOf("abc") }
        val sessionA = a.session()
        val sessionB = SyncSession(b.id, b.state, b.index, liar)
        var toB = sessionA.start()
        var toA = sessionB.start()
        while (toA.isNotEmpty() || toB.isNotEmpty()) {
            val nextToB = toA.flatMap { sessionA.receive(it) }
            val nextToA = toB.flatMap { sessionB.receive(it) }
            toB = nextToB
            toA = nextToA
        }

        assertEquals(SyncSession.Status.FAILED, sessionA.status)
        assertTrue(sessionA.failure!!.contains("does not match"))
        assertNull(a.lines(key("1")))
    }

    @Test
    fun framesBeforeHelloAreAProtocolError() {
        val session = a.session()
        session.start()

        val reply = session.receive(WireFrame(com.lavacrafter.notes.sync.wire.DoneBody(com.lavacrafter.notes.sync.wire.Done())))

        assertEquals(CloseCode.PROTOCOL_ERROR, (reply.single().body as CloseBody).close.code)
        assertFalse(session.isActive)
    }
}

/** Both replicas hold the same objects and the same version of every object. */
fun assertConverged(vararg devices: Device) {
    val first = devices.first()
    for (other in devices.drop(1)) {
        assertEquals("objects of ${first.id} and ${other.id}", first.repository.objects.keys, other.repository.objects.keys)
        for ((key, content) in first.repository.objects) {
            assertTrue("content of $key", content.contentEquals(other.repository.objects.getValue(key)))
        }
        val keys = first.state.localRecordsAfter(0).map { it.key }.toSet() + other.state.localRecordsAfter(0).map { it.key }
        for (key in keys) {
            val x = first.state.localRecord(key)
            val y = other.state.localRecord(key)
            assertNotNull("${first.id} has an entry for $key", x)
            assertNotNull("${other.id} has an entry for $key", y)
            assertTrue("same version of $key: $x vs $y", x!!.sameVersionAs(y!!))
            assertEquals("index matches repository for $key", first.repository.objects[key]?.let(ContentHash::of), x.hash)
        }
    }
}
