// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.state.InMemorySyncStateStore
import com.lavacrafter.notes.sync.state.SyncStateStore
import com.lavacrafter.notes.sync.wire.Close
import com.lavacrafter.notes.sync.wire.CloseBody
import com.lavacrafter.notes.sync.wire.CloseCode
import com.lavacrafter.notes.sync.wire.DataBody
import com.lavacrafter.notes.sync.wire.Done
import com.lavacrafter.notes.sync.wire.DoneBody
import com.lavacrafter.notes.sync.wire.Hello
import com.lavacrafter.notes.sync.wire.HelloBody
import com.lavacrafter.notes.sync.wire.IndexUpdateBody
import com.lavacrafter.notes.sync.wire.RequestBody
import com.lavacrafter.notes.sync.wire.WireFrame
import java.io.UncheckedIOException
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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
    fun anErrorWhileSettlingKeepsTheEntriesOfObjectsAlreadyWritten() {
        val keys = (1..5).map { key("$it") }
        for (k in keys) a.editLines(k) { setOf("v") }
        sync()
        for (k in keys) a.put(k, null)
        // b applies all five deletions while handling one IndexUpdate; the third write fails.
        b.repository.failWritesAfter = 2

        assertThrows(UncheckedIOException::class.java) { Link(a, b, random).runToEnd() }

        assertEquals(3, b.repository.objects.size)
        for (k in keys) {
            assertEquals("index matches repository for $k", b.repository.objects[k]?.let(ContentHash::of), b.state.localRecord(k)!!.hash)
        }
        b.repository.failWritesAfter = -1
        sync()
        assertConverged(a, b)
        assertTrue(b.repository.objects.isEmpty())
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

    /** The merge holds everything in the peer's version, so what the peer does next is a change to that version. */
    @Test
    fun aMergeThePeerHasNotTakenYetCountsForTheNextMerge() {
        a.editLines(key("1")) { setOf("both") }
        sync()
        a.editLines(key("1")) { it!! + "a1" }
        b.editLines(key("1")) { it!! + "b1" }
        b.repository.busy += key("1")
        sync()
        assertEquals(setOf("both", "a1", "b1"), a.lines(key("1")))
        assertEquals("the peer has it open and does not take the result", setOf("both", "b1"), b.lines(key("1")))

        b.editLines(key("1")) { it!! - "b1" + "b2" }
        sync()
        assertEquals("the peer removed its own line again", setOf("both", "a1", "b2"), a.lines(key("1")))

        // The same for a deletion the merge overruled.
        b.put(key("1"), null)
        sync()
        b.editLines(key("1")) { setOf("b3") }
        b.repository.busy.clear()
        sync()
        assertEquals(setOf("both", "a1", "b2", "b3"), a.lines(key("1")))
        assertConverged(a, b)
    }

    /** b's line reached a through c, so a and b both come from b's first version although they never synced it. */
    @Test
    fun aVersionThatCameThroughAThirdDeviceIsTheCommonAncestor() {
        val c = Device("device-c", 0xC1, 0xC2, clock)
        val k = key("1")
        a.editLines(k) { setOf("first") }
        sync()
        b.editLines(k) { it!! + "passed on" }
        Link(b, c, random).runToEnd()
        Link(a, c, random).runToEnd()
        a.editLines(k) { it!! + "a" }
        b.editLines(k) { it!! - "passed on" + "b" }
        sync()
        assertEquals(setOf("first", "a", "b"), a.lines(k))
        assertConverged(a, b)

        // What c alone knows of is no common version: b has not seen that.
        c.editLines(k) { it!! + "c" }
        Link(a, c, random).runToEnd()
        a.editLines(k) { it!! - "c" }
        b.editLines(k) { it!! + "b2" }
        sync()
        assertEquals(setOf("first", "a", "b", "b2"), a.lines(k))
    }

    /** a removed w and put it back. An outdated version shared with c must not make that look like a removal by b. */
    @Test
    fun anOutdatedVersionSharedWithAThirdDeviceRemovesNothing() {
        fun check(name: String, config: SyncConfig = SyncConfig(), removeAndAgree: (Device, Device, Device, ObjectKey) -> Unit) {
            val a = Device("device-a", 0xA1, 0xA2, clock)
            val b = Device("device-b", 0xB1, 0xB2, clock)
            val c = Device("device-c", 0xC1, 0xC2, clock)
            val k = key("1")
            removeAndAgree(a, b, c, k)
            assertEquals(name, setOf("x"), a.lines(k))
            assertEquals(name, setOf("x"), b.lines(k))
            a.editLines(k) { it!! + "w" }
            b.editLines(k) { it!! + "b" }
            Link(a, b, random, config).runToEnd()
            assertEquals(name, setOf("w", "x", "b"), a.lines(k))
            assertConverged(a, b)
        }
        fun link(x: Device, y: Device, config: SyncConfig = SyncConfig()) = Link(x, y, random, config).also { it.runToEnd() }
        fun linkUntilTaken(x: Device, y: Device, k: ObjectKey) = Link(x, y, random).let { while (y.lines(k) != x.lines(k)) assertTrue(it.step()) }

        check("paired again") { a, b, c, k ->
            a.editLines(k) { setOf("w", "x") }
            link(a, b)
            link(a, c)
            a.editLines(k) { it!! - "w" }
            link(a, b)
            a.state.forgetPeer(b.id)
            b.state.forgetPeer(a.id)
        }
        check("never synced before") { a, b, c, k ->
            a.editLines(k) { setOf("w", "x") }
            link(a, c)
            a.editLines(k) { it!! - "w" }
            linkUntilTaken(a, c, k)
            link(c, b)
        }
        check("an older version is shared with the peer") { a, b, c, k ->
            a.editLines(k) { setOf("x") }
            link(a, b)
            b.editLines(k) { it!! + "w" }
            link(b, c)
            link(a, c)
            a.editLines(k) { it!! - "w" }
            linkUntilTaken(a, c, k)
            link(c, b)
        }
    }

    /** The other way round: the version a shares with b still has the w that a removed and put back. */
    @Test
    fun anOutdatedVersionSharedWithThePeerRemovesNothingWhenANewerOneIsKnown() {
        val k = key("1")
        fun check(name: String, haveBTakeY: (Device, Device, Device) -> Unit) {
            val a = Device("device-a", 0xA1, 0xA2, clock)
            val b = Device("device-b", 0xB1, 0xB2, clock)
            val c = Device("device-c", 0xC1, 0xC2, clock)
            a.editLines(k) { setOf("w", "x") }
            Link(a, b, random).runToEnd()
            a.editLines(k) { it!! - "w" }
            Link(a, c, random).runToEnd()
            a.editLines(k) { it!! + "y" }
            haveBTakeY(a, b, c)
            assertEquals(name, setOf("x", "y"), b.lines(k))
            a.editLines(k) { it!! + "w" }
            b.editLines(k) { it!! + "b" }
            Link(a, b, random).runToEnd()
            assertEquals(name, setOf("w", "x", "y", "b"), a.lines(k))
            assertConverged(a, b)
        }

        check("the session with c broke off") { a, b, c ->
            Link(a, c, random).let { while (c.lines(k) != a.lines(k)) assertTrue(it.step()) }
            Link(c, b, random).runToEnd()
        }
        check("through a fourth device") { a, b, _ ->
            val d = Device("device-d", 0xD1, 0xD2, clock)
            Link(a, d, random).runToEnd()
            Link(d, b, random).runToEnd()
            a.editLines(k) { it!! + "z" }
            a.editLines(k) { it!! - "z" }
            Link(a, d, random).runToEnd()
        }
    }

    /** What a shares with b lacks the removal of w, and what it shares with c lacks p: neither is newer. */
    @Test
    fun anOutdatedVersionSharedWithThePeerRemovesNothingWhenAnotherHasMore() {
        val c = Device("device-c", 0xC1, 0xC2, clock)
        val k = key("1")
        fun link(x: Device, y: Device) = Link(x, y, random).runToEnd()
        a.editLines(k) { setOf("w", "x") }
        link(a, b)
        link(a, c)
        link(b, c)
        b.editLines(k) { it!! + "p" }
        link(a, b)
        c.editLines(k) { it!! - "w" }
        c.repository.busy += k
        link(a, c)
        link(b, c)
        assertEquals(setOf("x", "p"), a.lines(k))
        assertEquals(setOf("x", "p"), b.lines(k))
        a.editLines(k) { it!! + "w" }
        b.editLines(k) { it!! + "b" }
        link(a, b)
        assertEquals(setOf("w", "x", "p", "b"), a.lines(k))
        assertConverged(a, b)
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
    fun anErrorAfterTakingThePeersVersionDoesNotLeaveAnOlderAncestor() {
        val k = key("1")
        a.editLines(k) { setOf("x", "y") }
        sync()
        b.editLines(k) { setOf("y") }
        a.repository.failReads = true
        runCatching { Link(a, b, random).runToEnd() }
        a.repository.failReads = false
        assertEquals(setOf("y"), a.lines(k))

        // Seen from the first version, only b's removal of x would remain.
        a.editLines(k) { it!! + "x" }
        b.editLines(k) { it!! + "z" }
        sync()

        assertConverged(a, b)
        assertEquals(setOf("x", "y", "z"), a.lines(k))
    }

    @Test
    fun aChangeNotReportedYetDoesNotCostTheCommonAncestor() {
        val k = key("1")
        a.editLines(k) { setOf("x", "y") }
        sync()
        a.editLines(k) { it!! + "a" }
        b.editLines(k) { it!! + "b" }
        val link = Link(a, b, random)
        while (b.lines(k) != setOf("x", "y", "a", "b")) check(link.step())
        // The user removes y; the report is still on its way when b confirms the merge.
        a.repository.objects[k] = encodeSet(setOf("x", "a", "b"))
        link.runToEnd()
        a.index.recordLocalChange(k, a.repository.objects[k])
        b.editLines(k) { it!! + "z" }
        sync()

        assertConverged(a, b)
        assertEquals(setOf("x", "a", "b", "z"), a.lines(k))
    }

    @Test
    fun aRequestForReplacedContentDoesNotMakeANewVersion() {
        val k = key("1", OPAQUE_TYPE)
        a.put(k, "h1".toByteArray())
        val link = Link(a, b, random)
        // b asks for h1; a has announced h2 by the time it reads that.
        while (link.sentByB.none { it.body is RequestBody }) check(link.step())
        a.put(k, "h2".toByteArray())
        link.localChanged(a)
        while (link.sentByA.none { (it.body as? DataBody)?.data?.unavailable == true }) check(link.step())
        val version = a.state.localRecord(k)!!.version
        link.report(a, k, "h2".toByteArray(), clock())
        assertEquals(version, a.state.localRecord(k)!!.version)
        link.runToEnd()
        assertConverged(a, b)
    }

    @Test
    fun theWorkOfAFirstSyncGrowsWithTheNumberOfObjects() {
        var transactions = 0
        val inner = InMemorySyncStateStore(0xC1, 0xC2)
        val counting = object : SyncStateStore by inner {
            override fun <T> transaction(block: () -> T): T {
                transactions++
                return inner.transaction(block)
            }
        }
        val c = Device("device-c", counting, clock)
        repeat(300) { i -> a.editLines(key("$i")) { setOf("v$i") } }

        val link = Link(a, c, random, SyncConfig(maxRequestsInFlight = 3))
        link.runToEnd()

        assertConverged(a, c)
        assertTrue("$transactions transactions", transactions <= 2 * link.framesToB.size)
    }

    @Test
    fun reportsOfChangesThePeersVersionReplacedAreNotRecorded() {
        val k = key("1", OPAQUE_TYPE)
        val (old, passing, new) = listOf("old", "passing", "new").map { it.toByteArray() }
        a.put(k, old)
        sync()
        b.put(k, new)
        val link = Link(a, b, random)
        // The user changed the object and undid it, and the reports wait while the session writes.
        while (!new.contentEquals(a.repository.objects[k])) check(link.step())
        link.report(a, k, passing, clock())
        link.report(a, k, old, clock())
        link.runToEnd()

        assertTrue(link.finished)
        assertConverged(a, b)
        assertTrue(new.contentEquals(b.repository.objects[k]))
    }

    @Test
    fun contentThatWasAwayWhenThePeerAskedIsOfferedAgain() {
        val k = key("1", OPAQUE_TYPE)
        val (old, passing) = listOf("old", "passing").map { it.toByteArray() }
        a.put(k, old)
        // Keeps the session going after the first reply.
        a.put(key("2", OPAQUE_TYPE), "other".toByteArray())
        val link = Link(a, b, random, SyncConfig(maxRequestsInFlight = 1))
        a.repository.objects[k] = passing
        while (link.sentByA.none { (it.body as? DataBody)?.data?.unavailable == true }) check(link.step())
        a.repository.objects[k] = old
        link.report(a, k, passing, clock())
        link.report(a, k, old, clock())
        link.runToEnd()

        assertTrue(link.finished)
        assertConverged(a, b)
    }

    @Test
    fun aReportOfAnObjectAboveTheLimitReadsNothing() {
        val k = key("1", OPAQUE_TYPE)
        a.put(k, "small".toByteArray())
        val session = a.session(SyncConfig(maxObjectBytes = 100))
        val large = ByteArray(200)
        a.repository.objects[k] = large
        a.repository.onRead = { throw AssertionError("read $it") }
        session.recordLocalChange(k, ContentHash.of(large), 200)
        assertEquals(200L, a.state.localRecord(k)!!.size)
    }

    @Test
    fun aLateReportCountsFromWhenTheChangeWasMade() {
        val k = key("1", OPAQUE_TYPE)
        a.put(k, "old".toByteArray())
        sync()
        val made = clock()
        b.put(k, "later".toByteArray())
        val link = Link(a, b, random)
        a.repository.objects[k] = "earlier".toByteArray()
        link.report(a, k, "earlier".toByteArray(), made)
        link.runToEnd()

        assertConverged(a, b)
        assertEquals("later", String(a.repository.objects.getValue(k)))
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
