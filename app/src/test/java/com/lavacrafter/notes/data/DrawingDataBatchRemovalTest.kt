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
