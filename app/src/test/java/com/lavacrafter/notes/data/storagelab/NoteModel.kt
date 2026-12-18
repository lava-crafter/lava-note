// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.ImageImportAssetPolicy
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.nextMathWidgetId
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import kotlinx.serialization.protobuf.ProtoBuf

/**
 * The reference the real storage is compared against: an ordered page list, stroke->page,
 * image->page and each page's math widgets. Math is followed by label: a copied widget keeps its
 * label but takes its ID from a process-wide counter that a crash replay does not reproduce.
 */
internal data class ModelState(
    val pages: List<Long>,
    val strokes: Map<Int, Long>,
    val images: Map<Long, Long> = emptyMap(),
    /** page -> labels of its widgets, sorted; pages without math are absent. */
    val math: Map<Long, List<String>> = emptyMap(),
) {
    fun pageAt(index: Int): Long = pages[index.coerceIn(0, pages.lastIndex)]
    fun indexOf(pageId: Long): Int = pages.indexOf(pageId)
    fun strokesOn(pageId: Long): List<Int> = strokes.filterValues { it == pageId }.keys.sorted()
    fun imagesOn(pageId: Long): List<Long> = images.filterValues { it == pageId }.keys.sorted()
    fun maxStrokeId(): Int = strokes.keys.maxOrNull() ?: 0
    fun maxImageId(): Long = images.keys.maxOrNull() ?: 0L

    fun withMath(pageId: Long, labels: List<String>): ModelState =
        copy(math = if (labels.isEmpty()) math - pageId else math + (pageId to labels.sorted()))

    fun matches(observation: Observation): Boolean =
        observation.openable && observation.pages == pages && observation.strokes == strokes &&
            observation.images == images && observation.math == math

    override fun toString(): String =
        "Model(pages=$pages strokes=${strokes.entries.sortedBy { it.key }.map { "${it.key}@${it.value}" }}" +
            (if (images.isEmpty()) "" else " images=$images") + (if (math.isEmpty()) "" else " math=$math") + ")"
}

/** One stroke-level change inside a batch; a crash may leave any prefix of a batch applied. */
internal sealed interface Change {
    /** [global]: a DocumentGlobal stroke, stored in the global shard but still on its page. */
    data class Add(val id: Int, val pageId: Long, val global: Boolean = false) : Change
    data class Remove(val ids: List<Int>) : Change
    data object Clear : Change
}

internal fun ModelState.apply(change: Change): ModelState = when (change) {
    is Change.Add -> copy(strokes = strokes + (change.id to change.pageId))
    is Change.Remove -> copy(strokes = strokes - change.ids.toSet())
    Change.Clear -> copy(strokes = emptyMap())
}

internal data class OpResult(
    val affectedPageId: Long? = null,
    /** Pages an import added, in order; empty when it failed. */
    val addedPageIds: List<Long> = emptyList(),
    /** The imported image; null when the import failed. */
    val imageId: Long? = null,
)

internal sealed interface Op {
    val label: String

    /** Stroke-level changes when the op is a mutation batch; null for page-structure ops. */
    fun changes(before: ModelState): List<Change>? = null

    fun expected(before: ModelState, result: OpResult): ModelState

    suspend fun run(repository: NoteContentRepository, lab: StorageLab, before: ModelState): OpResult
}

private fun mutation(lab: StorageLab, change: Change, before: ModelState): BranchNoteMutation = when (change) {
    is Change.Add -> BranchNoteMutation(
        lab.branchId, OpType.ADD,
        StorageLab.stroke(
            change.id, change.pageId, before.indexOf(change.pageId).coerceAtLeast(0),
            if (change.global) StrokeCoordinateSpace.DocumentGlobal else StrokeCoordinateSpace.PageLocal,
        ),
    )
    is Change.Remove -> BranchNoteMutation(lab.branchId, OpType.REMOVE_MANY, targetIds = change.ids)
    Change.Clear -> BranchNoteMutation(lab.branchId, OpType.CLEAR)
}

internal abstract class BatchOp : Op {
    override fun expected(before: ModelState, result: OpResult): ModelState =
        changes(before)!!.fold(before) { state, change -> state.apply(change) }

    override suspend fun run(repository: NoteContentRepository, lab: StorageLab, before: ModelState): OpResult {
        val changes = changes(before)!!
        if (changes.size == 1 && changes[0] == Change.Clear) {
            repository.appendClear(lab.noteId, lab.branchId)
        } else {
            repository.appendMutations(lab.noteId, changes.map { mutation(lab, it, before) })
        }
        return OpResult()
    }
}

