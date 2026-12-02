// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteBranchStoreHelpersTest {
    @Test
    fun renameTrimsNameAndKeepsActiveBranch() {
        val branches = listOf(
            branch(branchId = DEFAULT_NOTE_BRANCH_ID, name = "Main", active = true, updatedAt = 10L),
            branch(branchId = "a", name = "A", active = false, updatedAt = 20L),
        )

        val renamed = renameNoteBranches(branches, "a", "  Renamed A  ", now = 99L)

        assertEquals("Renamed A", renamed[1].displayName)
        assertEquals(99L, renamed[1].updatedAt)
        assertTrue(renamed[0].isActive)
        assertTrue(!renamed[1].isActive)
    }

    @Test
    fun renameBlankIsIgnored() {
        val branches = listOf(branch(branchId = DEFAULT_NOTE_BRANCH_ID, name = "Main", active = true))

        val renamed = renameNoteBranches(branches, DEFAULT_NOTE_BRANCH_ID, "   ", now = 99L)

        assertEquals(branches, renamed)
    }

    @Test
    fun deleteInactiveBranchKeepsActiveBranch() {
        val branches = listOf(
            branch(branchId = DEFAULT_NOTE_BRANCH_ID, name = "Main", active = true),
            branch(branchId = "a", name = "A", active = false),
            branch(branchId = "b", name = "B", active = false),
        )

        val result = deleteNoteBranches(branches, "a", now = 50L)

        assertEquals("a", result.deletedBranchId)
        assertEquals(DEFAULT_NOTE_BRANCH_ID, result.activeBranchId)
        assertEquals(listOf(DEFAULT_NOTE_BRANCH_ID, "b"), result.branches.map { it.branchId })
        assertEquals(1, result.branches.count { it.isActive })
        assertEquals(DEFAULT_NOTE_BRANCH_ID, result.branches.first { it.isActive }.branchId)
    }

    @Test
    fun deleteActiveBranchPicksPreviousBranch() {
        val branches = listOf(
            branch(branchId = DEFAULT_NOTE_BRANCH_ID, name = "Main", active = false, updatedAt = 10L),
            branch(branchId = "a", name = "A", active = true, updatedAt = 20L),
            branch(branchId = "b", name = "B", active = false, updatedAt = 30L),
        )

        val result = deleteNoteBranches(branches, "a", now = 77L)

        assertEquals("a", result.deletedBranchId)
        assertEquals(DEFAULT_NOTE_BRANCH_ID, result.activeBranchId)
        assertEquals(1, result.branches.count { it.isActive })
        assertEquals(77L, result.branches.first { it.branchId == DEFAULT_NOTE_BRANCH_ID }.updatedAt)
    }

    @Test
    fun deleteFinalBranchIsIgnored() {
        val branches = listOf(branch(branchId = DEFAULT_NOTE_BRANCH_ID, name = "Main", active = true))

        val result = deleteNoteBranches(branches, DEFAULT_NOTE_BRANCH_ID, now = 77L)

        assertNull(result.deletedBranchId)
        assertEquals(branches, result.branches)
        assertEquals(DEFAULT_NOTE_BRANCH_ID, result.activeBranchId)
    }

    private fun branch(
        branchId: String,
        name: String,
        active: Boolean,
        updatedAt: Long = 1L,
    ): NoteBranchMeta {
        return NoteBranchMeta(
            branchId = branchId,
            displayName = name,
            createdAt = 1L,
            updatedAt = updatedAt,
            isActive = active,
        )
    }
}
