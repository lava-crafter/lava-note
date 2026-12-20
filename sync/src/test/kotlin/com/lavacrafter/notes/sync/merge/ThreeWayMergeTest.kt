// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.merge

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The merge helpers' contract, checked on random inputs: swapping the sides (and with them the
 * preferred side) gives the same result, merging a value with itself gives it back, and a change
 * made on one side only is taken as it is.
 */
class ThreeWayMergeTest {
    private val random = Random(42)

    private fun randomSet(): Set<Int> = (0 until random.nextInt(8)).map { random.nextInt(12) }.toSet()

    private fun randomList(): List<Int> = (0 until 12).shuffled(random).take(random.nextInt(9))

    /** A list derived from [base] by removals, insertions and moves, like an edit would. */
    private fun editList(base: List<Int>): List<Int> {
        val result = base.toMutableList()
        repeat(random.nextInt(4)) {
            when (random.nextInt(3)) {
                0 -> if (result.isNotEmpty()) result.removeAt(random.nextInt(result.size))
                1 -> (100 + random.nextInt(20)).let { if (it !in result) result.add(random.nextInt(result.size + 1), it) }
                else -> if (result.size > 1) result.add(random.nextInt(result.size), result.removeAt(random.nextInt(result.size)))
            }
        }
        return result
    }

    @Test
    fun setMergeIsSymmetricIdempotentAndKeepsOneSidedChanges() {
        repeat(2_000) {
            val base = randomSet()
            val local = randomSet()
            val remote = randomSet()
            assertEquals(mergeSet(base, local, remote), mergeSet(base, remote, local))
            assertEquals(local, mergeSet(base, local, local))
            assertEquals(local, mergeSet(base, local, base))
            assertEquals(local, mergeSet(base, base, local))
        }
    }

    @Test
    fun setMergeAddsAndRemoves() {
        assertEquals(setOf(2, 3, 4), mergeSet(setOf(1, 2), setOf(2, 3), setOf(1, 2, 4)))
        assertEquals(setOf(1, 2), mergeSet(emptySet(), setOf(1), setOf(2)))
    }

    @Test
    fun valueMergeSettlesOneSidedChangesAndReportsConflicts() {
        assertEquals(ValueMerge("b", null), mergeValue("a", "a", "b", preferLocal = true))
        assertEquals(ValueMerge("b", null), mergeValue("a", "b", "a", preferLocal = false))
        assertEquals(ValueMerge("x", Conflict("title", "x", "y")), mergeValue("a", "x", "y", preferLocal = true, field = "title"))
        assertEquals(ValueMerge("y", Conflict("title", "y", "x")), mergeValue("a", "x", "y", preferLocal = false, field = "title"))
        assertEquals(ValueMerge<String?>(null, Conflict("", null, "y")), mergeValueWithoutBase<String?>(null, "y", preferLocal = true))
        repeat(1_000) {
            val (b, l, r) = List(3) { random.nextInt(3) }
            val p = random.nextBoolean()
            val forward = mergeValue(b, l, r, p)
            val backward = mergeValue(b, r, l, !p)
            assertEquals(forward.value, backward.value)
            assertEquals(forward.conflict, backward.conflict)
            assertEquals(l, mergeValue(b, l, l, p).value)
        }
    }

    private fun entry(base: Int?, local: Int, remote: Int, preferLocal: Boolean): Int =
        if (base == null) mergeValueWithoutBase(local, remote, preferLocal).value else mergeValue(base, local, remote, preferLocal).value

    @Test
    fun mapMergeLetsAnEditBeatARemoval() {
        val merged = mergeMap(
            base = mapOf("kept" to 1, "removed" to 2, "edited" to 3),
            local = mapOf("kept" to 1, "edited" to 30, "new" to 9),
            remote = mapOf("kept" to 1, "removed" to 2),
        ) { _, b, l, r -> entry(b, l, r, true) }
        assertEquals(mapOf("kept" to 1, "edited" to 30, "new" to 9), merged)
    }

