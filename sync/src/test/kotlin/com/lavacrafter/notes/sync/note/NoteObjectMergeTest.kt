// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.note

import com.lavacrafter.notes.sync.engine.MergeRequest
import com.lavacrafter.notes.sync.engine.MergeSide
import com.lavacrafter.notes.sync.model.ObjectKey
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteObjectMergeTest {
    private val codec = NoteObjectCodec
    private val merge = NoteObjectMerge(TestMath)
    private val meta = PageMeta(width = 10f, height = 20f, createdAt = 5)

    private val pageKey = NoteObjectKey.Page("n", "main", 3).toObjectKey()
    private val listKey = NoteObjectKey.PageList("n", "main").toObjectKey()
    private val metaKey = NoteObjectKey.Meta("n").toObjectKey()
    private val mathKey = NoteObjectKey.Math("n").toObjectKey()

    private fun outcome(key: ObjectKey, base: ByteArray?, local: ByteArray?, remote: ByteArray?, preferLocal: Boolean = true, used: BranchIds = TestUse()) =
        merge.merge(
            MergeRequest(key, base != null, base, MergeSide(local, 0, "a"), MergeSide(remote, 0, "b"), preferLocal), used, TestIds(100, 100, 100, 100),
        )

    private fun merged(key: ObjectKey, base: ByteArray?, local: ByteArray?, remote: ByteArray?, used: BranchIds = TestUse()): ByteArray? =
        (outcome(key, base, local, remote, used = used) as NoteMergeOutcome.Merged).content

    private fun page(vararg strokes: PageElement, createdAt: Long = 5) = codec.encode(PageObject(meta = meta.copy(createdAt = createdAt), strokes = strokes.toList()))
    private fun list(vararg pages: Pair<Long, Long>) = PageListObject(pages = pages.map { PageListEntry(it.first, it.second) })
    private fun branches(vararg branches: BranchInfo) = NoteMetaObject(defaultWidth = 10f, defaultHeight = 20f, branches = branches.toList())
    private fun workspace(content: Int) = NoteMathObject(NoteObjectCodec.FORMAT, byteArrayOf(content.toByte()))

    private fun <T> value(merge: NoteMerge<T>): T = (merge as NoteMerge.Merged).value

    @Test
    fun aDeletionCountsUnlessTheOtherSideChangedTheObject() {
        val objects = mapOf(
            pageKey to (page() to page(stroke(1, 1))), listKey to (codec.encode(list(1L to 1L)) to codec.encode(list(1L to 1L, 2L to 2L))),
            metaKey to (codec.encode(branches(BranchInfo("a"))) to codec.encode(branches(BranchInfo("b")))),
            mathKey to (codec.encode(workspace(1)) to codec.encode(workspace(2))),
        )
        for ((key, versions) in objects) {
            val (base, edited) = versions
            assertNull(merged(key, base, base, null))
            assertNull(merged(key, base, null, base))
            assertNull(merged(key, base, null, null))
            assertArrayEquals(edited, merged(key, base, edited, null))
            assertArrayEquals(edited, merged(key, base, null, edited))
            assertArrayEquals("without a common version nobody knows of a deletion", base, merged(key, null, null, base))
            assertArrayEquals(edited, merged(key, base, base, edited))
        }
    }

    @Test
    fun whatIsNewerOrDamagedIsLeftAlone() {
        val newer = byteArrayOf(0x08, 0x02, 0x7a, 0x01, 0x00)
        val good = mapOf(pageKey to page(), listKey to codec.encode(list(1L to 1L)), metaKey to codec.encode(branches()), mathKey to codec.encode(workspace(1)))
        for ((key, content) in good) for (bad in listOf(newer, byteArrayOf(-1, -1), content + 0)) {
            assertEquals(NoteMergeOutcome.Deferred, outcome(key, bad, content, content))
            assertEquals(NoteMergeOutcome.Deferred, outcome(key, content, bad, content))
            assertEquals(NoteMergeOutcome.Deferred, outcome(key, content, content, bad))
            assertEquals(NoteMergeOutcome.Deferred, outcome(key, content, bad, null))
        }
        // Payloads are read only where they matter, and can be damaged too.
        val damaged = page(PageElement(1, byteArrayOf(-1)))
        assertEquals(NoteMergeOutcome.Deferred, outcome(pageKey, page(stroke(1, 1)), damaged, page(stroke(1, 1, 1))))
        val widget = codec.encode(PageObject(meta = meta, math = listOf(PageElement(1, byteArrayOf(1)))))
        assertEquals(NoteMergeOutcome.Deferred, outcome(pageKey, null, widget, page()))
        assertEquals(NoteMergeOutcome.Deferred, outcome(ObjectKey("other", "x"), null, page(), page()))
    }

    @Test
    fun aMergedPageTakesNoIdOfAnotherPage() {
        val used = TestUse { kind, id -> if (kind == "stroke" && id == 2L) IdUse.UNSETTLED else IdUse.FREE }
        val content = merged(pageKey, page(), page(stroke(1, 1)), page(stroke(2, 2)), used)!!
        assertEquals(setOf(1L, 101L), codec.decodePage(content).strokes.map { it.id }.toSet())
        assertEquals(listOf(101L), codec.decodePage(merged(pageKey, page(), null, page(stroke(2, 2)), used)!!).strokes.map { it.id })
    }

    @Test
    fun twoPagesUnderOneIdAreNotMerged() {
        val clash = outcome(pageKey, null, page(createdAt = 5), page(createdAt = 6)) as NoteMergeOutcome.ChangeFirst
        assertEquals(LocalChange.RenumberPages(setOf(3)), clash.change)
        // The page that had the ID before says nothing about this one.
        val content = merged(pageKey, page(stroke(1, 1), createdAt = 4), page(stroke(1, 1)), page(stroke(2, 2)))!!
        assertEquals(setOf(1L, 2L), codec.decodePage(content).strokes.map { it.id }.toSet())
    }

    @Test
    fun pageListsMergeInOrder() {
        val base = list(1L to 1L, 2L to 2L, 3L to 3L)
        val local = list(3L to 3L, 1L to 1L, 2L to 2L)
        val remote = list(1L to 1L, 4L to 4L, 3L to 3L)
        for (prefer in listOf(true, false)) {
            assertEquals(codec.normalized(list(3L to 3L, 1L to 1L, 4L to 4L)), value(mergePageLists(base, local, remote, prefer)))
        }
        assertEquals(
            NoteMerge.ChangeFirst(LocalChange.RenumberPages(setOf(4))),
            mergePageLists(base, list(1L to 1L, 4L to 9L), list(1L to 1L, 4L to 4L), true),
        )
        assertEquals(NoteMerge.ChangeFirst(LocalChange.AddPage), mergePageLists(list(1L to 1L, 2L to 2L), list(1L to 1L), list(2L to 2L), true))
        val change = outcome(listKey, codec.encode(list(1L to 1L, 2L to 2L)), codec.encode(list(1L to 1L)), codec.encode(list(2L to 2L)))
        assertEquals(LocalChange.AddPage, (change as NoteMergeOutcome.ChangeFirst).change)
    }

    @Test
    fun branchesMergeFieldByFieldAndNamesThatLoseAreReported() {
        val main = BranchInfo("main", "Main", 1)
        val other = BranchInfo("x", "Other", 2, icon = "i")
        val base = branches(main, other)
        val local = branches(main.copy(displayName = "Here"), other.copy(color = "red"), BranchInfo("l", "New", 3))
        val remote = branches(main.copy(displayName = "There", icon = "r"), other.copy(icon = "j"), BranchInfo("r", "New", 3)).copy(defaultWidth = 11f)
        val merged = mergeNoteMeta(base, local, remote, preferLocal = false) as NoteMerge.Merged
        assertEquals(
            codec.normalized(branches(main.copy(displayName = "There", icon = "r"), other.copy(icon = "j", color = "red"), BranchInfo("l", "New", 3), BranchInfo("r", "New", 3)).copy(defaultWidth = 11f)),
            merged.value,
        )
        assertEquals(listOf(NoteConflict.BranchName("main", kept = "There", lost = "Here")), merged.conflicts)
        assertEquals(merged, mergeNoteMeta(base, remote, local, preferLocal = true))

        assertEquals("a branch renamed on one side and deleted on the other stays", listOf("main", "x"),
            value(mergeNoteMeta(base, branches(main), branches(main, other.copy(displayName = "Y")), true)).branches.map { it.branchId })
        assertEquals(NoteMerge.ChangeFirst(LocalChange.AddBranch), mergeNoteMeta(base, branches(main), branches(other), true))
    }

    @Test
    fun theWorkspaceIsOneValueAndTheOneThatLosesIsKept() {
        assertEquals(NoteMerge.Merged(workspace(2)), mergeNoteMath(workspace(1), workspace(2), workspace(1), false))
        val merged = mergeNoteMath(workspace(1), workspace(2), workspace(3), preferLocal = false) as NoteMerge.Merged
        assertEquals(NoteMerge.Merged(workspace(3), listOf(NoteConflict.MathWorkspace(workspace(2)))), merged)
        assertEquals(merged, mergeNoteMath(null, workspace(2), workspace(3), preferLocal = false))
        assertEquals(1, (outcome(mathKey, null, codec.encode(workspace(2)), codec.encode(workspace(3))) as NoteMergeOutcome.Merged).conflicts.size)
    }

    // Lists and pages

    private fun entries(vararg ids: Long) = ids.map { PageListEntry(it, it) }
    private fun reconcile(list: List<PageListEntry>, previous: List<PageListEntry>, held: List<PageListEntry>, vararg deleted: Long) =
        reconcilePageList(PageListObject(pages = list), PageListObject(pages = previous), held.toSet(), deleted.toSet())
            .let { it.list.pages.map(PageListEntry::pageId) to it.missing.map(PageListEntry::pageId) }

    @Test
    fun aPageThatWasDrawnOnGoesBackIntoTheList() {
        // 2 and 3 were deleted on the other device, 3 was drawn on here.
        assertEquals(listOf(1L, 3L, 4L) to emptyList<Long>(), reconcile(entries(1, 4), entries(1, 2, 3, 4), entries(1, 3, 4), 2))
        assertEquals("before the first", listOf(1L, 2L, 3L), reconcile(entries(3), entries(1, 2, 3), entries(1, 2, 3)).first)
        assertEquals("not in the list before", listOf(1L, 7L), reconcile(entries(1), entries(1), entries(1, 7)).first)
        assertEquals("both deleted one", emptyList<Long>(), reconcile(entries(2), entries(1, 2), emptyList(), 1, 2).first)
    }

    @Test
    fun aListWaitsForItsPages() {
        assertEquals(listOf(1L, 2L) to listOf(2L), reconcile(entries(1, 2), entries(1), entries(1)))
        val other = PageListEntry(2, 99)
        assertEquals("another page has the ID here", listOf(1L, 2L) to listOf(2L), reconcile(entries(1, 2), entries(1) + other, entries(1) + other))
    }

    @Test
    fun aBranchWithPagesStays() {
        val previous = branches(BranchInfo("a"), BranchInfo("b"), BranchInfo("c"))
        assertEquals(previous, reconcileBranches(branches(BranchInfo("a"), BranchInfo("c")), previous, setOf("a", "b", "c")))
        // The branch it followed was renamed.
        val renamed = BranchInfo("a", displayName = "new")
        assertEquals(
            branches(renamed, BranchInfo("b"), BranchInfo("c")),
            reconcileBranches(branches(renamed, BranchInfo("c")), previous, setOf("a", "b", "c")),
        )
        val meta = branches(BranchInfo("c"), BranchInfo("d"))
        assertEquals(meta, reconcileBranches(meta, previous, setOf("c")))
    }

    @Test
    fun reconcilingHoldsForAnyPages() {
        forSeeds(3_000) { seed ->
            val random = Random(seed)
            fun some() = (1L..8L).shuffled(random).take(random.nextInt(9))
            val (deleted, rest) = (1L..8L).partition { random.nextInt(4) == 0 }
            val held = rest.filter { random.nextInt(4) != 0 }.map { PageListEntry(it, it + random.nextInt(8) / 7) }.toSet()
            val list = PageListObject(pages = entries(*some().toLongArray()))
            val previous = PageListObject(pages = entries(*some().toLongArray()))
            val result = reconcilePageList(list, previous, held, deleted.toSet())
            val ids = result.list.pages.map(PageListEntry::pageId)
            assertEquals(ids.distinct(), ids)
            assertTrue(ids.none { it in deleted } && ids.containsAll(held.map(PageListEntry::pageId)))
            assertEquals(result.list.pages.toSet() - held, result.missing)
            assertEquals(result, reconcilePageList(result.list, previous, held, deleted.toSet()))
            if (list.pages.toSet() == held) assertEquals(list, result.list)
            // What the list says of the order stays.
            assertEquals(list.pages.filter { it in result.list.pages }, result.list.pages.filter { it in list.pages })
        }
    }
}
