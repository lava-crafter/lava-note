package com.lavacrafter.notes.ink

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher

/** Deterministically holds raster work before coroutine entry, including cancellation races. */
internal class QueuedRasterTestDispatcher : CoroutineDispatcher() {
    private val tasks = ArrayDeque<Runnable>()
    override fun dispatch(context: CoroutineContext, block: Runnable) { tasks.addLast(block) }
    fun runAll() { while (tasks.isNotEmpty()) tasks.removeFirst().run() }
}
