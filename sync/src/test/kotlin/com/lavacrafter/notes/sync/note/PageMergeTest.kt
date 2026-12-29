// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.note

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageMergeTest {
    private val codec = NoteObjectCodec
    private val meta = PageMeta(width = 10f, height = 20f, createdAt = 5)

    private fun strokes(vararg strokes: PageElement) = PageObject(meta = meta, strokes = strokes.toList())
    private fun math(vararg math: PageElement) = PageObject(meta = meta, math = math.toList())

    private fun merge(base: PageObject?, local: PageObject, remote: PageObject, preferLocal: Boolean = true): PageObject {
        val ids = TestIds()
        for (page in listOfNotNull(base, local, remote)) ids.raiseAbove(page)
        return mergePages(base, local, remote, preferLocal, TestMath, ids)
    }

    private fun PageObject.drawn() = strokes.map { it.id to it.strokeDrawn() }

    @Test
    fun strokesDrawnUnderTheSameIdBothStay() {
        val merged = merge(strokes(stroke(1, 1)), strokes(stroke(1, 1), stroke(2, 20), stroke(3, 21)), strokes(stroke(1, 1), stroke(2, 30)))
        // The peer's keeps the ID. What each side drew in a row stays together, the newer side on top.
        assertEquals(listOf(1L to Drawn(1), 2L to Drawn(30), 4L to Drawn(20), 3L to Drawn(21)), merged.drawn())
        val other = merge(strokes(stroke(1, 1)), strokes(stroke(1, 1), stroke(2, 20), stroke(3, 21)), strokes(stroke(1, 1), stroke(2, 30)), preferLocal = false)
        assertEquals(listOf(1, 20, 21, 30), other.strokes.map { it.strokeDrawn().mark })
    }

    @Test
    fun withoutACommonVersionEverythingIsKeptOnce() {
        val merged = merge(null, strokes(stroke(1, 1), stroke(2, 2), stroke(5, 7)), strokes(stroke(1, 1), stroke(2, 3), stroke(9, 7)))
        assertEquals(setOf(1L to Drawn(1), 2L to Drawn(3), 9L to Drawn(7), 10L to Drawn(2)), merged.drawn().toSet())
    }

    /** The merged page is not with the peer yet, which goes on from its own version. */
    @Test
    fun aStrokeThatGotANewIdIsStillKnownWhenThePeerChangesIt() {
        val base = strokes(stroke(5, 1))
        // Here stroke 1 went to 6 for the 2 of a third device, and the peer moved it under its old ID.
        val merged = merge(base, strokes(stroke(5, 2), stroke(6, 1)), strokes(stroke(5, 1, version = 1)))
        assertEquals(setOf(5L to Drawn(2), 6L to Drawn(1, 1)), merged.drawn().toSet())
        assertEquals(setOf(5L to Drawn(2)), merge(base, strokes(stroke(5, 2), stroke(6, 1)), strokes()).drawn().toSet())
    }

    /** By then it cannot be known that 6 was 5, but its shape tells that 5 is another stroke now. */
    @Test
    fun aStrokeInThePlaceOfAnotherDoesNotReplaceItsEdit() {
        for (prefer in listOf(true, false)) {
            val merged = merge(strokes(stroke(5, 1)), strokes(stroke(5, 2), stroke(6, 1, version = 1)), strokes(stroke(5, 1, version = 2)), prefer)
            assertEquals(setOf(Drawn(2), Drawn(1, 1), Drawn(1, 2)), merged.strokes.map { it.strokeDrawn() }.toSet())
        }
    }

    /** The device erased the stroke, was restarted and gave its ID to the next one, while the other changed the old one. */
    @Test
    fun aStrokeThatTookTheIdOfAnErasedOneDoesNotReplaceIt() {
        fun circle(x: Float, radius: Float) = strokeOf(5, *Array(65) { val a = 2 * PI * it / 64; x + radius * cos(a).toFloat() to radius * sin(a).toFloat() })
        fun line(x: Float, length: Float) = strokeOf(5, x to 0f, x + length to 0f)
        val cases = listOf(
            Triple(strokeOf(5, 1f to 1f), strokeOf(5, 100f to 1f), strokeOf(5, 2f to 1f)),
            // A tap can have two points, at almost one place.
            Triple(strokeOf(5, 1f to 1f, 1f to 1f), strokeOf(5, 100f to 1f, 100f to 1f), strokeOf(5, 2f to 1f, 2f to 1f)),
            Triple(circle(100f, 50f), circle(300f, 60f), circle(110f, 50f)),
            Triple(line(1f, 20f), line(40f, 22f), line(2f, 20f)),
        )
        for ((base, new, moved) in cases) for (prefer in listOf(true, false)) {
            for ((local, remote) in listOf(new to moved, moved to new)) {
                val merged = merge(strokes(base), strokes(local), strokes(remote), prefer)
                assertEquals(setOf(new.copyWithId(0), moved.copyWithId(0)), merged.strokes.map { it.copyWithId(0) }.toSet())
                assertEquals("the peer's keeps the ID", remote, merged.strokes.first { it.id == 5L })
            }
        }
    }

    /** Stroke 1 made room for 2 on both sides, and only one of them still has it as it was. */
    @Test
    fun aStrokeBothSidesHaveUnderTheIdOfAnotherStaysOne() {
        val moved = strokes(stroke(6, 1, version = 1), stroke(1, 2))
        val other = strokes(stroke(2, 1), stroke(1, 2), stroke(3, 3))
        for ((local, remote) in listOf(moved to other, other to moved)) {
            assertEquals(setOf(6L to Drawn(1, 1), 1L to Drawn(2), 3L to Drawn(3)), merge(strokes(stroke(1, 1)), local, remote).drawn().toSet())
        }
    }

    @Test
    fun aStrokeMovedOnBothSidesStaysOne() {
        // Far down a long note a position is only exact to a fraction of a pixel.
        val base = strokes(strokeOf(5, 1f to 1f, 9f to 5f, 20f to 2f))
        val local = strokes(strokeOf(5, 11f to 1f, 19.03f to 5f, 30f to 1.97f))
        val remote = strokes(strokeOf(5, 1f to 31f, 9f to 35f, 20f to 32f))
        assertEquals(local.strokes, merge(base, local, remote, preferLocal = true).strokes)
        assertEquals(remote.strokes, merge(base, local, remote, preferLocal = false).strokes)
    }

    /** Two pasted copies of one stroke are alike too, so it takes more than that where the common version is known. */
    @Test
    fun aStrokeOnBothSidesIsOneOnlyIfItCanComeFromAThirdDevice() {
        val local = strokes(stroke(5, 1, version = 1))
        val remote = strokes(stroke(5, 1, version = 2))
        fun merged(baseIsLatest: Boolean) = mergePages(strokes(), local, remote, true, TestMath, TestIds(5), baseIsLatest).drawn()
        assertEquals(setOf(6L to Drawn(1, 1), 5L to Drawn(1, 2)), merged(baseIsLatest = true).toSet())
        assertEquals(listOf(5L to Drawn(1, 1)), merged(baseIsLatest = false))
    }

    /** Each device pasted a copy of 1, and both copies are 5. */
    @Test
    fun copiesPastedOnTwoDevicesBothStay() {
        fun page(vararg versions: Pair<Long, Int>) = PageObject(
            meta = meta, strokes = versions.map { (id, version) -> stroke(id, 1, version) }, images = versions.map { (id, version) -> image(id, Drawn(1, version)) },
        )
        val local = page(1L to 0, 5L to 100)
        val remote = page(1L to 0, 5L to 900)
        val cases = listOf(
            Triple(page(1L to 0), local, remote),
            Triple(null, local, remote),
            // It was erased after that, on one side or on both.
            Triple(null, page(5L to 100), remote),
            Triple(page(1L to 0), page(5L to 100), page(5L to 900)),
        )
        for ((base, l, r) in cases) for (prefer in listOf(true, false)) {
            val merged = mergePages(base, l, r, prefer, TestMath, TestIds(5, 5), baseIsLatest = false)
            assertEquals(setOf(6L to Drawn(1, 100), 5L to Drawn(1, 900)), merged.drawn().filter { it.first != 1L }.toSet())
            assertEquals(setOf(6L to Drawn(1, 100), 5L to Drawn(1, 900)), merged.images.map { it.id to it.imageDrawn() }.filter { it.first != 1L }.toSet())
        }
    }

    /** 2 was a copy of 1. One device erased it, was restarted and pasted another, which is 2 as well. */
    @Test
    fun aCopyThatTookTheIdOfAnErasedCopyDoesNotReplaceIt() {
        fun page(version: Int) = PageObject(
            meta = meta, strokes = listOf(stroke(1, 1), stroke(2, 1, version)), images = listOf(image(1, Drawn(1)), image(2, Drawn(1, version))),
        )
        for (prefer in listOf(true, false)) {
            val merged = merge(page(50), page(100), page(900), prefer)
            assertEquals(setOf(1L to Drawn(1), 3L to Drawn(1, 100), 2L to Drawn(1, 900)), merged.drawn().toSet())
            assertEquals(setOf(1L to Drawn(1), 3L to Drawn(1, 100), 2L to Drawn(1, 900)), merged.images.map { it.id to it.imageDrawn() }.toSet())
        }
    }

    /** Lines that recognition straightened all have the same times and pressure. */
    @Test(timeout = 20_000)
    fun manyStrokesWithTheSameTimesAreMergedInOneGo() {
        fun page(x: Float) = strokes(*Array(5_000) { strokeOf(it + 1L, x to 0f, x + 10 + it to 5f) })
        val moved = page(3f)
        assertEquals(moved.strokes.size, mergePages(null, page(1f), moved, true, TestMath, TestIds(9_000), baseIsLatest = false).strokes.size)
    }

    private fun PageElement.copyWithId(id: Long) = PageElement(id, payload)

    @Test
    fun aPointThatTookTheIdOfAnErasedOneDoesNotReplaceIt() {
        val line = Widget(Drawn(2), listOf(1), listOf(1), group = 1, groupMark = 1)
        val base = math(Widget(Drawn(1)).element(1), line.element(2))
        val remote = math(Widget(Drawn(1, 1)).element(1), line.copy(drawn = Drawn(2, 1)).element(2))
        for (prefer in listOf(true, false)) {
            val merged = merge(base, math(Widget(Drawn(3)).element(1)), remote, prefer)
            assertEquals(remote.math.toSet() + Widget(Drawn(3)).element(3), merged.math.toSet())
        }
    }

    /** The line was erased and the device restarted; a point with a greater ID kept the widgets from starting at the old ID too. */
    @Test
    fun aConstructionThatTookTheGroupOfAnErasedOneIsAnother() {
        val points = arrayOf(Widget(Drawn(1)).element(1), Widget(Drawn(2)).element(11))
        val line = Widget(Drawn(3), listOf(1), listOf(1), group = 5, groupMark = 1)
        val base = math(*points, line.element(10))
        val new = math(*points, Widget(Drawn(4), listOf(11), listOf(2), group = 5, groupMark = 2).element(12))
        val edited = math(*points, line.copy(drawn = Drawn(3, 1)).element(10))
        for (prefer in listOf(true, false)) for ((local, remote) in listOf(new to edited, edited to new)) {
            val merged = merge(base, local, remote, prefer)
            assertWhole(merged)
            assertEquals(setOf(1L, 10L, 11L, 12L), merged.math.map { it.id }.toSet())
            assertTrue("the peer's keeps the number", merged.math.containsAll(remote.math))
        }
    }

    /** The line was erased and the device restarted, so that the next construction, which has two results, has its ID and group. */
    @Test
    fun aConstructionThatTookTheIdAndGroupOfAnErasedOneIsAnother() {
        val points = arrayOf(Widget(Drawn(1)).element(1), Widget(Drawn(2)).element(2))
        val line = Widget(Drawn(3), listOf(1), listOf(1), group = 1, groupMark = 1)
        val fromAnother = Widget(Drawn(4), listOf(2), listOf(2), group = 1, groupMark = 2)
        val inAnotherWay = Widget(Drawn(4), listOf(1), listOf(1), group = 1, groupMark = 2, operation = 1)
        val edited = math(*points, line.copy(drawn = Drawn(3, 1)).element(3))
        for (result in listOf(fromAnother, inAnotherWay)) for (prefer in listOf(true, false)) for (swap in listOf(true, false)) {
            val new = math(*points, result.element(3), result.copy(drawn = Drawn(5)).element(4))
            val (local, remote) = if (swap) edited to new else new to edited
            val merged = merge(math(*points, line.element(3)), local, remote, prefer)
            assertWhole(merged)
            assertEquals(setOf(Drawn(1), Drawn(2), Drawn(3, 1), Drawn(4), Drawn(5)), merged.math.map { it.widget().drawn }.toSet())
            assertEquals("the results of one stay together", 1, merged.math.filter { it.widget().groupMark == 2 }.map { it.widget().group }.toSet().size)
            assertTrue("the peer's keeps the number", merged.math.containsAll(remote.math))
        }
    }

    /** The same when the point it was made from was drawn anew too, while the other device moved the old one and with it the line. */
    @Test
    fun aFigureThatTookTheIdsOfAnErasedOneIsAnother() {
        fun line(mark: Int, version: Int, from: Int) = Widget(Drawn(mark, version), listOf(1), listOf(from), group = 1, groupMark = from)
        val base = math(Widget(Drawn(1)).element(1), line(2, 0, from = 1).element(2))
        val new = math(Widget(Drawn(3)).element(1), line(4, 0, from = 3).element(2), line(5, 0, from = 3).element(3))
        val moved = math(Widget(Drawn(1, 1)).element(1), line(2, 1, from = 1).element(2))
        for (prefer in listOf(true, false)) for ((local, remote) in listOf(new to moved, moved to new)) {
            val merged = merge(base, local, remote, prefer)
            assertWhole(merged)
            assertEquals((new.math + moved.math).map { it.widget().drawn }.toSet(), merged.math.map { it.widget().drawn }.toSet())
        }
    }

    /** This device kept result 2, which the peer had erased and does not have yet. Then both changed the other one. */
    @Test
    fun theResultsOfAConstructionStayTogether() {
        val point = Widget(Drawn(1)).element(1)
        fun result(mark: Int, version: Int = 0) = Widget(Drawn(mark, version), listOf(1), listOf(1), group = 1, groupMark = 1).element(mark.toLong())
        val base = math(point, result(3))
        val local = math(point, result(2, 1))
        val remote = math(point, result(3, 1))
        for (prefer in listOf(true, false)) for ((l, r) in listOf(local to remote, remote to local)) {
            assertEquals(setOf(point, result(2, 1), result(3, 1)), merge(base, l, r, prefer).math.toSet())
        }
    }

    /** Point 2 is there twice then, but only the point was changed, not the line made from it. */
    @Test
    fun theResultsOfAPointWithAGreaterIdAreTakenApartWithIt() {
        for (point in listOf(5L, 10L)) for (preferLocal in listOf(true, false)) {
            fun result(mark: Int, version: Int) = Widget(Drawn(mark, version), listOf(point), listOf(1), group = 1, groupMark = 1)
            fun page(version: Int) = math(Widget(Drawn(1, version)).element(point), result(2, version).element(6), result(3, version).element(12))
            val merged = merge(page(0), page(1), page(2), preferLocal)
            assertEquals("point $point", (page(1).math + page(2).math).map { it.widget().drawn }.toSet(), merged.math.map { it.widget().drawn }.toSet())
            for (made in merged.math.map { it.widget() }.filter { it.group != null }.groupBy { it.group }.values) {
                assertEquals("point $point", setOf(2, 3), made.map { it.drawn.mark }.toSet())
                assertEquals(1, made.map { it.sources }.toSet().size)
            }
        }
    }

    @Test
    fun theResultsOfAPointTakenApartStayInOneConstruction() {
        fun page(point: Int, first: Int = 0, second: Int = 0) = math(
            Widget(Drawn(1, point)).element(1),
            Widget(Drawn(2, first), listOf(1), listOf(1), group = 1, groupMark = 1).element(2),
            Widget(Drawn(3, second), listOf(1), listOf(1), group = 1, groupMark = 1).element(3),
        )
        for ((local, remote) in listOf(page(1) to page(2, second = 9), page(1, second = 9) to page(2), page(1, first = 8) to page(2, second = 9))) {
            for (preferLocal in listOf(true, false)) {
                val widgets = merge(page(0), local, remote, preferLocal).math
                val results = widgets.map { it.widget() }.filter { it.group != null }
                assertEquals(listOf(2, 3), results.map { it.drawn.mark })
                assertEquals(9, results[1].drawn.version)
                assertEquals(1, results.map { it.group to it.sources }.toSet().size)
                assertEquals(if (preferLocal) 1 else 2, widgets.single { it.id == results[0].sources.single() }.widget().drawn.version)
            }
        }
    }

    @Test
    fun aConstructionWithTheIdOfAnErasedResultDoesNotJoinItsGroup() {
        fun point(version: Int) = Widget(Drawn(1, version)).element(1)
        fun result(mark: Int, version: Int = 0) = Widget(Drawn(mark, version), listOf(1), listOf(1), group = 1, groupMark = 1).element(mark.toLong())
        val base = math(point(0), result(2), result(3))
        val edited = math(point(2), result(2), result(3, 5))
        for ((group, operation) in listOf(1L to 1, 2L to 1, 2L to 0)) for (preferLocal in listOf(true, false)) {
            val reused = math(point(1), Widget(Drawn(20), listOf(1), listOf(1), group, groupMark = 9, operation = operation).element(2))
            for (merged in listOf(merge(base, reused, edited, preferLocal), merge(base, edited, reused, preferLocal))) {
                val made = merged.math.map { it.widget() }.filter { it.group != null }
                assertEquals(setOf(20, 3), made.map { it.drawn.mark }.toSet())
                assertEquals("group $group operation $operation", 2, made.map { it.group }.toSet().size)
            }
        }
    }

    @Test
    fun aPointMovedOnBothSidesDoesNotMakeItsLineChanged() {
        val point = Widget(Drawn(2))
        val line = Widget(Drawn(3), listOf(2), listOf(2), group = 1, groupMark = 1)
        val base = math(point.element(2), line.element(3))
        val here = point.copy(drawn = Drawn(2, 1)).element(2)
        val there = point.copy(drawn = Drawn(2, 2)).element(2)
        val recoloured = line.copy(drawn = Drawn(3, 1)).element(3)
        for (prefer in listOf(true, false)) for (swap in listOf(true, false)) {
            fun lines(other: PageObject): List<Widget> {
                val unchanged = math(here, line.element(3))
                val merged = if (swap) merge(base, other, unchanged, prefer) else merge(base, unchanged, other, prefer)
                assertWhole(merged)
                assertEquals(setOf(Drawn(2, 1), Drawn(2, 2)), merged.math.map { it.widget().drawn }.filter { it.mark == 2 }.toSet())
                return merged.math.map { it.widget() }.filter { it.drawn.mark == 3 }
            }
            assertEquals("erased", emptyList<Widget>(), lines(math(there)))
            assertEquals("changed", listOf(Drawn(3, 1)), lines(math(there, recoloured)).map { it.drawn })
            assertEquals("unchanged", listOf(Drawn(3)), lines(math(there, line.element(3))).map { it.drawn })
        }
    }

    /** Making room for another page changes the group of a widget but not its ID. */
    @Test
    fun aWidgetWhoseGroupGotANewIdIsStillTheSource() {
        val widget = Widget(Drawn(1), group = 7, groupMark = 1)
        val line = Widget(Drawn(2), listOf(3), listOf(1), group = 8, groupMark = 2)
        val base = math(widget.element(3), line.element(4))
        val local = math(widget.copy(drawn = Drawn(1, 1), group = 9).element(3), line.element(4))
        val recoloured = line.copy(drawn = Drawn(2, 1)).element(4)
        for (prefer in listOf(true, false)) {
            assertEquals(listOf(local.math[0], recoloured), merge(base, local, math(base.math[0], recoloured), prefer).math)
        }
        // With a change of it on both sides the line must still have a source that is there.
        val both = merge(base, local, math(widget.copy(drawn = Drawn(1, 2)).element(3), recoloured), preferLocal = false)
        assertWhole(both)
        assertTrue(both.math.first { it.widget().drawn == Drawn(2, 1) }.widget().sources.single() in both.math.map { it.id })
    }

    @Test
    fun anEditBeatsARemovalAndTheNewerOfTwoEditsWins() {
        val base = strokes(stroke(1, 1), stroke(2, 2), stroke(3, 3))
        val merged = merge(base, strokes(stroke(2, 2, 1), stroke(3, 3)), strokes(stroke(1, 1, 5), stroke(2, 2, 2)))
        assertEquals(listOf(1L to Drawn(1, 5), 2L to Drawn(2, 1)), merged.drawn())
    }

    @Test
    fun restoringAnErasedStrokeOnTopIsAChangeOfOrder() {
        val base = strokes(stroke(1, 1), stroke(2, 2), stroke(3, 3))
        val merged = merge(base, strokes(stroke(2, 2), stroke(3, 3), stroke(1, 1)), strokes(stroke(1, 1), stroke(2, 2), stroke(3, 3), stroke(4, 4)), preferLocal = false)
        assertEquals(listOf(2L, 3L, 4L, 1L), merged.strokes.map { it.id })
    }

    @Test
    fun sizeAndBackgroundAreOneFieldEach() {
        val lined = PageBackground(BackgroundKind.LINED)
        val base = PageObject(meta = meta)
        val local = PageObject(meta = meta.copy(width = 30f))
        val remote = PageObject(meta = meta.copy(height = 40f, background = lined))
        assertEquals(meta.copy(width = 30f, background = lined), merge(base, local, remote, preferLocal = true).meta)
        assertEquals(meta.copy(height = 40f, background = lined), merge(base, local, remote, preferLocal = false).meta)
    }

    @Test
    fun aWidgetWithANewIdTakesItsReferencesAndGroupAlong() {
        val local = math(Widget(Drawn(1)).element(1), Widget(Drawn(2), listOf(1), listOf(1), group = 1, groupMark = 1).element(2))
        val remote = math(Widget(Drawn(3)).element(1), Widget(Drawn(4), listOf(1), listOf(3), group = 1, groupMark = 2).element(2))
        val merged = merge(null, local, remote)
        assertEquals(remote.math.toSet(), merged.math.filter { it.id <= 2 }.toSet())
        assertEquals(
            listOf(Widget(Drawn(1)).element(3), Widget(Drawn(2), listOf(3), listOf(1), group = 2, groupMark = 1).element(4)),
            merged.math.filter { it.id > 2 }.sortedBy { it.id },
        )
    }

    /** The peer still names the widgets by their old IDs, also in what it changes. */
    @Test
    fun aConstructionThatGotNewIdsIsStillKnown() {
        val point = Widget(Drawn(1))
        val line = Widget(Drawn(2), listOf(1), listOf(1), group = 1, groupMark = 1)
        val base = math(point.element(1), line.element(2))
        val others = arrayOf(Widget(Drawn(3)).element(1), Widget(Drawn(4), listOf(1), listOf(3), group = 1, groupMark = 2).element(2))
        val local = math(*others, point.element(3), line.copy(sources = listOf(3), group = 2).element(4))
        val moved = line.copy(drawn = Drawn(2, 1))
        val merged = merge(base, local, math(point.element(1), moved.element(2)))
        assertEquals((others.toList() + point.element(3) + moved.copy(sources = listOf(3), group = 2).element(4)).toSet(), merged.math.toSet())
        // The point is gone, and its old ID is of another widget: the line must not be taken for one made from that.
        val withoutPoint = merge(base, local, math(moved.element(2)))
        assertEquals(listOf(3L), withoutPoint.math.first { it.widget().drawn == Drawn(2, 1) }.widget().sources)
        assertTrue(withoutPoint.math.none { it.id == 3L })
    }

    /** The peer erased the point its line was made from; a widget drawn here under the same ID is not that point. */
    @Test
    fun aNameWithoutAWidgetDoesNotGoToAnother() {
        val line = Widget(Drawn(2), listOf(1), listOf(1), group = 1, groupMark = 1)
        for (base in listOf(null, math())) {
            val merged = merge(base, math(Widget(Drawn(3)).element(1)), math(line.element(2)))
            assertWhole(merged)
            assertEquals(setOf(1L, 2L), merged.math.map { it.id }.toSet())
            assertTrue(merged.math.first { it.id == 2L }.widget().sources.single() > 2)
        }
        // Here the 1 of the base has become 2, and the point that got its ID then is erased.
        val other = Widget(Drawn(3))
        val local = math(other.element(2), line.element(3))
        val merged = merge(math(other.element(1)), local, math(other.element(1), Widget(Drawn(4)).element(5)))
        assertWhole(merged)
        assertEquals(setOf(2L, 3L, 5L), merged.math.map { it.id }.toSet())
    }

    @Test
    fun takenIdsAreReplacedThroughoutAPage() {
        val page = PageObject(
            meta = meta, strokes = listOf(stroke(1, 1), stroke(2, 2)), images = listOf(image(1, Drawn(1))),
            math = listOf(Widget(Drawn(1)).element(1), Widget(Drawn(2), listOf(1), listOf(1), group = 7, groupMark = 1).element(2)),
        )
        val taken = setOf("stroke" to 2L, "image" to 1L, "math" to 1L, "group" to 7L)
        fun used(use: IdUse) = TestUse { kind, id -> if (kind to id in taken) use else IdUse.FREE }
        // The next IDs are on the page already, and are skipped.
        val freed = freeTakenIds(page, used(IdUse.SETTLED), TestMath, TestIds(widgets = 1, groups = 6))
        assertEquals(listOf(1L to Drawn(1), 3L to Drawn(2)), freed.drawn())
        assertEquals(listOf(2L), freed.images.map { it.id })
        assertEquals(listOf(Widget(Drawn(1)).element(3), Widget(Drawn(2), listOf(3), listOf(1), group = 8, groupMark = 1).element(2)), freed.math)
        assertEquals(page, freeTakenIds(page, TestUse(), TestMath, TestIds()))

        fun receive(use: IdUse, smaller: Boolean) = receivePage(page, used(use), smaller, TestMath, TestIds(10, 10, 10, 10))
        val renumbered = receive(IdUse.SETTLED, smaller = true)
        assertEquals(renumbered, receive(IdUse.SETTLED, smaller = false))
        assertEquals(renumbered, receive(IdUse.UNSETTLED, smaller = true))
        assertNull(receive(IdUse.UNSETTLED, smaller = false))
        for ((kind, id) in taken) {
            val one = TestUse { k, i -> if (k == kind && i == id) IdUse.UNSETTLED else IdUse.FREE }
            assertNull(kind, receivePage(page, one, smallerDevice = false, TestMath, TestIds()))
        }
        assertEquals(page, receivePage(page, TestUse(), smallerDevice = false, TestMath, TestIds()))
    }

    /** The line was made from widget 12, which is erased. */
    @Test
    fun aNewIdIsNotOneThatAPayloadStillNames() {
        val page = math(Widget(Drawn(1)).element(5), Widget(Drawn(2), listOf(12), listOf(3), group = 1, groupMark = 1).element(6))
        val freed = freeTakenIds(page, TestUse { kind, id -> if (kind == "math" && id == 5L) IdUse.SETTLED else IdUse.FREE }, TestMath, TestIds(widgets = 11))
        assertEquals(listOf(13L, 6L), freed.math.map { it.id })
        assertEquals(page.math[1], freed.math[1])
    }

    /** Each widget is made from the one before, and all have new IDs here. */
    @Test
    fun aLongConstructionIsMatchedInOneGo() {
        var calls = 0
        val counting = object : MathPayloads by TestMath {
            override fun withIds(payload: ByteArray, widgets: Map<Long, Long>, groups: Map<Long, Long>) = TestMath.withIds(payload, widgets, groups).also { calls++ }
        }
        val count = 400
        fun chain(first: Long) = math(*Array(count) { i ->
            if (i == 0) Widget(Drawn(1)).element(first) else Widget(Drawn(i + 1), listOf(first + i - 1), listOf(i), group = first + i, groupMark = i).element(first + i)
        })
        for (base in listOf(chain(1), null)) {
            calls = 0
            val remote = chain(1).let { it.copy(math = it.math + Widget(Drawn(5_000)).element(5_000)) }
            val merged = mergePages(base, chain(1_001).copy(meta = meta.copy(width = 3f)), remote, true, counting, TestIds(widgets = 9_000, groups = 9_000))
            assertEquals(count + 1, merged.math.size)
            assertWhole(merged)
            assertTrue("$calls calls", calls < 30 * count)
        }
    }

    // Random pages

    /** Edits a page as a device does. Two devices that go on from one page give the same IDs. */
    private class Editor(private val random: Random) {
        var marks = 0
        private val refilled = HashSet<Long>()
        fun drawn() = Drawn(++marks)

        fun edit(page: PageObject, ids: TestIds, addOnly: Boolean): PageObject {
            return when (if (addOnly) random.nextInt(3) else random.nextInt(13)) {
                0 -> page.copy(strokes = page.strokes.plusAt(random.nextInt(page.strokes.size + 1), stroke(ids.stroke(), drawn())))
                1 -> page.copy(images = page.images + image(ids.image(), drawn()))
                2 -> {
                    val sources = page.math.shuffled(random).take(random.nextInt(3))
                    val group = if (sources.isEmpty()) null else ids.mathGroup()
                    val operation = random.nextInt(3)
                    val made = List(if (group == null) 1 else 1 + random.nextInt(2)) {
                        Widget(drawn(), sources.map(PageElement::id), sources.map { it.widget().drawn.mark }, group, group?.let { marks }, operation).element(ids.math())
                    }
                    page.copy(math = page.math + made.map { it.widget().copy(groupMark = group?.let { marks }).element(it.id) })
                }
                3, 4 -> page.copy(strokes = page.strokes.change { stroke(it.id, it.strokeDrawn().edited()) })
                5 -> page.copy(images = page.images.change { image(it.id, it.imageDrawn().edited()) })
                6 -> page.copy(math = page.math.change { e -> e.widget().let { it.copy(drawn = it.drawn.edited()).element(e.id) } })
                7 -> page.copy(strokes = page.strokes.change { null })
                8 -> page.copy(images = page.images.change { null })
                // What was made from one that took an ID and then went looks as if made from the one that had the ID before.
                9 -> page.copy(math = page.math.change { e -> e.takeIf { it.id in refilled } })
                10 -> page.copy(strokes = page.strokes.change { null }.let { rest -> page.strokes.filter { it !in rest } + rest })
                // What an earlier merge with a third device does.
                11 -> {
                    val moved = freeTakenIds(page, TestUse { _, _ -> if (random.nextInt(3) == 0) IdUse.SETTLED else IdUse.FREE }, TestMath, ids)
                    fun freed(of: (PageObject) -> List<PageElement>) = of(page).map { it.id } - of(moved).map { it.id }.toSet()
                    moved.copy(
                        strokes = moved.strokes + freed(PageObject::strokes).map { stroke(it, drawn()) },
                        images = moved.images + freed(PageObject::images).map { image(it, drawn()) },
                        // One of the same kind could not be told from an edit once the old one is edited too.
                        math = moved.math + freed(PageObject::math).filter(refilled::add).map { id ->
                            val alone = page.math.first { it.id == id }.widget().group != null
                            Widget(drawn(), group = if (alone) null else ids.mathGroup(), groupMark = if (alone) null else marks).element(id)
                        },
                    )
                }
                else -> page.copy(meta = page.meta.copy(width = random.nextInt(9).toFloat()))
            }
        }

        private fun Drawn.edited() = copy(version = ++marks)
        private fun <T> List<T>.plusAt(index: Int, element: T) = take(index) + element + drop(index)
        private fun <T : Any> List<T>.change(change: (T) -> T?): List<T> {
            if (isEmpty()) return this
            val at = random.nextInt(size)
            return take(at) + listOfNotNull(change(this[at])) + drop(at + 1)
        }

        fun edits(page: PageObject, ids: TestIds, count: Int, addOnly: Boolean = false) =
            NoteObjectCodec.normalized(generateSequence(page) { edit(it, ids, addOnly) }.drop(count).first())
    }

    /** What a page shows, whatever the IDs are. */
    private fun shown(page: PageObject): List<Any> {
        val widgets = page.math.associate { it.id to it.widget().drawn }
        return listOf(
            page.meta, page.strokes.map { it.strokeDrawn() }, page.images.map { it.imageDrawn() }.toSet(),
            page.math.map { e -> e.widget().let { listOf(it.drawn, it.sources.map(widgets::get), it.groupMark) } },
        )
    }

    private fun assertWhole(page: PageObject) {
        val bytes = codec.encode(page) // refuses an ID that is there twice
        assertEquals(page, codec.decodePage(bytes))
        val marks = page.math.associate { it.id to it.widget().drawn.mark }
        val groups = HashMap<Long, Widget>()
        for (element in page.math) {
            val widget = element.widget()
            for ((source, mark) in widget.sources.zip(widget.sourceMarks)) {
                assertTrue("widget ${element.id} is made from $mark, not ${marks[source]}", marks[source] == null || marks[source] == mark)
            }
            // One made the same way from the same widgets that got the number of an erased one cannot be told from it.
            val other = groups.getOrPut(widget.group ?: continue) { widget }
            val alike = other.operation == widget.operation && other.sourceMarks.toSet() == widget.sourceMarks.toSet()
            assertTrue("group ${widget.group} is of ${other.groupMark} and ${widget.groupMark}", other.groupMark == widget.groupMark || alike)
        }
    }

    @Test
    fun randomMergesKeepTheRules() {
        var renumbered = 0
        forSeeds(10_000) { seed ->
            val random = Random(seed)
            val editor = Editor(random)
            val ids = TestIds()
            val base = editor.edits(PageObject(meta = meta), ids, random.nextInt(12))
            fun side(): PageObject {
                val sideIds = ids.copy()
                val before = editor.edits(base, sideIds, random.nextInt(4))
                if (random.nextInt(4) == 0) sideIds.restartGroups(before)
                return editor.edits(before, sideIds, random.nextInt(5))
            }
            val local = side()
            val remote = side()
            val prefer = random.nextBoolean()
            for (side in listOf(local, remote)) {
                assertArrayEquals(codec.encode(side), codec.encode(merge(base, side, base, prefer)))
                assertArrayEquals(codec.encode(side), codec.encode(merge(base, base, side, prefer)))
                assertArrayEquals(codec.encode(side), codec.encode(merge(null, side, side, prefer)))
            }
            for (before in listOf(base, null)) {
                val merged = merge(before, local, remote, prefer)
                val swapped = merge(before, remote, local, !prefer)
                assertWhole(merged)
                if (before != null) for ((side, other) in listOf(local to remote, remote to local)) for (e in base.math) {
                    val mark = e.widget().drawn.mark
                    if (e in side.math && other.math.none { it.widget().drawn.mark == mark }) assertTrue("$mark was erased", merged.math.none { it.widget().drawn.mark == mark })
                }
                assertEquals("swapped", shown(merged), shown(swapped))
                if (merged != swapped) renumbered++
                assertEquals("merging again changes nothing", merged, merge(before, merged, merged, prefer))
            }
        }
        assertTrue("IDs clash often: $renumbered", renumbered > 1_000)
    }

    @Test
    fun whatIsOnlyAddedIsAllThere() {
        forSeeds(1_000) { seed ->
            val random = Random(seed)
            val editor = Editor(random)
            val ids = TestIds()
            val base = editor.edits(PageObject(meta = meta), ids, random.nextInt(8), addOnly = true)
            val local = editor.edits(base, ids.copy(), random.nextInt(8), addOnly = true)
            val remote = editor.edits(base, ids.copy(), random.nextInt(8), addOnly = true)
            val merged = merge(base, local, remote, random.nextBoolean())
            fun marks(page: PageObject) = page.strokes.map { it.strokeDrawn().mark } + page.images.map { it.imageDrawn().mark } + page.math.map { it.widget().drawn.mark }
            assertEquals((marks(local) + marks(remote)).distinct().sorted(), marks(merged).sorted())
            assertWhole(merged)
        }
    }
}
