// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.content.Context
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import com.lavacrafter.notes.ink.RenderMemoryCoordinator
import com.lavacrafter.notes.performance.RenderAllocationProbe
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Off-UI observations, never advertised as exact continuous native/PSS peaks. */
internal class ProfileMemoryAcceptanceProbe(
    private val context: Context,
    private val file: File,
    private val header: Map<String, Any?>,
) : AutoCloseable {
    private val lock = Any()
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private val evidenceStore = ProfileMemoryEvidenceStore(file)
    private val diagnosticMode = ProfileMemoryDiagnosticMode.resolve(
        header["lifecycleReferenceDiagnostics"] == true, header["lifecycleDiagnosticMode"] as? String)
    private val calibration = ProfileMemoryCalibrationMode.resolve(header["memoryCalibrationMode"] as? String, diagnosticMode)
    // Extra reads next to getPss only when the header says the diagnostic was resolved by the Activity.
    private val pssComponents = ProfilePssComponentDiagnostic.resolve(
        header["pssComponentDiagnostics"] == true, diagnosticMode, calibration.enabled,
        header["memoryDiagnosticWindow"] as? String ?: "none", interfering = false)
    @Volatile var foreignInput: ProfileForeignInputLog? = null
    @Volatile private var window = -2 to "open"
    private var failure: String? = null
    private var lastPssAt = 0L
    private var collectionNanos = 0L
    private var diagnosticNanos = 0L
    private var encodeNanos = 0L
    private var appendNanos = 0L
    private var publishNanos = 0L
    private var publishCount = 0L
    private var recordCount = 0L
    private var encodedChars = 0L
    private var closedStabilityEvidence: Map<String, Any?>? = null

    init {
        if (calibration.periodicSamples) executor.scheduleWithFixedDelay({
            try {
                synchronized(lock) {
                    val now = SystemClock.elapsedRealtimeNanos()
                    val includePss = now - lastPssAt >= 500_000_000L
                    append("sample", includePss)
                    if (includePss) lastPssAt = now
                }
            } catch (error: Throwable) {
                synchronized(lock) { failure = "memory-sampler: ${error.message}" }
            }
        }, 0, 50, TimeUnit.MILLISECONDS)
    }

    fun enter(cycle: Int, stage: String) {
        window = cycle to stage // No UI-thread wait for native/PSS or file I/O.
        ProfileCanvasAutomationBridge.lifecycleReferenceWindow(cycle, stage)
    }

    suspend fun checkpoint(valid: Boolean, identities: List<Map<String, Any?>>, extra: Map<String, Any?> = emptyMap()) {
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                append("checkpoint", true, mapOf("valid" to valid, "identity" to identities) + extra)
            }
        }
    }

    suspend fun closedStabilitySample(
        sequence: Int,
        closeRequestedAtNanos: Long,
        gcCountAtCloseRequest: Long?,
    ): ProfileClosedStability.Sample =
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                val row = append("closed-stability-sample", true, mapOf(
                    "stabilitySequence" to sequence, "closeRequestedAtNanos" to closeRequestedAtNanos,
                    "gcCountAtCloseRequest" to gcCountAtCloseRequest))
                fun number(value: Any?) = (value as? Number)?.toLong()
                @Suppress("UNCHECKED_CAST") val a = row["allocator"] as Map<String, Any?>
                @Suppress("UNCHECKED_CAST") val l = row["allocationLifetime"] as Map<String, Any?>
                // A missing count still fails as unclosed; only a reported drop is an overflow.
                val overflowCount = number(row["measurementOverflowCount"])
                val closed = window.second == "closed" && row["accountingCoherent"] == true &&
                    row["collectionWindowStable"] == true &&
                    listOf("grantedBytes", "retiredBytes", "leaseCount").all { number(a[it]) == 0L } &&
                    listOf("actualAllocatedBytes", "delayedRetirementBytes").all { number(l[it]) == 0L } &&
                    number(l["allocationCount"]) != null && number(l["allocationCount"]) == number(l["physicalReleaseCount"]) &&
                    listOf("pendingPersistenceJobs", "persistenceFailureEvents", "persistenceCancellationEvents")
                        .all { number(row[it]) == 0L } && overflowCount != null
                ProfileClosedStability.Sample(
                    row.getValue("collectionStartedAtNanos") as Long,
                    row.getValue("collectionEndedAtNanos") as Long,
                    row.getValue("nativeHeapAllocatedBytes") as Long,
                    row.getValue("pssKb") as Long, row.getValue("graphicsKb") as Long, closed,
                    measurementOverflow = overflowCount != null && overflowCount != 0L)
            }
        }

    fun preserveClosedStability(snapshot: Map<String, Any?>) {
        synchronized(lock) { closedStabilityEvidence = snapshot }
    }

    suspend fun publish(completedCycles: Int, error: String? = null,
        extraHeader: Map<String, Any?> = emptyMap()) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (error != null) failure = error
            val value = header + extraHeader +
                (closedStabilityEvidence?.let { mapOf("closedStabilityFinal" to it) }.orEmpty()) +
                (pssComponents?.let { mapOf("pssComponentDiagnosticFinal" to it.snapshot()) }.orEmpty()) +
                (foreignInput?.let { mapOf("foreignInputDiagnosticFinal" to it.snapshot()) }.orEmpty()) + mapOf(
                "completedCycles" to completedCycles, "failure" to failure,
                "peakScope" to "controlled-lifetime;native-pss-sampled;rss-kernel-high-water",
                "nativePollDelayMs" to 50, "pssPollTargetMs" to 500,
                "evidenceStorageVersion" to "disk-spooled-raw-json-v1",
                "clockScope" to "android-elapsed-realtime-nanos",
                "memoryCalibrationMode" to calibration.wireName,
                "memoryCalibrationDiagnostics" to calibration.enabled,
                "periodicSamplingEnabled" to calibration.periodicSamples,
            ) + (if (calibration.enabled) mapOf("calibrationTotals" to mapOf(
                "scope" to "serialized-probe-wall-time-not-ui-cpu;publication-excludes-current-call",
                "collectionNanos" to collectionNanos, "diagnosticNanos" to diagnosticNanos,
                "encodeNanos" to encodeNanos, "appendNanos" to appendNanos,
                "publishNanos" to publishNanos, "publishCount" to publishCount,
                "recordCount" to recordCount, "encodedChars" to encodedChars,
            )) else emptyMap())
            val started = if (calibration.enabled) SystemClock.elapsedRealtimeNanos() else 0L
            evidenceStore.publish(JSONObject(value).toString())
            if (calibration.enabled) {
                publishNanos += SystemClock.elapsedRealtimeNanos() - started
                publishCount++
            }
        }
    }

    private fun append(kind: String, pss: Boolean, extra: Map<String, Any?> = emptyMap()): Map<String, Any?> {
        val (cycle, stage) = window
        val collectionStartedAtNanos = SystemClock.elapsedRealtimeNanos()
        val status = File("/proc/self/status").readLines().associate { line ->
            line.substringBefore(':') to line.substringAfter(':').trim().substringBefore(' ')
        }
        val accounting = captureProfileAccounting(
            allocatorSnapshot = { RenderMemoryCoordinator.allocatorSnapshot(context) },
            lifetimeSnapshot = { RenderAllocationProbe.snapshot() }, generation = { it.generation })
        val allocator = accounting.allocator
        val lifetime = accounting.lifetime
        val at = SystemClock.elapsedRealtimeNanos()
        // Read-only counter of completed ART collections, taken just before native, so a closed
        // endpoint can be attributed to "a natural GC ran after close" or not. Never requests GC.
        val gcCount = artGcCount()
        val native = Debug.getNativeHeapAllocatedSize()
        val totalPss = if (pss) Debug.getPss() else null
        // Unchanged getPss above; the component reads follow it and carry their own clock spans.
        val pssComponentRead = if (pss) pssComponents?.capture(
            clock = SystemClock::elapsedRealtimeNanos,
            readStatus = { File("/proc/self/status").readLines() },
            readSummary = {
                val info = Debug.MemoryInfo()
                Debug.getMemoryInfo(info)
                ProfilePssComponentDiagnostic.SUMMARY_KEYS.associateWith { info.getMemoryStat(it) }
            }) else null
        // Only the explicit future measurement policy reads categories here. Full PSS remains
        // unmodified; Graphics is an additional, non-atomic Android accounting observation.
        val graphics = if (kind == "closed-stability-sample") {
            val info = Debug.MemoryInfo()
            Debug.getMemoryInfo(info)
            requireNotNull(info.getMemoryStat("summary.graphics")?.toLongOrNull())
        } else null
        // Record-only (Phase 7 §17.65): Android's PSS categories at checkpoints, read after the
        // acceptance interval closed so they cannot move it.
        val pssCategories = if (kind == "checkpoint") {
            val info = Debug.MemoryInfo()
            Debug.getMemoryInfo(info)
            info.memoryStats.toMap()
        } else null
        val ended = SystemClock.elapsedRealtimeNanos()
        // Opt-in observation after the original raw collection interval; never
        // requests GC or claims a GC event implies finalizer/native completion.
        val gcProgress = ProfileArtGcProgressProbe.capture(
            enabled = diagnosticMode.gcProgressEnabled || calibration.enabled && kind == "checkpoint",
            includeFullStats = kind == "checkpoint",
            clock = SystemClock::elapsedRealtimeNanos,
            gcCount = { Debug.getRuntimeStat("art.gc.gc-count") },
            runtimeStats = Debug::getRuntimeStats)
        val references = diagnosticMode.captureReferences(kind) {
            ProfileCanvasAutomationBridge.lifecycleReferenceSnapshot(cycle, stage)
        }
        val diagnosticMemory = diagnosticMode.captureMemory(kind, stage) {
            val started = SystemClock.elapsedRealtimeNanos()
            val info = Debug.MemoryInfo()
            Debug.getMemoryInfo(info)
            // Allocated bytes alone cannot distinguish retained native objects from
            // freed malloc capacity / resident pages. Keep these later diagnostic
            // reads separate from the original acceptance sample and its interval.
            val values = mapOf(
                "nativePssKb" to info.nativePss, "dalvikPssKb" to info.dalvikPss,
                "otherPssKb" to info.otherPss, "summary" to info.memoryStats.toMap(),
                "nativeHeapAllocatedBytes" to Debug.getNativeHeapAllocatedSize(),
                "nativeHeapFreeBytes" to Debug.getNativeHeapFreeSize(),
                "nativeHeapSizeBytes" to Debug.getNativeHeapSize(),
                "javaUsedBytes" to (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()),
                "javaCommittedBytes" to Runtime.getRuntime().totalMemory())
            values + mapOf("scope" to "opt-in-diagnostic-only-not-acceptance;android-memory-info",
                "collectionStartedAtNanos" to started,
                "collectionEndedAtNanos" to SystemClock.elapsedRealtimeNanos())
        }
        val diagnosticEnded = if (calibration.enabled) SystemClock.elapsedRealtimeNanos() else 0L
        val record = mapOf(
            "kind" to kind, "atNanos" to at, "cycle" to cycle, "stage" to stage,
            "collectionStartedAtNanos" to collectionStartedAtNanos,
            "collectionEndedAtNanos" to ended, "collectionWindowStable" to (window == (cycle to stage)),
            "nativeHeapAllocatedBytes" to native,
            "gcCount" to gcCount,
            "artGcProgressDiagnostic" to gcProgress,
            "pssKb" to totalPss,
            "rssKb" to status.getValue("VmRSS").toLong(),
            "rssHighWaterKb" to status.getValue("VmHWM").toLong(),
            "allocator" to mapOf("capBytes" to allocator.capBytes, "grantedBytes" to allocator.grantedBytes,
                "peakGrantedBytes" to allocator.peakGrantedBytes, "retiredBytes" to allocator.retiredBytes,
                "leaseCount" to allocator.leaseCount, "generation" to allocator.generation),
            "allocatorStall" to RenderMemoryCoordinator.allocatorStallDiagnostic(context),
            "allocationLifetime" to lifetime,
            "accountingCoherent" to accounting.coherent,
            "accountingSnapshotAttempts" to accounting.attempts,
            "accountingAfterGeneration" to accounting.afterGeneration,
            "measurementOverflowCount" to CanvasPerformanceMetrics.measurement?.evidenceOverflowCount(),
            "pendingPersistenceJobs" to ProfileCanvasAutomationBridge.pendingPersistenceJobs(),
            "nativeConstructionDiagnostic" to if (kind == "checkpoint")
                (com.lavacrafter.notes.performance.NativeConstructionDiagnostics.observer as? ProfileNativeConstructionCounter)?.snapshot()
                else null,
        ) + (graphics?.let { mapOf("graphicsKb" to it) }.orEmpty()) +
            (pssCategories?.let { mapOf("pssCategories" to it) }.orEmpty()) +
            (pssComponentRead?.let { mapOf("pssComponents" to it) }.orEmpty()) +
            ProfileCanvasAutomationBridge.persistenceOutcomeSnapshot() + extra + (references?.let { mapOf("lifecycleReferences" to it) }.orEmpty()) +
            (diagnosticMemory?.let { mapOf("lifecycleDiagnosticMemory" to it) }.orEmpty()) +
            (if (calibration.enabled) mapOf("calibrationCost" to mapOf(
                "collectionNanos" to ended - collectionStartedAtNanos,
                "diagnosticNanos" to diagnosticEnded - ended)) else emptyMap())
        val encodeStarted = if (calibration.enabled) SystemClock.elapsedRealtimeNanos() else 0L
        val encoded = JSONObject(record).toString()
        val appendStarted = if (calibration.enabled) SystemClock.elapsedRealtimeNanos() else 0L
        evidenceStore.append(encoded)
        if (calibration.enabled) {
            collectionNanos += ended - collectionStartedAtNanos
            diagnosticNanos += diagnosticEnded - ended
            encodeNanos += appendStarted - encodeStarted
            appendNanos += SystemClock.elapsedRealtimeNanos() - appendStarted
            recordCount++
            encodedChars += encoded.length
        }
        // Preserve only already-collected late diagnostic scalars incrementally.
        // NONE emits nothing; original raw reads and acceptance remain untouched.
        profileClosedMemoryDiagnosticEvent(diagnosticMode, kind, stage, cycle, header, diagnosticMemory)?.let {
            android.util.Log.i("LavaProfileCanvas", JSONObject(it).toString())
        }
        return record
    }

    override fun close() {
        executor.shutdown()
        check(executor.awaitTermination(10, TimeUnit.SECONDS)) { "memory sampler failed to terminate" }
        evidenceStore.close()
    }

    companion object {
        /** Completed ART collections so far, or null when the runtime does not report it. */
        fun artGcCount(): Long? = Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull()

        fun processIdentity(): Map<String, Any> {
            val stat = File("/proc/self/stat").readText().substringAfterLast(") ").trim().split(Regex("\\s+"))
            return mapOf("processId" to Process.myPid(), "processStartTicks" to stat[19])
        }
    }
}
