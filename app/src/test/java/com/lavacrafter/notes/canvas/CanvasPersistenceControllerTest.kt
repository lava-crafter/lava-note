package com.lavacrafter.notes.canvas

import android.graphics.Color
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.NoteLoadResult
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.ToolType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasPersistenceControllerTest {
    @Test
    fun appendMutationsAreBatchedIntoSingleRepositoryWrite() {
        val dispatcher = FakePersistenceCallbackDispatcher()
        val repository = RecordingDocumentSource()
        val controller = controller(
            contentRepository = repository,
            callbackDispatcher = dispatcher,
        )

        controller.persistStrokeAdded("main", testStroke(1))
        controller.persistStrokeAdded("main", testStroke(2))
        dispatcher.advanceBy(48L)
        runBlocking { controller.flush().join() }

        assertEquals(1, repository.appendMutationCalls.size)
        assertEquals(listOf(1, 2), repository.appendMutationCalls.single().mapNotNull { it.stroke?.id })
    }

    @Test
    fun autoCompactionWaitsUntilRealtimeInputEndsAndIdleDelayPasses() {
        val dispatcher = FakePersistenceCallbackDispatcher()
        val repository = RecordingDocumentSource()
        val controller = controller(
            contentRepository = repository,
            callbackDispatcher = dispatcher,
        )

        controller.onRealtimeInputStarted()
        controller.setPendingOperationCount(50)
        dispatcher.advanceBy(1_000L)
        runBlocking { controller.flush().join() }

        assertEquals(0, repository.compactCalls.size)

        controller.onRealtimeInputEnded()
        dispatcher.advanceBy(191L)
        runBlocking { controller.flush().join() }
        assertEquals(0, repository.compactCalls.size)

        dispatcher.advanceBy(1L)
        runBlocking { controller.flush().join() }

        assertEquals(1, repository.compactCalls.size)
        assertEquals(0, controller.pendingOperationCount.get())
    }

    @Test
    fun compactNowFlushesBufferedMutationsBeforeSnapshotCompaction() {
        val dispatcher = FakePersistenceCallbackDispatcher()
        val repository = RecordingDocumentSource()
        val controller = controller(
            contentRepository = repository,
            callbackDispatcher = dispatcher,
        )

        controller.persistStrokeAdded("main", testStroke(7))
        runBlocking {
            controller.compactNow()?.join()
            controller.flush().join()
        }

        assertEquals(listOf("append:1", "compact:0"), repository.events)
        assertTrue(repository.appendMutationCalls.single().single().stroke?.id == 7)
    }

    @Test
    fun compactNowDefersWhileAndroidxStrokeIsActive() {
        val dispatcher = FakePersistenceCallbackDispatcher()
        val repository = RecordingDocumentSource()
        var finishCalls = 0
        val controller = CanvasPersistenceController(
            noteId = 1L,
            persistenceScope = CoroutineScope(Dispatchers.Unconfined + Job()),
            contentRepository = repository,
            onPreviewPathUpdated = {},
            currentBranchId = { "main" },
            currentActiveStrokeId = { 42 },
            finishActiveStrokeForCompaction = {
                finishCalls += 1
                null
            },
            snapshotCurrentStrokes = { emptyList() },
            callbackDispatcher = dispatcher,
            clock = dispatcher::currentTimeMillis,
        )

        val job = controller.compactNow()

        assertEquals(null, job)
        assertEquals(0, finishCalls)
        assertTrue(repository.compactCalls.isEmpty())
    }

    private fun controller(
        contentRepository: DocumentSource,
        callbackDispatcher: FakePersistenceCallbackDispatcher,
    ): CanvasPersistenceController {
        return CanvasPersistenceController(
            noteId = 1L,
            persistenceScope = CoroutineScope(Dispatchers.Unconfined + Job()),
            contentRepository = contentRepository,
            onPreviewPathUpdated = {},
            currentBranchId = { "main" },
            currentActiveStrokeId = { null },
            finishActiveStrokeForCompaction = { null },
            snapshotCurrentStrokes = { emptyList() },
            callbackDispatcher = callbackDispatcher,
            clock = callbackDispatcher::currentTimeMillis,
        )
    }

    private fun testStroke(id: Int): Stroke {
        return Stroke(
            id = id,
            brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            points = listOf(StrokePoint(x = id.toFloat(), y = id.toFloat(), pressure = 1f, elapsedTimeMillis = 0L)),
            pageIndex = 0,
        )
    }

    private class RecordingDocumentSource : DocumentSource {
        val appendMutationCalls = mutableListOf<List<BranchNoteMutation>>()
        val compactCalls = mutableListOf<Pair<String, List<Stroke>>>()
        val events = mutableListOf<String>()

        override suspend fun loadNote(noteId: Long): NoteLoadResult = throw UnsupportedOperationException()

        override suspend fun loadPage(noteId: Long, pageIndex: Int): DocumentPageSnapshot = throw UnsupportedOperationException()

        override suspend fun saveMathWidgets(noteId: Long, pageIndex: Int, widgets: List<MathWidget>): String? = null

        override suspend fun appendAdd(noteId: Long, stroke: Stroke) = Unit

        override suspend fun appendMutations(noteId: Long, mutations: List<BranchNoteMutation>) {
            appendMutationCalls += mutations
            events += "append:${mutations.size}"
        }

        override suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>) = Unit

        override suspend fun appendClear(noteId: Long) = Unit

        override suspend fun compact(noteId: Long, strokes: List<Stroke>): String? = null

        override suspend fun compact(noteId: Long, branchId: String, strokes: List<Stroke>): String? {
            compactCalls += branchId to strokes
            events += "compact:${strokes.size}"
            return null
        }

        override fun deleteNoteFiles(noteId: Long) = Unit

        override fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long) = Unit
    }

    private class FakePersistenceCallbackDispatcher : PersistenceCallbackDispatcher {
        private data class ScheduledTask(
            val runnable: Runnable,
            val dueAtMs: Long,
        )

        private val scheduledTasks = mutableListOf<ScheduledTask>()
        private var nowMs: Long = 0L

        override fun postDelayed(runnable: Runnable, delayMs: Long) {
            scheduledTasks += ScheduledTask(runnable = runnable, dueAtMs = nowMs + delayMs)
        }

        override fun removeCallbacks(runnable: Runnable) {
            scheduledTasks.removeAll { it.runnable == runnable }
        }

        fun advanceBy(delayMs: Long) {
            val targetTimeMs = nowMs + delayMs
            while (true) {
                val nextTask = scheduledTasks.minByOrNull { it.dueAtMs } ?: break
                if (nextTask.dueAtMs > targetTimeMs) {
                    break
                }
                scheduledTasks.remove(nextTask)
                nowMs = nextTask.dueAtMs
                nextTask.runnable.run()
            }
            nowMs = targetTimeMs
        }

        fun currentTimeMillis(): Long = nowMs
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(clazz) as T
    }
}
