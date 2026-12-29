// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.state

import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.model.ObjectRecord
import com.lavacrafter.notes.sync.model.VersionVector
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What every [SyncStateStore] must do. A subclass supplies a new, empty store and a way to count
 * the distinct ancestor contents it holds.
 */
abstract class SyncStateStoreContract {

    /** A new store with no entries, peers or ancestors. */
    protected abstract fun newStore(): SyncStateStore

    /** The number of distinct ancestor contents [store] holds. */
    protected abstract fun storedAncestorContents(store: SyncStateStore): Int

    private val key = ObjectKey("t", "1")
    private val other = ObjectKey("t", "2")

    protected val version = VersionVector.of(7L to 3L, -5L to 1L)

    protected fun ancestor(text: String) = text.toByteArray().let { Ancestor(ContentHash.of(it), it, version) }

    protected fun record(key: ObjectKey, sequence: Long, content: String? = "c$sequence", counter: Long = sequence) = ObjectRecord(
        key = key,
        version = VersionVector.of(0x5EEDL to counter, 7L to 1L),
        hash = content?.let { ContentHash.of(it.toByteArray()) },
        size = content?.length?.toLong() ?: 0,
        sequence = sequence,
        modifiedAtMillis = 1_000 + sequence,
        modifiedBy = "device-$sequence",
    )

    @Test
    fun aNewStoreIsEmpty() {
        val store = newStore()
        assertEquals(0, store.localSequence)
        assertTrue(store.localRecordsAfter(0).isEmpty())
        assertNull(store.localRecord(key))
        assertNull(store.peer("p"))
        assertEquals(emptySet<String>(), store.peerIds())
        assertTrue(store.peerRecords("p").isEmpty())
        assertNull(store.ancestor("p", key))
    }

    @Test
    fun localEntriesReplaceEachOtherPerKeyAndComeInSequenceOrder() {
        val store = newStore()
        store.putLocalRecord(record(key, 1))
        store.putLocalRecord(record(other, 2, content = null))
        store.putLocalRecord(record(key, 3))

        assertEquals(3, store.localSequence)
        assertEquals(record(key, 3), store.localRecord(key))
        assertEquals(record(other, 2, content = null), store.localRecord(other))
        assertEquals(listOf(record(other, 2, content = null), record(key, 3)), store.localRecordsAfter(0))
        assertEquals(listOf(record(key, 3)), store.localRecordsAfter(2))
        assertTrue(store.localRecordsAfter(3).isEmpty())
    }

    @Test
    fun aLocalEntryOutOfSequenceIsRefusedAndChangesNothing() {
        val store = newStore()
        store.putLocalRecord(record(key, 1))

        assertThrows(IllegalArgumentException::class.java) { store.putLocalRecord(record(other, 3)) }
        assertThrows(IllegalArgumentException::class.java) { store.putLocalRecord(record(other, 1)) }

        assertEquals(1, store.localSequence)
        assertNull(store.localRecord(other))
    }

    @Test
    fun peerEntriesAdvanceThePeerSequence() {
        val store = newStore()
        store.resetPeer("p", PeerState(10, 20, 99), keepAncestors = false)
        assertEquals("a reset peer starts at sequence 0", PeerState(10, 20, 0), store.peer("p"))

        store.putPeerRecords("p", listOf(record(key, 4), record(other, 6)))
        store.putPeerRecords("p", listOf(record(key, 9)))

        assertEquals(PeerState(10, 20, 9), store.peer("p"))
        assertEquals(record(key, 9), store.peerRecord("p", key))
        assertEquals(setOf(record(key, 9), record(other, 6)), store.peerRecords("p").toSet())
        assertNull(store.peerRecord("q", key))
    }

    @Test
    fun peerEntriesOutOfOrderAreRefusedAndChangeNothing() {
        val store = newStore()
        store.resetPeer("p", PeerState(10, 20, 0), keepAncestors = false)
        store.putPeerRecords("p", listOf(record(key, 4)))

        assertThrows(IllegalArgumentException::class.java) { store.putPeerRecords("p", listOf(record(other, 5), record(key, 5))) }
        assertThrows(IllegalArgumentException::class.java) { store.putPeerRecords("p", listOf(record(other, 4))) }

        assertEquals(4, store.peer("p")!!.sequence)
        assertNull(store.peerRecord("p", other))
    }

    @Test
    fun anUnknownPeerHasNoEntriesOrAncestorsToStore() {
        val store = newStore()
        assertThrows(IllegalStateException::class.java) { store.putPeerRecords("p", listOf(record(key, 1))) }
        assertThrows(IllegalStateException::class.java) { store.putAncestor("p", key, ancestor("x")) }
    }

    @Test
    fun ancestorContentIsSharedBetweenPeersAndDroppedWhenUnused() {
        val store = newStore()
        store.resetPeer("p", PeerState(10, 20, 0), keepAncestors = false)
        store.resetPeer("q", PeerState(11, 21, 0), keepAncestors = false)
        store.putAncestor("p", key, ancestor("same"))
        store.putAncestor("q", key, ancestor("same"))
        store.putAncestor("q", other, ancestor("same"))
        assertEquals(1, storedAncestorContents(store))

        store.putAncestor("p", key, ancestor("newer"))
        assertEquals(2, storedAncestorContents(store))

        store.resetPeer("q", PeerState(12, 22, 0), keepAncestors = false)
        assertNull(store.ancestor("q", key))
        assertEquals(1, storedAncestorContents(store))
        assertEquals("newer", String(store.ancestor("p", key)!!.content!!))

        store.putAncestor("q", key, ancestor("newer"))
        store.removeAncestor("q", key)
        assertNull(store.ancestor("q", key))
        assertEquals("p still has it", 1, storedAncestorContents(store))
        store.removeAncestor("q", key)
        store.removeAncestor("stranger", key)

        store.putAncestor("p", key, Ancestor(null, null, version))
        assertEquals(0, storedAncestorContents(store))
        store.removeAncestor("p", key)
        assertNull(store.ancestor("p", key))
    }

