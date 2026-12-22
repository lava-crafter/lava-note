// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.graphics.Bitmap
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Storage baseline on a real device (real Ink, real Pdfium, real filesystem):
 *  - [reproduceIssue129] replays the reported sequence and logs what happens.
 *  - [measureBaseline] times each page/import operation and counts what it writes.
 *  - [measureStrokeBatches] times stroke batches and page loads on a note with 10 000 strokes.
 *  - [measureNoteObjectScan] times listing a note's sync objects.
 *
 * These are measurements, not pass/fail checks. Results are `STORAGE_BASELINE {json}` lines in
 * logcat; tools/device-test/run_storage_baseline.sh collects them. Debug/profile packages only.
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
class StorageBaselineDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var strokeManager: StrokeManager
    private lateinit var repository: NoteContentRepository
    private val fileStore = NoteContentFileStore(context)
    private val noteIds = mutableListOf<Long>()
    private val branch = DEFAULT_NOTE_BRANCH_ID

    /** Set while the concurrent probe stroke writes, so its writes are kept out of the op's counts. */
    private val probeWriting = ThreadLocal<Boolean>()

    /** Fresh id per probe stroke, so every probe adds a stroke instead of replacing an earlier one. */
    private var nextProbeStrokeId = 900_000
    /**
     * Ids of split lines. Every test method gets a new instance, so a fixed start would repeat the
     * ids of earlier methods and let a lost piece be joined with another line's pieces.
     */
    private var nextChunkedLine = System.nanoTime() and Long.MAX_VALUE

    @Before
    fun setUp() {
        strokeManager = StrokeManager()
        repository = NoteContentRepository(context, strokeManager)
    }

    @After
    fun tearDown() {
        noteIds.forEach(fileStore::deleteNoteFiles)
    }

    /**
     * One JSON object per logical line. logcat cuts a message at about 4 KB, so longer lines go out
     * as `~<id>:<part>/<parts>:<text>` pieces that run_storage_baseline.sh joins back together.
     */
    private fun emit(kind: String, vararg fields: Pair<String, Any?>) {
        val body = (listOf("kind" to kind, "device" to Build.MODEL, "sdk" to Build.VERSION.SDK_INT) + fields)
            .joinToString(",", "{", "}") { (k, v) -> "\"$k\":" + if (v is Number || v is Boolean) v.toString() else "\"${v.toString().replace("\\", "/").replace("\"", "'").replace("\n", " | ")}\"" }
        // Also kept whole in files/e2e, which run_e2e.py pulls after the step: a long run can push
        // early lines out of a small logcat buffer.
        runCatching {
            File(context.getExternalFilesDir(null), "e2e").apply { mkdirs() }
                .resolve("storage-baseline.jsonl").appendText(body + "\n")
        }
        if (body.length <= LOG_CHUNK) {
            Log.i(TAG, body)
            return
        }
        val id = nextChunkedLine++
        val parts = body.chunked(LOG_CHUNK)
        parts.forEachIndexed { index, part -> Log.i(TAG, "~$id:$index/${parts.size}:$part") }
    }

    private suspend fun newNote(): Long {
        val id = System.nanoTime() and Long.MAX_VALUE
        noteIds += id
        repository.loadPageContents(id)
        repository.loadNote(id, branch) // activates the page store
        return id
    }

    private fun strokeAt(id: Int, page: PageContentData, y: Float): Stroke = requireNotNull(
        strokeManager.buildStrokeFromData(
            StrokeData(
                id = id,
                points = (0..12).map { PointData(100f + it * 30f, y + (it % 3), 1f, 1L + it) },
                color = 0xFF000000.toInt(), width = 4f, toolType = 0,
                pageIndex = page.pageIndex, pageId = page.pageId,
                coordinateSpace = StrokeCoordinateSpace.PageLocal,
            ),
        ),
    )

    private suspend fun draw(noteId: Long, page: PageContentData, firstId: Int, count: Int, y0: Float = 50f, dy: Float = 20f) {
        (0 until count).chunked(100).forEach { chunk ->
            repository.appendMutations(noteId, chunk.map {
                BranchNoteMutation(branch, OpType.ADD, strokeAt(firstId + it, page, y0 + it * dy))
            })
        }
    }

    /** A math widget shown on [page] of the canvas. */
    private fun mathWidgetOn(page: PageContentData, id: Long) = com.lavacrafter.notes.math.MathWidget(
        id = id,
        bounds = android.graphics.RectF(100f, 100f, 300f, 200f),
        pageIndex = com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex(page.pageIndex),
        notePageId = page.pageId,
        storageRole = com.lavacrafter.notes.math.MathWidgetStorageRole.NOTE_PAGE,
    )

    private fun pdf(pages: Int): File {
        val file = File(context.cacheDir, "baseline-$pages.pdf")
        val document = PdfDocument()
        try {
            repeat(pages) { index ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(612, 792, index + 1).create())
                page.canvas.drawColor(android.graphics.Color.WHITE)
                document.finishPage(page)
            }
            file.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
        return file
    }

    /**
     * A [pages]-page PDF whose first pages carry incompressible noise, so the file is about
     * [targetBytes] and copying it costs what a large scanned PDF costs. Built once per run.
     */
    private fun largePdf(pages: Int, targetBytes: Long): File {
        val file = File(context.cacheDir, "baseline-large-$pages.pdf")
        if (file.isFile && file.length() >= targetBytes) return file
        val random = java.util.Random(7)
        val side = 2000
        val noise = IntArray(side * side)
        val document = PdfDocument()
        try {
            var noisePages = 0
            repeat(pages) { index ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(612, 792, index + 1).create())
                page.canvas.drawColor(android.graphics.Color.WHITE)
                // Opaque RGB noise: about 12 MB a page after compression; enough pages to reach the target.
                if (noisePages * 12_000_000L < targetBytes) {
                    for (i in noise.indices) noise[i] = random.nextInt() or (0xFF shl 24)
                    val bitmap = Bitmap.createBitmap(noise, side, side, Bitmap.Config.ARGB_8888)
                    page.canvas.drawBitmap(bitmap, null, android.graphics.Rect(0, 0, 612, 792), null)
                    bitmap.recycle()
                    noisePages += 1
                }
                document.finishPage(page)
            }
            file.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
        return file
    }

    private suspend fun materializeAll(repo: NoteContentRepository, noteId: Long): String {
        val session = repo.openDocumentSession(noteId, branch)
        return try {
            val manifest = session.manifest(refresh = true)
            val ids = manifest.pages.map { it.pageId }.toSet()
            session.updateDemand(DocumentPageDemand("baseline", ids, motion = DocumentViewportMotion.PowerSaver, adjacentPageCount = ids.size))
            session.pageStates().entries.joinToString { (id, s) -> "$id=${s::class.simpleName}${(s as? DocumentPageState.Failed)?.let { ":" + it.cause } ?: ""}" }
        } catch (failure: Throwable) {
            "OPEN-FAILED ${failure::class.simpleName}: ${failure.message}\n" + failure.stackTraceToString().lines().take(8).joinToString("\n")
        } finally {
            session.close()
        }
    }

    /** A page with a PDF background and ink is duplicated, then part of its ink lasso-deleted. */
    @Test
    fun reproduceIssue129() = runBlocking {
        val noteId = newNote()
        val source = pdf(1)
        val imported = requireNotNull(repository.importPdf(noteId, branch, Uri.fromFile(source), insertAtPageIndex = 0))
        val pdfPage = repository.loadPageContents(noteId, branch).first()
        draw(noteId, pdfPage, firstId = 1, count = 20, y0 = 40f, dy = 50f)
        emit("issue129", "step" to "prepared", "pdfPages" to imported.insertedPageCount, "after" to materializeAll(repository, noteId))

        val copiedId = requireNotNull(repository.copyPage(noteId, branch, pdfPage.pageId, null)).affectedPageId
        val loaded = repository.loadNote(noteId, branch)
        emit("issue129", "step" to "duplicated", "strokes" to loaded.strokes.size, "pages" to loaded.pageContents.size)

        // Lasso over the upper half of the duplicate: remove every stroke whose first point is above y=500.
        val upper = loaded.strokes.filter { it.pageId == copiedId && strokeManager.toStrokeData(it).points.first().y < 500f }.map { it.id }
        repository.appendMutations(noteId, listOf(BranchNoteMutation(branch, OpType.REMOVE_MANY, targetIds = upper)))
        emit("issue129", "step" to "deleted", "removed" to upper.size)
        runCatching { repository.compact(noteId, branch, emptyList()) }

        // App restart: new process state, open the note the way the canvas does.
        val restarted = NoteContentRepository(context, StrokeManager())
        val load = runCatching { restarted.loadNote(noteId, branch) }
        emit(
            "issue129", "step" to "reopened",
            "loadNote" to (load.exceptionOrNull()?.let { "FAILED ${it::class.simpleName}: ${it.message}" } ?: "ok strokes=${load.getOrNull()?.strokes?.size}"),
            "session" to materializeAll(restarted, noteId),
        )
        emit("issue129", "step" to "files", "tree" to fileTree(fileStore.noteDir(noteId)))
    }

    /**
     * Variations on [reproduceIssue129] that the plain sequence does not cover: the canvas keeps one session open
     * throughout, a lasso "move" is remove + add with fresh ids, and the process can die before
     * compaction. Each variant logs where, if anywhere, the note stops loading.
     */
    @Test
    fun reproduceIssue129Variants() = runBlocking {
        for (variant in listOf("open-session", "lasso-move", "no-compact", "double-duplicate", "delete-all-of-copy")) {
            val noteId = newNote()
            val source = pdf(3)
            requireNotNull(repository.importPdf(noteId, branch, Uri.fromFile(source), insertAtPageIndex = 0))
            val pdfPage = repository.loadPageContents(noteId, branch).first()
            draw(noteId, pdfPage, firstId = 1, count = 20, y0 = 40f, dy = 50f)
            val session = repository.openDocumentSession(noteId, branch)
            val outcome = runCatching {
                val manifest = session.manifest(refresh = true)
                val ids = manifest.pages.map { it.pageId }.toSet()
                session.updateDemand(DocumentPageDemand("v", ids, motion = DocumentViewportMotion.PowerSaver, adjacentPageCount = ids.size))
                var copiedId = requireNotNull(repository.copyPage(noteId, branch, pdfPage.pageId, null)).affectedPageId
                if (variant == "double-duplicate") copiedId = requireNotNull(repository.copyPage(noteId, branch, copiedId, null)).affectedPageId
                val loaded = repository.loadNote(noteId, branch)
                val onCopy = loaded.strokes.filter { it.pageId == copiedId }
                val upper = onCopy.filter { strokeManager.toStrokeData(it).points.first().y < 500f }
                val toRemove = if (variant == "delete-all-of-copy") onCopy else upper
                val mutations = mutableListOf(BranchNoteMutation(branch, OpType.REMOVE_MANY, targetIds = toRemove.map { it.id }))
                if (variant == "lasso-move") {
                    val page = loaded.pageContents.first { it.pageId == copiedId }
                    toRemove.forEach { old ->
                        mutations += BranchNoteMutation(branch, OpType.ADD, strokeAt(strokeManager.allocateStrokeId(), page, strokeManager.toStrokeData(old).points.first().y + 200f))
                    }
                }
                repository.appendMutations(noteId, mutations)
                if (variant != "no-compact") runCatching { repository.compact(noteId, branch, emptyList()) }
                // Same session keeps going: re-read every page without restarting.
                session.manifest(refresh = true)
                session.updateDemand(DocumentPageDemand("v", session.manifest().pages.map { it.pageId }.toSet(), motion = DocumentViewportMotion.PowerSaver, adjacentPageCount = 9))
                session.pageStates().entries.joinToString { (id, st) -> "$id=${st::class.simpleName}" }
            }
            session.close()
            val restarted = NoteContentRepository(context, StrokeManager())
            val load = runCatching { restarted.loadNote(noteId, branch) }
            emit(
                "issue129-variant", "variant" to variant,
                "sameSession" to (outcome.exceptionOrNull()?.let { "FAILED ${it::class.simpleName}: ${it.message}" } ?: outcome.getOrNull()),
                "restartLoadNote" to (load.exceptionOrNull()?.let { "FAILED ${it::class.simpleName}: ${it.message}" } ?: "ok strokes=${load.getOrNull()?.strokes?.size}"),
                "restartSession" to materializeAll(restarted, noteId),
            )
        }
    }

    private fun fileTree(dir: File): String =
        dir.walkTopDown().filter { it.isFile }.joinToString(";") { it.relativeTo(dir).path + ":" + it.length() }

    /**
     * Threads the probe stroke ran on (`tid:name`), so a trace can show what they were doing while
     * it wrote.
     */
    private class ProbeThreads {
        val seen: MutableSet<String> = Collections.synchronizedSet(linkedSetOf())
        fun record() {
            seen += "${android.os.Process.myTid()}:${Thread.currentThread().name}"
        }
    }

    /** Events arrive from the operation's and the probe stroke's I/O threads at the same time. */
    private class Recorder(private val probeWriting: ThreadLocal<Boolean>, private val probeThreads: ProbeThreads) : StorageWriteObserver {
        val events: MutableList<StorageWriteEvent> = Collections.synchronizedList(mutableListOf())
        val probeEvents: MutableList<StorageWriteEvent> = Collections.synchronizedList(mutableListOf())
        override fun onEvent(event: StorageWriteEvent) {
            if (probeWriting.get() == true) {
                probeEvents += event
                probeThreads.record()
            } else {
                events += event
            }
        }
    }

    /**
     * Every note-lock hold while an operation runs. The probe stroke's own holds are kept
     * apart and reported in their own columns, so they never change the operation's.
     */
    private class LockRecorder(private val probeWriting: ThreadLocal<Boolean>, private val probeThreads: ProbeThreads) : NoteLockObserver {
        val holds: MutableList<NoteLockHold> = Collections.synchronizedList(mutableListOf())
        val probeHolds: MutableList<NoteLockHold> = Collections.synchronizedList(mutableListOf())
        override fun onReleased(hold: NoteLockHold) {
            if (probeWriting.get() == true) {
                probeHolds += hold
                probeThreads.record()
            } else {
                holds += hold
            }
        }
    }

    private val traceCookie = AtomicInteger()

    /**
     * An async trace section (not tied to a thread, so it survives the coroutine changing threads)
     * around [block]. Nothing is recorded unless a trace is running.
     */
    private inline fun <T> traced(name: String, block: () -> T): T {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return block()
        val cookie = traceCookie.incrementAndGet()
        android.os.Trace.beginAsyncSection(name, cookie)
        try {
            return block()
        } finally {
            android.os.Trace.endAsyncSection(name, cookie)
        }
    }

    private suspend fun measure(
        label: String,
        noteId: Long,
        pages: Int,
        touchedPageIds: Set<Long>,
        allPageIds: List<Long>,
        probePage: PageContentData,
        repeats: Int = 1,
        /** Also writes a stroke while the operation runs, if it runs for more than 8 ms. */
        probeStroke: Boolean = true,
        /** Runs before each round and is not measured. */
        prepare: suspend (Int) -> Unit = {},
        operation: suspend (Int) -> Unit,
    ) {
        repeat(repeats) { round ->
            prepare(round)
            val probeThreads = ProbeThreads()
            val recorder = Recorder(probeWriting, probeThreads)
            val lockRecorder = LockRecorder(probeWriting, probeThreads)
            val section = "$label:$pages:$round"
            StorageWriteProbe.observer = recorder
            NoteLockProbe.observer = lockRecorder
            var opMs = 0.0
            var stallMs = -1.0
            try {
                kotlinx.coroutines.coroutineScope {
                    val job = async(Dispatchers.Default) {
                        val t0 = System.nanoTime()
                        traced("pr8-op:$section") { operation(round) }
                        opMs = (System.nanoTime() - t0) / 1e6
                    }
                    // A stroke written while the operation runs shows how long the note lock blocks ink.
                    if (probeStroke) delay(8)
                    if (probeStroke && job.isActive) {
                        val t0 = System.nanoTime()
                        val probe = strokeAt(nextProbeStrokeId++, probePage, 30f)
                        // The context element follows the call onto whichever IO thread does the write.
                        traced("pr8-probe:$section") {
                            withContext(probeWriting.asContextElement(true)) {
                                repository.appendMutations(noteId, listOf(BranchNoteMutation(branch, OpType.ADD, probe)))
                            }
                        }
                        stallMs = (System.nanoTime() - t0) / 1e6
                    }
                    job.await()
                }
            } finally {
                StorageWriteProbe.observer = null
                NoteLockProbe.observer = null
            }
            val done = recorder.events.toList().filter { it.phase == StorageWritePhase.AFTER && !it.kind.isDeletion }
            val probeWrites = recorder.probeEvents.toList().count { it.phase == StorageWritePhase.AFTER && it.kind.writesFile }
            val untouched = done.count { e ->
                e.kind.writesFile && allPageIds.filter { it !in touchedPageIds }.any { "/pages/$it/" in e.file.path }
            }
            emit(
                "op", "op" to label, "pages" to pages, "round" to round, "ms" to opMs, "concurrentStrokeStallMs" to stallMs,
                "writes" to done.count { it.kind.writesFile }, "bytes" to done.sumOf { it.bytes }, "fsyncs" to done.sumOf { it.fsyncs },
                "untouchedPageShardWrites" to untouched, "probeStrokeWritesExcluded" to probeWrites,
                *lockFields(lockRecorder.holds.toList()),
                *probeLockFields(lockRecorder.probeHolds.toList(), probeThreads.seen.toList()),
            )
        }
    }

    /**
     * How long the operation held the note lock, in total and at most once, how long it
     * waited for it, and which repository methods held it (`name:holds:ms`, longest first).
     */
    private fun lockFields(holds: List<NoteLockHold>): Array<Pair<String, Any?>> {
        val holders = holds.groupBy { "${it.holder}/${it.mode.name.lowercase()}" }
            .map { (name, group) -> Triple(name, group.size, group.sumOf { it.holdNanos } / 1e6) }
            .sortedByDescending { it.third }
            .joinToString(";") { (name, count, ms) -> "$name:$count:${"%.2f".format(java.util.Locale.ROOT, ms)}" }
        return arrayOf(
            "lockHolds" to holds.size,
            "lockHoldMs" to holds.sumOf { it.holdNanos } / 1e6,
            "lockHoldMaxMs" to (holds.maxOfOrNull { it.holdNanos } ?: 0L) / 1e6,
            "lockWaitMs" to holds.sumOf { it.waitNanos } / 1e6,
            "lockHolders" to holders,
        )
    }

    /** The probe stroke's own note-lock wait and hold, and its threads. */
    private fun probeLockFields(holds: List<NoteLockHold>, threads: List<String>): Array<Pair<String, Any?>> = arrayOf(
        "probeLockHolds" to holds.size,
        "probeLockWaitMs" to holds.sumOf { it.waitNanos } / 1e6,
        "probeLockHoldMs" to holds.sumOf { it.holdNanos } / 1e6,
        "probeThreads" to threads.joinToString(";"),
    )

    /** A note of [pageCount] standard pages with 100 strokes each, as both measurements start from. */
    private suspend fun inkNote(pageCount: Int): Pair<Long, List<PageContentData>> {
        val noteId = newNote()
        repeat(pageCount - 1) { repository.addStandardPage(noteId, branch, null) }
        val pages = repository.loadPageContents(noteId, branch)
        pages.forEachIndexed { index, page -> draw(noteId, page, firstId = 1 + index * 1000, count = 100) }
        return noteId to pages
    }

    /** Opens a session, loads [target] and closes it again. */
    private suspend fun loadOnePage(noteId: Long, target: PageContentData, from: NoteContentRepository = repository) {
        val session = from.openDocumentSession(noteId, branch)
        try {
            val loaded = session.updateDemand(
                DocumentPageDemand("baseline", setOf(target.pageId), motion = DocumentViewportMotion.PowerSaver),
            )
            check(loaded.readyPages.any { it.pageId == target.pageId }) { "page ${target.pageId} not loaded" }
        } finally {
            session.close()
        }
    }

    private suspend fun refreshPreview(noteId: Long, what: String) {
        check(repository.refreshPreview(noteId, branch) is NotePreviewGenerationResult.Generated) { "no $what preview" }
    }

    /**
     * Only the three items whose concurrent stroke slowed down under lock contention on a test device,
     * [CONTENTION_ROUNDS] rounds each instead of three,
     * from the same starting note as [measureBaseline] but without the operations between them there.
     * Lines go out as in [measureBaseline]; record a trace around it (run_e2e.py --trace) to see the
     * `pr8-op:` and `pr8-probe:` sections.
     */
    @Test
    fun measurePreviewContention() = runBlocking {
        emit("contention", "rounds" to CONTENTION_ROUNDS)
        for (pageCount in listOf(10, 40)) {
            val (noteId, pages) = inkNote(pageCount)
            val probePage = pages.first()
            val ids = pages.map { it.pageId }
            // A different page each round (4, 5, ... wrapping round): a closed session leaves its pages for reuse.
            measure("session-page-load", noteId, pageCount, emptySet(), ids, probePage, repeats = CONTENTION_ROUNDS) { r ->
                loadOnePage(noteId, pages[(4 + r) % pageCount])
            }
            measure("refresh-preview-ink", noteId, pageCount, emptySet(), ids, probePage, repeats = CONTENTION_ROUNDS) {
                refreshPreview(noteId, "ink")
            }
            repository.importPdf(noteId, branch, Uri.fromFile(pdf(20)), insertAtPageIndex = 0)
            measure("refresh-preview-pdf", noteId, pageCount, emptySet(), ids, probePage, repeats = CONTENTION_ROUNDS) {
                refreshPreview(noteId, "PDF")
            }
        }
    }

    /** Compaction with new strokes on every page, so that each round folds every page's log. */
    @Test
    fun measureCompaction() = runBlocking {
        for (pageCount in listOf(10, 40)) {
            val (noteId, pages) = inkNote(pageCount)
            val ids = pages.map { it.pageId }
            measure(
                "compact-all-pages", noteId, pageCount, ids.toSet(), ids, pages.first(), repeats = COMPACTION_ROUNDS,
                prepare = { round ->
                    pages.forEachIndexed { index, page -> draw(noteId, page, firstId = 501 + index * 1000 + round * 5, count = 5) }
                },
            ) {
                repository.compact(noteId, branch, emptyList())
            }
        }
    }

    /**
     * What a stroke batch costs on a note with 10 000 strokes (all in the manifest's stroke index),
     * and what loading a page costs with no commits since the last compaction and with 1000. Each load
     * opens the note in a new repository, which has read nothing yet, and no probe stroke adds a commit.
     */
    @Test
    fun measureStrokeBatches() = runBlocking {
        val (noteId, pages) = inkNote(10)
        pages.forEachIndexed { index, page -> draw(noteId, page, firstId = 101 + index * 1000, count = 900, dy = 1f) }
        val ids = pages.map { it.pageId }
        val last = pages.last()
        fun strokes(firstId: Int, count: Int) = (0 until count).map {
            BranchNoteMutation(branch, OpType.ADD, strokeAt(firstId + it, last, 60f + it))
        }
        suspend fun loadPages(label: String) {
            lateinit var opened: NoteContentRepository
            measure(
                label, noteId, pages.size, emptySet(), ids, last, repeats = pages.size - 1, probeStroke = false,
                prepare = { opened = NoteContentRepository(context, StrokeManager()) },
            ) { r -> loadOnePage(noteId, pages[r], opened) }
        }

        repository.compact(noteId, branch, emptyList())
        loadPages("cold-page-load-0-commits")
        measure("stroke-batch-10-of-10000", noteId, pages.size, setOf(last.pageId), ids, last, repeats = STROKE_BATCH_ROUNDS) { r ->
            repository.appendMutations(noteId, strokes(500_000 + r * 100, 10))
        }
        repository.compact(noteId, branch, emptyList())
        repeat(1000) { repository.appendMutations(noteId, strokes(600_000 + it, 1)) }
        loadPages("cold-page-load-1000-commits")
    }

    @Test
    fun measureBaseline() = runBlocking {
        for (pageCount in listOf(10, 40)) {
            val (noteId, pages) = inkNote(pageCount)
            val probePage = pages.first()
            val ids = pages.map { it.pageId }
            suspend fun current() = repository.loadPageContents(noteId, branch)

            measure("stroke-batch-10", noteId, pageCount, setOf(pages[2].pageId), ids, probePage, repeats = 5) { r ->
                repository.appendMutations(noteId, (0 until 10).map {
                    BranchNoteMutation(branch, OpType.ADD, strokeAt(500_000 + r * 100 + it, pages[2], 60f + it))
                })
            }
            var inserted = 0L
            measure("insert-page", noteId, pageCount, emptySet(), ids, probePage, repeats = 3) {
                inserted = requireNotNull(repository.addStandardPage(noteId, branch, pageCount / 2).affectedPageId)
            }
            measure("move-page", noteId, pageCount, setOf(pages[0].pageId, pages[pageCount - 1].pageId), ids, probePage, repeats = 3) { r ->
                repository.movePage(noteId, branch, pages[0].pageId, if (r % 2 == 0) pageCount - 1 else 0)
            }
            val copies = mutableListOf<Long>()
            measure("copy-page", noteId, pageCount, setOf(pages[3].pageId), ids, probePage, repeats = 3) {
                copies += requireNotNull(repository.copyPage(noteId, branch, pages[3].pageId, null)).affectedPageId
            }
            // Three rounds instead of one, so the median means something.
            measure("delete-page", noteId, pageCount, copies.toSet(), ids, probePage, repeats = 3) { r ->
                repository.deletePage(noteId, branch, copies[r])
            }
            measure("reload-note-after-op", noteId, pageCount, emptySet(), ids, probePage, repeats = 3) {
                repository.loadNote(noteId, branch)
            }
            // The holds that build native ink or a preview under the lock on main.
            measure("session-page-load", noteId, pageCount, emptySet(), ids, probePage, repeats = 3) { r ->
                // A different page each round: a closed session leaves its pages for reuse.
                loadOnePage(noteId, pages[4 + r])
            }
            measure("refresh-preview-ink", noteId, pageCount, emptySet(), ids, probePage, repeats = 3) {
                refreshPreview(noteId, "ink")
            }
            measure("math-save-with-preview", noteId, pageCount, emptySet(), ids, probePage, repeats = 3) { r ->
                repository.saveMathWidgets(noteId, branch, 0, listOf(mathWidgetOn(pages[0], 700_000L + r)))
            }
            // As the canvas saves math: the pages whose math changed, with every widget it has loaded
            // (here one more on another page, which the save leaves alone).
            measure("math-save-pages", noteId, pageCount, setOf(pages[0].pageId), ids, probePage, repeats = 3) { r ->
                repository.saveMathWidgetsForPages(
                    noteId, branch, setOf(pages[0].pageId),
                    listOf(mathWidgetOn(pages[0], 710_000L + r), mathWidgetOn(pages[1], 720_000L)),
                )
            }
            measure("compact-with-preview", noteId, pageCount, emptySet(), ids, probePage, repeats = 3) {
                repository.compact(noteId, branch, emptyList())
            }
            // Math on every page; then a new process opens the note: the math ID reservation reads each branch's math once.
            repository.saveMathWidgetsForPages(noteId, branch, ids.toSet(), pages.mapIndexed { index, page -> mathWidgetOn(page, 730_000L + index) })
            measure("first-open", noteId, pageCount, emptySet(), ids, probePage, repeats = 3) {
                val session = NoteContentRepository(context, StrokeManager()).openDocumentSession(noteId, branch)
                try {
                    session.manifest(refresh = true)
                } finally {
                    session.close()
                }
            }
            // A branch copy, then its first full load (which used to include its migration to the page store).
            val branchCopies = mutableListOf<String>()
            measure("duplicate-branch", noteId, pageCount, emptySet(), ids, probePage, repeats = 3) { r ->
                branchCopies += repository.duplicateNoteBranch(noteId, branch, "copy $r").branchId
            }
            repository.setActiveNoteBranch(noteId, branch)
            measure("open-copied-branch", noteId, pageCount, emptySet(), ids, probePage, repeats = 3) { r ->
                repository.loadNote(noteId, branchCopies[r])
            }
            // Gone again, so the copies do not change the later measurements (a note copy copies every branch).
            branchCopies.forEach { repository.deleteNoteBranch(noteId, it) }
            repository.setActiveNoteBranch(noteId, branch)
            for (pdfPages in listOf(20, 100)) {
                val source = pdf(pdfPages)
                measure("import-pdf-$pdfPages", noteId, pageCount, emptySet(), ids, probePage, repeats = 1) {
                    repository.importPdf(noteId, branch, Uri.fromFile(source), insertAtPageIndex = 0)
                }
                // Drop the imported pages again so the next size starts from the same page count.
                val extra = current().filter { it.pageKind == NotePageKind.PDF }.map { it.pageId }
                extra.forEach { repository.deletePage(noteId, branch, it) }
            }
            val png = File(context.cacheDir, "baseline.png").also { file ->
                val bitmap = Bitmap.createBitmap(2000, 2000, Bitmap.Config.ARGB_8888).also { it.eraseColor(0xFF3366CC.toInt()) }
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            measure("import-image", noteId, pageCount, setOf(pages[1].pageId), ids, probePage, repeats = 3) {
                repository.importImage(noteId, branch, Uri.fromFile(png), 1, 794f, 1123f, pageId = pages[1].pageId)
            }
            measure("paste-image-webp", noteId, pageCount, setOf(pages[1].pageId), ids, probePage, repeats = 3) {
                repository.importImage(
                    noteId, branch, Uri.fromFile(png), 1, 794f, 1123f, pageId = pages[1].pageId,
                    assetPolicy = ImageImportAssetPolicy.CLIPBOARD_LOSSLESS_WEBP,
                )
            }
            // A PDF first page; the preview renders it with Pdfium.
            repository.importPdf(noteId, branch, Uri.fromFile(pdf(20)), insertAtPageIndex = 0)
            measure("refresh-preview-pdf", noteId, pageCount, emptySet(), ids, probePage, repeats = 3) {
                refreshPreview(noteId, "PDF")
            }
            current().filter { it.pageKind == NotePageKind.PDF }.map { it.pageId }.forEach { repository.deletePage(noteId, branch, it) }
            // A large source shows whether the copy holds the note lock.
            val large = largePdf(100, LARGE_PDF_BYTES)
            emit("fixture", "name" to "import-pdf-large", "bytes" to large.length())
            measure("import-pdf-large", noteId, pageCount, emptySet(), ids, probePage, repeats = 1) {
                repository.importPdf(noteId, branch, Uri.fromFile(large), insertAtPageIndex = 0)
            }
            current().filter { it.pageKind == NotePageKind.PDF }.map { it.pageId }.forEach { repository.deletePage(noteId, branch, it) }
            // The library flow on a note just created, as LibraryPdfImportCoordinator runs it.
            val libraryGateway = com.lavacrafter.notes.library.DocumentLibraryPdfImportGateway(
                branchGateway = repository,
                assetImportService = repository,
                pageOperations = repository,
                previewOperations = repository,
            )
            val librarySource = pdf(20)
            // Offset by index: three nanoTime() calls in a row can return the same value on some devices.
            val libraryNotes = List(3) { index -> (System.nanoTime() + index) and Long.MAX_VALUE }.onEach { noteIds += it }
            // As LibraryRepository.createNote does before the import: one blank page 0 (outside the timing).
            libraryNotes.forEach { PageMetadataStore(fileStore).initializeNote(it, NotePageDefaults()) }
            measure("library-import-pdf", noteId, pageCount, emptySet(), ids, probePage, repeats = 3) { r ->
                val created = libraryNotes[r]
                val createdBranch = requireNotNull(libraryGateway.activeBranchId(created))
                requireNotNull(libraryGateway.importPdf(created, createdBranch, Uri.fromFile(librarySource)))
            }
            // A backup or a note copy holds the note's lock only for the capture. Keep a
            // 100-page PDF in the note so its largest file is an asset.
            repository.importPdf(noteId, branch, Uri.fromFile(pdf(100)), insertAtPageIndex = null)
            val captureIds = current().map { it.pageId }
            measure("capture-note", noteId, pageCount, emptySet(), captureIds, probePage, repeats = 3) {
                repository.readFrozenNoteFiles(noteId) { }
            }
            measure("capture-and-pack", noteId, pageCount, emptySet(), captureIds, probePage, repeats = 3) {
                repository.readFrozenNoteFiles(noteId) { frozen ->
                    val sink = object : java.io.OutputStream() {
                        override fun write(b: Int) = Unit
                        override fun write(b: ByteArray, off: Int, len: Int) = Unit
                    }
                    frozen.entries.filterNot { it is FrozenNoteFiles.Entry.EmptyDirectory }
                        .forEach { entry -> frozen.open(entry).use { it.copyTo(sink) } }
                }
            }
            measure("copy-note", noteId, pageCount, emptySet(), captureIds, probePage, repeats = 3) {
                val target = System.nanoTime() and Long.MAX_VALUE
                noteIds += target
                repository.copyNoteFilesTo(noteId, fileStore.noteDir(target))
            }
            // Saves that ran a full asset scan on main. The note holds a 100-page
            // PDF and six images by now. Inputs are read before the timed block: the first window
            // loaded the note inside it, and that load (190/515 ms) hid the scan.
            val imagePage = setOf(pages[1].pageId)
            val images = repository.loadNote(noteId, branch).imageObjects
            measure("move-image", noteId, pageCount, imagePage, captureIds, probePage, repeats = 3) { r ->
                repository.saveImageObjectsForPages(
                    noteId, branch, imagePage,
                    images.map { if (it.pageId == pages[1].pageId) it.copy(xOnPage = it.xOnPage + 1f + r) else it },
                )
            }
            val victims = images.filter { it.pageId == pages[1].pageId }.takeLast(3).map { it.id }
            check(victims.size == 3) { "expected six images on page 1, found ${images.count { it.pageId == pages[1].pageId }}" }
            measure("delete-image", noteId, pageCount, imagePage, captureIds, probePage, repeats = 3) { r ->
                val gone = victims.take(r + 1).toSet()
                repository.saveImageObjectsForPages(noteId, branch, imagePage, images.filterNot { it.id in gone })
            }
            val contents = current()
            measure("save-page-contents", noteId, pageCount, emptySet(), captureIds, probePage, repeats = 3) {
                repository.savePageContents(noteId, branch, contents)
            }
            // The scan those saves no longer run, now done once when the note unloads.
            fileStore.assetGcPendingFile(noteId).createNewFile()
            measure("asset-gc-on-unload", noteId, pageCount, emptySet(), captureIds, probePage, repeats = 1) {
                check(repository.runPendingAssetGc(noteId)?.skippedReason == null) { "asset GC did not run" }
            }
            emit("note-size", "pages" to pageCount, "bytes" to fileStore.noteDir(noteId).walkTopDown().filter { it.isFile }.sumOf { it.length() })
        }
    }

    /**
     * Restoring a library from a ZIP: the total time, and the longest a small library write waits
     * meanwhile (a restore's Room transaction keeps every other write out). Then copying one restored
     * note through the library. The archive holds [RESTORE_NOTES] copies of a 40-page ink note; each
     * round restores it into its own notes root and database file under `files/restore-bench/`, so
     * the app's notes are not touched. Uses only APIs that main has too, for a comparison run.
     */
    @Test
    fun measureRestore() = runBlocking {
        val (sourceNoteId, _) = inkNote(40)
        val work = File(context.filesDir, "restore-bench").apply { deleteRecursively(); mkdirs() }
        val bootstrap = object : androidx.room.RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                com.lavacrafter.notes.data.tasks.TaskSchema.initialize(db)
            }
        }
        fun database(name: String) = androidx.room.Room.databaseBuilder(context, AppDatabase::class.java, File(work, name).path)
            .addCallback(bootstrap).build()
        try {
            val sourceRoot = File(work, "source")
            val sourceFiles = NoteContentFileStore(context, sourceRoot)
            val sourceDb = database("source.db")
            val archive = File(work, "library.zip")
            try {
                repeat(RESTORE_NOTES) { index ->
                    val id = sourceDb.noteDao().insertNote(NoteEntity(title = "Restore $index", folderId = null))
                    fileStore.noteDir(sourceNoteId).copyRecursively(sourceFiles.noteDir(id))
                }
                archive.outputStream().use { com.lavacrafter.notes.data.backup.NoteLibraryBackupService(context, sourceDb, sourceFiles).exportTo(it) }
            } finally {
                sourceDb.close()
            }
            val sourceFileCount = sourceRoot.walkTopDown().count { it.isFile }
            repeat(3) { round ->
                val targetRoot = File(work, "target-$round")
                val targetFiles = NoteContentFileStore(context, targetRoot)
                val targetDb = database("target-$round.db")
                try {
                    var restoreMs = 0.0
                    val writeWaits = Collections.synchronizedList(mutableListOf<Double>())
                    kotlinx.coroutines.coroutineScope {
                        val restore = async(Dispatchers.IO) {
                            val t0 = System.nanoTime()
                            archive.inputStream().use { com.lavacrafter.notes.data.backup.NoteLibraryBackupService(context, targetDb, targetFiles).importFrom(it) }
                            restoreMs = (System.nanoTime() - t0) / 1e6
                        }
                        // What a user renaming a folder meanwhile would wait for.
                        launch(Dispatchers.IO) {
                            var n = 0
                            while (restore.isActive) {
                                val t0 = System.nanoTime()
                                targetDb.noteDao().insertFolder(FolderEntity(name = "w${n++}"))
                                writeWaits += (System.nanoTime() - t0) / 1e6
                                delay(10)
                            }
                        }
                        restore.await()
                    }
                    emit(
                        "op", "op" to "restore-library", "pages" to 40, "round" to round, "ms" to restoreMs,
                        "notes" to RESTORE_NOTES, "files" to sourceFileCount, "archiveBytes" to archive.length(),
                        "concurrentWriteMaxMs" to (writeWaits.maxOrNull() ?: 0.0), "concurrentWrites" to writeWaits.size,
                    )
                    val note = targetDb.noteDao().getAllNotesSnapshot().first { it.title.startsWith("Restore") }
                    val library = com.lavacrafter.notes.library.LibraryRepository(
                        targetDb.noteDao(), targetFiles, AppPreferences(context), targetDb,
                        com.lavacrafter.notes.data.tasks.TaskTargetLifecycle(targetDb),
                    )
                    val t0 = System.nanoTime()
                    library.duplicateNote(note)
                    emit("op", "op" to "library-copy-note", "pages" to 40, "round" to round, "ms" to (System.nanoTime() - t0) / 1e6)
                } finally {
                    targetDb.close()
                }
            }
        } finally {
            work.deleteRecursively()
        }
    }

    /**
     * Listing a note's sync objects: every page read, then nothing changed (in a new process, which
     * compares fingerprints, and in the same one), then one page changed. The large note has ink on
     * every tenth page, the others were never written to.
     */
    @Test
    fun measureNoteObjectScan() = runBlocking {
        for ((pageCount, inkEvery) in listOf(40 to 1, 1000 to 10)) {
            val noteId = newNote()
            repeat(pageCount - 1) { repository.addStandardPage(noteId, branch, null) }
            val pages = repository.loadPageContents(noteId, branch)
            val inked = pages.filterIndexed { index, _ -> index % inkEvery == 0 }
            inked.forEachIndexed { index, page -> draw(noteId, page, firstId = 1 + index * 1000, count = 100) }
            val ids = pages.map { it.pageId }
            val uuid = java.util.UUID.randomUUID().toString()
            // A page is only cached once its files are two seconds old.
            suspend fun settle() = delay(2_500)
            fun newProcess() = NoteContentRepository(context, StrokeManager())
            suspend fun scan(from: NoteContentRepository) {
                val scan = from.scanNoteObjects(noteId, uuid)
                check(scan.problems.isEmpty()) { "scan left out ${scan.problems}" }
            }
            var scanning = repository
            settle()
            try {
                measure(
                    "scan-objects-first", noteId, pageCount, emptySet(), ids, pages.first(), repeats = 3,
                    prepare = {
                        repository.retainNoteObjectCaches(emptySet())
                        scanning = newProcess()
                    },
                ) { scan(scanning) }
                // The strokes drawn meanwhile are on the first page; this scan caches it.
                settle()
                scan(newProcess())
                measure(
                    "scan-objects-unchanged", noteId, pageCount, emptySet(), ids, pages.first(), repeats = 3,
                    probeStroke = false, prepare = { scanning = newProcess() },
                ) { scan(scanning) }
                measure("scan-objects-same-process", noteId, pageCount, emptySet(), ids, pages.first(), repeats = 3, probeStroke = false) {
                    scan(scanning)
                }
                measure(
                    "scan-objects-one-page", noteId, pageCount, emptySet(), ids, pages.first(), repeats = 3,
                    probeStroke = false,
                    prepare = { round ->
                        draw(noteId, inked[1], firstId = 800_001 + round, count = 1)
                        settle()
                        scanning = newProcess()
                    },
                ) { scan(scanning) }
            } finally {
                repository.retainNoteObjectCaches(emptySet())
            }
        }
    }

    private companion object {
        const val TAG = "STORAGE_BASELINE"
        const val LOG_CHUNK = 3000
        const val LARGE_PDF_BYTES = 64L * 1024 * 1024

        /** Rounds per item in [measurePreviewContention]: three left one normal round in three on a test device. */
        const val CONTENTION_ROUNDS = 10
        const val COMPACTION_ROUNDS = 10
        const val STROKE_BATCH_ROUNDS = 20
        const val RESTORE_NOTES = 20
    }
}
