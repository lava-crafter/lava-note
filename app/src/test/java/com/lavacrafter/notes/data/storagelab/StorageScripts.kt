// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

/** Hand-written op lists that cover each structural write the app performs. */
internal object StorageScripts {
    private fun seeded(vararg ops: Op) = ops.toList()

    /** Ink on a two-page note: new strokes, erase, lasso-move, undo-style removal. */
    val strokeEditing = Script(
        name = "stroke-editing",
        setup = seeded(AddPage(null), AddStrokes(0, listOf(1, 2)), AddStrokes(1, listOf(3))),
        ops = listOf(
            AddStrokes(0, listOf(4, 5, 6)),
            RemoveStrokes(listOf(2, 3)),
            ReplaceStrokes(listOf(4, 5), listOf(7, 8)),
            AddStrokes(1, listOf(9)),
            ClearStrokes,
            AddStrokes(0, listOf(10)),
        ),
    )

    /** Page list changes on a note with ink on every page. */
    val pageStructure = Script(
        name = "page-structure",
        setup = seeded(AddPage(null), AddPage(null), AddStrokes(0, listOf(1, 2)), AddStrokes(1, listOf(3)), AddStrokes(2, listOf(4, 5))),
        ops = listOf(
            AddPage(1),
            // The new page has no shard files yet: its first stroke materializes it.
            AddStrokes(1, listOf(21)),
            AddPage(null),
            MovePage(0, 3),
            CopyPage(2),
            DeletePage(1),
            AddStrokes(0, listOf(20)),
        ),
    )

    /** The duplicated-PDF-page crash sequence, as far as the host can run it. */
    val duplicateThenDelete = Script(
        name = "issue-129-duplicate-then-delete",
        setup = seeded(AddStrokes(0, listOf(1, 2, 3, 4, 5, 6))),
        ops = listOf(
            CopyPage(0),
            RemoveStrokes(listOf(7, 8, 9)),
            Compact,
            AddStrokes(1, listOf(30)),
        ),
    )

    /** Log compaction between edits. */
    val compaction = Script(
        name = "compaction",
        setup = seeded(AddStrokes(0, listOf(1, 2, 3)), AddPage(null), AddStrokes(1, listOf(4))),
        ops = listOf(
            Compact,
            AddStrokes(0, listOf(5)),
            RemoveStrokes(listOf(1)),
            Compact,
            AddStrokes(1, listOf(6)),
        ),
    )

    /** Images, math and PDF pages around page changes, and imports that fail. */
    val content = Script(
        name = "content",
        setup = seeded(AddPage(null), AddStrokes(0, listOf(1, 2)), AddStrokes(1, listOf(3)), ImportImage(1), SaveMath(0, listOf("a"))),
        ops = listOf(
            ImportImage(0),
            ImportImage(1, unreadable = true),
            // The page with the setup's image moves; a second image lands on it at its new index.
            MovePage(1, 0),
            ImportImage(0),
            SaveMath(1, listOf("b", "c")),
            SaveMath(0, listOf("d"), full = true),
            ImportPdf(1, pageCount = 2),
            // First content on each new PDF page: an image on one, math on the other.
            ImportImage(1),
            SaveMath(2, listOf("p")),
            ImportPdf(null, pageCount = 1, unreadable = true),
            CopyPage(0),
            DeletePage(3),
            SaveMath(1, emptyList()),
            AddStrokes(1, listOf(10)),
        ),
    )

    /**
     * Document-global strokes (kept in the global shard) and logged, uncompacted strokes on pages
     * that are copied and deleted, and a copy of a page that was never written.
     */
    val globalStrokes = Script(
        name = "global-strokes",
        setup = seeded(AddPage(null), AddPage(null), AddStrokes(0, listOf(1, 2)), AddStrokes(0, listOf(3), global = true), Compact),
        ops = listOf(
            AddStrokes(0, listOf(4)),
            AddStrokes(1, listOf(5), global = true),
            CopyPage(0),
            RemoveStrokes(listOf(3, 6)),
            CopyPage(3),
            DeletePage(0),
            CopyPage(2),
            DeletePage(1),
            AddStrokes(0, listOf(30), global = true),
        ),
    )

    val all = listOf(strokeEditing, pageStructure, duplicateThenDelete, compaction, content, globalStrokes)
}