    @Test
    fun mapMergeIsSymmetric() {
        repeat(1_000) {
            fun randomMap() = randomSet().associateWith { random.nextInt(3) }
            val base = randomMap()
            val local = randomMap()
            val remote = randomMap()
            val p = random.nextBoolean()
            val forward = mergeMap(base, local, remote) { _, b, l, r -> entry(b, l, r, p) }
            val backward = mergeMap(base, remote, local) { _, b, l, r -> entry(b, l, r, !p) }
            assertEquals(forward, backward)
            assertEquals(local, mergeMap(base, local, local) { _, b, l, r -> entry(b, l, r, p) })
        }
    }

    @Test
    fun orderedListMergeIsSymmetricIdempotentAndKeepsOneSidedChanges() {
        repeat(3_000) {
            val base = randomList()
            val local = editList(base)
            val remote = editList(base)
            val p = random.nextBoolean()
            val merged = mergeOrderedList(base, local, remote, p)
            assertEquals(merged, mergeOrderedList(base, remote, local, !p))
            assertEquals(mergeSet(base.toSet(), local.toSet(), remote.toSet()), merged.toSet())
            assertEquals(merged.size, merged.toSet().size)
            assertEquals(local, mergeOrderedList(base, local, local, p))
            assertEquals(local, mergeOrderedList(base, local, base, p))
            assertEquals(local, mergeOrderedList(base, base, local, p))
            assertEquals(merged, mergeOrderedList(base, merged, merged, p))
        }
    }

    @Test
    fun orderedListMergeTakesTheReorderAndPlacesInsertionsAfterTheirNeighbour() {
        // Local moved c to the front; remote inserted x after a. The reorder wins, x follows a.
        assertEquals(listOf("c", "a", "x", "b"), mergeOrderedList(listOf("a", "b", "c"), listOf("c", "a", "b"), listOf("a", "x", "b", "c"), preferLocal = false))
        // Both reordered: the preferred side's order wins.
        assertEquals(listOf("b", "a"), mergeOrderedList(listOf("a", "b", "c"), listOf("b", "a"), listOf("c", "b", "a"), preferLocal = true))
    }

    private data class Task(val title: String, val done: Boolean, val note: String)

    private val taskMerge = RecordMerge(
        listOf(
            RecordMerge.Field("title", Task::title) { t, v -> t.copy(title = v) },
            RecordMerge.Field("done", Task::done) { t, v -> t.copy(done = v) },
            RecordMerge.Field("note", Task::note) { t, v -> t.copy(note = v) },
        ),
    )

    @Test
    fun recordMergeMergesFieldByFieldAndNamesConflicts() {
        val base = Task("t", done = false, note = "")
        val local = base.copy(title = "local title", done = true)
        val remote = base.copy(title = "remote title", note = "remote note")

        val merged = taskMerge.merge(base, local, remote, preferLocal = false)

        assertEquals(Task("remote title", done = true, note = "remote note"), merged.value)
        assertEquals(listOf(Conflict("title", "remote title", "local title")), merged.conflicts)
        assertEquals(merged, taskMerge.merge(base, remote, local, preferLocal = true))
        assertTrue(taskMerge.merge(base, local, local, preferLocal = false).conflicts.isEmpty())
    }

    @Test
    fun recordMergeWithoutBaseTreatsEveryDifferenceAsAConflict() {
        val merged = taskMerge.merge(null, Task("a", false, "n"), Task("b", false, "n"), preferLocal = true)
        assertEquals(Task("a", false, "n"), merged.value)
        assertEquals(1, merged.conflicts.size)
    }

    @Test
    fun tieBreakPrefersNewerThenGreaterDeviceId() {
        assertTrue(TieBreak.firstWins(2, "a", 1, "b"))
        assertTrue(TieBreak.firstWins(1, "b", 1, "a"))
        assertTrue(!TieBreak.firstWins(1, "a", 1, "b"))
        // UTF-8 byte order, not String order: U+FF61 sorts after U+1F600 in UTF-16 code units
        // (FF61 > D83D) but before it in UTF-8 bytes (EF < F0). ASCII sorts first either way.
        assertTrue(TieBreak.compareDeviceIds("z", "\uFF61") < 0)
        assertTrue(TieBreak.compareDeviceIds("\uFF61", "\uD83D\uDE00") < 0)
        assertTrue("\uFF61" > "\uD83D\uDE00")
    }
}