internal class AddStrokes(private val pageIndex: Int, private val ids: List<Int>, private val global: Boolean = false) : BatchOp() {
    override val label get() = "add ${ids.size} ${if (global) "global " else ""}strokes p$pageIndex"
    override fun changes(before: ModelState) = before.pageAt(pageIndex).let { page -> ids.map { Change.Add(it, page, global) } }
}

internal class RemoveStrokes(private val ids: List<Int>) : BatchOp() {
    override val label get() = "remove ${ids.size} strokes"
    override fun changes(before: ModelState) = listOf(Change.Remove(ids.filter { it in before.strokes }))
        .filter { it.ids.isNotEmpty() }
}

/** The lasso move/transform: the old strokes disappear and new ones appear on the same page. */
internal class ReplaceStrokes(private val oldIds: List<Int>, private val newIds: List<Int>) : BatchOp() {
    override val label get() = "replace ${oldIds.size} strokes"
    override fun changes(before: ModelState): List<Change> {
        val page = before.strokes.getValue(oldIds.first())
        return listOf<Change>(Change.Remove(oldIds)) + newIds.map { Change.Add(it, page) }
    }
}

internal object ClearStrokes : BatchOp() {
    override val label get() = "clear"
    override fun changes(before: ModelState) = listOf(Change.Clear)
}

internal class AddPage(private val at: Int?) : Op {
    override val label get() = "add page at $at"
    override fun expected(before: ModelState, result: OpResult): ModelState {
        val index = (at ?: before.pages.size).coerceIn(0, before.pages.size)
        return before.copy(pages = before.pages.take(index) + result.affectedPageId!! + before.pages.drop(index))
    }

    override suspend fun run(repository: NoteContentRepository, lab: StorageLab, before: ModelState) =
        OpResult(repository.addStandardPage(lab.noteId, lab.branchId, at).affectedPageId)
}

internal class MovePage(private val pageIndex: Int, private val target: Int) : Op {
    override val label get() = "move page $pageIndex -> $target"
    override fun expected(before: ModelState, result: OpResult): ModelState {
        val pages = before.pages.toMutableList()
        val page = pages.removeAt(before.pages.indexOf(before.pageAt(pageIndex)))
        pages.add(target.coerceIn(0, pages.size), page)
        return before.copy(pages = pages)
    }

    override suspend fun run(repository: NoteContentRepository, lab: StorageLab, before: ModelState) =
        OpResult(repository.movePage(lab.noteId, lab.branchId, before.pageAt(pageIndex), target)?.affectedPageId)
}

/** Deleting the only page leaves a new blank page in its place; [OpResult.addedPageIds] names it. */
internal class DeletePage(private val pageIndex: Int) : Op {
    override val label get() = "delete page $pageIndex"
    override fun expected(before: ModelState, result: OpResult): ModelState {
        val page = before.pageAt(pageIndex)
        return ModelState(
            (before.pages - page).ifEmpty { result.addedPageIds },
            before.strokes.filterValues { it != page },
            before.images.filterValues { it != page },
            before.math - page,
        )
    }

    override suspend fun run(repository: NoteContentRepository, lab: StorageLab, before: ModelState): OpResult {
        val result = repository.deletePage(lab.noteId, lab.branchId, before.pageAt(pageIndex))
        val blank = if (before.pages.size == 1) result?.pageContents?.map { it.pageId }.orEmpty() else emptyList()
        return OpResult(result?.affectedPageId, addedPageIds = blank)
    }
}

internal class CopyPage(private val pageIndex: Int) : Op {
    override val label get() = "copy page $pageIndex"
    override fun expected(before: ModelState, result: OpResult): ModelState {
        val source = before.pageAt(pageIndex)
        val copy = result.affectedPageId!!
        val sourceIndex = before.indexOf(source)
        // The copy takes the next IDs; which source item gets which does not matter to the model.
        var next = before.maxStrokeId()
        val copied = before.strokesOn(source).associate { ++next to copy }
        var nextImage = before.maxImageId()
        val copiedImages = before.imagesOn(source).associate { ++nextImage to copy }
        return ModelState(
            before.pages.take(sourceIndex + 1) + copy + before.pages.drop(sourceIndex + 1),
            before.strokes + copied,
            before.images + copiedImages,
            before.math,
        ).withMath(copy, before.math[source].orEmpty())
    }

    override suspend fun run(repository: NoteContentRepository, lab: StorageLab, before: ModelState) =
        OpResult(repository.copyPage(lab.noteId, lab.branchId, before.pageAt(pageIndex), null)?.affectedPageId)
}

/** Imports a small PNG onto a page; [unreadable] makes the source unreadable so the import fails. */
internal class ImportImage(private val pageIndex: Int, val unreadable: Boolean = false) : Op {
    override val label get() = "import image p$pageIndex" + if (unreadable) " (unreadable)" else ""
    override fun expected(before: ModelState, result: OpResult): ModelState =
        result.imageId?.let { id -> before.copy(images = before.images + (id to before.pageAt(pageIndex))) } ?: before

