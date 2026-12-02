// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.graphics.Color
import android.graphics.RectF
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Random

/**
 * Phase 8B C3b: `removeAllById` must leave exactly the state that `removeAt` for each stroke in list order leaves,
 * across every index (page buckets by index and id, counts, spatial index, unindexed strokes, order map), and only
 * coarsen the bookkeeping (one journal entry, one version step, one revision step).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DrawingDataBatchRemovalTest {
    private val ink: InkStroke = allocateWithoutConstructor(InkStroke::class.java)
    private val pageRects = mapOf(0 to RectF(0f, 0f, 600f, 840f), 1 to RectF(0f, 900f, 600f, 1740f), 2 to RectF(0f, 1800f, 600f, 2640f))

    private fun stroke(id: Int, random: Random): Stroke {
        val pageIndex = random.nextInt(3)
        val space = if (random.nextInt(3) == 0) StrokeCoordinateSpace.PageLocal else StrokeCoordinateSpace.DocumentGlobal
        val left = random.nextFloat() * 560f
        val top = random.nextFloat() * 800f + (if (space == StrokeCoordinateSpace.PageLocal) 0f else pageRects.getValue(pageIndex).top)
        val width = listOf(0f, 4f, 40f, 300f)[random.nextInt(4)]
        val height = listOf(0f, 4f, 40f, 300f)[random.nextInt(4)]
        val bounds = if (random.nextInt(10) == 0) null else RectF(left, top, left + width, top + height)
        return Stroke(
            id = id,
            brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
            inkStroke = ink,
            bounds = bounds,
            points = if (bounds == null) emptyList() else listOf(StrokePoint(bounds.left, bounds.top, 1f, 0L)),
            pageIndex = pageIndex,
            coordinateSpace = space,
            pageId = if (random.nextInt(3) == 0) 0L else (pageIndex + 1).toLong(),
        )
    }

    private fun assertSameState(label: String, a: DrawingData, b: DrawingData, random: Random) {
        assertEquals("$label list", a.strokes.map { it.id }, b.strokes.map { it.id })
        assertEquals("$label maxPageIndex", a.maxPageIndex(), b.maxPageIndex())
        for (pageIndex in 0..3) {
            assertEquals("$label page $pageIndex", a.strokesInPage(pageIndex).map { it.id }, b.strokesInPage(pageIndex).map { it.id })
            repeat(25) {
                val x = random.nextFloat() * 600f; val y = random.nextFloat() * 2700f
                val viewport = RectF(x, y, x + 20f + random.nextFloat() * 400f, y + 20f + random.nextFloat() * 400f)
                val pageRect = pageRects[pageIndex]
                assertEquals("$label viewport $pageIndex", a.strokesInPage(pageIndex, viewport, pageRect).map { it.id },
                    b.strokesInPage(pageIndex, viewport, pageRect).map { it.id })
                assertEquals("$label near $pageIndex", a.strokesNear(pageIndex, viewport, pageRect).map { it.id },
                    b.strokesNear(pageIndex, viewport, pageRect).map { it.id })
            }
        }
        for (pageId in 1L..4L) {
            assertEquals("$label pageId $pageId", a.strokesInPage(pageId, 0).map { it.id }, b.strokesInPage(pageId, 0).map { it.id })
        }
        for (id in 1..800) {
            assertEquals("$label has $id", a.strokes.containsHistoryStrokeId(id), b.strokes.containsHistoryStrokeId(id))
        }
        a.strokes.forEach { assertEquals("$label order ${it.id}", a.strokes.historyOrderFor(it), b.strokes.historyOrderFor(it)) }
    }

    @Test
    fun batchRemovalLeavesTheStateOfSequentialRemoval() {
        val random = Random(8_003L)
        repeat(6) { round ->
            val strokes = (1..700).map { stroke(it, random) }
            val sequential = DrawingData().apply { strokes.forEach { this.strokes.add(it) } }
            val batch = DrawingData().apply { strokes.forEach { this.strokes.add(it) } }
            val victims = strokes.filter { random.nextInt(if (round == 0) 2 else 12) == 0 }.map { it.id }.toSet()

            strokes.filter { it.id in victims }.forEach { victim ->
                sequential.strokes.removeAt(sequential.strokes.indexOfFirst { it.id == victim.id })
            }
            val removed = batch.strokes.removeAllById(victims + 99_999)

            assertEquals("removed in list order", strokes.filter { it.id in victims }.map { it.id }, removed.map { it.id })
            assertSameState("round $round", sequential, batch, Random(round.toLong()))

            // The indexes must stay usable: add, query and remove again on both.
            val extra = (801..830).map { stroke(it, random) }
            extra.forEach { sequential.strokes.add(it); batch.strokes.add(it) }
            val second = extra.take(10).map { it.id }.toSet() + strokes.filter { it.id !in victims }.take(15).map { it.id }
            second.forEach { id -> sequential.strokes.removeAt(sequential.strokes.indexOfFirst { it.id == id }) }
            batch.strokes.removeAllById(second)
            assertSameState("round $round again", sequential, batch, Random(100L + round))
        }
    }

    /**
     * Phase 8C: removal finds strokes by binary search on their order, which needs the list and every bucket sorted
     * by order. Any edit sequence, including the non-append insertions that renumber orders and undo's re-append of
     * removed strokes, must leave the same answers as a list built fresh from the same strokes.
     */
    @Test
    fun randomEditSequencesLeaveWhatAFreshlyBuiltListHolds() {
        val random = Random(8_101L)
        repeat(4) { round ->
            var nextId = 1
            val model = ArrayList<Stroke>()
            val data = DrawingData()
            repeat(300) { model += stroke(nextId++, random) }
            data.strokes.addAll(model)
            repeat(120) { step ->
                val op = random.nextInt(20)
                when (op) {
                    in 0..3 -> stroke(nextId++, random).let { model += it; data.strokes.add(it) }
                    in 4..5 -> (0 until 1 + random.nextInt(15)).map { stroke(nextId++, random) }
                        .let { model += it; data.strokes.addAll(it) }
                    in 6..10 -> {
                        val ids = model.filter { random.nextInt(9) == 0 }.map { it.id }.toSet() + (90_000 + step)
                        val expected = model.filter { it.id in ids }
                        model.removeAll { it.id in ids }
                        assertEquals("round $round step $step removed", expected.map { it.id },
                            data.strokes.removeAllById(ids).map { it.id })
                    }
                    in 11..12 -> if (model.isNotEmpty()) {
                        val index = random.nextInt(model.size)
                        assertEquals(model.removeAt(index).id, data.strokes.removeAt(index).id)
                    }
                    13 -> { // undo of an erase: the removed strokes come back at the end
                        val ids = model.filter { random.nextInt(6) == 0 }.map { it.id }.toSet()
                        val back = data.strokes.removeAllById(ids)
                        model.removeAll { it.id in ids }
                        model += back
                        data.strokes.addAll(back)
                    }
                    14 -> { // iterator removal through AbstractMutableList
                        val predicate = { s: Stroke -> s.id % 17 == step % 17 }
                        model.removeAll(predicate)
                        data.strokes.removeAll(predicate)
                    }
                    15 -> { // non-append insertion renumbers every order
                        val index = random.nextInt(model.size + 1)
                        val inserted = stroke(nextId++, random)
                        model.add(index, inserted)
                        data.strokes.add(index, inserted)
                    }
                    16 -> if (model.isNotEmpty()) {
                        val index = random.nextInt(model.size)
                        val replacement = stroke(nextId++, random)
                        model[index] = replacement
                        data.strokes[index] = replacement
                    }
                    17 -> {
                        val index = random.nextInt(model.size + 1)
                        val batch = (0 until 1 + random.nextInt(5)).map { stroke(nextId++, random) }
                        model.addAll(index, batch)
                        data.strokes.addAll(index, batch)
                    }
                    else -> if (model.isNotEmpty()) { // the single removal undo uses
                        val victim = model[random.nextInt(model.size)]
                        model.remove(victim)
                        data.strokes.removeAllById(setOf(victim.id))
                    }
                }
                if (step % 10 == 9 || op in 15..17) {
                    val fresh = DrawingData().apply { strokes.addAll(model) }
                    assertSameAnswers("round $round step $step op $op", fresh, data, Random(step.toLong()), nextId)
                }
            }
        }
    }

    /**
     * Ids are document-unique; if a caller breaks that, removal falls back to scanning and removes every copy from the
     * list and the page buckets, as before 8C. (The spatial index keys its entries by id, so a duplicate's cells were
     * never cleaned, before or after; that is not checked here.)
     */
    @Test
    fun duplicatedIdsFallBackToScanningRemoval() {
        val random = Random(8_102L)
        val data = DrawingData()
        val strokes = (1..40).map { stroke(it, random) }
        data.strokes.addAll(strokes)
        data.strokes.add(stroke(7, random))
        assertEquals("list order", listOf(7, 9, 7), data.strokes.removeAllById(setOf(7, 9)).map { it.id })
        val fresh = DrawingData().apply { this.strokes.addAll(strokes.filter { it.id != 7 && it.id != 9 }) }
        assertEquals(fresh.strokes.map { it.id }, data.strokes.map { it.id })
        for (pageIndex in 0..3) {
            assertEquals(fresh.strokesInPage(pageIndex).map { it.id }, data.strokesInPage(pageIndex).map { it.id })
        }
        for (pageId in 1L..4L) {
            assertEquals(fresh.strokesInPage(pageId, 0).map { it.id }, data.strokesInPage(pageId, 0).map { it.id })
        }
    }

    /** [assertSameState] without absolute order values, which a fresh list numbers differently. */
    private fun assertSameAnswers(label: String, a: DrawingData, b: DrawingData, random: Random, idLimit: Int) {
        assertEquals("$label list", a.strokes.map { it.id }, b.strokes.map { it.id })
        assertEquals("$label maxPageIndex", a.maxPageIndex(), b.maxPageIndex())
        for (pageIndex in 0..3) {
            assertEquals("$label page $pageIndex", a.strokesInPage(pageIndex).map { it.id }, b.strokesInPage(pageIndex).map { it.id })
            repeat(12) {
                val x = random.nextFloat() * 600f; val y = random.nextFloat() * 2700f
                val viewport = RectF(x, y, x + 20f + random.nextFloat() * 400f, y + 20f + random.nextFloat() * 400f)
                val pageRect = pageRects[pageIndex]
                assertEquals("$label viewport $pageIndex", a.strokesInPage(pageIndex, viewport, pageRect).map { it.id },
                    b.strokesInPage(pageIndex, viewport, pageRect).map { it.id })
                assertEquals("$label near $pageIndex", a.strokesNear(pageIndex, viewport, pageRect).map { it.id },
                    b.strokesNear(pageIndex, viewport, pageRect).map { it.id })
            }
        }
        for (pageId in 1L..4L) {
            assertEquals("$label pageId $pageId", a.strokesInPage(pageId, 0).map { it.id }, b.strokesInPage(pageId, 0).map { it.id })
        }
        for (id in 1..idLimit) {
            assertEquals("$label has $id", a.strokes.containsHistoryStrokeId(id), b.strokes.containsHistoryStrokeId(id))
        }
        val orders = b.strokes.map { requireNotNull(b.strokes.historyOrderFor(it)) }
        assertEquals("$label orders increase along the list", orders.sorted(), orders)
        assertEquals("$label orders unique", orders.size, orders.toSet().size)
    }

    /** A stroke with non-finite bounds has no usable cell; it is unindexed, so every query (the eraser's) still returns it. */
    @Test
    fun strokesWithNonFiniteBoundsAreReturnedByEveryQuery() {
        val data = DrawingData()
        fun add(id: Int, bounds: RectF) = data.strokes.add(Stroke(
            id = id, brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f), inkStroke = ink, bounds = bounds,
            points = listOf(StrokePoint(bounds.left, bounds.top, 1f, 0L)), pageIndex = 0,
            coordinateSpace = StrokeCoordinateSpace.DocumentGlobal, pageId = 1L))
        add(1, RectF(Float.NaN, Float.NaN, Float.NaN, Float.NaN))
        add(2, RectF(300f, 400f, Float.POSITIVE_INFINITY, 410f))
        add(3, RectF(300f, 400f, 310f, 410f))
        val farFromOrigin = RectF(295f, 395f, 315f, 415f)
        assertEquals(listOf(1, 2, 3), data.strokesNear(0, farFromOrigin, pageRects.getValue(0)).map { it.id })
        assertEquals(listOf(1, 2, 3), data.strokesInPage(0, farFromOrigin, pageRects.getValue(0)).map { it.id })
        assertEquals(listOf(1, 2), data.strokesNear(0, RectF(500f, 700f, 510f, 710f), pageRects.getValue(0)).map { it.id })
        data.strokes.removeAllById(setOf(1, 2))
        assertEquals(listOf(3), data.strokesNear(0, farFromOrigin, pageRects.getValue(0)).map { it.id })
    }

    @Test
    fun batchRemovalOfEverythingEmptiesAllIndexes() {
        val random = Random(8_004L)
        val data = DrawingData()
        val strokes = (1..120).map { stroke(it, random) }
        strokes.forEach { data.strokes.add(it) }
        data.strokes.removeAllById(strokes.map { it.id }.toSet())
        val fresh = DrawingData()
        assertSameState("empty", fresh, data, Random(1L))
        assertEquals(-1, data.maxPageIndex())
    }

    @Test
    fun batchRemovalIsOneJournalEntryOneVersionAndOneRevisionStep() {
        val random = Random(8_005L)
        val data = DrawingData()
        (1..60).forEach { data.strokes.add(stroke(it, random)) }
        val version = data.strokes.historyMutationVersion()
        val revision = data.contentRevision
        val victims = data.strokes.filter { it.id % 7 == 0 }.map { it.id }
        assertTrue(victims.size >= 5)

        data.strokes.removeAllById(victims.toSet())

        assertEquals(revision + 1, data.contentRevision)
        assertEquals(version + 1, data.strokes.historyMutationVersion())
        val snapshot = requireNotNull(data.strokes.historyMutationsSince(version))
        val entry = snapshot.mutations.single() as PageIndexedStrokeMutation.Removed
        assertEquals(victims, entry.strokes.map { it.id })
        assertEquals(60 - victims.size, snapshot.strokeCount)
    }

    @Test
    fun unknownIdsAndEmptySetsChangeNothing() {
        val random = Random(8_006L)
        val data = DrawingData()
        (1..20).forEach { data.strokes.add(stroke(it, random)) }
        val version = data.strokes.historyMutationVersion()
        val revision = data.contentRevision
        assertEquals(emptyList<Stroke>(), data.strokes.removeAllById(emptySet()))
        assertEquals(emptyList<Stroke>(), data.strokes.removeAllById(setOf(500, 501)))
        assertEquals(version, data.strokes.historyMutationVersion())
        assertEquals(revision, data.contentRevision)
        assertEquals(20, data.strokes.size)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        return (unsafeField.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }
}
