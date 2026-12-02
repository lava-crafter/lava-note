// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock

/** Read-only, version-specific diagnostic. Never owns or releases an SDK resource. */
internal class ProfileInkGraphicsRetirementProbe(
    private val capacity: Int = 256,
    private val weak: (Any) -> WeakReference<Any> = { WeakReference(it) },
    private val closed: (Any) -> Boolean = ::readClosedWithoutWaiting,
    private val rendererReader: (Any) -> List<Any> = ::rendererPair,
) {
    private data class Sample(val cycle: Int, val resource: WeakReference<Any>, var closeObserved: Boolean = false)
    private val samples = mutableListOf<Sample>()
    private val captures = linkedMapOf<Int, Map<String, Any?>>()
    private var overflow = false
    private var readErrors = 0

    init { require(capacity in 1..4096) }

    fun observe(cycle: Int, resources: List<Any>) {
        require(cycle in -2..29)
        resources.forEach { resource ->
            if (samples.any { it.resource.get() === resource }) return@forEach
            if (samples.size == capacity) { overflow = true; return@forEach }
            samples += Sample(cycle, weak(resource))
        }
    }

    fun capture(cycle: Int, views: List<Any>, expectedViews: Int, traversalComplete: Boolean) {
        require(cycle in -2..29)
        require(expectedViews in 1..3)
        val errors = mutableListOf<String>()
        var count = 0
        views.forEach { view ->
            try {
                val resources = rendererReader(view)
                require(resources.size == 2 && resources[0] !== resources[1])
                observe(cycle, resources)
                count += resources.size
            } catch (error: Exception) {
                errors += error.javaClass.simpleName
            }
        }
        captures[cycle] = mapOf("cycle" to cycle, "viewCount" to views.size, "expectedViews" to expectedViews,
            "observedRendererCount" to count, "traversalComplete" to traversalComplete,
            "supported" to (traversalComplete && views.size == expectedViews && count == expectedViews * 2 && errors.isEmpty()),
            "errorCount" to errors.size, "errors" to errors.take(4))
    }

    fun snapshot(cycle: Int): Map<String, Any?> {
        require(cycle in -2..29)
        val byCycle = samples.groupBy { it.cycle }.map { (allocatedCycle, selected) ->
            var open = 0
            var clearedUnknown = 0
            var errors = 0
            selected.forEach { sample ->
                if (!sample.closeObserved) {
                    val resource = sample.resource.get()
                    if (resource == null) clearedUnknown++ else try {
                        if (closed(resource)) sample.closeObserved = true else open++
                    } catch (_: Exception) { errors++; readErrors++ }
                }
            }
            mapOf("allocatedCycle" to allocatedCycle, "observedCount" to selected.size,
                "closeObservedCount" to selected.count { it.closeObserved }, "reachableOpenCount" to open,
                "clearedWithoutCloseObservationCount" to clearedUnknown, "readErrorCount" to errors)
        }
        return mapOf("scope" to "opt-in-weak-current-pair-before-close-isClosed;not-all-gpu-resources-or-physical-release-proof",
            "currentCycle" to cycle, "capacity" to capacity, "overflow" to overflow,
            "readErrorCount" to readErrors, "capture" to captures[cycle],
            "earlierReachableOpenCount" to byCycle.filter { (it["allocatedCycle"] as Int) < cycle }.sumOf { it["reachableOpenCount"] as Int },
            "totalCloseObservedCount" to samples.count { it.closeObserved },
            "totalClearedWithoutCloseObservationCount" to byCycle.sumOf { it["clearedWithoutCloseObservationCount"] as Int },
            "firstEarlierOpenCycles" to byCycle.filter { (it["allocatedCycle"] as Int) < cycle && (it["reachableOpenCount"] as Int) > 0 }
                .map { it["allocatedCycle"] }.take(8),
            "captures" to captures.values.toList(), "byCycle" to byCycle)
    }

    companion object {
        private fun field(owner: Any, name: String): Any = owner.javaClass.getDeclaredField(name).let {
            it.isAccessible = true
            requireNotNull(it.get(owner)) { "Uninitialized SDK field: $name" }
        }

        internal fun readWithNoWait(lock: ReentrantLock, read: () -> Boolean): Boolean {
            check(lock.tryLock()) { "SDK renderer state is busy; not waiting for a GPU fence" }
            return try { read() } finally { lock.unlock() }
        }

        // graphics-core 1.0.4 V34 isClosed() takes mPool.mLock. Its close()
        // can hold this lock while awaiting a release fence. Acquire it with
        // tryLock first, so the public getter's reentrant acquisition cannot wait.
        private fun readClosedWithoutWaiting(renderer: Any): Boolean {
            val impl = field(renderer, "mImpl")
            require(impl.javaClass.name == "androidx.graphics.CanvasBufferedRendererV34")
            val pool = field(impl, "mPool")
            val lock = field(pool, "mLock") as ReentrantLock
            return readWithNoWait(lock) { renderer.javaClass.getMethod("isClosed").invoke(renderer) as Boolean }
        }

        // Ink 1.1.0-alpha06 through alpha10 API33+ only. Unsupported layouts fail closed, no fallback mutation.
        internal fun rendererPair(view: Any): List<Any> {
            require(view.javaClass.name == "androidx.ink.authoring.InProgressStrokesView")
            val shapes = field(view, "inProgressShapesView")
            val state = field(shapes, "initializedState")
            val helper = field(state, "renderHelper")
            require(helper.javaClass.name == "androidx.ink.authoring.internal.CanvasInProgressStrokesRenderHelperV33")
            val viewport = field(helper, "currentViewport")
            val buffers = requireNotNull((field(viewport, "buffersState") as AtomicReference<*>).get())
            return listOf(field(field(buffers, "active"), "renderer"), field(field(buffers, "inactive"), "renderer"))
                .also { pair -> require(pair.all { it.javaClass.name == "androidx.graphics.CanvasBufferedRenderer" }) }
        }
    }
}