    override suspend fun run(repository: NoteContentRepository, lab: StorageLab, before: ModelState): OpResult {
        val result = repository.importImage(
            noteId = lab.noteId,
            branchId = lab.branchId,
            sourceUri = if (unreadable) lab.unreadableSource("png") else lab.imageSource(),
            pageIndex = before.indexOf(before.pageAt(pageIndex)),
            pageWidthPx = 200f,
            pageHeightPx = 300f,
            pageId = null,
            centerXOnPage = null,
            centerYOnPage = null,
            assetPolicy = ImageImportAssetPolicy.PRESERVE_SOURCE,
            placement = null,
        )
        check(unreadable == (result == null)) { "$label returned $result" }
        return OpResult(imageId = result?.imageObject?.id)
    }
}

/**
 * Imports a [pageCount]-page PDF at [at] (null: the end); [unreadable] makes it fail after it
 * started. The pages it adds have no content.
 */
internal class ImportPdf(
    private val at: Int?,
    val pageCount: Int,
    val unreadable: Boolean = false,
    /** Source pages to import through the page-selection preview; null: all, directly. */
    private val selection: List<Int>? = null,
) : Op {
    val importedPageCount: Int get() = selection?.size ?: pageCount
    override val label get() = "import $pageCount-page pdf at $at" +
        (selection?.let { " pages $it" } ?: "") + if (unreadable) " (unreadable)" else ""
    override fun expected(before: ModelState, result: OpResult): ModelState {
        if (result.addedPageIds.isEmpty()) return before
        val index = (at ?: before.pages.size).coerceIn(0, before.pages.size)
        return before.copy(pages = before.pages.take(index) + result.addedPageIds + before.pages.drop(index))
    }

    override suspend fun run(repository: NoteContentRepository, lab: StorageLab, before: ModelState): OpResult {
        val source = if (unreadable) lab.unreadableSource("pdf") else lab.pdfSource(pageCount)
        val result = if (selection == null) {
            repository.importPdf(lab.noteId, lab.branchId, source, at)
        } else {
            repository.stagePdfImportPreview(source)?.let { preview ->
                repository.importPdfPages(lab.noteId, lab.branchId, preview, at, selection)
            }
        }
        check(unreadable == (result == null)) { "$label returned $result" }
        result ?: return OpResult()
        val pages = repository.loadPageContents(lab.noteId, lab.branchId)
        return OpResult(addedPageIds = pages.drop(result.insertedPageStart).take(result.insertedPageCount).map { it.pageId })
    }
}

/**
 * Imports a [pageCount]-page PDF in place of the page at [pageIndex], or with [selection] those
 * source pages through the page-selection preview. The import is refused, changing nothing,
 * unless the page is a blank standard page holding nothing; the model does not track page kinds,
 * so only an accepted import is checked against it.
 */
internal class ReplacePageWithPdf(
    private val pageIndex: Int,
    val pageCount: Int,
    private val selection: List<Int>? = null,
    /** When known, whether the import must be accepted. */
    private val replaces: Boolean? = null,
) : Op {
    val importedPageCount: Int get() = selection?.size ?: pageCount
    override val label get() = "replace page $pageIndex with $pageCount-page pdf" + (selection?.let { " pages $it" } ?: "")
    override fun expected(before: ModelState, result: OpResult): ModelState {
        if (result.addedPageIds.isEmpty()) return before
        val page = before.pageAt(pageIndex)
        val index = before.indexOf(page)
        return before.copy(pages = before.pages.take(index) + result.addedPageIds + before.pages.drop(index + 1))
    }

    override suspend fun run(repository: NoteContentRepository, lab: StorageLab, before: ModelState): OpResult {
        val page = before.pageAt(pageIndex)
        val source = lab.pdfSource(pageCount)
        val result = if (selection == null) {
            repository.importPdfReplacingPage(lab.noteId, lab.branchId, source, page)
        } else {
            val preview = requireNotNull(repository.stagePdfImportPreview(source))
            repository.importPdfPagesReplacingPage(lab.noteId, lab.branchId, preview, page, selection)
        }
        replaces?.let { check(it == (result != null)) { "$label returned $result" } }
        result ?: return OpResult()
        check(before.strokesOn(page).isEmpty() && before.imagesOn(page).isEmpty() && page !in before.math) {
            "$label replaced a page with content: $before"
        }
        val pages = repository.loadPageContents(lab.noteId, lab.branchId)
        return OpResult(addedPageIds = pages.drop(result.insertedPageStart).take(result.insertedPageCount).map { it.pageId })
    }
}

