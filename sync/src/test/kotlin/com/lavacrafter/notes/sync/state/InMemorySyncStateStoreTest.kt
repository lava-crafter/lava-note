// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.state

import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InMemorySyncStateStoreTest {
    private val key = ObjectKey("t", "1")

    private fun ancestor(text: String) = text.toByteArray().let { Ancestor(ContentHash.of(it), it) }

    @Test
    fun ancestorContentIsSharedBetweenPeersAndDroppedWhenUnused() {
        val store = InMemorySyncStateStore(1, 2)
        store.resetPeer("p", PeerState(10, 20, 0), keepAncestors = false)
        store.resetPeer("q", PeerState(11, 21, 0), keepAncestors = false)
        store.putAncestor("p", key, ancestor("same"))
        store.putAncestor("q", key, ancestor("same"))
        assertEquals(1, store.storedAncestorContents)

        store.putAncestor("p", key, ancestor("newer"))
        assertEquals(2, store.storedAncestorContents)

        store.resetPeer("q", PeerState(12, 22, 0), keepAncestors = false)
        assertNull(store.ancestor("q", key))
        assertEquals(1, store.storedAncestorContents)
        assertEquals("newer", String(store.ancestor("p", key)!!.content!!))
    }

    @Test
    fun resetKeepingAncestorsForgetsOnlyThePeerIndex() {
        val store = InMemorySyncStateStore(1, 2)
        store.resetPeer("p", PeerState(10, 20, 0), keepAncestors = false)
        store.putAncestor("p", key, Ancestor(null, null))

        store.resetPeer("p", PeerState(10, 21, 0), keepAncestors = true)

        assertEquals(PeerState(10, 21, 0), store.peer("p"))
        assertNull(store.ancestor("p", key)!!.hash)
    }
}
