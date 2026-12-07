// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.data.StorageWriteEvent
import com.lavacrafter.notes.data.StorageWriteProbe
import kotlinx.coroutines.runBlocking

/** A named list of ops applied to a note that starts from [initial] (built by [setup]). */
internal class Script(
    val name: String,
    val setup: List<Op> = emptyList(),
    val ops: List<Op>,
)

/** One divergence the matrix found, already attributed to a [KnownStorageIssues] ID or "UNCLASSIFIED". */
internal data class Divergence(
    val issue: String,
    val script: String,
    val opIndex: Int,
    val opLabel: String,
    val eventIndex: Int,
    val event: String,
    val kind: CrashKind,
    val detail: String,
) {
    override fun toString() = "[$script op#$opIndex '$opLabel' event#$eventIndex $event $kind] $detail"
}

internal class MatrixResult(
    val script: Script,
    val eventCount: Int,
    val crashPoints: Int,
    /** POWER_LOSS crash points whose image also undid a log truncation that was never fsynced. */
    val truncationRollbacks: Int,
    /** LOST_RENAME crash points where a snapshot's rename was still at risk. */
    val lostRenames: Int,
    val divergences: List<Divergence>,
    val baselineProblems: List<String>,
    val perOpStats: List<Pair<String, WriteStats>>,
) {
    val byIssue: Map<String, List<Divergence>> get() = divergences.groupBy { it.issue }
}

/**
 * Executes [script] once to learn the model and the write events of every op, then re-executes
 * it once per (event, crash kind), crashing at that event. After each crash the "device" reboots
 * (a new repository opens the note and recovers), the result is compared to the model, a probe
 * stroke is written and the note is rebooted again. A run is judged against these rules:
 *
 *  1. The note opens.
 *  2. Everything acknowledged before the crashed op is still there.
 *  3. The crashed op is atomic: before, after, or - for stroke batches - a prefix of the batch.
 *  4. The legacy files (still the authoritative copy) agree with the page store.
 *  5. A stroke written after recovery survives a second reboot, and nothing else appears.
 *
 * Without a crash, every op must also leave the page store item for item as a rebuild from the
 * legacy files would ([StorageLab.pageStoreDifferencesFromRebuild]); the next crash recovery
 * would otherwise change what the user sees.
 */
internal class CrashMatrix(private val lab: StorageLab) {
    companion object {
        const val PROBE_STROKE_ID = 90_000

        /** Divergences caused by a power cut undoing a log truncation that was never fsynced. */
        const val TRUNCATE_ROLLBACK = "A6t"
    }

