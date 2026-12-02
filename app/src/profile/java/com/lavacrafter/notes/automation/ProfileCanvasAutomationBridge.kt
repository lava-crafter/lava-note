// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import java.util.concurrent.ConcurrentHashMap

/** In-process profile driver registry. No debug diagnostics or instrumentation are involved. */
internal object ProfileCanvasAutomationBridge {
    const val enabled = true
    private val sessions = ConcurrentHashMap<String, ProfileCanvasAutomationSession>()
    private val branchLoads = ProfileBranchLoadProbe(android.os.SystemClock::elapsedRealtimeNanos)
    @Volatile private var lifecycleReferences: ProfileLifecycleReferenceProbe? = null
    @Volatile private var sdkBufferReferences: ProfileSdkBufferReferenceProbe? = null
    @Volatile private var sdkNativePointers: ProfileSdkNativePointerProbe? = null
    private var sdkNativePointerObserver: ProfileSdkNativePointerObserver? = null
    private val inkCreations = java.util.concurrent.atomic.AtomicLong()
    private val inkCreationCallers = linkedMapOf<String, Long>()
    private val persistenceJobs = java.util.concurrent.atomic.AtomicInteger()
    private val persistenceOutcomes = ProfilePersistenceOutcomeProbe()
    fun persistenceWorkFailed() = persistenceOutcomes.failed()
    fun persistenceOutcomeSnapshot(): Map<String, Long> = persistenceOutcomes.snapshot()
    fun observePersistenceJob(job: kotlinx.coroutines.Job) {
        com.lavacrafter.notes.performance.StartupStateObservation.observer?.event("persistence-job")
        persistenceJobs.incrementAndGet()
        persistenceOutcomes.observe(job) {
            persistenceJobs.decrementAndGet()
        }
    }
    fun pendingPersistenceJobs(): Int = persistenceJobs.get()

    fun enableLifecycleReferenceDiagnostics(includeSdkBufferSamples: Boolean = false,
        includeSdkNativePointerCallbacks: Boolean = false) {
        check(sdkNativePointerObserver == null) { "SDK native pointer observer already installed" }
        if (includeSdkNativePointerCallbacks) {
            val nativePointers = ProfileSdkNativePointerProbe()
            nativePointers.enter(-3, "before-memory-cycles")
            sdkNativePointerObserver = ProfileSdkNativePointerObserver.install(nativePointers)
            sdkNativePointers = nativePointers
        }
        inkCreations.set(0)
        synchronized(inkCreationCallers) { inkCreationCallers.clear() }
        // 043/044 did not support this owner hypothesis. Further diagnostics do
        // not silently expunge SDK keys while observing natural close frames.
        sdkBufferReferences = if (includeSdkBufferSamples) ProfileSdkBufferReferenceProbe() else null
        lifecycleReferences = ProfileLifecycleReferenceProbe(capacity = 4096)
    }
    fun lifecycleReferenceWindow(cycle: Int, stage: String) {
        lifecycleReferences?.setWindow(cycle.toLong(), stage)
        sdkNativePointers?.enter(cycle, stage)
    }
    fun observeLifecycleReference(kind: String, value: Any) { lifecycleReferences?.track(kind, value) }
    fun observeInkReference(value: Any) {
        val probe = lifecycleReferences ?: return
        // Bounded weak samples, not a native allocation/release census.
        if (inkCreations.incrementAndGet() % 256L == 0L) {
            probe.track("ink-stroke", value)
            val caller = Thread.currentThread().stackTrace.asSequence()
                .filter { it.className.startsWith("com.lavacrafter.notes.") &&
                    !it.className.startsWith("com.lavacrafter.notes.manager.StrokeManager") &&
                    !it.className.startsWith("com.lavacrafter.notes.automation.ProfileCanvasAutomationBridge") }
                .take(5).joinToString(" > ") { "${it.className}.${it.methodName}:${it.lineNumber}" }
            synchronized(inkCreationCallers) {
                val key = if (caller in inkCreationCallers || inkCreationCallers.size < 24) caller else "other-caller-capacity-overflow"
                inkCreationCallers[key] = (inkCreationCallers[key] ?: 0L) + 1L
            }
        }
    }
    fun lifecycleReferenceSnapshot(cycle: Int, stage: String): Map<String, Any>? = lifecycleReferences?.snapshot()?.plus(
        mapOf("inkCreationCount" to inkCreations.get(), "inkSamplingStride" to 256,
            "inkCreationCallerSampleScope" to "opt-in-stack-samples-not-exact-call-counts;no-object-retention",
            "inkCreationCallerSamples" to synchronized(inkCreationCallers) { inkCreationCallers.toMap() }))?.let { snapshot ->
        val buffers = ProfileSdkBufferReferenceProbe.capture(sdkBufferReferences, cycle, stage) {
            val sdkClass = Class.forName("androidx.ink.geometry.JvmMeshExtensions")
            sdkClass.getMethod("getMeshesReferencedByBuffers").invoke(null) as java.util.WeakHashMap<*, *>
        }
        sdkNativePointerObserver?.verifyInstalled()
        snapshot + mapOf("sdkBufferReferences" to (buffers ?: emptyMap<String, Any>()),
            "sdkNativePointerReferences" to (sdkNativePointers?.snapshot() ?: emptyMap<String, Any>()))
    }

    fun beginBranchLoad(noteId: Long) = branchLoads.begin(noteId)
    fun branchLoadStage(id: Long, stage: String) = branchLoads.stage(id, stage)
    fun finishBranchLoad(id: Long, failed: Boolean) = branchLoads.finish(id, failed)
    fun branchLoadSnapshot(noteId: Long) = branchLoads.snapshot(noteId)

    fun attach(session: ProfileCanvasAutomationSession) {
        com.lavacrafter.notes.performance.StartupStateObservation.observer?.event("canvas-attach")
        observeLifecycleReference("canvas-session", session)
        sessions[session.sessionId] = session
    }

    fun detach(sessionId: String, session: ProfileCanvasAutomationSession) {
        sessions.remove(sessionId, session)
    }

    fun sessionsForNote(noteId: Long): List<ProfileCanvasAutomationSession> =
        sessions.values.filter { it.noteId == noteId }.sortedBy(ProfileCanvasAutomationSession::sessionId)

    fun activeSessionCount(): Int = sessions.size

    fun clear() {
        sdkNativePointerObserver?.close()
        sdkNativePointerObserver = null
        sdkNativePointers = null
        sessions.clear()
        branchLoads.clear()
        lifecycleReferences = null
        sdkBufferReferences?.clear()
        sdkBufferReferences = null
    }
}
