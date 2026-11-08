package com.lavacrafter.notes.data.storagelab

import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.OpType

/** The reference the real storage is compared against: an ordered page list and stroke->page. */
internal data class ModelState(val pages: List<Long>, val strokes: Map<Int, Long>) {
    fun pageAt(index: Int): Long = pages[index.coerceIn(0, pages.lastIndex)]
    fun indexOf(pageId: Long): Int = pages.indexOf(pageId)
    fun strokesOn(pageId: Long): List<Int> = strokes.filterValues { it == pageId }.keys.sorted()
    fun maxStrokeId(): Int = strokes.keys.maxOrNull() ?: 0

    fun matches(observation: Observation): Boolean =
        observation.openable && observation.pages == pages && observation.strokes == strokes

    override fun toString(): String =
        "Model(pages=$pages strokes=${strokes.entries.sortedBy { it.key }.map { "${it.key}@${it.value}" }})"
}

/** One stroke-level change inside a batch; a crash may leave any prefix of a batch applied. */
internal sealed interface Change {
    data class Add(val id: Int, val pageId: Long) : Change
    data class Remove(val ids: List<Int>) : Change
    data object Clear : Change
}

internal fun ModelState.apply(change: Change): ModelState = when (change) {
    is Change.Add -> copy(strokes = strokes + (change.id to change.pageId))
    is Change.Remove -> copy(strokes = strokes - change.ids.toSet())
    Change.Clear -> copy(strokes = emptyMap())
}

internal data class OpResult(val affectedPageId: Long? = null)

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
        StorageLab.stroke(change.id, change.pageId, before.indexOf(change.pageId).coerceAtLeast(0)),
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

internal class AddStrokes(private val pageIndex: Int, private val ids: List<Int>) : BatchOp() {
    override val label get() = "add ${ids.size} strokes p$pageIndex"
    override fun changes(before: ModelState) = before.pageAt(pageIndex).let { page -> ids.map { Change.Add(it, page) } }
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

internal class DeletePage(private val pageIndex: Int) : Op {
    override val label get() = "delete page $pageIndex"
    override fun expected(before: ModelState, result: OpResult): ModelState {
        val page = before.pageAt(pageIndex)
        return ModelState(before.pages - page, before.strokes.filterValues { it != page })
    }

    override suspend fun run(repository: NoteContentRepository, lab: StorageLab, before: ModelState) =
        OpResult(repository.deletePage(lab.noteId, lab.branchId, before.pageAt(pageIndex))?.affectedPageId)
}

internal class CopyPage(private val pageIndex: Int) : Op {
    override val label get() = "copy page $pageIndex"
    override fun expected(before: ModelState, result: OpResult): ModelState {
        val source = before.pageAt(pageIndex)
        val copy = result.affectedPageId!!
        val sourceIndex = before.indexOf(source)
        var next = before.maxStrokeId()
        // The copy takes the next ids in the source's stroke order (ascending id here).
        val copied = before.strokesOn(source).associateWith { ++next }.values.associateWith { copy }
        return ModelState(
            before.pages.take(sourceIndex + 1) + copy + before.pages.drop(sourceIndex + 1),
            before.strokes + copied,
        )
    }

    override suspend fun run(repository: NoteContentRepository, lab: StorageLab, before: ModelState) =
        OpResult(repository.copyPage(lab.noteId, lab.branchId, before.pageAt(pageIndex), null)?.affectedPageId)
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