    fun run(
        script: Script,
        kinds: List<CrashKind> = CrashKind.entries,
        select: (eventIndex: Int, kind: CrashKind) -> Boolean = { _, _ -> true },
    ): MatrixResult {
        lab.initializeNote()
        lab.activatePageStore()
        var state = ModelState(lab.observe().pages, emptyMap())
        val repository = lab.newRepository()
        script.setup.forEach { op -> state = runBlocking { applyOp(repository, op, state) } }
        lab.activatePageStore()
        val start = lab.capture()

        // Baseline: no crash. Learn per-op model states and write events.
        val before = mutableListOf<ModelState>()
        val after = mutableListOf<ModelState>()
        val eventsPerOp = mutableListOf<List<StorageWriteEvent>>()
        val perOpStats = mutableListOf<Pair<String, WriteStats>>()
        val baselineProblems = mutableListOf<String>()
        val baselineRepo = lab.newRepository()
        script.ops.forEachIndexed { index, op ->
            before += state
            val (result, stats) = lab.recording { runBlocking { op.run(baselineRepo, lab, state) } }
            state = op.expected(state, result)
            after += state
            eventsPerOp += stats.events
            perOpStats += op.label to stats
            val observed = lab.observe()
            if (!state.matches(observed)) {
                baselineProblems += "${script.name} op#$index '${op.label}' (no crash): expected $state but found $observed"
            }
            lab.pageStoreDifferencesFromRebuild().forEach { difference ->
                baselineProblems += "${script.name} op#$index '${op.label}' (no crash): $difference"
            }
        }

        val divergences = mutableListOf<Divergence>()
        var crashPoints = 0
        var truncationRollbacks = 0
        var lostRenames = 0
        val firstEventOfOp = eventsPerOp.runningFold(0) { acc, events -> acc + events.size }
        val allEvents = eventsPerOp.flatten()
        val powerLossDiffers = CrashInjector.powerLossDiffers(allEvents)
        if (baselineProblems.isEmpty()) {
            for (k in allEvents.indices) {
                val opIndex = firstEventOfOp.indexOfLast { it <= k }
                for (kind in kinds) {
                    if (!CrashInjector.appliesTo(kind, allEvents[k], powerLossDiffers[k]) || !select(k, kind)) continue
                    lab.restore(start)
                    val injector = lab.runWithCrash(CrashPlan(k, kind)) {
                        // Replay relies on before[] and deterministic page-ID allocation.
                        val repo = lab.newRepository()
                        script.ops.forEachIndexed { index, op ->
                            (StorageWriteProbe.observer as CrashInjector).operationStarts()
                            runBlocking { op.run(repo, lab, before[index]) }
                        }
                    }
                    val image = injector.crashImage
                        ?: error("${script.name}: crash plan #$k never fired (non-deterministic replay?)")
                    if (kind == CrashKind.LOST_RENAME) {
                        if (!injector.lostRename) {
                            image.dispose()
                            continue
                        }
                        lostRenames++
                    }
                    crashPoints++
                    val found = mutableListOf<Divergence>()
                    if (injector.rolledBackTruncation) truncationRollbacks++
                    // A power cut that also undid a truncation: judge the lost appends alone first,
                    // so only what the undone truncation adds on top is attributed to it.
                    injector.appendsOnlyImage?.let { appendsOnly ->
                        lab.restore(appendsOnly)
                        appendsOnly.dispose()
                        judge(script, opIndex, k, allEvents[k], kind, false, before[opIndex], after[opIndex], script.ops[opIndex], found)
                    }
                    if (found.isEmpty()) {
                        lab.restore(image)
                        judge(
                            script, opIndex, k, allEvents[k], kind, injector.rolledBackTruncation,
                            before[opIndex], after[opIndex], script.ops[opIndex], found,
                        )
                    }
                    image.dispose()
                    divergences += found
                }
            }
        }
        start.dispose()
        return MatrixResult(script, allEvents.size, crashPoints, truncationRollbacks, lostRenames, divergences, baselineProblems, perOpStats)
    }

    private suspend fun applyOp(repository: com.lavacrafter.notes.data.NoteContentRepository, op: Op, state: ModelState): ModelState =
        op.expected(state, op.run(repository, lab, state))

    /** Prefix states a crashed op may legitimately leave behind. */
    private fun allowedStates(op: Op, before: ModelState, after: ModelState): List<ModelState> {
        val changes = op.changes(before) ?: return listOf(before, after)
        return changes.runningFold(before) { state, change -> state.apply(change) }
    }

