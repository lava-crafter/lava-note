// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.state.InMemorySyncStateStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncIndexTest {
    private val state = InMemorySyncStateStore(1, 2)
    private val index = SyncIndex(state, "device-a", TestClock())
    private val task = ObjectKey("tasks", "1")
    private val page = ObjectKey("page", "1")
    private val otherPage = ObjectKey("page", "2")

    private fun content(text: String) = text.toByteArray().let { ContentHash.of(it) to it.size.toLong() }

    @Test
    fun aScanRecordsDeletionsOnlyInThePartItCovers() {
        listOf(task, page, otherPage).forEach { index.recordLocalChange(it, "old".toByteArray()) }

        index.scan(mapOf(page to content("new"))) { it.type == "page" }

        assertEquals(content("new").first, state.localRecord(page)!!.hash)
        assertTrue(state.localRecord(otherPage)!!.deleted)
        assertFalse("not looked at, so not deleted", state.localRecord(task)!!.deleted)
    }

    @Test
    fun aScanRefusesObjectsOutsideThePartItCoversAndChangesNothing() {
        assertThrows(IllegalArgumentException::class.java) {
            index.scan(mapOf(page to content("x"), task to content("y"))) { it.type == "page" }
        }
        assertEquals(0, state.localSequence)
    }

    @Test
    fun scanningUnchangedObjectsRecordsNothing() {
        index.recordLocalChange(page, "x".toByteArray())

        index.scan(mapOf(page to content("x"))) { true }

        assertEquals(1, state.localSequence)
    }
}