/**
 * Saves the whole page list as loaded, [reversed] and without the page at [dropIndex] (null: none),
 * as the profile workloads do. A dropped page's content goes with it.
 */
internal class SavePageList(private val reversed: Boolean, private val dropIndex: Int? = null) : Op {
    override val label get() = "save page list" + (if (reversed) " reversed" else "") + (dropIndex?.let { " without page $it" } ?: "")
    private fun dropped(before: ModelState): Long? = dropIndex?.let(before::pageAt)?.takeIf { before.pages.size > 1 }

    override fun expected(before: ModelState, result: OpResult): ModelState {
        val dropped = dropped(before)
        val kept = before.pages.filterNot { it == dropped }
        return ModelState(
            if (reversed) kept.reversed() else kept,
            before.strokes.filterValues { it != dropped },
            before.images.filterValues { it != dropped },
            before.math - setOfNotNull(dropped),
        )
    }

    override suspend fun run(repository: NoteContentRepository, lab: StorageLab, before: ModelState): OpResult {
        val dropped = dropped(before)
        val kept = repository.loadPageContents(lab.noteId, lab.branchId).filterNot { it.pageId == dropped }
        val ordered = if (reversed) kept.reversed() else kept
        repository.savePageContents(lab.noteId, lab.branchId, ordered.mapIndexed { index, page -> page.copy(pageIndex = index) })
        return OpResult()
    }
}

/**
 * Replaces the math on one page with widgets labelled [labels] (none: deletes the page's math).
 * [full] saves through the whole-branch entry with every other page's widgets as loaded, as the
 * canvas does; otherwise through the per-page entry.
 */
internal class SaveMath(private val pageIndex: Int, private val labels: List<String>, private val full: Boolean = false) : Op {
    override val label get() = "save math p$pageIndex $labels" + if (full) " (full)" else ""
    override fun expected(before: ModelState, result: OpResult): ModelState = before.withMath(before.pageAt(pageIndex), labels)

    override suspend fun run(repository: NoteContentRepository, lab: StorageLab, before: ModelState): OpResult {
        val page = before.pageAt(pageIndex)
        val widgets = labels.map { StorageLab.mathWidget(nextMathWidgetId(), it, page, before.indexOf(page)) }
        if (full) {
            val others = repository.loadMathWidgets(lab.noteId, lab.branchId).filter { it.notePageId != page }
            repository.saveMathWidgets(lab.noteId, lab.branchId, others + widgets)
        } else {
            repository.saveMathWidgetsForPages(lab.noteId, lab.branchId, setOf(page), widgets)
        }
        return OpResult()
    }
}

/**
 * Saves [pageIndex]'s images as a canvas does after deleting all but the one with the lowest ID.
 * That image is read from the page store.
 */
internal class SaveImages(private val pageIndex: Int) : Op {
    override val label get() = "save images p$pageIndex (keep first)"
    override fun expected(before: ModelState, result: OpResult): ModelState =
        before.copy(images = before.images - before.imagesOn(before.pageAt(pageIndex)).drop(1).toSet())

    override suspend fun run(repository: NoteContentRepository, lab: StorageLab, before: ModelState): OpResult {
        val page = before.pageAt(pageIndex)
        val keep = before.imagesOn(page).firstOrNull()
        @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
        val store = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)
        val kept = store.readPageImages(lab.noteId, lab.branchId, store.readManifest(lab.noteId, lab.branchId), page).filter { it.id == keep }
        repository.saveImageObjectsForPages(lab.noteId, lab.branchId, setOf(page), kept)
        return OpResult()
    }
}

/** Creates a math workspace and deletes it again: every branch's math is read and rewritten, unchanged. */
internal object DeleteMathWorkspace : Op {
    override val label get() = "create and delete a math workspace"
    override fun expected(before: ModelState, result: OpResult) = before

    override suspend fun run(repository: NoteContentRepository, lab: StorageLab, before: ModelState): OpResult {
        val workspace = repository.createMathWorkspace(lab.noteId, "scratch")
        check(repository.deleteMathWorkspace(lab.noteId, workspace.workspaceId, confirmReferencedEmbeds = true).deleted)
        return OpResult()
    }
}

/**
 * Folds the log into the snapshot. Content is unchanged. The repository then renders a preview
 * with the device-only Ink library, which cannot load on the host; by then every byte of the
 * storage compaction has been written, so that link error is the expected end of the host run.
 */
internal object Compact : Op {
    override val label get() = "compact"
    override fun expected(before: ModelState, result: OpResult) = before

    override suspend fun run(repository: NoteContentRepository, lab: StorageLab, before: ModelState): OpResult {
        try {
            repository.compact(lab.noteId, lab.branchId, emptyList())
        } catch (_: LinkageError) {
            // Ink JNI missing on the host.
        }
        return OpResult()
    }
}