    private fun judge(
        script: Script,
        opIndex: Int,
        eventIndex: Int,
        event: StorageWriteEvent,
        kind: CrashKind,
        /** True when the only difference from an already clean judgement is an undone truncation. */
        rolledBackTruncation: Boolean,
        before: ModelState,
        after: ModelState,
        op: Op,
        out: MutableList<Divergence>,
    ) {
        fun report(issue: String, detail: String) {
            // A power cut that undid an unsynced log truncation is its own failure mode: the old
            // records come back on top of the snapshot that already contains them.
            val attributed = if (rolledBackTruncation) TRUNCATE_ROLLBACK else issue
            val where = "${event.kind}/${event.phase}/${event.file.name}" + if (rolledBackTruncation) " +truncation-undone" else ""
            out += Divergence(attributed, script.name, opIndex, op.label, eventIndex, where, kind, detail)
        }
        val recovered = lab.observe()
        if (!recovered.openable) {
            report(if (kind == CrashKind.TORN_WRITE) "A1" else "A3", "note does not open: ${recovered.openError}")
            return
        }
        val allowed = allowedStates(op, before, after)
        val ok = allowed.any { it.matches(recovered) }
        if (!ok) {
            val pagesOk = allowed.any { it.pages == recovered.pages }
            val lostAcked = before.strokes.keys.filter { it !in recovered.strokes && it !in removedBy(op, before) }
            when {
                !pagesOk -> report("A?pages", "page list ${recovered.pages} not in ${allowed.map { it.pages }.distinct()}")
                allowed.any { it.pages == recovered.pages && it.strokes == recovered.strokes } ->
                    report("A?content", "images or math recovered=$recovered not in allowed ${allowed.size} states (before=$before after=$after)")
                kind == CrashKind.LOST_RENAME -> report("A?rename", "edits lost with a snapshot's rename (missing=${lostAcked.sorted()}); recovered=$recovered")
                // Appended log bytes were never fsynced, so a power cut can drop them: acknowledged
                // strokes vanish, or acknowledged erasures are undone.
                kind == CrashKind.POWER_LOSS -> report("A6", "acknowledged edits lost (missing=${lostAcked.sorted()}); recovered=$recovered")
                lostAcked.isNotEmpty() -> report("A?lost", "acknowledged strokes ${lostAcked.sorted()} lost; recovered=$recovered")
                else -> report("A?partial", "recovered=$recovered not in allowed ${allowed.size} states (before=$before after=$after)")
            }
            return
        }
        if (recovered.legacyStrokes != null && recovered.legacyStrokes != recovered.strokes) {
            report(if (kind == CrashKind.POWER_LOSS) "A6" else "A?legacy", "legacy ${recovered.legacyStrokes} differs from page store ${recovered.strokes}")
        }
        if (recovered.legacyImages != null && recovered.legacyImages != recovered.images) {
            report("A?legacy", "legacy images ${recovered.legacyImages} differ from page store ${recovered.images}")
        }
        if (recovered.legacyMath != null && recovered.legacyMath != recovered.math) {
            report("A?legacy", "legacy math ${recovered.legacyMath} differs from page store ${recovered.math}")
        }
        // Keep working after recovery. A stroke acknowledged now, followed by a page operation
        // (which rebuilds the page store from the legacy files), must survive another reboot.
        val page = recovered.pages.first()
        val repository = lab.newRepository()
        runCatching {
            runBlocking {
                repository.appendMutations(
                    lab.noteId,
                    listOf(BranchNoteMutation(lab.branchId, OpType.ADD, StorageLab.stroke(PROBE_STROKE_ID, page, 0))),
                )
                repository.addStandardPage(lab.noteId, lab.branchId, null)
            }
        }.onFailure {
            // A torn log tail followed by more appends makes the shard undecodable (plan A1).
            report(if (kind == CrashKind.TORN_WRITE) "A1" else "A?write", "write after recovery failed: $it")
            return
        }
        val later = lab.observe()
        val expectedLater = recovered.strokes + (PROBE_STROKE_ID to page)
        when {
            !later.openable -> report("A1", "note stops opening after more writes: ${later.openError}")
            later.strokes == expectedLater -> Unit
            PROBE_STROKE_ID !in later.strokes || (expectedLater.keys - later.strokes.keys).isNotEmpty() ->
                report("A1", "strokes written after recovery are lost; recovered=${recovered.strokes.keys.sorted()} later=${later.strokes.keys.sorted()}")
            // After a power cut, stale bytes beyond the lost tail can make old strokes reappear.
            else -> report(if (kind == CrashKind.POWER_LOSS) "A6" else "A2", "strokes that were not there after recovery appeared: ${(later.strokes.keys - expectedLater.keys).sorted()}")
        }
    }

    private fun removedBy(op: Op, before: ModelState): Set<Int> =
        (op.changes(before) ?: emptyList()).flatMap {
            when (it) {
                is Change.Remove -> it.ids
                Change.Clear -> before.strokes.keys.toList()
                else -> emptyList()
            }
        }.toSet()
}