    @Test
    fun anAncestorHoldsItsContentOrADeletion() {
        val store = newStore()
        store.resetPeer("p", PeerState(10, 20, 0), keepAncestors = false)
        val content = ByteArray(70_000) { (it * 31).toByte() }
        store.putAncestor("p", key, Ancestor(ContentHash.of(content), content, version))
        store.putAncestor("p", other, Ancestor(null, null, version))

        val stored = store.ancestor("p", key)!!
        assertEquals(ContentHash.of(content), stored.hash)
        assertEquals(version, stored.version)
        assertArrayEquals(content, stored.content)
        val deleted = store.ancestor("p", other)
        assertNotNull(deleted)
        assertNull(deleted!!.hash)
        assertEquals(version, deleted.version)
        assertNull(deleted.content)

        assertTrue(store.hasAncestor("p", key, ContentHash.of(content), version))
        assertFalse(store.hasAncestor("p", key, null, version))
        assertFalse(store.hasAncestor("p", key, ContentHash.of(content), version.increment(7L)))
        assertFalse(store.hasAncestor("p", key, ContentHash.of(byteArrayOf(1)), version))
        assertTrue(store.hasAncestor("p", other, null, version))
        assertFalse(store.hasAncestor("q", key, ContentHash.of(content), version))
        assertFalse(store.hasAncestor("p", ObjectKey("t", "none"), null, version))
    }

    @Test
    fun resetKeepingAncestorsForgetsOnlyThePeerIndex() {
        val store = newStore()
        store.resetPeer("p", PeerState(10, 20, 0), keepAncestors = false)
        store.putPeerRecords("p", listOf(record(key, 3)))
        store.putAncestor("p", key, ancestor("kept"))
        store.putAncestor("p", other, Ancestor(null, null, version))

        store.resetPeer("p", PeerState(10, 21, 0), keepAncestors = true)

        assertEquals(PeerState(10, 21, 0), store.peer("p"))
        assertTrue(store.peerRecords("p").isEmpty())
        assertEquals("kept", String(store.ancestor("p", key)!!.content!!))
        assertNull(store.ancestor("p", other)!!.hash)
        assertEquals(1, storedAncestorContents(store))
    }

    @Test
    fun forgettingAPeerDropsItsStateEntriesAndAncestors() {
        val store = newStore()
        store.resetPeer("p", PeerState(10, 20, 0), keepAncestors = false)
        store.resetPeer("q", PeerState(11, 21, 0), keepAncestors = false)
        store.putPeerRecords("p", listOf(record(key, 3)))
        store.putAncestor("p", key, ancestor("only p"))
        store.putAncestor("p", other, ancestor("shared"))
        store.putAncestor("q", other, ancestor("shared"))

        assertEquals(setOf("p", "q"), store.peerIds())

        store.forgetPeer("p")

        assertEquals(setOf("q"), store.peerIds())
        assertNull(store.peer("p"))
        assertTrue(store.peerRecords("p").isEmpty())
        assertNull(store.ancestor("p", key))
        assertNull(store.ancestor("p", other))
        assertEquals("shared", String(store.ancestor("q", other)!!.content!!))
        assertEquals(1, storedAncestorContents(store))
        // Forgetting a peer that is not known does nothing.
        store.forgetPeer("unknown")
    }

    @Test
    fun aTransactionKeepsEverythingItWrote() {
        val store = newStore()
        val result = store.transaction {
            store.putLocalRecord(record(key, 1))
            store.resetPeer("p", PeerState(10, 20, 0), keepAncestors = false)
            store.transaction { store.putPeerRecords("p", listOf(record(key, 5))) }
            store.putAncestor("p", key, ancestor("x"))
            "done"
        }

        assertEquals("done", result)
        assertEquals(1, store.localSequence)
        assertEquals(5, store.peer("p")!!.sequence)
        assertEquals("x", String(store.ancestor("p", key)!!.content!!))
    }

    @Test
    fun aTransactionThatThrowsLeavesNothingBehind() {
        val store = newStore()
        store.putLocalRecord(record(key, 1))
        store.resetPeer("p", PeerState(10, 20, 0), keepAncestors = false)
        store.putPeerRecords("p", listOf(record(key, 2)))
        store.putAncestor("p", key, ancestor("before"))
        val failure = IllegalStateException("crash")

        val thrown = assertThrows(IllegalStateException::class.java) {
            store.transaction {
                store.putLocalRecord(record(other, 2))
                store.putLocalRecord(record(key, 3))
                store.putPeerRecords("p", listOf(record(other, 7)))
                store.putAncestor("p", key, ancestor("during"))
                store.putAncestor("p", other, ancestor("new"))
                store.resetPeer("q", PeerState(11, 21, 0), keepAncestors = false)
                store.transaction { store.forgetPeer("p") }
                throw failure
            }
        }

        assertTrue(thrown === failure)
        assertEquals(1, store.localSequence)
        assertEquals(listOf(record(key, 1)), store.localRecordsAfter(0))
        assertEquals(PeerState(10, 20, 2), store.peer("p"))
        assertEquals(listOf(record(key, 2)), store.peerRecords("p"))
        assertNull(store.peer("q"))
        assertEquals("before", String(store.ancestor("p", key)!!.content!!))
        assertNull(store.ancestor("p", other))
        assertEquals(1, storedAncestorContents(store))

        // The store goes on working after the rollback.
        store.putLocalRecord(record(other, 2))
        assertEquals(2, store.localSequence)
    }
}
