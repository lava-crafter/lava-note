package com.lavacrafter.notes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InkBranchStoreHelpersTest {
    @Test
    fun renameTrimsNameAndKeepsActiveBranch() {
        val branches = listOf(
            branch(branchId = DEFAULT_INK_BRANCH_ID, name = "Main", active = true, updatedAt = 10L),
            branch(branchId = "a", name = "A", active = false, updatedAt = 20L),
        )

        val renamed = renameInkBranches(branches, "a", "  Renamed A  ", now = 99L)

        assertEquals("Renamed A", renamed[1].name)
        assertEquals(99L, renamed[1].updatedAt)
        assertTrue(renamed[0].active)
        assertTrue(!renamed[1].active)
    }

    @Test
    fun renameBlankIsIgnored() {
        val branches = listOf(branch(branchId = DEFAULT_INK_BRANCH_ID, name = "Main", active = true))

        val renamed = renameInkBranches(branches, DEFAULT_INK_BRANCH_ID, "   ", now = 99L)

        assertEquals(branches, renamed)
    }

    @Test
    fun deleteInactiveBranchKeepsActiveBranch() {
        val branches = listOf(
            branch(branchId = DEFAULT_INK_BRANCH_ID, name = "Main", active = true),
            branch(branchId = "a", name = "A", active = false),
            branch(branchId = "b", name = "B", active = false),
        )

        val result = deleteInkBranches(branches, "a", now = 50L)

        assertEquals("a", result.deletedBranchId)
        assertEquals(DEFAULT_INK_BRANCH_ID, result.activeBranchId)
        assertEquals(listOf(DEFAULT_INK_BRANCH_ID, "b"), result.branches.map { it.branchId })
        assertEquals(1, result.branches.count { it.active })
        assertEquals(DEFAULT_INK_BRANCH_ID, result.branches.first { it.active }.branchId)
    }

    @Test
    fun deleteActiveBranchPicksPreviousBranch() {
        val branches = listOf(
            branch(branchId = DEFAULT_INK_BRANCH_ID, name = "Main", active = false, updatedAt = 10L),
            branch(branchId = "a", name = "A", active = true, updatedAt = 20L),
            branch(branchId = "b", name = "B", active = false, updatedAt = 30L),
        )

        val result = deleteInkBranches(branches, "a", now = 77L)

        assertEquals("a", result.deletedBranchId)
        assertEquals(DEFAULT_INK_BRANCH_ID, result.activeBranchId)
        assertEquals(1, result.branches.count { it.active })
        assertEquals(77L, result.branches.first { it.branchId == DEFAULT_INK_BRANCH_ID }.updatedAt)
    }

    @Test
    fun deleteFinalBranchIsIgnored() {
        val branches = listOf(branch(branchId = DEFAULT_INK_BRANCH_ID, name = "Main", active = true))

        val result = deleteInkBranches(branches, DEFAULT_INK_BRANCH_ID, now = 77L)

        assertNull(result.deletedBranchId)
        assertEquals(branches, result.branches)
        assertEquals(DEFAULT_INK_BRANCH_ID, result.activeBranchId)
    }

    private fun branch(
        branchId: String,
        name: String,
        active: Boolean,
        updatedAt: Long = 1L,
    ): InkBranchMeta {
        return InkBranchMeta(
            branchId = branchId,
            name = name,
            createdAt = 1L,
            updatedAt = updatedAt,
            active = active,
        )
    }
}
